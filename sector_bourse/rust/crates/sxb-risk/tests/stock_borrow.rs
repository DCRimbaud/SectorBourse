//! 股票借券合同的离线行为测试。
//!
//! 测试覆盖日费向上取整与幂等、跨日累计、部分归还、召回/BUY_IN、归还身份冲突和状态边界。
//! 测试不访问游戏、账户现金、账本 payable、订单、UI 或持久化。
//!
//! 最近修改：2026-12-07 13:36:26 +08:00

use sxb_risk::{
    StockBorrowAccrualStatusV1, StockBorrowCloseStatusV1, StockBorrowContractStatusV1,
    StockBorrowContractV1, StockBorrowErrorCode, StockBorrowRecallStatusV1,
};
use sxb_types::{Money, Price, Quantity, RateBps, PRICE_SCALE};

const ACCOUNT: &str = "acct-borrow";
const INSTRUMENT: &str = "eq.short";
const POOL: &str = "pool-a";

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn price(whole_units: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = whole_units
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn bps(value: i64) -> Result<RateBps, Box<dyn std::error::Error>> {
    Ok(RateBps::from_minor_units(
        value.checked_mul(10_000).ok_or("bps fixture overflow")?,
    )?)
}

fn credits(value: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(value)?)
}

fn contract(
    borrow_id: &str,
    units: i64,
    daily_bps: i64,
    recall_eligible_tick: i64,
) -> Result<StockBorrowContractV1, Box<dyn std::error::Error>> {
    Ok(StockBorrowContractV1::new(
        borrow_id.to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        POOL.to_owned(),
        quantity(units)?,
        bps(daily_bps)?,
        0,
        recall_eligible_tick,
    )?)
}

#[test]
fn daily_fee_uses_risk_mark_quantity_and_ceiling_rounding() -> Result<(), Box<dyn std::error::Error>>
{
    let mut borrow = contract("borrow-fee", 100, 100, 10)?;
    let accrued = borrow.accrue_daily_fee(0, price(10)?)?;
    assert_eq!(accrued.status(), StockBorrowAccrualStatusV1::Applied);
    assert_eq!(accrued.accrual().quantity().units(), 100);
    assert_eq!(accrued.accrual().risk_mark(), price(10)?);
    assert_eq!(accrued.accrual().fee(), credits(10)?);
    assert_eq!(accrued.total_accrued_fee(), credits(10)?);

    let replay = borrow.accrue_daily_fee(0, price(10)?)?;
    assert_eq!(replay.status(), StockBorrowAccrualStatusV1::Replayed);
    assert_eq!(replay.total_accrued_fee(), credits(10)?);

    let next_day = borrow.accrue_daily_fee(1, price(20)?)?;
    assert_eq!(next_day.accrual().fee(), credits(20)?);
    assert_eq!(next_day.total_accrued_fee(), credits(30)?);
    Ok(())
}

#[test]
fn one_minor_unit_fee_is_rounded_up() -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-rounding", 1, 1, 1)?;
    let accrued = borrow.accrue_daily_fee(0, price(1)?)?;
    assert_eq!(accrued.accrual().fee().minor_units(), 1);
    Ok(())
}

#[test]
fn same_day_changed_mark_or_day_regression_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-idempotency", 100, 100, 1)?;
    borrow.accrue_daily_fee(1, price(10)?)?;
    assert_eq!(
        borrow
            .accrue_daily_fee(1, price(11)?)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::IdempotencyConflict)
    );
    borrow.accrue_daily_fee(2, price(10)?)?;
    assert_eq!(
        borrow
            .accrue_daily_fee(1, price(10)?)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    Ok(())
}

#[test]
fn partial_close_updates_remaining_quantity_and_replays_by_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-close", 100, 10, 1)?;
    let first = borrow.close_quantity("close-a".to_owned(), quantity(30)?, 5)?;
    assert_eq!(first.status(), StockBorrowCloseStatusV1::Applied);
    assert_eq!(first.returned_quantity().units(), 30);
    assert_eq!(first.remaining_quantity().units(), 70);
    assert_eq!(first.contract_status(), StockBorrowContractStatusV1::Active);
    let replay = borrow.close_quantity("close-a".to_owned(), quantity(30)?, 5)?;
    assert_eq!(replay.status(), StockBorrowCloseStatusV1::Replayed);
    assert_eq!(borrow.remaining_quantity().units(), 70);
    assert_eq!(
        borrow
            .close_quantity("close-a".to_owned(), quantity(30)?, 6)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::IdempotencyConflict)
    );
    let final_close = borrow.close_quantity("close-b".to_owned(), quantity(70)?, 6)?;
    assert_eq!(
        final_close.contract_status(),
        StockBorrowContractStatusV1::Closed
    );
    assert_eq!(final_close.remaining_quantity().units(), 0);
    Ok(())
}

#[test]
fn next_day_accrual_uses_post_close_remaining_quantity() -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-after-close", 100, 100, 1)?;
    borrow.accrue_daily_fee(0, price(10)?)?;
    borrow.close_quantity("close-part".to_owned(), quantity(40)?, 1)?;
    let replay = borrow.accrue_daily_fee(0, price(10)?)?;
    assert_eq!(replay.status(), StockBorrowAccrualStatusV1::Replayed);
    assert_eq!(replay.accrual().quantity().units(), 100);
    assert_eq!(replay.total_accrued_fee(), credits(10)?);
    let next = borrow.accrue_daily_fee(1, price(10)?)?;
    assert_eq!(next.accrual().quantity().units(), 60);
    assert_eq!(next.accrual().fee(), credits(6)?);
    assert_eq!(next.total_accrued_fee(), credits(16)?);
    Ok(())
}

#[test]
fn recall_is_idempotent_and_buy_in_requires_deadline_and_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-recall", 100, 10, 10)?;
    let recall = borrow.recall(10, 5)?;
    assert_eq!(recall.status(), StockBorrowRecallStatusV1::Applied);
    assert_eq!(recall.buy_in_deadline_tick(), 15);
    let replay = borrow.recall(10, 5)?;
    assert_eq!(replay.status(), StockBorrowRecallStatusV1::Replayed);
    assert_eq!(
        borrow
            .require_buy_in("a".repeat(64), 14)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidState)
    );
    borrow.require_buy_in("a".repeat(64), 15)?;
    assert_eq!(borrow.status(), StockBorrowContractStatusV1::BuyInRequired);
    let recall_replay = borrow.recall(10, 5)?;
    assert_eq!(recall_replay.status(), StockBorrowRecallStatusV1::Replayed);
    borrow.require_buy_in("a".repeat(64), 16)?;
    Ok(())
}

#[test]
fn closed_contract_cannot_accrue_or_close_again() -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-closed", 10, 10, 1)?;
    borrow.accrue_daily_fee(0, price(10)?)?;
    borrow.close_quantity("close-all".to_owned(), quantity(10)?, 2)?;
    let replay = borrow.accrue_daily_fee(0, price(10)?)?;
    assert_eq!(replay.status(), StockBorrowAccrualStatusV1::Replayed);
    assert_eq!(
        borrow
            .accrue_daily_fee(3, price(10)?)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidState)
    );
    assert_eq!(
        borrow
            .close_quantity("close-extra".to_owned(), quantity(1)?, 3)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidState)
    );
    Ok(())
}

#[test]
fn close_tick_cannot_precede_recall_or_buy_in() -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-close-order", 10, 10, 10)?;
    borrow.recall(10, 5)?;
    assert_eq!(
        borrow
            .close_quantity("close-before-recall".to_owned(), quantity(1)?, 9)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    borrow.require_buy_in("a".repeat(64), 15)?;
    assert_eq!(
        borrow
            .close_quantity("close-before-buy-in".to_owned(), quantity(1)?, 14)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    borrow.close_quantity("close-after-buy-in".to_owned(), quantity(1)?, 15)?;
    Ok(())
}

#[test]
fn over_return_missing_recall_and_close_tick_regression_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut borrow = contract("borrow-errors", 10, 10, 100)?;
    assert_eq!(
        borrow
            .close_quantity("close-over".to_owned(), quantity(11)?, 1)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InsufficientBorrowedQuantity)
    );
    borrow.close_quantity("close-first".to_owned(), quantity(2)?, 5)?;
    assert_eq!(
        borrow
            .close_quantity("close-back".to_owned(), quantity(2)?, 4)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    assert_eq!(
        borrow.recall(99, 5).err().map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    Ok(())
}

#[test]
fn invalid_construction_and_identifiers_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    assert_eq!(
        StockBorrowContractV1::new(
            "bad borrow".to_owned(),
            ACCOUNT.to_owned(),
            INSTRUMENT.to_owned(),
            POOL.to_owned(),
            quantity(1)?,
            bps(1)?,
            0,
            0,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidIdentifier)
    );
    assert_eq!(
        StockBorrowContractV1::new(
            "borrow-bad".to_owned(),
            ACCOUNT.to_owned(),
            INSTRUMENT.to_owned(),
            POOL.to_owned(),
            quantity(0)?,
            bps(1)?,
            0,
            0,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowErrorCode::InvalidInput)
    );
    Ok(())
}
