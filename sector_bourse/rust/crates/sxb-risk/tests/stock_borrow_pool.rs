//! 单标的借券池额度与合同生命周期测试。
//!
//! 覆盖预留/释放/承诺/归还恒等式、请求和归还幂等、供应不足、合同创建、费用与召回代理，以及
//! 重放不重复返还供应。测试不访问游戏、订单、现金、账本、UI 或持久化。
//!
//! 最近修改：2026-12-07 13:49:28 +08:00

use sxb_risk::{
    StockBorrowPoolCommitStatusV1, StockBorrowPoolErrorCode, StockBorrowPoolReleaseStatusV1,
    StockBorrowPoolReservationStatusV1, StockBorrowPoolV1,
};
use sxb_types::{Money, Price, Quantity, RateBps, PRICE_SCALE};

const POOL: &str = "pool-main";
const INSTRUMENT: &str = "eq.short";
const ACCOUNT: &str = "acct-short";

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn bps(value: i64) -> Result<RateBps, Box<dyn std::error::Error>> {
    Ok(RateBps::from_minor_units(
        value.checked_mul(10_000).ok_or("bps fixture overflow")?,
    )?)
}

fn price(value: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = value
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn credits(value: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(value)?)
}

fn pool(total: i64, daily_rate_bps: i64) -> Result<StockBorrowPoolV1, Box<dyn std::error::Error>> {
    Ok(StockBorrowPoolV1::new(
        POOL.to_owned(),
        INSTRUMENT.to_owned(),
        quantity(total)?,
        bps(daily_rate_bps)?,
    )?)
}

#[test]
fn reserve_moves_supply_and_replays_by_request_payload() -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    let first = pool.reserve("req-a".to_owned(), quantity(40)?, 1)?;
    assert_eq!(first.status(), StockBorrowPoolReservationStatusV1::Applied);
    assert_eq!(pool.unencumbered_quantity().units(), 60);
    assert_eq!(pool.reserved_quantity().units(), 40);
    assert_eq!(pool.borrowed_quantity().units(), 0);
    let replay = pool.reserve("req-a".to_owned(), quantity(40)?, 1)?;
    assert_eq!(
        replay.status(),
        StockBorrowPoolReservationStatusV1::Replayed
    );
    assert_eq!(pool.reserved_quantity().units(), 40);
    assert_eq!(
        pool.reserve("req-a".to_owned(), quantity(39)?, 1)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn insufficient_supply_and_invalid_pool_inputs_are_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(10, 100)?;
    assert_eq!(
        pool.reserve("req-over".to_owned(), quantity(11)?, 1)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::InsufficientSupply)
    );
    assert_eq!(
        StockBorrowPoolV1::new(
            POOL.to_owned(),
            INSTRUMENT.to_owned(),
            quantity(0)?,
            bps(100)?,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::InvalidInput)
    );
    Ok(())
}

#[test]
fn release_returns_supply_and_replays_without_double_credit(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-a".to_owned(), quantity(40)?, 1)?;
    let release = pool.release("release-a".to_owned(), "req-a".to_owned())?;
    assert_eq!(release.status(), StockBorrowPoolReleaseStatusV1::Applied);
    assert_eq!(pool.unencumbered_quantity().units(), 100);
    assert_eq!(pool.reserved_quantity().units(), 0);
    let delayed_reserve_retry = pool.reserve("req-a".to_owned(), quantity(40)?, 1)?;
    assert_eq!(
        delayed_reserve_retry.status(),
        StockBorrowPoolReservationStatusV1::PreviouslyReleased
    );
    assert_eq!(pool.unencumbered_quantity().units(), 100);
    assert_eq!(pool.reserved_quantity().units(), 0);
    let replay = pool.release("release-a".to_owned(), "req-a".to_owned())?;
    assert_eq!(replay.status(), StockBorrowPoolReleaseStatusV1::Replayed);
    assert_eq!(pool.unencumbered_quantity().units(), 100);
    assert_eq!(
        pool.release("release-a".to_owned(), "req-b".to_owned())
            .err()
            .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn commit_converts_reservation_into_contract_and_replays() -> Result<(), Box<dyn std::error::Error>>
{
    let mut pool = pool(100, 100)?;
    pool.reserve("req-commit".to_owned(), quantity(40)?, 1)?;
    let commit = pool.commit(
        "req-commit".to_owned(),
        "borrow-a".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    assert_eq!(commit.status(), StockBorrowPoolCommitStatusV1::Applied);
    assert_eq!(commit.contract().remaining_quantity().units(), 40);
    assert_eq!(commit.contract().daily_fee_rate(), bps(100)?);
    assert_eq!(pool.unencumbered_quantity().units(), 60);
    assert_eq!(pool.reserved_quantity().units(), 0);
    assert_eq!(pool.borrowed_quantity().units(), 40);

    let replay = pool.commit(
        "req-commit".to_owned(),
        "borrow-a".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    assert_eq!(replay.status(), StockBorrowPoolCommitStatusV1::Replayed);
    assert_eq!(pool.borrowed_quantity().units(), 40);
    Ok(())
}

#[test]
fn reserved_slice_commit_preserves_remainder_and_replays_by_borrow_id(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-slices".to_owned(), quantity(40)?, 1)?;
    let first = pool.commit_reserved_slice(
        "req-slices".to_owned(),
        "borrow-a".to_owned(),
        ACCOUNT.to_owned(),
        quantity(15)?,
        1,
        10,
    )?;
    assert_eq!(first.status(), StockBorrowPoolCommitStatusV1::Applied);
    assert_eq!(first.contract().remaining_quantity().units(), 15);
    assert_eq!(
        pool.active_reservation_quantity("req-slices")
            .map(|q| q.units()),
        Some(25)
    );
    assert_eq!(pool.reserved_quantity().units(), 25);
    assert_eq!(pool.borrowed_quantity().units(), 15);
    let replay = pool.commit_reserved_slice(
        "req-slices".to_owned(),
        "borrow-a".to_owned(),
        ACCOUNT.to_owned(),
        quantity(15)?,
        1,
        10,
    )?;
    assert_eq!(replay.status(), StockBorrowPoolCommitStatusV1::Replayed);
    assert_eq!(pool.reserved_quantity().units(), 25);
    assert_eq!(pool.borrowed_quantity().units(), 15);

    let last = pool.commit_reserved_slice(
        "req-slices".to_owned(),
        "borrow-b".to_owned(),
        ACCOUNT.to_owned(),
        quantity(25)?,
        2,
        10,
    )?;
    assert_eq!(last.status(), StockBorrowPoolCommitStatusV1::Applied);
    assert_eq!(pool.active_reservation_quantity("req-slices"), None);
    assert!(pool.has_released_request("req-slices"));
    assert_eq!(pool.reserved_quantity().units(), 0);
    assert_eq!(pool.borrowed_quantity().units(), 40);
    assert_eq!(pool.unencumbered_quantity().units(), 60);
    assert_eq!(
        pool.reserve("req-slices".to_owned(), quantity(40)?, 1)
            .err()
            .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn committed_contract_cannot_open_before_reservation() -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-order".to_owned(), quantity(10)?, 10)?;
    assert_eq!(
        pool.commit(
            "req-order".to_owned(),
            "borrow-order".to_owned(),
            ACCOUNT.to_owned(),
            9,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::InvalidInput)
    );
    assert_eq!(pool.reserved_quantity().units(), 10);
    assert_eq!(pool.borrowed_quantity().units(), 0);
    Ok(())
}

#[test]
fn committed_request_payload_cannot_be_reused() -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-commit".to_owned(), quantity(10)?, 1)?;
    pool.commit(
        "req-commit".to_owned(),
        "borrow-a".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    assert_eq!(
        pool.commit(
            "req-commit".to_owned(),
            "borrow-b".to_owned(),
            ACCOUNT.to_owned(),
            1,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::IdempotencyConflict)
    );
    assert_eq!(
        pool.commit(
            "req-commit".to_owned(),
            "borrow-a".to_owned(),
            "other-account".to_owned(),
            1,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn partial_and_full_close_return_only_new_quantity_to_supply(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-close".to_owned(), quantity(40)?, 1)?;
    pool.commit(
        "req-close".to_owned(),
        "borrow-close".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    let first = pool.close_borrowed(
        "borrow-close".to_owned(),
        "close-a".to_owned(),
        quantity(10)?,
        10,
    )?;
    assert_eq!(first.returned_quantity().units(), 10);
    assert_eq!(pool.unencumbered_quantity().units(), 70);
    assert_eq!(pool.borrowed_quantity().units(), 30);
    let replay = pool.close_borrowed(
        "borrow-close".to_owned(),
        "close-a".to_owned(),
        quantity(10)?,
        10,
    )?;
    assert_eq!(
        replay.status(),
        sxb_risk::StockBorrowCloseStatusV1::Replayed
    );
    assert_eq!(pool.unencumbered_quantity().units(), 70);
    let final_close = pool.close_borrowed(
        "borrow-close".to_owned(),
        "close-b".to_owned(),
        quantity(30)?,
        11,
    )?;
    assert_eq!(
        final_close.contract_status(),
        sxb_risk::StockBorrowContractStatusV1::Closed
    );
    assert_eq!(pool.unencumbered_quantity().units(), 100);
    assert_eq!(pool.borrowed_quantity().units(), 0);
    Ok(())
}

#[test]
fn over_close_preserves_contract_quantity_error() -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-over-close".to_owned(), quantity(10)?, 1)?;
    pool.commit(
        "req-over-close".to_owned(),
        "borrow-over-close".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    assert_eq!(
        pool.close_borrowed(
            "borrow-over-close".to_owned(),
            "close-over".to_owned(),
            quantity(11)?,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::InsufficientBorrowedQuantity)
    );
    assert_eq!(pool.borrowed_quantity().units(), 10);
    Ok(())
}

#[test]
fn fee_and_recall_proxy_to_owned_contract() -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    pool.reserve("req-proxy".to_owned(), quantity(40)?, 1)?;
    pool.commit(
        "req-proxy".to_owned(),
        "borrow-proxy".to_owned(),
        ACCOUNT.to_owned(),
        1,
        10,
    )?;
    let accrual = pool.accrue_borrow_fee("borrow-proxy", 0, price(10)?)?;
    assert_eq!(accrual.accrual().fee(), credits(4)?);
    assert_eq!(pool.accrued_borrow_fee("borrow-proxy"), Some(credits(4)?));
    let recall = pool.recall_borrow("borrow-proxy", 10, 5)?;
    assert_eq!(recall.buy_in_deadline_tick(), 15);
    assert_eq!(
        pool.contract("borrow-proxy")
            .map(|contract| contract.status()),
        Some(sxb_risk::StockBorrowContractStatusV1::Recalled)
    );
    Ok(())
}

#[test]
fn missing_reservation_contract_and_released_request_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = pool(100, 100)?;
    assert_eq!(
        pool.commit(
            "missing".to_owned(),
            "borrow-missing".to_owned(),
            ACCOUNT.to_owned(),
            1,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::ReservationNotFound)
    );
    assert_eq!(
        pool.close_borrowed(
            "borrow-missing".to_owned(),
            "close-missing".to_owned(),
            quantity(1)?,
            1,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::ContractNotFound)
    );
    pool.reserve("req-release".to_owned(), quantity(10)?, 1)?;
    pool.release("release-a".to_owned(), "req-release".to_owned())?;
    assert_eq!(
        pool.commit(
            "req-release".to_owned(),
            "borrow-released".to_owned(),
            ACCOUNT.to_owned(),
            1,
            10,
        )
        .err()
        .map(|error| error.code()),
        Some(StockBorrowPoolErrorCode::ReservationNotFound)
    );
    Ok(())
}
