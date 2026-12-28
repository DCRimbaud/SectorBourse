//! 验证市场会话时钟的逐 tick/整日推进、外部日开事实闭合、影响报价演进、幂等与失败语义。

use std::collections::BTreeMap;
use sxb_market::{
    calculate_market_day_open_quote_v1, transition_market_price_v1, FillImpactTransitionPolicyV1,
    FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
    LiquidityDayState, LiquiditySnapshot, MarketClockAdvanceRequestV1, MarketClockAdvanceStatusV1,
    MarketClockBackwardPolicyV1, MarketClockErrorCodeV1, MarketClockMultiDayPolicyV1,
    MarketClockPolicyV1, MarketClockTargetV1, MarketDayOpenBundleV1, MarketDayOpenFactsV1,
    MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1, MarketLaneImpactInputV1, MarketLaneSetV1,
    MarketPriceTransitionInputV1, MarketSessionClockV1, MARKET_CANONICAL_ENCODING_VERSION,
    MARKET_SCHEMA_VERSION,
};
use sxb_types::{OrderSide, Price, Quantity, RateBps, RatePpm};

const TICKS_PER_DAY: u32 = 3;
const INSTRUMENT_A: &str = "equity:aaa";
const INSTRUMENT_B: &str = "equity:bbb";
const GENERATION: &str = "0000000001";

fn hash(character: char) -> String {
    character.to_string().repeat(64)
}

fn state(
    instrument_id: &str,
    day_id: u64,
    tick: u64,
    tick_cursor: u64,
    snapshot_version: u64,
    day_version: u64,
    impact_version: u64,
) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
    let budgets = [400_000_i64, 300_000, 300_000];
    let cumulative = [400_000_i64, 700_000, 1_000_000];
    let tick_budget = budgets[usize::try_from(tick).map_err(|_| "tick range")?];
    let mut tick_consumed = vec![Quantity::from_units(0)?; usize::try_from(TICKS_PER_DAY)?];
    if tick_cursor == u64::from(TICKS_PER_DAY) && tick == u64::from(TICKS_PER_DAY - 1) {
        tick_consumed[usize::try_from(tick)?] = Quantity::from_units(0)?;
    }
    let impact = ImpactState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_bps(800)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_bps(800)?,
        None,
        None,
        0,
        0,
        "market-math-liquidity-v2".to_owned(),
        impact_version,
    )?;
    let day_state = LiquidityDayState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        day_id,
        GENERATION.to_owned(),
        2,
        hash('a'),
        "participant.open.0001".to_owned(),
        hash('d'),
        Quantity::from_units(1_000_000)?,
        TICKS_PER_DAY,
        1,
        hash('f'),
        cumulative
            .into_iter()
            .map(Quantity::from_units)
            .collect::<Result<Vec<_>, _>>()?,
        budgets
            .into_iter()
            .map(Quantity::from_units)
            .collect::<Result<Vec<_>, _>>()?,
        hash('c'),
        RatePpm::from_unit_interval(1_000_000)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(0)?,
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
        GENERATION.to_owned(),
        Price::from_raw(100_000)?,
        quote.bid(),
        quote.ask(),
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(100)?,
        Quantity::from_units(1)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(tick_budget)?,
        Quantity::from_units(1_000_000)?,
        Quantity::from_units(0)?,
        impact.permanent_impact(),
        RateBps::from_bps(800)?,
        impact.permanent_impact_cap_bps(),
        impact.inventory_pressure_bps(),
        impact.inventory_pressure_cap_bps(),
        impact.state_version(),
        impact.impact_state_hash().to_owned(),
        2,
        hash('a'),
        hash('b'),
        "participant.open.0001".to_owned(),
        hash('d'),
        "participant.liquidity.0001".to_owned(),
        hash('e'),
        snapshot_version,
    )?;
    Ok(FillStagedCommitMarketStateV1::with_execution(
        snapshot,
        day_state,
        impact,
        InstrumentStatus::Active,
        InstrumentAvailability::Tradable,
        quote.ask(),
    )?)
}

fn initial_lanes(
    day_id: u64,
) -> Result<BTreeMap<String, FillStagedCommitMarketStateV1>, Box<dyn std::error::Error>> {
    let mut lanes = BTreeMap::new();
    for instrument_id in [INSTRUMENT_A, INSTRUMENT_B] {
        lanes.insert(
            instrument_id.to_owned(),
            state(instrument_id, day_id, 0, 0, 1, 1, 1)?,
        );
    }
    Ok(lanes)
}

fn clock(day_id: u64) -> Result<MarketSessionClockV1, Box<dyn std::error::Error>> {
    Ok(MarketSessionClockV1::from_lanes(MarketLaneSetV1::new(
        initial_lanes(day_id)?,
    )?)?)
}

fn lane_fact_input(
    instrument_id: &str,
    reference_price_raw: i64,
    spread_bps_raw: i64,
) -> Result<MarketDayOpenLaneInputV1, Box<dyn std::error::Error>> {
    Ok(MarketDayOpenLaneInputV1 {
        instrument_id: instrument_id.to_owned(),
        reference_price: Price::from_raw(reference_price_raw)?,
        spread_bps: RateBps::from_minor_units(spread_bps_raw)?,
        effective_spread_bps: RateBps::from_minor_units(spread_bps_raw)?,
        base_volume_at_open: Quantity::from_units(1_000_000)?,
        tick_budgets: vec![
            Quantity::from_units(400_000)?,
            Quantity::from_units(300_000)?,
            Quantity::from_units(300_000)?,
        ],
        liquidity_policy_version: 2,
        liquidity_policy_hash: hash('a'),
        tick_allocation_policy_version: 1,
        tick_allocation_policy_hash: hash('f'),
        tick_allocation_curve_hash: hash('c'),
        participant_open_input_id: "participant.open.0101".to_owned(),
        participant_open_input_hash: hash('d'),
        participant_liquidity_input_id: "participant.liquidity.0101".to_owned(),
        participant_liquidity_input_hash: hash('e'),
        market_base_snapshot_hash: hash('b'),
        instrument_status: InstrumentStatus::Active,
        instrument_availability: InstrumentAvailability::Tradable,
        participant_context: None,
    })
}

fn day_open_facts(
    day_id: u64,
    reference_a: i64,
    reference_b: i64,
) -> Result<MarketDayOpenFactsV1, Box<dyn std::error::Error>> {
    let lanes = BTreeMap::from([
        (
            INSTRUMENT_A.to_owned(),
            MarketDayOpenLaneFactsV1::new(lane_fact_input(INSTRUMENT_A, reference_a, 100)?)?,
        ),
        (
            INSTRUMENT_B.to_owned(),
            MarketDayOpenLaneFactsV1::new(lane_fact_input(INSTRUMENT_B, reference_b, 100)?)?,
        ),
    ]);
    Ok(MarketDayOpenFactsV1::new(
        day_id,
        GENERATION.to_owned(),
        TICKS_PER_DAY,
        lanes,
    )?)
}

fn impact_policy() -> Result<FillImpactTransitionPolicyV1, Box<dyn std::error::Error>> {
    Ok(FillImpactTransitionPolicyV1::create(
        RatePpm::from_unit_interval(1_000_000)?,
        RateBps::from_bps(800)?,
        RateBps::from_bps(800)?,
        RateBps::from_bps(0)?,
        "market-math-liquidity-v2".to_owned(),
    )?)
}

fn impact(
    instrument_id: &str,
    fill_id: &str,
    units: i64,
) -> Result<MarketLaneImpactInputV1, Box<dyn std::error::Error>> {
    impact_with_sequence(instrument_id, fill_id, 1, units)
}

fn impact_with_sequence(
    instrument_id: &str,
    fill_id: &str,
    fill_sequence: u64,
    units: i64,
) -> Result<MarketLaneImpactInputV1, Box<dyn std::error::Error>> {
    Ok(MarketLaneImpactInputV1::new(
        instrument_id.to_owned(),
        fill_id.to_owned(),
        fill_sequence,
        hash('1'),
        OrderSide::Buy,
        Quantity::from_units(units)?,
        RateBps::from_bps(5)?,
        impact_policy()?,
    )?)
}

#[test]
fn advances_multi_lane_ticks_evolves_quotes_and_replays_target(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    assert_eq!(initial.day_id(), 100);
    assert_eq!(initial.local_tick(), 0);
    assert!(!initial.is_closed());
    assert_eq!(initial.recompute_hash()?, initial.state_hash());

    let target = MarketClockTargetV1::new(100, 1)?;
    let request = MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
    let before_a = initial
        .lanes()
        .current_market_state(INSTRUMENT_A)
        .ok_or("lane A missing")?
        .clone();
    let expected = transition_market_price_v1(MarketPriceTransitionInputV1 {
        instrument_id: before_a.snapshot().instrument_id(),
        generation_id: before_a.snapshot().generation_id(),
        day_id: i64::try_from(before_a.snapshot().day_id())?,
        next_tick: 1,
        current_clean_mark_raw: before_a.snapshot().clean_mark().raw(),
        tick_budget_units: before_a.snapshot().tick_budget().units(),
        spread_bps: before_a.snapshot().spread_bps().minor_units(),
        effective_spread_bps: before_a.snapshot().effective_spread_bps().minor_units(),
    })
    .map_err(|error| error.diagnostic_code())?;

    let advanced = initial.advance(&request)?;
    assert_eq!(advanced.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(advanced.ticks_advanced(), 1);
    assert_eq!(advanced.impacts_applied(), 0);
    assert!(advanced.closed_days().is_empty());
    assert!(advanced.opened_days().is_empty());
    let next = advanced.state();
    assert_eq!(next.day_id(), 100);
    assert_eq!(next.local_tick(), 1);
    for instrument_id in [INSTRUMENT_A, INSTRUMENT_B] {
        let lane = next
            .lanes()
            .current_market_state(instrument_id)
            .ok_or("advanced lane missing")?;
        assert_eq!(lane.snapshot().tick(), 1);
        assert_eq!(lane.day_state().tick_cursor(), 1);
        assert_eq!(lane.snapshot().state_version(), 2);
    }
    let lane_a = next
        .lanes()
        .current_market_state(INSTRUMENT_A)
        .ok_or("lane A missing")?;
    assert_eq!(lane_a.snapshot().clean_mark(), expected.clean_mark());
    assert_eq!(lane_a.snapshot().bid(), expected.bid());
    assert_eq!(lane_a.snapshot().ask(), expected.ask());
    assert_eq!(next.recompute_hash()?, next.state_hash());
    assert_ne!(next.state_hash(), initial.state_hash());

    let replayed = next.advance(&request)?;
    assert_eq!(replayed.status(), MarketClockAdvanceStatusV1::Replayed);
    assert_eq!(replayed.ticks_advanced(), 0);
    assert_eq!(replayed.impacts_applied(), 0);
    assert_eq!(replayed.state(), next);
    assert_eq!(replayed.state().state_hash(), next.state_hash());
    Ok(())
}

#[test]
fn next_day_open_admits_a_new_instrument_lane_without_rewriting_existing_lanes(
) -> Result<(), Box<dyn std::error::Error>> {
    const INSTRUMENT_C: &str = "equity:ccc";

    let closed = clock(100)?
        .advance(&MarketClockAdvanceRequestV1::new(
            MarketClockTargetV1::new(100, TICKS_PER_DAY)?,
            MarketClockPolicyV1::strict(),
        ))?
        .into_state();
    assert!(closed.is_closed());

    let mut lanes = day_open_facts(101, 110_000, 120_000)?.lanes().clone();
    lanes.insert(
        INSTRUMENT_C.to_owned(),
        MarketDayOpenLaneFactsV1::new(lane_fact_input(INSTRUMENT_C, 130_000, 100)?)?,
    );
    let opened = closed
        .open_next_day(MarketDayOpenFactsV1::new(
            101,
            GENERATION.to_owned(),
            TICKS_PER_DAY,
            lanes,
        )?)?
        .into_state();

    assert_eq!(opened.day_id(), 101);
    assert_eq!(opened.local_tick(), 0);
    assert_eq!(opened.lanes().markets().len(), 3);
    let new_lane = opened
        .lanes()
        .current_market_state(INSTRUMENT_C)
        .ok_or("new lane missing")?;
    assert_eq!(new_lane.snapshot().day_id(), 101);
    assert_eq!(new_lane.snapshot().tick(), 0);
    assert_eq!(new_lane.snapshot().clean_mark(), Price::from_raw(130_000)?);
    assert_eq!(
        new_lane.snapshot().lot_size_units(),
        closed
            .lanes()
            .current_market_state(INSTRUMENT_A)
            .ok_or("instrument A missing")?
            .snapshot()
            .lot_size_units()
    );

    let next_tick = opened.advance(&MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(101, 1)?,
        MarketClockPolicyV1::strict(),
    ))?;
    assert_eq!(next_tick.state().lanes().markets().len(), 3);
    assert!(next_tick
        .state()
        .lanes()
        .markets()
        .contains_key(INSTRUMENT_C));
    Ok(())
}

#[test]
fn applies_player_fill_impact_then_evolves_next_tick_and_opens_from_facts(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    let mut request = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 1)?,
        MarketClockPolicyV1::strict(),
    );
    request.push_impacts(
        MarketClockTargetV1::new(100, 0)?,
        vec![impact(INSTRUMENT_A, "fill-0001", 10_000)?],
    );
    let advanced = initial.advance(&request)?;
    assert_eq!(advanced.impacts_applied(), 1);
    assert_eq!(advanced.ticks_advanced(), 1);
    let after_impact = advanced.state();
    let lane_a = after_impact
        .lanes()
        .current_market_state(INSTRUMENT_A)
        .ok_or("lane A missing")?;
    assert_eq!(lane_a.day_state().daily_player_consumed().units(), 10_000);
    assert_eq!(lane_a.day_state().tick_consumed()[0].units(), 10_000);
    assert_eq!(lane_a.day_state().last_committed_fill_seq(), 1);
    assert_eq!(lane_a.impact_state().last_fill_seq(), 1);
    assert_eq!(
        lane_a.impact_state().last_pressure_fill_id(),
        Some("fill-0001")
    );
    assert_eq!(lane_a.snapshot().permanent_impact().minor_units(), 50_000);
    assert!(lane_a.impact_state().inventory_pressure_bps().minor_units() > 0);
    assert_eq!(
        lane_a.snapshot().impact_state_hash(),
        lane_a.impact_state().impact_state_hash()
    );
    let lane_b = after_impact
        .lanes()
        .current_market_state(INSTRUMENT_B)
        .ok_or("lane B missing")?;
    assert_eq!(lane_b.day_state().daily_player_consumed().units(), 0);
    assert_eq!(lane_b.impact_state().last_fill_seq(), 0);

    let replayed = after_impact.advance(&request)?;
    assert_eq!(replayed.status(), MarketClockAdvanceStatusV1::Replayed);
    assert_eq!(replayed.state(), after_impact);
    assert_eq!(replayed.impacts_applied(), 0);

    let mut to_next_day = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(101, 0)?,
        MarketClockPolicyV1::strict(),
    );
    let facts = day_open_facts(101, 200_000, 250_000)?;
    let facts_hash = facts.facts_hash().to_owned();
    to_next_day.push_day_open_facts(facts)?;
    let opened = after_impact.advance(&to_next_day)?;
    assert_eq!(opened.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(opened.closed_days(), &[100]);
    assert_eq!(opened.opened_days().len(), 1);
    assert_eq!(opened.opened_days()[0].day_id(), 101);
    assert_eq!(opened.opened_days()[0].facts_hash(), facts_hash);
    let opened_state = opened.state();
    assert_eq!(opened_state.day_id(), 101);
    assert_eq!(opened_state.local_tick(), 0);
    let quote_a = calculate_market_day_open_quote_v1(200_000, 100)
        .map_err(|error| error.diagnostic_code())?;
    let quote_b = calculate_market_day_open_quote_v1(250_000, 100)
        .map_err(|error| error.diagnostic_code())?;
    let lane_a = opened_state
        .lanes()
        .current_market_state(INSTRUMENT_A)
        .ok_or("opened lane A missing")?;
    let lane_b = opened_state
        .lanes()
        .current_market_state(INSTRUMENT_B)
        .ok_or("opened lane B missing")?;
    assert_eq!(lane_a.snapshot().clean_mark().raw(), 200_000);
    assert_eq!(lane_a.snapshot().bid(), quote_a.bid());
    assert_eq!(lane_a.snapshot().ask(), quote_a.ask());
    assert_eq!(lane_a.executable_price(), quote_a.ask());
    assert_eq!(lane_b.snapshot().clean_mark().raw(), 250_000);
    assert_eq!(lane_b.snapshot().bid(), quote_b.bid());
    assert_eq!(lane_b.snapshot().ask(), quote_b.ask());
    assert_eq!(lane_a.impact_state().permanent_impact().minor_units(), 0);
    assert_eq!(
        lane_a.impact_state().inventory_pressure_bps().minor_units(),
        0
    );
    assert_eq!(lane_a.day_state().daily_player_consumed().units(), 0);
    let bundle = MarketDayOpenBundleV1::new(101, opened_state.lanes().markets().clone())?;
    assert_eq!(opened.opened_days()[0].bundle_hash(), bundle.bundle_hash());
    Ok(())
}

#[test]
fn applies_same_target_impacts_idempotently_and_closes_when_all_lanes_fill_at_last_tick(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    let target = MarketClockTargetV1::new(100, 0)?;
    let mut first = MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
    first.push_impacts(
        target,
        vec![impact_with_sequence(
            INSTRUMENT_A,
            "fill-same-1",
            1,
            10_000,
        )?],
    );
    let after_first = initial.advance(&first)?;
    assert_eq!(after_first.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(after_first.impacts_applied(), 1);
    assert_eq!(after_first.ticks_advanced(), 0);
    assert_eq!(after_first.state().local_tick(), 0);
    let replay_first = after_first.state().advance(&first)?;
    assert_eq!(replay_first.status(), MarketClockAdvanceStatusV1::Replayed);
    assert_eq!(replay_first.impacts_applied(), 0);
    assert_eq!(replay_first.state(), after_first.state());

    let mut second = MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
    second.push_impacts(
        target,
        vec![impact_with_sequence(INSTRUMENT_A, "fill-same-2", 2, 5_000)?],
    );
    let after_second = after_first.state().advance(&second)?;
    assert_eq!(after_second.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(after_second.impacts_applied(), 1);
    assert_eq!(
        after_second
            .state()
            .lanes()
            .current_market_state(INSTRUMENT_A)
            .ok_or("lane A missing")?
            .day_state()
            .daily_player_consumed()
            .units(),
        15_000
    );
    let stale_replay = after_second.state().advance(&first)?;
    assert_eq!(stale_replay.status(), MarketClockAdvanceStatusV1::Replayed);
    assert_eq!(stale_replay.state(), after_second.state());

    let mut sequence_conflict =
        MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
    sequence_conflict.push_impacts(
        target,
        vec![impact_with_sequence(INSTRUMENT_A, "fill-conflict", 2, 1)?],
    );
    assert_eq!(
        after_second
            .state()
            .advance(&sequence_conflict)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::DuplicateImpact)
    );
    let mut sequence_gap = MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
    sequence_gap.push_impacts(
        target,
        vec![impact_with_sequence(INSTRUMENT_A, "fill-gap", 4, 1)?],
    );
    assert_eq!(
        after_second
            .state()
            .advance(&sequence_gap)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidImpact)
    );

    let last_tick_target = MarketClockTargetV1::new(100, TICKS_PER_DAY - 1)?;
    let mut last_tick =
        MarketClockAdvanceRequestV1::new(last_tick_target, MarketClockPolicyV1::strict());
    last_tick.push_impacts(
        last_tick_target,
        vec![
            impact_with_sequence(INSTRUMENT_A, "fill-last-a", 3, 1_000)?,
            impact_with_sequence(INSTRUMENT_B, "fill-last-b", 1, 1_000)?,
        ],
    );
    let closed_by_fills = after_second.state().advance(&last_tick)?;
    assert_eq!(
        closed_by_fills.status(),
        MarketClockAdvanceStatusV1::Advanced
    );
    assert_eq!(closed_by_fills.impacts_applied(), 2);
    assert!(closed_by_fills.state().is_closed());
    assert_eq!(closed_by_fills.state().local_tick(), TICKS_PER_DAY - 1);
    assert_eq!(closed_by_fills.closed_days(), &[100]);
    let closed_state = closed_by_fills.state().clone();
    assert_eq!(
        closed_state
            .advance(&last_tick)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidImpact)
    );
    assert_eq!(
        closed_state.state_hash(),
        closed_by_fills.state().state_hash()
    );
    assert_eq!(
        closed_by_fills.state().close_day()?.status(),
        MarketClockAdvanceStatusV1::Replayed
    );
    Ok(())
}

#[test]
fn explicitly_closes_and_opens_next_day_with_hash_closed_facts(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    let final_tick = initial.advance(&MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 2)?,
        MarketClockPolicyV1::strict(),
    ))?;
    assert_eq!(final_tick.ticks_advanced(), 2);
    let closed = final_tick.state().close_day()?;
    assert_eq!(closed.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(closed.closed_days(), &[100]);
    assert!(closed.state().is_closed());
    assert_eq!(closed.state().local_tick(), TICKS_PER_DAY - 1);
    assert_eq!(
        closed
            .state()
            .advance(&MarketClockAdvanceRequestV1::new(
                closed.state().position(),
                MarketClockPolicyV1::strict()
            ))?
            .status(),
        MarketClockAdvanceStatusV1::Replayed
    );
    assert_eq!(
        closed.state().close_day()?.status(),
        MarketClockAdvanceStatusV1::Replayed
    );

    let facts = day_open_facts(101, 150_000, 175_000)?;
    let expected_bundle = MarketDayOpenBundleV1::new(101, {
        let mut lanes = BTreeMap::new();
        lanes.insert(
            INSTRUMENT_A.to_owned(),
            state(INSTRUMENT_A, 101, 0, 0, 1, 1, 1)?,
        );
        lanes.insert(
            INSTRUMENT_B.to_owned(),
            state(INSTRUMENT_B, 101, 0, 0, 1, 1, 1)?,
        );
        lanes
    })?;
    let opened = closed.state().open_next_day(facts)?;
    assert_eq!(opened.closed_days(), &[100]);
    assert_eq!(opened.opened_days().len(), 1);
    assert_eq!(opened.state().day_id(), 101);
    assert_eq!(opened.state().local_tick(), 0);
    assert_eq!(opened.opened_days()[0].facts_hash().len(), 64);
    assert_ne!(
        opened.opened_days()[0].bundle_hash(),
        expected_bundle.bundle_hash()
    );
    assert_eq!(
        opened.state().recompute_hash()?,
        opened.state().state_hash()
    );
    Ok(())
}

#[test]
fn handles_backwards_and_multi_day_policies_without_partial_commit(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    let tick_one = initial
        .advance(&MarketClockAdvanceRequestV1::new(
            MarketClockTargetV1::new(100, 1)?,
            MarketClockPolicyV1::strict(),
        ))?
        .into_state();
    let backwards = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 0)?,
        MarketClockPolicyV1::strict(),
    );
    assert_eq!(
        tick_one
            .advance(&backwards)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::BackwardsTarget)
    );
    let retained = tick_one.advance(&MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 0)?,
        MarketClockPolicyV1::new(
            MarketClockBackwardPolicyV1::RetainCommitted,
            MarketClockMultiDayPolicyV1::Reject,
        ),
    ))?;
    assert_eq!(
        retained.status(),
        MarketClockAdvanceStatusV1::IgnoredBackward
    );
    assert_eq!(retained.state(), &tick_one);

    let multi_day_target = MarketClockTargetV1::new(102, 0)?;
    assert_eq!(
        tick_one
            .advance(&MarketClockAdvanceRequestV1::new(
                multi_day_target,
                MarketClockPolicyV1::strict(),
            ))
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::MultiDayTargetRejected)
    );
    let mut catch_up =
        MarketClockAdvanceRequestV1::new(multi_day_target, MarketClockPolicyV1::host_catch_up());
    assert_eq!(
        tick_one
            .advance(&catch_up)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::MissingDayOpenFacts)
    );
    catch_up.push_day_open_facts(day_open_facts(101, 120_000, 130_000)?)?;
    catch_up.push_day_open_facts(day_open_facts(102, 140_000, 150_000)?)?;
    catch_up.push_impacts(
        MarketClockTargetV1::new(101, 0)?,
        vec![impact(INSTRUMENT_A, "fill-cross-day", 10_000)?],
    );
    let advanced = tick_one.advance(&catch_up)?;
    assert_eq!(advanced.status(), MarketClockAdvanceStatusV1::Advanced);
    assert_eq!(advanced.closed_days(), &[100, 101]);
    assert_eq!(advanced.opened_days().len(), 2);
    assert_eq!(advanced.impacts_applied(), 1);
    assert_eq!(advanced.ticks_advanced(), 3);
    assert_eq!(advanced.state().day_id(), 102);
    assert_eq!(advanced.state().local_tick(), 0);
    assert_eq!(advanced.state().generation_id().to_string(), GENERATION);
    Ok(())
}

#[test]
fn rejects_invalid_targets_facts_impacts_and_overflow_atomically(
) -> Result<(), Box<dyn std::error::Error>> {
    let initial = clock(100)?;
    assert_eq!(
        initial
            .advance(&MarketClockAdvanceRequestV1::new(
                MarketClockTargetV1::new(100, TICKS_PER_DAY + 1)?,
                MarketClockPolicyV1::strict(),
            ))
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidTarget)
    );
    let mut extra_facts = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 1)?,
        MarketClockPolicyV1::strict(),
    );
    extra_facts.push_day_open_facts(day_open_facts(101, 100_000, 100_000)?)?;
    assert_eq!(
        initial
            .advance(&extra_facts)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::UnexpectedDayOpenFacts)
    );

    let mut bad_input = lane_fact_input(INSTRUMENT_A, 100_000, -1)?;
    bad_input.spread_bps = RateBps::from_minor_units(-1)?;
    assert_eq!(
        MarketDayOpenLaneFactsV1::new(bad_input)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidDayOpenFacts)
    );
    let mut bad_hash = lane_fact_input(INSTRUMENT_A, 100_000, 100)?;
    bad_hash.liquidity_policy_hash = "bad".to_owned();
    assert_eq!(
        MarketDayOpenLaneFactsV1::new(bad_hash)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidDayOpenFacts)
    );
    let mut over_budget = lane_fact_input(INSTRUMENT_A, 100_000, 100)?;
    over_budget.tick_budgets = vec![Quantity::from_units(1_000_001)?];
    assert_eq!(
        MarketDayOpenLaneFactsV1::new(over_budget)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidDayOpenFacts)
    );

    let closed = initial
        .advance(&MarketClockAdvanceRequestV1::new(
            MarketClockTargetV1::new(100, 2)?,
            MarketClockPolicyV1::strict(),
        ))?
        .into_state()
        .close_day()?
        .into_state();
    let wrong_generation = MarketDayOpenFactsV1::new(
        101,
        "0000000002".to_owned(),
        TICKS_PER_DAY,
        day_open_facts(101, 100_000, 100_000)?.lanes().clone(),
    )?;
    assert_eq!(
        closed
            .open_next_day(wrong_generation)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidDayOpenFacts)
    );
    let missing_lane = MarketDayOpenFactsV1::new(
        101,
        GENERATION.to_owned(),
        TICKS_PER_DAY,
        BTreeMap::from([(
            INSTRUMENT_A.to_owned(),
            MarketDayOpenLaneFactsV1::new(lane_fact_input(INSTRUMENT_A, 100_000, 100)?)?,
        )]),
    )?;
    assert_eq!(
        closed
            .open_next_day(missing_lane)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidDayOpenFacts)
    );
    assert_eq!(
        initial
            .open_next_day(day_open_facts(101, 100_000, 100_000)?)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::DayNotComplete)
    );

    let mut closed_sentinel_impact = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, TICKS_PER_DAY)?,
        MarketClockPolicyV1::strict(),
    );
    closed_sentinel_impact.push_impacts(
        MarketClockTargetV1::new(100, TICKS_PER_DAY)?,
        vec![impact(INSTRUMENT_A, "fill-closed", 1)?],
    );
    assert_eq!(
        initial
            .advance(&closed_sentinel_impact)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::ImpactPositionOutOfRange)
    );
    let mut duplicate_impacts = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 1)?,
        MarketClockPolicyV1::strict(),
    );
    duplicate_impacts.push_impacts(
        MarketClockTargetV1::new(100, 0)?,
        vec![
            impact(INSTRUMENT_A, "fill-duplicate", 1)?,
            impact(INSTRUMENT_B, "fill-duplicate", 1)?,
        ],
    );
    assert_eq!(
        initial
            .advance(&duplicate_impacts)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::DuplicateImpact)
    );
    assert_eq!(
        MarketLaneImpactInputV1::new(
            INSTRUMENT_A.to_owned(),
            "fill-zero".to_owned(),
            1,
            hash('1'),
            OrderSide::Buy,
            Quantity::from_units(0)?,
            RateBps::default(),
            impact_policy()?,
        )
        .map(|_| ())
        .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidImpact)
    );

    let mut over_budget_impact = MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 1)?,
        MarketClockPolicyV1::strict(),
    );
    over_budget_impact.push_impacts(
        MarketClockTargetV1::new(100, 0)?,
        vec![impact(INSTRUMENT_A, "fill-over-budget", 400_001)?],
    );
    assert_eq!(
        initial
            .advance(&over_budget_impact)
            .map(|_| ())
            .map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::InvalidImpact)
    );

    let max_signed_version = u64::try_from(i64::MAX)?;
    let mut overflow_lanes = initial_lanes(100)?;
    overflow_lanes.insert(
        INSTRUMENT_A.to_owned(),
        state(
            INSTRUMENT_A,
            100,
            0,
            0,
            max_signed_version,
            max_signed_version,
            1,
        )?,
    );
    overflow_lanes.insert(
        INSTRUMENT_B.to_owned(),
        state(
            INSTRUMENT_B,
            100,
            0,
            0,
            max_signed_version,
            max_signed_version,
            1,
        )?,
    );
    let overflow_clock = MarketSessionClockV1::from_lanes(MarketLaneSetV1::new(overflow_lanes)?)?;
    let overflow_result = overflow_clock.advance(&MarketClockAdvanceRequestV1::new(
        MarketClockTargetV1::new(100, 1)?,
        MarketClockPolicyV1::strict(),
    ));
    assert_eq!(
        overflow_result.map(|_| ()).map_err(|error| error.code()),
        Err(MarketClockErrorCodeV1::ArithmeticOverflow)
    );
    assert_eq!(overflow_clock.local_tick(), 0);
    Ok(())
}
