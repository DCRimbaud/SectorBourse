//! 文件：rust/crates/sxb-market/tests/market_lane_state.rs
//! 职责：验证不可变市场 lane 的 tick 推进、日终游标、次日 bundle 和失败闭包。
//!
//! 失败不变量：非法输入、时钟分歧、hash/版本/预算不一致和重复开盘不得产生部分结果。
//! 边界：只使用纯内存值构造器，不访问 ABI、Java、游戏、文件或共享证据。
//! 最近修改：2026-12-19 21:15:00 +08:00。

use std::collections::BTreeMap;
use sxb_market::{
    advance_all_snapshots_to_next_tick_v1, advance_snapshot_to_next_tick_v1,
    apply_fill_to_market_lane_v1, apply_next_day_open_v1, calculate_market_day_open_quote_v1,
    close_day_v1, transition_market_price_v1, validate_market_lane_state_v1,
    FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
    LiquidityDayState, LiquiditySnapshot, MarketDayOpenBundleV1, MarketLaneErrorCodeV1,
    MarketLaneSetV1, MarketPriceTransitionInputV1, MARKET_CANONICAL_ENCODING_VERSION,
    MARKET_MATH_ALGORITHM_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_types::{Price, Quantity, RateBps, RatePpm};

const TICKS_PER_DAY: u32 = 3;
const INSTRUMENT_A: &str = "equity:aaa";
const INSTRUMENT_B: &str = "equity:bbb";
const GENERATION: &str = "0000000001";

#[allow(clippy::too_many_arguments)]
fn state(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    tick: u64,
    tick_cursor: u64,
    daily_consumed: i64,
    snapshot_version: u64,
    day_version: u64,
) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
    let (snapshot, day, impact, _) = lane_parts(
        instrument_id,
        generation_id,
        day_id,
        tick,
        tick_cursor,
        daily_consumed,
        snapshot_version,
        day_version,
    )?;
    let executable_price = snapshot.ask();
    Ok(FillStagedCommitMarketStateV1::with_execution(
        snapshot,
        day,
        impact,
        InstrumentStatus::Active,
        InstrumentAvailability::Tradable,
        executable_price,
    )?)
}

#[allow(clippy::too_many_arguments)]
fn lane_parts(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    tick: u64,
    tick_cursor: u64,
    daily_consumed: i64,
    snapshot_version: u64,
    day_version: u64,
) -> Result<(LiquiditySnapshot, LiquidityDayState, ImpactState, Price), Box<dyn std::error::Error>>
{
    let ticks_per_day = TICKS_PER_DAY;
    let budgets = [400_000_i64, 300_000, 300_000];
    let tick_index = usize::try_from(tick)?;
    let tick_budget = *budgets
        .get(tick_index)
        .ok_or("snapshot tick has no budget")?;
    let mut tick_consumed = vec![Quantity::from_units(0)?; usize::try_from(ticks_per_day)?];
    if daily_consumed > 0 {
        tick_consumed[0] = Quantity::from_units(daily_consumed)?;
    }
    let impact = ImpactState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(50_000)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(40_000)?,
        None,
        None,
        0,
        0,
        MARKET_MATH_ALGORITHM_VERSION.to_owned(),
        1,
    )?;
    let day = LiquidityDayState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        day_id,
        generation_id.to_owned(),
        2,
        "b".repeat(64),
        "participant.open.0001".to_owned(),
        "d".repeat(64),
        Quantity::from_units(1_000_000)?,
        ticks_per_day,
        1,
        "f".repeat(64),
        vec![
            Quantity::from_units(400_000)?,
            Quantity::from_units(700_000)?,
            Quantity::from_units(1_000_000)?,
        ],
        vec![
            Quantity::from_units(400_000)?,
            Quantity::from_units(300_000)?,
            Quantity::from_units(300_000)?,
        ],
        "c".repeat(64),
        RatePpm::from_unit_interval(500_000)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(daily_consumed)?,
        tick_consumed,
        tick_cursor,
        0,
        day_version,
    )?;
    let quote = calculate_market_day_open_quote_v1(100_000, 100)
        .map_err(|error| error.diagnostic_code())?;
    let snapshot = LiquiditySnapshot::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation_id.to_owned(),
        Price::from_raw(100_000)?,
        quote.bid(),
        quote.ask(),
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(100)?,
        Quantity::from_units(1)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(tick_budget)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(daily_consumed)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(50_000)?,
        RateBps::from_minor_units(50_000)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(40_000)?,
        impact.state_version(),
        impact.impact_state_hash().to_owned(),
        2,
        "b".repeat(64),
        "a".repeat(64),
        "participant.open.0001".to_owned(),
        "d".repeat(64),
        "participant.liquidity.0001".to_owned(),
        "e".repeat(64),
        snapshot_version,
    )?;
    Ok((snapshot, day, impact, quote.ask()))
}

fn initial_lane(
    instrument_id: &str,
    day_id: u64,
) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
    state(instrument_id, GENERATION, day_id, 0, 0, 0, 1, 1)
}

fn final_tick_lane(
    instrument_id: &str,
    day_id: u64,
    daily_consumed: i64,
    day_version: u64,
) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
    state(
        instrument_id,
        GENERATION,
        day_id,
        2,
        2,
        daily_consumed,
        day_version,
        day_version,
    )
}

fn closed_lanes(
    day_id: u64,
) -> Result<BTreeMap<String, FillStagedCommitMarketStateV1>, Box<dyn std::error::Error>> {
    let mut lanes = BTreeMap::new();
    for instrument_id in [INSTRUMENT_B, INSTRUMENT_A] {
        let final_tick = final_tick_lane(instrument_id, day_id, 100_000, 3)?;
        let closed = close_day_v1(&final_tick)?.ok_or("day did not close")?;
        lanes.insert(instrument_id.to_owned(), closed);
    }
    Ok(lanes)
}

fn next_day_lanes(
    day_id: u64,
    generation_id: &str,
) -> Result<BTreeMap<String, FillStagedCommitMarketStateV1>, Box<dyn std::error::Error>> {
    let mut lanes = BTreeMap::new();
    for instrument_id in [INSTRUMENT_B, INSTRUMENT_A] {
        lanes.insert(
            instrument_id.to_owned(),
            state(instrument_id, generation_id, day_id, 0, 0, 0, 1, 1)?,
        );
    }
    Ok(lanes)
}

#[test]
fn market_lane_fill_transition_updates_consumption_cursor_sequence_and_impact(
) -> Result<(), Box<dyn std::error::Error>> {
    let before = initial_lane(INSTRUMENT_A, 100)?;
    let after_impact = ImpactState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        INSTRUMENT_A.to_owned(),
        RateBps::from_minor_units(1_000)?,
        RateBps::from_minor_units(50_000)?,
        RateBps::from_minor_units(500)?,
        RateBps::from_minor_units(40_000)?,
        Some("e".repeat(64)),
        Some("fill.market.0001".to_owned()),
        0,
        1,
        MARKET_MATH_ALGORITHM_VERSION.to_owned(),
        2,
    )?;

    let after = apply_fill_to_market_lane_v1(
        &before,
        0,
        Quantity::from_units(100_000)?,
        Quantity::from_units(100_000)?,
        1,
        &after_impact,
    )?;

    validate_market_lane_state_v1(&after)?;
    assert_eq!(1, before.snapshot().state_version());
    assert_eq!(2, after.snapshot().state_version());
    assert_eq!(2, after.day_state().state_version());
    assert_eq!(1, after.day_state().tick_cursor());
    assert_eq!(1, after.day_state().last_committed_fill_seq());
    assert_eq!(100_000, after.snapshot().daily_player_consumed().units());
    assert_eq!(100_000, after.day_state().tick_consumed()[0].units());
    assert_eq!(0, after.day_state().tick_consumed()[1].units());
    assert_eq!(1_000, after.snapshot().permanent_impact().minor_units());
    assert_eq!(500, after.snapshot().inventory_pressure_bps().minor_units());
    assert_eq!(2, after.snapshot().impact_state_version());
    assert_eq!(
        after_impact.impact_state_hash(),
        after.snapshot().impact_state_hash()
    );
    assert_ne!(
        before.snapshot().snapshot_hash(),
        after.snapshot().snapshot_hash()
    );
    assert_ne!(
        before.day_state().liquidity_day_state_hash(),
        after.day_state().liquidity_day_state_hash()
    );

    let overflow = apply_fill_to_market_lane_v1(
        &before,
        0,
        Quantity::from_units(400_001)?,
        Quantity::from_units(400_001)?,
        1,
        &after_impact,
    );
    assert_eq!(
        overflow.map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidState)
    );
    let wrong_tick = apply_fill_to_market_lane_v1(
        &before,
        1,
        Quantity::from_units(100_000)?,
        Quantity::from_units(100_000)?,
        1,
        &after_impact,
    );
    assert_eq!(
        wrong_tick.map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidState)
    );
    Ok(())
}

#[test]
fn market_lane_state_advances_one_lane_with_hashes_versions_and_quotes(
) -> Result<(), Box<dyn std::error::Error>> {
    let before = initial_lane(INSTRUMENT_A, 100)?;
    validate_market_lane_state_v1(&before)?;
    let expected_transition = transition_market_price_v1(MarketPriceTransitionInputV1 {
        instrument_id: before.snapshot().instrument_id(),
        generation_id: before.snapshot().generation_id(),
        day_id: i64::try_from(before.snapshot().day_id())?,
        next_tick: 1,
        current_clean_mark_raw: before.snapshot().clean_mark().raw(),
        tick_budget_units: before.snapshot().tick_budget().units(),
        spread_bps: before.snapshot().spread_bps().minor_units(),
        effective_spread_bps: before.snapshot().effective_spread_bps().minor_units(),
    })
    .map_err(|error| error.diagnostic_code())?;

    let first = advance_snapshot_to_next_tick_v1(&before)?.ok_or("tick did not advance")?;
    let repeated = advance_snapshot_to_next_tick_v1(&before)?.ok_or("repeat did not advance")?;
    assert_eq!(first, repeated);
    assert_eq!(first.snapshot().tick(), 1);
    assert_eq!(first.day_state().tick_cursor(), 1);
    assert_eq!(first.snapshot().state_version(), 2);
    assert_eq!(first.day_state().state_version(), 2);
    assert_eq!(
        first.snapshot().clean_mark(),
        expected_transition.clean_mark()
    );
    assert_eq!(first.snapshot().bid(), expected_transition.bid());
    assert_eq!(first.snapshot().ask(), expected_transition.ask());
    assert_eq!(first.executable_price(), expected_transition.clean_mark());
    assert_eq!(first.impact_state(), before.impact_state());
    assert_eq!(
        first.snapshot().recompute_hash()?,
        first.snapshot().snapshot_hash()
    );
    assert_eq!(
        first.day_state().recompute_hash()?,
        first.day_state().liquidity_day_state_hash()
    );
    assert_eq!(
        first.impact_state().recompute_hash()?,
        first.impact_state().impact_state_hash()
    );
    assert_ne!(
        first.snapshot().snapshot_hash(),
        before.snapshot().snapshot_hash()
    );
    assert_ne!(
        first.day_state().liquidity_day_state_hash(),
        before.day_state().liquidity_day_state_hash()
    );
    validate_market_lane_state_v1(&first)?;
    Ok(())
}

#[test]
fn market_lane_state_multi_lane_advance_catches_up_cursors_and_closes_idempotently(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut lanes = BTreeMap::new();
    lanes.insert(
        INSTRUMENT_A.to_owned(),
        state(INSTRUMENT_A, GENERATION, 100, 0, 2, 0, 1, 1)?,
    );
    lanes.insert(
        INSTRUMENT_B.to_owned(),
        state(INSTRUMENT_B, GENERATION, 100, 0, 1, 0, 1, 1)?,
    );
    let set = MarketLaneSetV1::new(lanes)?;

    let once =
        advance_all_snapshots_to_next_tick_v1(set.markets())?.ok_or("first advance stopped")?;
    assert_eq!(once[INSTRUMENT_A].snapshot().tick(), 1);
    assert_eq!(once[INSTRUMENT_A].day_state().tick_cursor(), 2);
    assert_eq!(once[INSTRUMENT_B].snapshot().tick(), 1);
    assert_eq!(once[INSTRUMENT_B].day_state().tick_cursor(), 1);

    let twice = advance_all_snapshots_to_next_tick_v1(&once)?.ok_or("second advance stopped")?;
    assert_eq!(twice[INSTRUMENT_A].snapshot().tick(), 2);
    assert_eq!(twice[INSTRUMENT_A].day_state().tick_cursor(), 2);
    assert_eq!(twice[INSTRUMENT_B].snapshot().tick(), 2);
    assert_eq!(twice[INSTRUMENT_B].day_state().tick_cursor(), 2);
    assert!(advance_all_snapshots_to_next_tick_v1(&twice)?.is_none());

    let before_close = MarketLaneSetV1::new(twice.clone())?;
    let closed = before_close
        .close_all_snapshots_to_day_end()?
        .ok_or("set did not close")?;
    for instrument_id in [INSTRUMENT_A, INSTRUMENT_B] {
        let before = &twice[instrument_id];
        let after = closed
            .current_market_state(instrument_id)
            .ok_or("closed lane missing")?;
        assert_eq!(after.day_state().tick_cursor(), 3);
        assert_eq!(after.snapshot().tick(), before.snapshot().tick());
        assert_eq!(
            after.snapshot().clean_mark(),
            before.snapshot().clean_mark()
        );
        assert_eq!(after.snapshot().bid(), before.snapshot().bid());
        assert_eq!(after.snapshot().ask(), before.snapshot().ask());
        assert_eq!(
            after.snapshot().state_version(),
            before.snapshot().state_version() + 1
        );
        assert_eq!(
            after.day_state().state_version(),
            before.day_state().state_version() + 1
        );
    }
    assert!(closed.close_all_snapshots_to_day_end()?.is_none());
    Ok(())
}

#[test]
fn market_lane_state_close_preserves_consumption_and_quotes_but_rejects_early_close(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = initial_lane(INSTRUMENT_A, 100)?;
    assert_eq!(
        close_day_v1(&initial).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::DayNotComplete)
    );

    let final_tick = final_tick_lane(INSTRUMENT_A, 100, 100_000, 3)?;
    let closed = close_day_v1(&final_tick)?.ok_or("final tick did not close")?;
    assert_eq!(closed.day_state().tick_cursor(), 3);
    assert_eq!(
        closed.day_state().daily_player_consumed(),
        final_tick.day_state().daily_player_consumed()
    );
    assert_eq!(
        closed.day_state().tick_consumed(),
        final_tick.day_state().tick_consumed()
    );
    assert_eq!(
        closed.day_state().last_committed_fill_seq(),
        final_tick.day_state().last_committed_fill_seq()
    );
    assert_eq!(
        closed.snapshot().clean_mark(),
        final_tick.snapshot().clean_mark()
    );
    assert_eq!(closed.snapshot().bid(), final_tick.snapshot().bid());
    assert_eq!(closed.snapshot().ask(), final_tick.snapshot().ask());
    assert_eq!(closed.executable_price(), final_tick.executable_price());
    assert_eq!(closed.impact_state(), final_tick.impact_state());
    assert_eq!(closed.snapshot().state_version(), 4);
    assert_eq!(closed.day_state().state_version(), 4);
    assert!(close_day_v1(&closed)?.is_none());
    Ok(())
}

#[test]
fn market_lane_state_bundle_validates_lane_set_and_applies_next_day_without_partial_results(
) -> Result<(), Box<dyn std::error::Error>> {
    let closed = closed_lanes(100)?;
    let bundle = MarketDayOpenBundleV1::new(101, next_day_lanes(101, GENERATION)?)?;
    assert_eq!(
        bundle.instrument_ids(),
        &[INSTRUMENT_A.to_owned(), INSTRUMENT_B.to_owned()]
    );
    assert_eq!(bundle.recompute_hash()?, bundle.bundle_hash());
    assert_eq!(
        bundle.bundle_hash(),
        "a50a53a7d19fecb132d5b93741e7b16df425b5ebe499c60f62637e2fa7db212d"
    );
    assert_eq!(bundle.bundle_hash().len(), 64);
    assert!(bundle
        .bundle_hash()
        .bytes()
        .all(|byte| { byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte) }));

    let opened = apply_next_day_open_v1(&closed, &bundle)?;
    for instrument_id in [INSTRUMENT_A, INSTRUMENT_B] {
        let state = &opened[instrument_id];
        assert_eq!(state.snapshot().day_id(), 101);
        assert_eq!(state.day_state().day_id(), 101);
        assert_eq!(state.snapshot().tick(), 0);
        assert_eq!(state.day_state().tick_cursor(), 0);
        assert_eq!(state.day_state().daily_player_consumed().units(), 0);
        assert!(state
            .day_state()
            .tick_consumed()
            .iter()
            .all(|quantity| quantity.units() == 0));
        validate_market_lane_state_v1(state)?;
    }
    assert_eq!(
        apply_next_day_open_v1(&opened, &bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::DayNotComplete)
    );
    assert_eq!(closed[INSTRUMENT_A].snapshot().day_id(), 100);

    let mut incomplete = closed.clone();
    incomplete.insert(
        INSTRUMENT_A.to_owned(),
        final_tick_lane(INSTRUMENT_A, 100, 100_000, 3)?,
    );
    assert_eq!(
        apply_next_day_open_v1(&incomplete, &bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::DayNotComplete)
    );

    let mut missing_current_from_bundle = next_day_lanes(101, GENERATION)?;
    missing_current_from_bundle.remove(INSTRUMENT_B);
    let incomplete_bundle = MarketDayOpenBundleV1::new(101, missing_current_from_bundle)?;
    assert_eq!(
        apply_next_day_open_v1(&closed, &incomplete_bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::LaneSetMismatch)
    );

    let wrong_generation_bundle =
        MarketDayOpenBundleV1::new(101, next_day_lanes(101, "0000000002")?)?;
    assert_eq!(
        apply_next_day_open_v1(&closed, &wrong_generation_bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );

    let wrong_day_bundle = MarketDayOpenBundleV1::new(102, next_day_lanes(102, GENERATION)?)?;
    assert_eq!(
        apply_next_day_open_v1(&closed, &wrong_day_bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );

    assert_eq!(
        MarketDayOpenBundleV1::new(101, BTreeMap::new()).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );
    let mut mismatched_key = next_day_lanes(101, GENERATION)?;
    mismatched_key.insert(
        "equity:ccc".to_owned(),
        state(INSTRUMENT_A, GENERATION, 101, 0, 0, 0, 1, 1)?,
    );
    assert_eq!(
        MarketDayOpenBundleV1::new(101, mismatched_key).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );
    let mut nonzero_cursor = next_day_lanes(101, GENERATION)?;
    nonzero_cursor.insert(
        INSTRUMENT_A.to_owned(),
        state(INSTRUMENT_A, GENERATION, 101, 0, 1, 0, 1, 1)?,
    );
    assert_eq!(
        MarketDayOpenBundleV1::new(101, nonzero_cursor).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );
    let mut mixed_generation = next_day_lanes(101, GENERATION)?;
    mixed_generation.insert(
        INSTRUMENT_A.to_owned(),
        state(INSTRUMENT_A, "0000000002", 101, 0, 0, 0, 1, 1)?,
    );
    assert_eq!(
        MarketDayOpenBundleV1::new(101, mixed_generation).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidDayOpenBundle)
    );
    Ok(())
}

#[test]
fn market_lane_state_invalid_states_clock_divergence_and_version_overflow_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let valid = initial_lane(INSTRUMENT_A, 100)?;
    validate_market_lane_state_v1(&valid)?;

    let (snapshot, day, impact, _) = lane_parts(INSTRUMENT_A, GENERATION, 100, 0, 0, 0, 1, 1)?;
    let executable_outside_quote = Price::from_raw(
        snapshot
            .ask()
            .raw()
            .checked_add(1)
            .ok_or("price overflow")?,
    )?;
    let invalid_execution = FillStagedCommitMarketStateV1::with_execution(
        snapshot,
        day,
        impact,
        InstrumentStatus::Active,
        InstrumentAvailability::Tradable,
        executable_outside_quote,
    )?;
    assert_eq!(
        validate_market_lane_state_v1(&invalid_execution).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::InvalidState)
    );

    let mut mismatched_key = BTreeMap::new();
    mismatched_key.insert("equity:ccc".to_owned(), valid.clone());
    assert_eq!(
        MarketLaneSetV1::new(mismatched_key).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::LaneSetMismatch)
    );

    let mut diverged = BTreeMap::new();
    diverged.insert(INSTRUMENT_A.to_owned(), valid.clone());
    diverged.insert(
        INSTRUMENT_B.to_owned(),
        state(INSTRUMENT_B, GENERATION, 100, 1, 1, 0, 1, 1)?,
    );
    assert_eq!(
        MarketLaneSetV1::new(diverged).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::LaneClockDiverged)
    );

    let max_signed_version = u64::try_from(i64::MAX)?;
    let max_version_state = state(
        INSTRUMENT_A,
        GENERATION,
        100,
        1,
        1,
        0,
        max_signed_version,
        max_signed_version,
    )?;
    assert_eq!(
        advance_snapshot_to_next_tick_v1(&max_version_state).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::ArithmeticOverflow)
    );
    let max_version_last_tick = state(
        INSTRUMENT_A,
        GENERATION,
        100,
        2,
        2,
        0,
        max_signed_version,
        max_signed_version,
    )?;
    assert_eq!(
        close_day_v1(&max_version_last_tick).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::ArithmeticOverflow)
    );

    let last_day = u64::try_from(i64::MAX)?;
    let mut last_day_map = BTreeMap::new();
    for instrument_id in [INSTRUMENT_A, INSTRUMENT_B] {
        let closed_last_day =
            close_day_v1(&state(instrument_id, GENERATION, last_day, 2, 2, 0, 1, 1)?)?
                .ok_or("last representable day did not close")?;
        last_day_map.insert(instrument_id.to_owned(), closed_last_day);
    }
    let unrelated_bundle = MarketDayOpenBundleV1::new(1, next_day_lanes(1, GENERATION)?)?;
    assert_eq!(
        apply_next_day_open_v1(&last_day_map, &unrelated_bundle).map_err(|error| error.code()),
        Err(MarketLaneErrorCodeV1::ArithmeticOverflow)
    );
    Ok(())
}

#[test]
fn market_lane_state_parity_vector_matches_frozen_cross_language_hashes(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = next_day_lanes(100, GENERATION)?;
    assert_lane_vector(
        "initial.equity:aaa",
        &initial[INSTRUMENT_A],
        "d147e287417aca57a43ce851a6731a3656b8aba5e028fdcb2ab09791cca4b6fb",
        "bab8b4dbc604265b7940250b82236555e4fd36374807addb3816bd8e7cf7be14",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff",
    )?;
    assert_lane_vector(
        "initial.equity:bbb",
        &initial[INSTRUMENT_B],
        "5a7758afed942184d18a2028c93aa07aa3cf4001433804f7c2eec1a8e58bc8d2",
        "fdc3794317838b95a46868d2a8ba1d6fc9918fba0c8a654092d8a79003267e16",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d",
    )?;
    assert_lane_state(
        &initial[INSTRUMENT_A],
        100,
        0,
        0,
        1,
        1,
        100_000,
        99_500,
        100_500,
        100_500,
    );

    let initial_set = MarketLaneSetV1::new(initial)?;
    let tick1 = initial_set
        .advance_all_snapshots_to_next_tick()?
        .ok_or("first tick did not advance")?;
    assert_lane_vector(
        "tick1.equity:aaa",
        tick1
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        "7be64d3c54c5854ca39d852dbb756c7ed6464bc072a6bb11d42069ecaf74dfcf",
        "40b3d01650b1c36d2e5eeb36d95c809d47df3f42e1451181171012d148371557",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff",
    )?;
    assert_lane_vector(
        "tick1.equity:bbb",
        tick1
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        "32ba1379e9dd5c5ec02f17c045dd5dda18e1fee7deacd71db0d58a0283ca0259",
        "9d0225cdc68a520cd37702745b6414d3475de51fca2df35e6e615782976e0888",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d",
    )?;
    assert_lane_state(
        tick1
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        100,
        1,
        1,
        2,
        2,
        100_070,
        99_569,
        100_571,
        100_070,
    );
    assert_lane_state(
        tick1
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        100,
        1,
        1,
        2,
        2,
        100_050,
        99_549,
        100_551,
        100_050,
    );

    let tick2 = tick1
        .advance_all_snapshots_to_next_tick()?
        .ok_or("second tick did not advance")?;
    assert_lane_vector(
        "tick2.equity:aaa",
        tick2
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        "e3f0a12d2282cfc67df3cc7958a178585d027bfb567219249faa2ec0e5e0965d",
        "7cedefa98b7ceb10f4a60f7b8e06fbc690f84bed1d97b7f5a90e5eb3e24357f9",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff",
    )?;
    assert_lane_vector(
        "tick2.equity:bbb",
        tick2
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        "24ffe35213f635af8397cca77ffb9d9753fa47390583a2c165349e56cd82a50b",
        "6b46edeba2ede22277e8b1b2d14e46efbd9655f9564bf9a10f12114a7c594d49",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d",
    )?;
    assert_lane_state(
        tick2
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        100,
        2,
        2,
        3,
        3,
        100_121,
        99_620,
        100_622,
        100_121,
    );
    assert_lane_state(
        tick2
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        100,
        2,
        2,
        3,
        3,
        99_999,
        99_499,
        100_499,
        99_999,
    );
    assert!(tick2.advance_all_snapshots_to_next_tick()?.is_none());

    let closed = tick2
        .close_all_snapshots_to_day_end()?
        .ok_or("day did not close")?;
    assert_lane_vector(
        "close.equity:aaa",
        closed
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        "cd61f501de96a378d28e3a50ccc641afa8390aa464c2a5eaeff246c8ca85a7bc",
        "145c6f6fbc08cb7bdd10a4d744d598aebc87f1c623a742a3e251e0009d169945",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff",
    )?;
    assert_lane_vector(
        "close.equity:bbb",
        closed
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        "abdafa4a4a5950c1df12e96db28297500f3a5acc26ac6d53f49a4f20dc36abc4",
        "b5b1800eb0afbc14fbce403945af8f206527fa3832bdd3b7694818c13ba386b8",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d",
    )?;
    assert_lane_state(
        closed
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?,
        100,
        2,
        3,
        4,
        4,
        100_121,
        99_620,
        100_622,
        100_121,
    );
    assert_lane_state(
        closed
            .current_market_state(INSTRUMENT_B)
            .ok_or("lane B missing")?,
        100,
        2,
        3,
        4,
        4,
        99_999,
        99_499,
        100_499,
        99_999,
    );
    assert!(closed.close_all_snapshots_to_day_end()?.is_none());

    let next_day = next_day_lanes(101, GENERATION)?;
    assert_lane_vector(
        "day101.equity:aaa",
        &next_day[INSTRUMENT_A],
        "b7751de73df5023dec9c89faefa801defc65fc1df3a599cf62fc7d13a7540749",
        "4067594ed76bf670c9fcb1ebbc0648ba37dced59e8288e1c0289b5e188b1e184",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff",
    )?;
    assert_lane_vector(
        "day101.equity:bbb",
        &next_day[INSTRUMENT_B],
        "08604e1748e01fa578ef64c659ebae339d9893ae32cb3f7dab764cf90b76b286",
        "23a1884a71dd4fb84df090f5d3d354a5b116630cbfd1fdf988dd1f314745a51d",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d",
    )?;
    let bundle = MarketDayOpenBundleV1::new(101, next_day)?;
    assert_eq!(
        bundle.instrument_ids(),
        &[INSTRUMENT_A.to_owned(), INSTRUMENT_B.to_owned()]
    );
    assert_eq!(
        bundle.bundle_hash(),
        "a50a53a7d19fecb132d5b93741e7b16df425b5ebe499c60f62637e2fa7db212d"
    );
    assert_eq!(
        bundle.recompute_hash()?,
        "a50a53a7d19fecb132d5b93741e7b16df425b5ebe499c60f62637e2fa7db212d"
    );
    let opened = apply_next_day_open_v1(closed.markets(), &bundle)?;
    assert_eq!(
        opened[INSTRUMENT_A].snapshot().snapshot_hash(),
        bundle.markets()[INSTRUMENT_A].snapshot().snapshot_hash()
    );
    assert_eq!(
        opened[INSTRUMENT_B].snapshot().snapshot_hash(),
        bundle.markets()[INSTRUMENT_B].snapshot().snapshot_hash()
    );
    Ok(())
}

fn assert_lane_vector(
    label: &str,
    state: &FillStagedCommitMarketStateV1,
    snapshot_hash: &str,
    day_hash: &str,
    impact_hash: &str,
) -> Result<(), Box<dyn std::error::Error>> {
    assert_eq!(
        state.snapshot().snapshot_hash(),
        snapshot_hash,
        "{label}.snapshot"
    );
    assert_eq!(
        state.day_state().liquidity_day_state_hash(),
        day_hash,
        "{label}.day"
    );
    assert_eq!(
        state.impact_state().impact_state_hash(),
        impact_hash,
        "{label}.impact"
    );
    assert_eq!(
        state.snapshot().recompute_hash()?,
        snapshot_hash,
        "{label}.snapshotRecompute"
    );
    assert_eq!(
        state.day_state().recompute_hash()?,
        day_hash,
        "{label}.dayRecompute"
    );
    assert_eq!(
        state.impact_state().recompute_hash()?,
        impact_hash,
        "{label}.impactRecompute"
    );
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn assert_lane_state(
    state: &FillStagedCommitMarketStateV1,
    day_id: u64,
    tick: u64,
    tick_cursor: u64,
    snapshot_version: u64,
    day_version: u64,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    executable_raw: i64,
) {
    assert_eq!(state.snapshot().day_id(), day_id);
    assert_eq!(state.day_state().day_id(), day_id);
    assert_eq!(state.snapshot().tick(), tick);
    assert_eq!(state.day_state().tick_cursor(), tick_cursor);
    assert_eq!(state.snapshot().state_version(), snapshot_version);
    assert_eq!(state.day_state().state_version(), day_version);
    assert_eq!(state.snapshot().clean_mark().raw(), clean_mark_raw);
    assert_eq!(state.snapshot().bid().raw(), bid_raw);
    assert_eq!(state.snapshot().ask().raw(), ask_raw);
    assert_eq!(state.executable_price().raw(), executable_raw);
    assert_eq!(state.day_state().daily_player_consumed().units(), 0);
    assert_eq!(state.instrument_status(), InstrumentStatus::Active);
    assert_eq!(state.availability(), InstrumentAvailability::Tradable);
    assert!(state
        .day_state()
        .tick_consumed()
        .iter()
        .all(|quantity| quantity.units() == 0));
}
