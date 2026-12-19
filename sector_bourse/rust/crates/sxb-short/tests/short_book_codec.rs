//! 空头批次账本 canonical 快照往返和失败关闭测试。

use sxb_risk::StockBorrowContractV1;
use sxb_short::{
    decode_short_position_book_snapshot, encode_short_position_book_snapshot,
    ShortBookApplyStatusV1, ShortBookErrorCode, ShortCoverFillInputV1, ShortCoverFillPlanV1,
    ShortOpenFillInputV1, ShortOpenFillPlanV1, ShortPositionBookV1,
};
use sxb_types::{Money, Price, Quantity, RateBps, PRICE_SCALE};

const ACCOUNT: &str = "acct-short-codec";
const INSTRUMENT: &str = "eq.short.codec";
const POOL: &str = "pool-codec";
const BORROW: &str = "borrow-codec";

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn price(value: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = value.checked_mul(PRICE_SCALE).ok_or("price overflow")?;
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
            Money::from_minor_units(3),
            Money::from_minor_units(3),
        )?,
        &borrow(units)?,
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
            Money::from_minor_units(2),
            Money::from_minor_units(100),
        )?,
        lot,
    )?)
}

#[test]
fn empty_book_round_trips_canonically() -> Result<(), Box<dyn std::error::Error>> {
    let book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let encoded = encode_short_position_book_snapshot(&book)?;
    let decoded = decode_short_position_book_snapshot(&encoded)?;
    assert_eq!(decoded, book);
    assert_eq!(encode_short_position_book_snapshot(&decoded)?, encoded);
    Ok(())
}

#[test]
fn open_and_partial_cover_survive_round_trip_and_replay() -> Result<(), Box<dyn std::error::Error>>
{
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-open", "lot-codec", 100)?;
    book.apply_open(open.clone())?;
    let cover = cover_plan("tx-cover", open.lot(), 40, 1)?;
    book.apply_cover(cover.clone())?;

    let encoded = encode_short_position_book_snapshot(&book)?;
    let mut decoded = decode_short_position_book_snapshot(&encoded)?;
    assert_eq!(decoded, book);
    assert_eq!(
        decoded.apply_open(open)?.status(),
        ShortBookApplyStatusV1::Replayed
    );
    assert_eq!(
        decoded.apply_cover(cover)?.status(),
        ShortBookApplyStatusV1::Replayed
    );
    assert_eq!(
        decoded.lot("lot-codec").map(|lot| lot.quantity().units()),
        Some(60)
    );
    Ok(())
}

#[test]
fn fully_covered_lot_identity_survives_round_trip() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-open", "lot-closed", 10)?;
    book.apply_open(open.clone())?;
    book.apply_cover(cover_plan("tx-cover", open.lot(), 10, 1)?)?;

    let encoded = encode_short_position_book_snapshot(&book)?;
    let mut decoded = decode_short_position_book_snapshot(&encoded)?;
    assert!(decoded.lots().is_empty());
    assert_eq!(
        decoded
            .apply_open(open_plan("tx-reopen", "lot-closed", 10)?)
            .err()
            .map(|failure| failure.code()),
        Some(ShortBookErrorCode::DuplicateLot)
    );
    Ok(())
}

#[test]
fn noncanonical_or_tampered_source_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let encoded = encode_short_position_book_snapshot(&book)?;
    let pretty = encoded.replacen('{', "{ ", 1);
    assert_eq!(
        decode_short_position_book_snapshot(&pretty)
            .err()
            .map(|failure| failure.code()),
        Some(ShortBookErrorCode::NonCanonicalSnapshot)
    );
    let tampered = encoded.replacen("\"state_hash\":\"", "\"state_hash\":\"0", 1);
    assert!(decode_short_position_book_snapshot(&tampered).is_err());
    Ok(())
}
