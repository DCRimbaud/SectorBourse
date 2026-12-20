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

struct FixedSeedRng {
    state: u64,
}

impl FixedSeedRng {
    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

fn encode_partial_cover_fixture() -> Result<String, Box<dyn std::error::Error>> {
    let mut book = ShortPositionBookV1::new(ACCOUNT.to_owned())?;
    let open = open_plan("tx-corruption-open", "lot-corruption", 100)?;
    book.apply_open(open.clone())?;
    book.apply_cover(cover_plan("tx-corruption-cover", open.lot(), 40, 1)?)?;
    encode_short_position_book_snapshot(&book).map_err(Into::into)
}

fn assert_short_corruption_rejected(
    label: &str,
    source: &str,
) -> Result<(), Box<dyn std::error::Error>> {
    use std::panic::{catch_unwind, AssertUnwindSafe};

    match catch_unwind(AssertUnwindSafe(|| {
        decode_short_position_book_snapshot(source)
    })) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(decoded)) => Err(format!(
            "{label}: corrupted short book was accepted; canonical={}",
            encode_short_position_book_snapshot(&decoded)?
        )
        .into()),
        Err(_) => Err(format!("{label}: short book codec panicked on corrupted input").into()),
    }
}

#[test]
fn fixed_seed_short_book_corruption_fails_closed_without_panicking(
) -> Result<(), Box<dyn std::error::Error>> {
    let encoded = encode_partial_cover_fixture()?;
    let decoded = decode_short_position_book_snapshot(&encoded)?;
    assert_eq!(encode_short_position_book_snapshot(&decoded)?, encoded);

    for end in 0..encoded.len() {
        let prefix = encoded
            .get(..end)
            .ok_or("truncation boundary escaped encoded book")?;
        assert_short_corruption_rejected(&format!("truncate/end={end}"), prefix)?;
    }

    const FIXED_SEED: u64 = 0x5342_5348_4f52_5431;
    const CASES_PER_OPERATION: usize = 128;
    let operations = [
        (FIXED_SEED ^ 0x4249_545f_464c_4950, "bit-flip"),
        (FIXED_SEED ^ 0x5245_504c_4143_4531, "replace"),
        (FIXED_SEED ^ 0x494e_5345_5254_3031, "insert"),
        (FIXED_SEED ^ 0x4445_4c45_5445_3031, "delete"),
    ];
    for (seed, operation) in operations {
        let mut rng = FixedSeedRng::new(seed);
        for case_index in 0..CASES_PER_OPERATION {
            let mut bytes = encoded.as_bytes().to_vec();
            let detail = match operation {
                "bit-flip" => {
                    let offset = rng.bounded(bytes.len());
                    let bit = u8::try_from(rng.bounded(7))?;
                    let target = bytes.get_mut(offset).ok_or("bit-flip offset escaped")?;
                    *target ^= 1u8 << bit;
                    format!("offset={offset}/bit={bit}")
                }
                "replace" => {
                    let offset = rng.bounded(bytes.len());
                    let target = bytes.get_mut(offset).ok_or("replace offset escaped")?;
                    let mut replacement = 0x21 + u8::try_from(rng.bounded(94))?;
                    if replacement == *target {
                        replacement = if replacement == 0x7e {
                            0x21
                        } else {
                            replacement + 1
                        };
                    }
                    *target = replacement;
                    format!("offset={offset}/byte={replacement:#04x}")
                }
                "insert" => {
                    let offset = rng.bounded(bytes.len().saturating_add(1));
                    let inserted = 0x21 + u8::try_from(rng.bounded(94))?;
                    bytes.insert(offset, inserted);
                    format!("offset={offset}/byte={inserted:#04x}")
                }
                "delete" => {
                    if bytes.is_empty() {
                        return Err("corruption fixture unexpectedly empty".into());
                    }
                    let offset = rng.bounded(bytes.len());
                    let removed = bytes.remove(offset);
                    format!("offset={offset}/byte={removed:#04x}")
                }
                _ => return Err("unknown corruption operation".into()),
            };
            let mutated = String::from_utf8(bytes)?;
            assert_short_corruption_rejected(
                &format!(
                    "fixed-seed/seed={seed:#018x}/case={case_index}/operation={operation}/{detail}"
                ),
                &mutated,
            )?;
        }
    }
    Ok(())
}
