//! 账户级空头批次索引测试。
//!
//! 覆盖开仓/回补幂等、重复批次、基于旧批次的回补、部分与全部移除、跨账户拒绝。测试只更新内存
//! 空头索引，不提交账本或借券池。
//!
//! 最近修改：2026-12-07 17:58:57 +08:00

use sxb_risk::StockBorrowContractV1;
use sxb_short::{
    ShortBookApplyStatusV1, ShortBookErrorCode, ShortCoverFillInputV1, ShortCoverFillPlanV1,
    ShortOpenFillInputV1, ShortOpenFillPlanV1, ShortPositionBookV1,
};
use sxb_types::{Money, Price, Quantity, RateBps, PRICE_SCALE};

const ACCOUNT: &str = "acct-short";
const INSTRUMENT: &str = "eq.short";
const POOL: &str = "pool-main";
const BORROW: &str = "borrow-main";

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn price(value: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = value
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn borrow(units: i64) -> Result<StockBorrowContractV1, Box<dyn std::error::Error>> {
    Ok(StockBorrowContractV1::new(
        BORROW.to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        POOL.to_owned(),
        quantity(units)?,
        RateBps::from_minor_units(100_000)?,
        0,
        1,
    )?)
}

fn open_plan(
    transaction_id: &str,
    lot_id: &str,
    units: i64,
) -> Result<ShortOpenFillPlanV1, Box<dyn std::error::Error>> {
    let contract = borrow(units)?;
    Ok(ShortOpenFillPlanV1::create(
        ShortOpenFillInputV1::new(
            transaction_id.to_owned(),
            format!("idem-{transaction_id}"),
            ACCOUNT.to_owned(),
            INSTRUMENT.to_owned(),
            BORROW.to_owned(),
            format!("fill-{transaction_id}"),
            lot_id.to_owned(),
            0,
            quantity(units)?,
            price(10)?,
            Money::zero(),
            Money::zero(),
        )?,
        &contract,
    )?)
}

fn cover_plan(
    transaction_id: &str,
    lot: &sxb_short::ShortPositionLotV1,
    units: i64,
    tick: u64,
) -> Result<ShortCoverFillPlanV1, Box<dyn std::error::Error>> {
    Ok(ShortCoverFillPlanV1::create(
        ShortCoverFillInputV1::new(
            transaction_id.to_owned(),
            format!("idem-{transaction_id}"),
            format!("fill-{transaction_id}"),
            tick,
            quantity(units)?,
            price(8)?,
            Money::zero(),
            Money::zero(),
        )?,
        lot,
    )?)
}

#[test]
fn open_applies_and_replays_by_transaction_identity() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let plan = open_plan("tx-open", "lot-open", 100)?;
    let first = book.apply_open(plan.clone())?;
    assert_eq!(first.status(), ShortBookApplyStatusV1::Applied);
    assert_eq!(first.lot().map(|lot| lot.quantity().units()), Some(100));
    assert_eq!(book.lots().len(), 1);
    let replay = book.apply_open(plan)?;
    assert_eq!(replay.status(), ShortBookApplyStatusV1::Replayed);
    assert_eq!(book.lots().len(), 1);
    Ok(())
}

#[test]
fn duplicate_lot_and_transaction_conflicts_are_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let first = open_plan("tx-open", "lot-shared", 10)?;
    book.apply_open(first.clone())?;
    assert_eq!(
        book.apply_open(open_plan("tx-other", "lot-shared", 10)?)
            .err()
            .map(|error| error.code()),
        Some(ShortBookErrorCode::DuplicateLot)
    );
    let conflicting = open_plan("tx-open", "lot-different", 10)?;
    assert_eq!(
        book.apply_open(conflicting).err().map(|error| error.code()),
        Some(ShortBookErrorCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn partial_cover_updates_lot_and_replays() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-open", "lot-cover", 100)?;
    book.apply_open(open.clone())?;
    let cover = cover_plan("tx-cover", open.lot(), 40, 1)?;
    let applied = book.apply_cover(cover.clone())?;
    assert_eq!(applied.status(), ShortBookApplyStatusV1::Applied);
    assert_eq!(applied.lot().map(|lot| lot.quantity().units()), Some(60));
    let replay = book.apply_cover(cover)?;
    assert_eq!(replay.status(), ShortBookApplyStatusV1::Replayed);
    assert_eq!(
        book.lot("lot-cover").map(|lot| lot.quantity().units()),
        Some(60)
    );
    Ok(())
}

#[test]
fn cover_based_on_stale_lot_is_rejected_after_partial_fill(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-open", "lot-stale", 100)?;
    book.apply_open(open.clone())?;
    book.apply_cover(cover_plan("tx-cover-a", open.lot(), 40, 1)?)?;
    assert_eq!(
        book.apply_cover(cover_plan("tx-cover-b", open.lot(), 30, 2)?)
            .err()
            .map(|error| error.code()),
        Some(ShortBookErrorCode::StaleLot)
    );
    Ok(())
}

#[test]
fn full_cover_removes_lot_and_replay_does_not_restore_it() -> Result<(), Box<dyn std::error::Error>>
{
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-open", "lot-full", 10)?;
    book.apply_open(open.clone())?;
    let cover = cover_plan("tx-cover", open.lot(), 10, 1)?;
    let applied = book.apply_cover(cover.clone())?;
    assert!(applied.lot().is_none());
    assert!(book.lots().is_empty());
    let replay = book.apply_cover(cover)?;
    assert_eq!(replay.status(), ShortBookApplyStatusV1::Replayed);
    assert!(book.lots().is_empty());
    assert_eq!(
        book.apply_open(open_plan("tx-reopen", "lot-full", 10)?)
            .err()
            .map(|error| error.code()),
        Some(ShortBookErrorCode::DuplicateLot)
    );
    Ok(())
}

#[test]
fn cross_account_plan_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new("other-account".to_owned())?;
    assert_eq!(
        book.apply_open(open_plan("tx-open", "lot-cross", 10)?)
            .err()
            .map(|error| error.code()),
        Some(ShortBookErrorCode::AccountMismatch)
    );
    Ok(())
}
