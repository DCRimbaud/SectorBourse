//! 文件：rust/crates/sxb-sim/src/sim_market.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   为确定性仿真构造唯一 `LiveMarketStateV1`，并提供经过 `sxb-market` 正式校验的同 tick 报价刷新、
//!   单 tick 原子市场推进和次日完整日开 facts。所有动态成交由 `advance_live_market_session` 在同一
//!   事务中同时驱动市场 owner 与 `LiveCashStockRuntimeV1`。
//!
//! 边界与不变量：
//!   本模块不拥有第二套市场或账本状态，不直接修改 lane 内部字段，也不以测试专用旁路替换市场
//!   时钟。报价刷新通过 `LiquiditySnapshot`、`LiquidityDayState`、`FillStagedCommitMarketStateV1`、
//!   `MarketLaneSetV1`、`MarketSessionClockV1` 和 `LiveMarketStateV1::new` 重建已校验候选；tick
//!   推进只调用公开协调器 `advance_live_market_session`。
//!
//! 失败与恢复语义：
//!   任一身份、哈希、预算、价格、回执链、跨 owner 闭包或算术失败都在候选上拒绝，调用方不得
//!   发布部分市场或运行时状态。恢复时必须同时解码并经 `LiveCashStockRuntimeV1::restore` 证明
//!   运行时与市场视图一致。
//!
//! 线程与生命周期：
//!   纯值对象辅助函数，无全局状态、文件、系统时间、随机源、JNI 或游戏生命周期依赖；同一实例
//!   仍由调用方单线程串行持有。
//!
//! 最近修改：2026-12-21 21:28:00 +08:00

use crate::domain::DOMAIN_INSTRUMENT_IDS;
use crate::error::MachineError;
use crate::hash::digest_parts;
use std::collections::BTreeMap;
use sxb_application::{
    advance_live_market_session, decode_live_cash_stock_snapshot_binary,
    decode_live_market_state_binary, encode_live_cash_stock_snapshot_binary,
    encode_live_market_state_binary, LiveCashStockRuntimeV1, LiveCashStockSnapshotV1,
    LiveMarketAdvanceOutcomeV1, LiveMarketAdvancePlanV1, LiveMarketSideDomainStateV1,
    LiveMarketStateV1,
};
use sxb_market::{
    validate_market_lane_state_v1, FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1,
    ImpactState, InstrumentAvailability, InstrumentStatus, LiquidityDayState, LiquiditySnapshot,
    MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1,
    MarketLaneSetV1, MarketSessionClockV1, MARKET_CANONICAL_ENCODING_VERSION,
    MARKET_SCHEMA_VERSION,
};
use sxb_types::{GenerationId, Price, Quantity, RateBps, RatePpm};

pub(crate) const MIN_SIM_PRICE_RAW: i64 = 10_000;
pub(crate) const MAX_SIM_PRICE_RAW: i64 = 10_000_000_000;

const SIM_TICK_BUDGET_UNITS: i64 = 10_000;
const SIM_BASE_VOLUME_FLOOR_UNITS: i64 = 100_000;
const QUOTE_HALF_SPREAD_RAW: i64 = 100;
const IMPACT_CAP_RAW: i64 = 1_000_000;
const IMPACT_MATH_ALGORITHM_VERSION: &str = "market-math-liquidity-v2";
pub(crate) const MAX_MARKET_TICKS_PER_DAY: u32 = 4_096;

/// 将应用层市场失败映射为稳定的仿真状态机错误。
fn market_failure(operation: &'static str, detail: impl std::fmt::Display) -> MachineError {
    MachineError::new(
        "simulation_market_rejected",
        format!("{operation} failed: {detail}"),
    )
}

/// 校验单个仿真干净标记价格。
pub(crate) fn validate_clean_mark(value: i64) -> Result<(), MachineError> {
    if !(MIN_SIM_PRICE_RAW..=MAX_SIM_PRICE_RAW).contains(&value) {
        return Err(MachineError::new(
            "invalid_simulation_market_price",
            "clean mark price is outside the simulation range",
        ));
    }
    Ok(())
}

fn simulation_impact_policy() -> Result<FillImpactTransitionPolicyV1, MachineError> {
    FillImpactTransitionPolicyV1::create(
        RatePpm::from_unit_interval(1_000_000)
            .map_err(|error| market_failure("impact retention policy", error))?,
        RateBps::from_minor_units(20)
            .map_err(|error| market_failure("impact turnover policy", error))?,
        RateBps::from_minor_units(IMPACT_CAP_RAW)
            .map_err(|error| market_failure("impact pressure cap policy", error))?,
        RateBps::from_minor_units(0)
            .map_err(|error| market_failure("impact regime target policy", error))?,
        IMPACT_MATH_ALGORITHM_VERSION.to_owned(),
    )
    .map_err(|error| market_failure("impact policy creation", error))
}

fn simulate_hash(domain: &[u8], parts: &[&[u8]]) -> String {
    digest_parts(domain, parts).to_hex()
}

fn tick_budgets(
    ticks_per_day: u32,
) -> Result<(Vec<Quantity>, Vec<Quantity>, Quantity), MachineError> {
    if ticks_per_day == 0 || ticks_per_day > MAX_MARKET_TICKS_PER_DAY {
        return Err(MachineError::new(
            "invalid_simulation_market_configuration",
            "ticksPerDay is outside the simulation market range",
        ));
    }
    let count = usize::try_from(ticks_per_day).map_err(|_| {
        MachineError::new(
            "simulation_market_overflow",
            "ticksPerDay exceeds addressable range",
        )
    })?;
    let mut budgets = Vec::with_capacity(count);
    let mut cumulative = Vec::with_capacity(count);
    let mut running = 0_i64;
    for _ in 0..count {
        let budget = Quantity::from_units(SIM_TICK_BUDGET_UNITS)
            .map_err(|error| market_failure("tick budget", error))?;
        budgets.push(budget);
        running = running.checked_add(SIM_TICK_BUDGET_UNITS).ok_or_else(|| {
            MachineError::new(
                "simulation_market_overflow",
                "daily tick budget sum exceeds i64",
            )
        })?;
        cumulative.push(
            Quantity::from_units(running)
                .map_err(|error| market_failure("cumulative tick budget", error))?,
        );
    }
    let daily = Quantity::from_units(running)
        .map_err(|error| market_failure("daily player budget", error))?;
    Ok((budgets, cumulative, daily))
}

fn base_volume_at_open(daily_budget: Quantity) -> Result<Quantity, MachineError> {
    let units = daily_budget.units().max(SIM_BASE_VOLUME_FLOOR_UNITS);
    Quantity::from_units(units).map_err(|error| market_failure("base volume", error))
}

fn effective_participation(
    daily_budget: Quantity,
    base_volume: Quantity,
) -> Result<RatePpm, MachineError> {
    let ppm = i128::from(daily_budget.units())
        .checked_mul(1_000_000)
        .and_then(|value| value.checked_div(i128::from(base_volume.units())))
        .ok_or_else(|| {
            MachineError::new(
                "simulation_market_overflow",
                "effective participation ratio overflow",
            )
        })?;
    let ppm = i64::try_from(ppm).map_err(|_| {
        MachineError::new(
            "simulation_market_overflow",
            "effective participation ratio exceeds i64",
        )
    })?;
    RatePpm::from_unit_interval(ppm).map_err(|error| market_failure("participation", error))
}

fn quote_prices(clean_mark_raw: i64) -> Result<(Price, Price), MachineError> {
    let bid_raw = clean_mark_raw
        .checked_sub(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| {
            MachineError::new(
                "simulation_market_overflow",
                "quote bid raw value underflowed",
            )
        })?;
    let ask_raw = clean_mark_raw
        .checked_add(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| {
            MachineError::new(
                "simulation_market_overflow",
                "quote ask raw value overflowed",
            )
        })?;
    Ok((
        Price::from_raw(bid_raw).map_err(|error| market_failure("quote bid", error))?,
        Price::from_raw(ask_raw).map_err(|error| market_failure("quote ask", error))?,
    ))
}

fn build_initial_lane(
    instrument_id: &str,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    clean_mark_raw: i64,
) -> Result<FillStagedCommitMarketStateV1, MachineError> {
    validate_clean_mark(clean_mark_raw)?;
    let clean_mark =
        Price::from_raw(clean_mark_raw).map_err(|error| market_failure("clean mark", error))?;
    let (bid, ask) = quote_prices(clean_mark_raw)?;
    let spread =
        RateBps::from_minor_units(10).map_err(|error| market_failure("quote spread", error))?;
    let impact_cap = RateBps::from_minor_units(IMPACT_CAP_RAW)
        .map_err(|error| market_failure("impact cap", error))?;
    let (budgets, cumulative, daily_budget) = tick_budgets(ticks_per_day)?;
    let base_volume = base_volume_at_open(daily_budget)?;
    let participation = effective_participation(daily_budget, base_volume)?;
    let generation_text = generation_id.to_string();
    let instrument_seed = format!("{instrument_id}:{generation_text}:{day_id}:{tick}");
    let liquidity_policy_hash = simulate_hash(
        b"SXB_SIM_LIQUIDITY_POLICY_HASH_V1",
        &[instrument_id.as_bytes()],
    );
    let tick_allocation_policy_hash = simulate_hash(
        b"SXB_SIM_TICK_ALLOCATION_POLICY_HASH_V1",
        &[instrument_seed.as_bytes()],
    );
    let tick_allocation_curve_hash = simulate_hash(
        b"SXB_SIM_TICK_ALLOCATION_CURVE_HASH_V1",
        &[instrument_seed.as_bytes()],
    );
    let participant_open_input_hash = simulate_hash(
        b"SXB_SIM_PARTICIPANT_OPEN_HASH_V1",
        &[instrument_seed.as_bytes()],
    );
    let participant_liquidity_input_hash = simulate_hash(
        b"SXB_SIM_PARTICIPANT_LIQUIDITY_HASH_V1",
        &[instrument_seed.as_bytes()],
    );
    let market_base_hash = simulate_hash(
        b"SXB_SIM_MARKET_BASE_HASH_V1",
        &[instrument_seed.as_bytes()],
    );
    let impact_state = ImpactState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        RateBps::default(),
        impact_cap,
        RateBps::default(),
        impact_cap,
        None,
        None,
        0,
        0,
        IMPACT_MATH_ALGORITHM_VERSION.to_owned(),
        1,
    )
    .map_err(|error| market_failure("impact state", error))?;
    impact_state
        .recompute_hash()
        .map_err(|error| market_failure("impact state hash", error))?;
    let tick_index = usize::try_from(tick).map_err(|_| {
        MachineError::new(
            "simulation_market_overflow",
            "initial tick exceeds addressable range",
        )
    })?;
    let tick_budget = budgets.get(tick_index).copied().ok_or_else(|| {
        MachineError::new(
            "invalid_simulation_market_configuration",
            "initial tick has no tick budget",
        )
    })?;
    let tick_consumed = vec![Quantity::default(); budgets.len()];
    let day_state = LiquidityDayState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        day_id,
        generation_text.clone(),
        1,
        liquidity_policy_hash.clone(),
        "sim-participant-open".to_owned(),
        participant_open_input_hash.clone(),
        base_volume,
        ticks_per_day,
        1,
        tick_allocation_policy_hash.clone(),
        cumulative,
        budgets,
        tick_allocation_curve_hash,
        participation,
        daily_budget,
        Quantity::default(),
        tick_consumed,
        0,
        0,
        1,
    )
    .map_err(|error| market_failure("liquidity day state", error))?;
    let snapshot = LiquiditySnapshot::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation_text,
        clean_mark,
        bid,
        ask,
        spread,
        spread,
        Quantity::from_units(1).map_err(|error| market_failure("lot size", error))?,
        base_volume,
        tick_budget,
        daily_budget,
        Quantity::default(),
        impact_state.permanent_impact(),
        impact_cap,
        impact_state.permanent_impact_cap_bps(),
        impact_state.inventory_pressure_bps(),
        impact_state.inventory_pressure_cap_bps(),
        impact_state.state_version(),
        impact_state.impact_state_hash().to_owned(),
        1,
        liquidity_policy_hash,
        market_base_hash,
        "sim-participant-open".to_owned(),
        participant_open_input_hash,
        "sim-participant-liquidity".to_owned(),
        participant_liquidity_input_hash,
        1,
    )
    .map_err(|error| market_failure("initial liquidity snapshot", error))?;
    let lane = FillStagedCommitMarketStateV1::with_execution(
        snapshot.clone(),
        day_state,
        impact_state,
        InstrumentStatus::Active,
        InstrumentAvailability::Tradable,
        snapshot.ask(),
    )
    .map_err(|error| market_failure("initial market lane", error))?;
    validate_market_lane_state_v1(&lane)
        .map_err(|error| market_failure("initial market lane validation", error))?;
    Ok(lane)
}

/// 从固定仿真价格构造两个标的的唯一已提交市场 owner。
pub(crate) fn initialize_market(
    generation_id: GenerationId,
    day_id: u64,
    ticks_per_day: u32,
    ledger_tick: u64,
    clean_marks: [i64; 2],
) -> Result<LiveMarketStateV1, MachineError> {
    let mut markets = BTreeMap::new();
    for (index, instrument_id) in DOMAIN_INSTRUMENT_IDS.iter().copied().enumerate() {
        let clean_mark = clean_marks.get(index).copied().ok_or_else(|| {
            MachineError::new(
                "invalid_simulation_market_configuration",
                "initial clean mark slot is missing",
            )
        })?;
        markets.insert(
            instrument_id.to_owned(),
            build_initial_lane(
                instrument_id,
                generation_id,
                day_id,
                0,
                ticks_per_day,
                clean_mark,
            )?,
        );
    }
    let lanes = MarketLaneSetV1::new(markets)
        .map_err(|error| market_failure("initial market lane set", error))?;
    let clock = MarketSessionClockV1::from_lanes(lanes)
        .map_err(|error| market_failure("initial market session clock", error))?;
    let market = LiveMarketStateV1::from_clock(clock, simulation_impact_policy()?, ledger_tick)
        .map_err(|error| market_failure("initial live market state", error))?;
    market
        .validate()
        .map_err(|error| market_failure("initial live market validation", error))?;
    Ok(market)
}

fn refreshed_lane(
    before: &FillStagedCommitMarketStateV1,
    clean_mark_raw: i64,
) -> Result<FillStagedCommitMarketStateV1, MachineError> {
    validate_clean_mark(clean_mark_raw)?;
    let before_snapshot = before.snapshot();
    if before_snapshot.clean_mark().raw() == clean_mark_raw {
        return Ok(before.clone());
    }
    let clean_mark = Price::from_raw(clean_mark_raw)
        .map_err(|error| market_failure("refresh clean mark", error))?;
    let (bid, ask) = quote_prices(clean_mark_raw)?;
    let next_day_version = before
        .day_state()
        .state_version()
        .checked_add(1)
        .ok_or_else(|| {
            MachineError::new(
                "simulation_market_overflow",
                "market day-state version overflow",
            )
        })?;
    // 报价刷新与正常 tick 推进共享同一版本契约：候选 lane 在本 tick 被视为一次快照变更，
    // 因此 snapshot state_version 随日状态一起前进一次。后续 rebuild/rebase 只用候选报价
    // 校验是否闭合，不再从旧 baseline 重复累加，避免一次刷新出现 +2。
    let next_snapshot_version =
        before_snapshot
            .state_version()
            .checked_add(1)
            .ok_or_else(|| {
                MachineError::new(
                    "simulation_market_overflow",
                    "market snapshot version overflow",
                )
            })?;
    let day_state = before
        .day_state()
        .with_progress(
            before.day_state().daily_player_consumed(),
            before.day_state().tick_consumed().to_vec(),
            before.day_state().tick_cursor(),
            before.day_state().last_committed_fill_seq(),
            next_day_version,
        )
        .map_err(|error| market_failure("refresh day state", error))?;
    let local_tick = usize::try_from(before_snapshot.tick()).map_err(|_| {
        MachineError::new(
            "simulation_market_overflow",
            "market local tick exceeds addressable range",
        )
    })?;
    let tick_budget = day_state
        .tick_budget()
        .get(local_tick)
        .copied()
        .ok_or_else(|| {
            MachineError::new(
                "simulation_market_rejected",
                "market tick budget is missing during refresh",
            )
        })?;
    let snapshot = LiquiditySnapshot::new(
        before_snapshot.schema_version(),
        before_snapshot.canonical_encoding_version(),
        before_snapshot.instrument_id().to_owned(),
        before_snapshot.tick(),
        before_snapshot.day_id(),
        before_snapshot.generation_id().to_owned(),
        clean_mark,
        bid,
        ask,
        before_snapshot.spread_bps(),
        before_snapshot.effective_spread_bps(),
        before_snapshot.lot_size_units(),
        before_snapshot.base_volume_at_open(),
        tick_budget,
        before_snapshot.daily_player_budget(),
        before_snapshot.daily_player_consumed(),
        before_snapshot.permanent_impact(),
        before_snapshot.temporary_impact_cap_bps(),
        before_snapshot.permanent_impact_cap_bps(),
        before_snapshot.inventory_pressure_bps(),
        before_snapshot.inventory_pressure_cap_bps(),
        before_snapshot.impact_state_version(),
        before_snapshot.impact_state_hash().to_owned(),
        before_snapshot.liquidity_policy_version(),
        before_snapshot.liquidity_policy_hash().to_owned(),
        before_snapshot.market_base_snapshot_hash().to_owned(),
        before_snapshot.participant_open_input_id().to_owned(),
        before_snapshot.participant_open_input_hash().to_owned(),
        before_snapshot.participant_liquidity_input_id().to_owned(),
        before_snapshot
            .participant_liquidity_input_hash()
            .to_owned(),
        next_snapshot_version,
    )
    .map_err(|error| market_failure("refresh liquidity snapshot", error))?;
    let lane = FillStagedCommitMarketStateV1::with_execution(
        snapshot.clone(),
        day_state,
        before.impact_state().clone(),
        before.instrument_status(),
        before.availability(),
        snapshot.ask(),
    )
    .map_err(|error| market_failure("refresh market lane", error))?;
    validate_market_lane_state_v1(&lane)
        .map_err(|error| market_failure("refresh market lane validation", error))?;
    Ok(lane)
}

/// 在当前已提交日与 tick 上重建两个 lane 的报价，保留消费、预算、冲击、回执、价格历史与收盘历史。
pub(crate) fn refresh_market_quotes(
    market: &LiveMarketStateV1,
    clean_marks: [i64; 2],
) -> Result<LiveMarketStateV1, MachineError> {
    let mut markets = BTreeMap::new();
    let mut changed = false;
    for (index, instrument_id) in DOMAIN_INSTRUMENT_IDS.iter().copied().enumerate() {
        let mark = clean_marks.get(index).copied().ok_or_else(|| {
            MachineError::new(
                "invalid_simulation_market_configuration",
                "refresh clean mark slot is missing",
            )
        })?;
        validate_clean_mark(mark)?;
        let before = market
            .clock()
            .lanes()
            .current_market_state(instrument_id)
            .ok_or_else(|| {
                MachineError::new(
                    "simulation_market_rejected",
                    format!("refresh market lane {instrument_id} is missing"),
                )
            })?;
        if before.snapshot().clean_mark().raw() != mark {
            changed = true;
        }
        markets.insert(instrument_id.to_owned(), refreshed_lane(before, mark)?);
    }
    if !changed {
        return Ok(market.clone());
    }
    let lanes = MarketLaneSetV1::new(markets)
        .map_err(|error| market_failure("refresh market lane set", error))?;
    let clock = MarketSessionClockV1::from_lanes(lanes)
        .map_err(|error| market_failure("refresh market session clock", error))?;
    let refreshed = market
        .rebuild_preserving_price_history(
            clock,
            market.impact_policy().clone(),
            market.ledger_tick(),
            market
                .receipts()
                .values()
                .cloned()
                .map(|receipt| (receipt.request_id().to_owned(), receipt))
                .collect(),
            market.official_close_history().clone(),
        )
        .map_err(|error| market_failure("refresh live market state", error))?;
    refreshed
        .validate()
        .map_err(|error| market_failure("refresh live market validation", error))?;
    Ok(refreshed)
}

/// 从当前已提交 lane 构造指定下一市场日的完整原始日开 facts。
pub(crate) fn market_day_open_facts(
    market: &LiveMarketStateV1,
    day_id: u64,
) -> Result<MarketDayOpenFactsV1, MachineError> {
    let clock = market.clock();
    let mut lanes = BTreeMap::new();
    for (instrument_id, lane) in clock.lanes().markets() {
        let snapshot = lane.snapshot();
        let day_state = lane.day_state();
        let facts = MarketDayOpenLaneFactsV1::new(MarketDayOpenLaneInputV1 {
            instrument_id: instrument_id.clone(),
            reference_price: snapshot.clean_mark(),
            spread_bps: snapshot.spread_bps(),
            effective_spread_bps: snapshot.effective_spread_bps(),
            base_volume_at_open: snapshot.base_volume_at_open(),
            tick_budgets: day_state.tick_budget().to_vec(),
            liquidity_policy_version: snapshot.liquidity_policy_version(),
            liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
            tick_allocation_policy_version: day_state.tick_allocation_policy_version(),
            tick_allocation_policy_hash: day_state.tick_allocation_policy_hash().to_owned(),
            tick_allocation_curve_hash: day_state.tick_allocation_curve_hash().to_owned(),
            participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
            participant_open_input_hash: snapshot.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: snapshot.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: snapshot
                .participant_liquidity_input_hash()
                .to_owned(),
            market_base_snapshot_hash: snapshot.market_base_snapshot_hash().to_owned(),
            instrument_status: lane.instrument_status(),
            instrument_availability: lane.availability(),
            participant_context: None,
        })
        .map_err(|error| market_failure("day-open lane facts", error))?;
        lanes.insert(instrument_id.clone(), facts);
    }
    MarketDayOpenFactsV1::new(
        day_id,
        clock.generation_id().to_string(),
        clock.ticks_per_day(),
        lanes,
    )
    .map_err(|error| market_failure("day-open facts", error))
}

fn advance_request_hash(request_id: &str) -> String {
    simulate_hash(
        b"SXB_SIM_MARKET_ADVANCE_REQUEST_V1",
        &[request_id.as_bytes()],
    )
}

/// 通过公开市场推进协调器执行一个可执行 tick；最后 tick 后以完整日开 facts 打开下一日。
pub(crate) fn advance_one_market_tick(
    runtime: LiveCashStockRuntimeV1,
    market: LiveMarketStateV1,
    request_id: String,
) -> Result<LiveMarketAdvanceOutcomeV1, MachineError> {
    market
        .validate()
        .map_err(|error| market_failure("market advance pre-validation", error))?;
    let clock = market.clock();
    let ticks_per_day = clock.ticks_per_day();
    let current_day = clock.day_id();
    let target = if clock.is_closed() {
        let next_day = current_day.checked_add(1).ok_or_else(|| {
            MachineError::new("simulation_market_overflow", "next market day overflow")
        })?;
        MarketClockTargetV1::new(next_day, 0)
            .map_err(|error| market_failure("market advance target", error))?
    } else {
        let current_local = clock.local_tick();
        let next_local = current_local.checked_add(1).ok_or_else(|| {
            MachineError::new("simulation_market_overflow", "market local tick overflow")
        })?;
        if next_local < ticks_per_day {
            MarketClockTargetV1::new(current_day, next_local)
                .map_err(|error| market_failure("market advance target", error))?
        } else {
            let next_day = current_day.checked_add(1).ok_or_else(|| {
                MachineError::new("simulation_market_overflow", "next market day overflow")
            })?;
            MarketClockTargetV1::new(next_day, 0)
                .map_err(|error| market_failure("market advance target", error))?
        }
    };
    let mut day_open_facts = BTreeMap::new();
    if target.day_id() > current_day || clock.is_closed() {
        day_open_facts.insert(
            target.day_id(),
            market_day_open_facts(&market, target.day_id())?,
        );
    }
    let plan = LiveMarketAdvancePlanV1 {
        request_hash: advance_request_hash(&request_id),
        request_id,
        target,
        day_open_facts,
        company_day_observations: Vec::new(),
    };
    advance_live_market_session(
        runtime,
        market,
        LiveMarketSideDomainStateV1 {
            fund_runtime: None,
            dividend_runtime: None,
            company_day: None,
        },
        plan,
    )
    .map_err(|error| market_failure("market advance", error))
}

/// 同时证明并缓存运行时快照；市场 owner 与运行时 owner 必须来自同一 committed 视图。
pub(crate) fn prove_live_owners(
    runtime: &LiveCashStockRuntimeV1,
    market: &LiveMarketStateV1,
) -> Result<LiveCashStockSnapshotV1, MachineError> {
    market
        .validate()
        .map_err(|error| market_failure("market owner validation", error))?;
    let snapshot = runtime
        .capture_snapshot()
        .map_err(|error| market_failure("runtime snapshot capture", error))?;
    let restored = LiveCashStockRuntimeV1::restore(snapshot.clone(), market.view())
        .map_err(|error| market_failure("runtime restore proof", error))?;
    let restored_snapshot = restored
        .capture_snapshot()
        .map_err(|error| market_failure("restored runtime capture", error))?;
    if restored_snapshot != snapshot {
        return Err(MachineError::new(
            "simulation_owner_snapshot_mismatch",
            "runtime restore proof changed the committed snapshot",
        ));
    }
    Ok(snapshot)
}

/// 从两类 owner 的版本化二进制快照恢复完整仿真组合，并强制复核规范编码与跨 owner 闭包。
pub(crate) fn decode_live_owners(
    market_snapshot: &[u8],
    runtime_snapshot: &[u8],
) -> Result<
    (
        LiveCashStockRuntimeV1,
        LiveMarketStateV1,
        LiveCashStockSnapshotV1,
    ),
    MachineError,
> {
    let market = decode_live_market_state_binary(market_snapshot)
        .map_err(|error| market_failure("market snapshot decode", error))?;
    let snapshot = decode_live_cash_stock_snapshot_binary(runtime_snapshot)
        .map_err(|error| market_failure("runtime snapshot decode", error))?;
    let runtime = LiveCashStockRuntimeV1::restore(snapshot.clone(), market.view())
        .map_err(|error| market_failure("runtime snapshot restore", error))?;
    if encode_live_market_state_binary(&market)
        .map_err(|error| market_failure("market canonical encode", error))?
        != market_snapshot
    {
        return Err(MachineError::new(
            "non_canonical_market_state",
            "decoded market state did not re-encode canonically",
        ));
    }
    if encode_live_cash_stock_snapshot_binary(&snapshot)
        .map_err(|error| market_failure("runtime canonical encode", error))?
        != runtime_snapshot
    {
        return Err(MachineError::new(
            "non_canonical_runtime_state",
            "decoded runtime state did not re-encode canonically",
        ));
    }
    let captured = runtime
        .capture_snapshot()
        .map_err(|error| market_failure("restored runtime capture", error))?;
    if captured != snapshot {
        return Err(MachineError::new(
            "simulation_owner_snapshot_mismatch",
            "restored runtime snapshot differs from decoded canonical snapshot",
        ));
    }
    Ok((runtime, market, snapshot))
}
