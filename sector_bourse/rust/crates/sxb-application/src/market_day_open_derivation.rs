//! 市场日开原始观察的唯一派生实现。
//!
//! 职责：根据已提交 lane 或无前日状态的显式入口，从原始观察派生流动性预算、价差、
//! 参与者输入、tick 分配、市场价格基准与完整日开事实；公开
//! `apply_market_reference_move` 和 `apply_participant_flow_pressure` 让离线仿真复用
//! 同一条“波形/冲击 → 基本面收敛 → 公开资金压力”价格映射。
//! 边界：只做纯值计算，不读取或修改市场状态，不接收最终报价、预算或已派生哈希。

use crate::fundamental_price_anchor::daily_anchor_convergence_ppm;
use crate::live_market_price_history::LiveMarketPriceHistoryV1;
use crate::market_wave_dynamics::{derive_market_wave_move_v1, MAX_HISTORY_CLOSES};
use crate::{converge_fundamental_price, LiveRuntimeError, LiveRuntimeErrorCode};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use sxb_market::{
    calculate_market_day_open_quote_v1, calculate_market_liquidity_bootstrap,
    derive_market_tick_allocation_v1, project_player_market_impact, FillStagedCommitMarketStateV1,
    InstrumentAvailability, InstrumentStatus, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1,
    MarketDayOpenLaneInputV1, MarketDayOpenLaneObservationV1, MarketDayOpenObservationV1,
    MarketDayOpenParticipantObservationV1, MarketLiquidityBootstrapPolicyV1, MarketSessionClockV1,
    MarketTickAllocationInputV1, ParticipantLiquidityInput, ParticipantOpenInput,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_types::{Price, Quantity, RateBps, RATE_BPS_RAW_PER_BPS};

const GENESIS_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";
const LIQUIDITY_POLICY_VERSION: u64 = 1;
const MAX_PARTICIPANT_PRICE_MOVE_RAW_BPS: i64 = 5_000_000;
const MAX_EFFECTIVE_SPREAD_BPS: i64 = 400;
const MIN_FLUIDITY_PPM: i64 = 100_000;
const PPM_DENOMINATOR: i64 = 1_000_000;

/// 首日 FROZEN lane 的静态描述约束。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct FirstDayFrozenLaneContextV1 {
    /// 仅用于首日 FROZEN lane 的静态 fallback 参考价。
    pub reference_price: Price,
    /// 静态工具生命周期状态；FROZEN lane 继续按冻结规则投影状态。
    pub instrument_status: InstrumentStatus,
}

enum DayOpenLaneHistoryV1<'a> {
    PriorCommitted(&'a FillStagedCommitMarketStateV1),
    NoPriorObserved,
    NoPriorFrozen {
        reference_price: Price,
        instrument_status: InstrumentStatus,
    },
}

fn failure(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}

/// 从已提交市场时钟和各 lane 的原始观察派生完整日开事实。
pub(crate) fn derive_market_day_open_facts_for_clock(
    clock: &MarketSessionClockV1,
    price_history: &LiveMarketPriceHistoryV1,
    observation: MarketDayOpenObservationV1,
    admit_new_instruments: &BTreeSet<String>,
) -> Result<MarketDayOpenFactsV1, LiveRuntimeError> {
    let day_id = observation.day_id();
    let mut raw_lanes = observation.into_lanes();
    let generation_id = clock.generation_id().to_string();
    let mut lanes = BTreeMap::new();
    for (instrument_id, before) in clock.lanes().markets() {
        let raw = raw_lanes.remove(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("raw day-open observation is missing lane {instrument_id}"),
            )
        })?;
        let daily_closes = price_history.recent_daily_closes(instrument_id, MAX_HISTORY_CLOSES);
        let facts = derive_market_day_open_lane(
            day_id,
            &generation_id,
            clock.ticks_per_day(),
            instrument_id,
            DayOpenLaneHistoryV1::PriorCommitted(before),
            &daily_closes,
            raw,
        )?;
        lanes.insert(instrument_id.clone(), facts);
    }
    for instrument_id in admit_new_instruments {
        if clock.lanes().markets().contains_key(instrument_id) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("new instrument {instrument_id} already exists in the committed market"),
            ));
        }
        let raw = raw_lanes.remove(instrument_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("newly listed instrument {instrument_id} is missing day-open observation"),
            )
        })?;
        match &raw {
            MarketDayOpenLaneObservationV1::Observed(observed) => {
                if observed.participant.previous_liquidity_snapshot_hash != GENESIS_HASH
                    || observed
                        .participant
                        .open
                        .previous_day_summary_hash
                        .is_some()
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidCommand,
                        format!(
                            "newly listed instrument {instrument_id} requires a genesis participant open"
                        ),
                    ));
                }
            }
            MarketDayOpenLaneObservationV1::Frozen(_) => {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!(
                        "newly listed instrument {instrument_id} requires an OBSERVED day-open lane"
                    ),
                ));
            }
        }
        let facts = derive_market_day_open_lane(
            day_id,
            &generation_id,
            clock.ticks_per_day(),
            instrument_id,
            DayOpenLaneHistoryV1::NoPriorObserved,
            &[],
            raw,
        )?;
        lanes.insert(instrument_id.clone(), facts);
    }
    if !raw_lanes.is_empty() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "raw day-open observation contains lanes outside the committed market",
        ));
    }
    MarketDayOpenFactsV1::new(day_id, generation_id, clock.ticks_per_day(), lanes).map_err(
        |error| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("derived day-open facts are invalid: {error}"),
            )
        },
    )
}

/// 从无前日状态的显式入口派生首日完整日开事实。
pub(crate) fn derive_first_day_market_open_facts(
    generation_id: &str,
    day_id: u64,
    ticks_per_day: u32,
    observation: MarketDayOpenObservationV1,
    frozen_contexts: &BTreeMap<String, FirstDayFrozenLaneContextV1>,
) -> Result<MarketDayOpenFactsV1, LiveRuntimeError> {
    if observation.day_id() != day_id {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "first-day observation dayId differs from bootstrap dayId",
        ));
    }
    let raw_lanes = observation.into_lanes();
    if raw_lanes.is_empty() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "first-day observation must contain at least one lane",
        ));
    }
    let mut used_frozen = BTreeSet::new();
    let mut lanes = BTreeMap::new();
    for (instrument_id, raw) in raw_lanes {
        let history = match &raw {
            MarketDayOpenLaneObservationV1::Observed(observed) => {
                if observed.participant.previous_liquidity_snapshot_hash != GENESIS_HASH {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidCommand,
                        format!(
                            "first-day observed lane {instrument_id} requires genesis previousLiquiditySnapshotHash"
                        ),
                    ));
                }
                if observed
                    .participant
                    .open
                    .previous_day_summary_hash
                    .is_some()
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidCommand,
                        format!(
                            "first-day observed lane {instrument_id} requires null previousDaySummaryHash"
                        ),
                    ));
                }
                DayOpenLaneHistoryV1::NoPriorObserved
            }
            MarketDayOpenLaneObservationV1::Frozen(_) => {
                let context = frozen_contexts.get(&instrument_id).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidCommand,
                        format!(
                            "first-day frozen lane {instrument_id} requires static fallback reference price"
                        ),
                    )
                })?;
                used_frozen.insert(instrument_id.clone());
                DayOpenLaneHistoryV1::NoPriorFrozen {
                    reference_price: context.reference_price,
                    instrument_status: context.instrument_status,
                }
            }
        };
        let facts = derive_market_day_open_lane(
            day_id,
            generation_id,
            ticks_per_day,
            &instrument_id,
            history,
            &[],
            raw,
        )?;
        lanes.insert(instrument_id, facts);
    }
    if used_frozen.len() != frozen_contexts.len()
        || frozen_contexts
            .keys()
            .any(|instrument_id| !used_frozen.contains(instrument_id))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "static frozen fallback reference price is only valid for a first-day FROZEN lane",
        ));
    }
    MarketDayOpenFactsV1::new(day_id, generation_id.to_owned(), ticks_per_day, lanes).map_err(
        |error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("derived first-day facts are invalid: {error}"),
            )
        },
    )
}

fn derive_market_day_open_lane(
    day_id: u64,
    generation_id: &str,
    ticks_per_day: u32,
    instrument_id: &str,
    history: DayOpenLaneHistoryV1<'_>,
    daily_closes: &[i64],
    raw: MarketDayOpenLaneObservationV1,
) -> Result<MarketDayOpenLaneFactsV1, LiveRuntimeError> {
    let input = match (history, raw) {
        (history, MarketDayOpenLaneObservationV1::Observed(observed)) => {
            derive_observed_day_open_lane(
                day_id,
                generation_id,
                ticks_per_day,
                instrument_id,
                history,
                daily_closes,
                *observed,
            )?
        }
        (history, MarketDayOpenLaneObservationV1::Frozen(frozen)) => derive_frozen_day_open_lane(
            day_id,
            generation_id,
            ticks_per_day,
            instrument_id,
            history,
            frozen,
        )?,
    };
    MarketDayOpenLaneFactsV1::new(input).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("derived day-open lane facts are invalid: {error}"),
        )
    })
}

fn derive_observed_day_open_lane(
    day_id: u64,
    generation_id: &str,
    ticks_per_day: u32,
    instrument_id: &str,
    history: DayOpenLaneHistoryV1<'_>,
    daily_closes: &[i64],
    observed: sxb_market::MarketDayOpenObservedLaneV1,
) -> Result<MarketDayOpenLaneInputV1, LiveRuntimeError> {
    let opening_reference = match history {
        DayOpenLaneHistoryV1::PriorCommitted(before) => derive_observed_opening_reference(
            before,
            observed.external_reference_price,
            instrument_id,
            generation_id,
            i64::try_from(day_id).map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "market day exceeds signed 64-bit range",
                )
            })?,
            daily_closes,
        )?,
        DayOpenLaneHistoryV1::NoPriorObserved => observed.external_reference_price,
        DayOpenLaneHistoryV1::NoPriorFrozen { .. } => {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "OBSERVED lane cannot use FROZEN first-day context",
            ));
        }
    };
    let bootstrap_policy = bootstrap_policy(observed.liquidity_policy)?;
    let bootstrap = calculate_market_liquidity_bootstrap(
        observed.shares_outstanding_units,
        i64::from(ticks_per_day),
        opening_reference,
        &bootstrap_policy,
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!(
                "day-open liquidity bootstrap failed: {}",
                error.diagnostic_code()
            ),
        )
    })?;
    let (participant_open, participant_liquidity) = build_participant_inputs(
        day_id,
        generation_id,
        instrument_id,
        &observed.company_evidence_hash,
        &observed.valuation_evidence_hash,
        &observed.participant,
    )?;
    let participant_context = observed.participant.participant_context.clone();
    if let Some(context) = participant_context.as_ref() {
        context
            .validate_snapshot_binding(
                instrument_id,
                day_id,
                generation_id,
                participant_open.input_id(),
                participant_open.input_hash(),
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!("participant context binding is invalid: {error}"),
                )
            })?;
        let context_open = context.to_current_open_input().map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("participant context open input is invalid: {error}"),
            )
        })?;
        if context_open != participant_open {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "participant context open input differs from the raw lane observation",
            ));
        }
        if context.conflict_state().expected_war_risk_bps
            != observed.participant.expected_war_risk_bps.minor_units()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "participant context conflict state differs from expectedWarRiskBps",
            ));
        }
    }
    let expected_war_risk_rate = observed.participant.expected_war_risk_bps;
    let flow_pressure_rate = observed.participant.liquidity.flow_pressure_bps;
    let expected_war_risk = expected_war_risk_rate.minor_units();
    let adjusted_reference = apply_participant_flow_pressure(
        opening_reference,
        flow_pressure_rate,
        expected_war_risk_rate,
    )?;
    let base_spread_bps = observed
        .liquidity_policy
        .total_spread_rate()
        .ppm()
        .checked_div(100)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "base spread basis-point conversion failed",
            )
        })?;
    let stress_ppm = observed.participant.open.liquidity_stress_ppm.ppm();
    let effective_spread_bps =
        effective_spread_bps(base_spread_bps, stress_ppm, expected_war_risk)?;
    let fluidity_ppm = PPM_DENOMINATOR
        .checked_sub(stress_ppm.clamp(0, PPM_DENOMINATOR))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "participant fluidity conversion failed",
            )
        })?
        .max(MIN_FLUIDITY_PPM);
    let scaled_base_volume = multiply_ppm(
        bootstrap.base_volume_units(),
        fluidity_ppm,
        "participant base volume scaling",
    )?;
    let adjusted_tick_budget = scaled_base_volume
        .checked_div(i64::from(ticks_per_day))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "participant tick budget division failed",
            )
        })?
        .max(1);
    let adjusted_base_volume = adjusted_tick_budget
        .checked_mul(i64::from(ticks_per_day))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "participant base volume multiplication overflow",
            )
        })?;
    let allocation = derive_day_open_tick_allocation(
        instrument_id,
        generation_id,
        day_id,
        ticks_per_day,
        observed.tick_policy,
        adjusted_base_volume,
    )?;
    let tick_budgets = quantities(allocation.tick_budgets(), "tick budgets")?;
    let base_volume = quantity(adjusted_base_volume, "baseVolumeAtOpen")?;
    let liquidity_policy_hash = length_prefixed_sha256(
        "SXB_LIQUIDITY_POLICY_V1",
        &[
            LIQUIDITY_POLICY_VERSION.to_string(),
            adjusted_base_volume.to_string(),
            adjusted_base_volume.to_string(),
        ],
    );
    Ok(MarketDayOpenLaneInputV1 {
        instrument_id: instrument_id.to_owned(),
        reference_price: adjusted_reference,
        spread_bps: rate_bps(base_spread_bps, "spreadBps")?,
        effective_spread_bps: rate_bps(effective_spread_bps, "effectiveSpreadBps")?,
        base_volume_at_open: base_volume,
        tick_budgets,
        liquidity_policy_version: LIQUIDITY_POLICY_VERSION,
        liquidity_policy_hash,
        tick_allocation_policy_version: allocation.policy_version(),
        tick_allocation_policy_hash: allocation.policy_hash().to_owned(),
        tick_allocation_curve_hash: allocation.curve_hash().to_owned(),
        participant_open_input_id: participant_open.input_id().to_owned(),
        participant_open_input_hash: participant_open.input_hash().to_owned(),
        participant_liquidity_input_id: participant_liquidity.input_id().to_owned(),
        participant_liquidity_input_hash: participant_liquidity.input_hash().to_owned(),
        market_base_snapshot_hash: participant_open.market_open_base_snapshot_hash().to_owned(),
        instrument_status: InstrumentStatus::Active,
        instrument_availability: InstrumentAvailability::Tradable,
        participant_context,
    })
}

fn derive_frozen_day_open_lane(
    day_id: u64,
    generation_id: &str,
    ticks_per_day: u32,
    instrument_id: &str,
    history: DayOpenLaneHistoryV1<'_>,
    frozen: sxb_market::MarketDayOpenFrozenLaneV1,
) -> Result<MarketDayOpenLaneInputV1, LiveRuntimeError> {
    let (reference_price, instrument_status) = match history {
        DayOpenLaneHistoryV1::PriorCommitted(before) => (
            before.snapshot().clean_mark(),
            frozen_status(before.instrument_status()),
        ),
        DayOpenLaneHistoryV1::NoPriorFrozen {
            reference_price,
            instrument_status,
        } => (reference_price, frozen_status(instrument_status)),
        DayOpenLaneHistoryV1::NoPriorObserved => {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "FROZEN lane cannot use OBSERVED first-day context",
            ));
        }
    };
    let bootstrap_policy = bootstrap_policy(frozen.liquidity_policy)?;
    let bootstrap = calculate_market_liquidity_bootstrap(
        frozen.shares_outstanding_units,
        i64::from(ticks_per_day),
        reference_price,
        &bootstrap_policy,
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!(
                "frozen day-open liquidity bootstrap failed: {}",
                error.diagnostic_code()
            ),
        )
    })?;
    let base_volume_units = bootstrap.base_volume_units();
    let base_spread_bps = frozen
        .liquidity_policy
        .total_spread_rate()
        .ppm()
        .checked_div(100)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "frozen spread basis-point conversion failed",
            )
        })?;
    let spread_bps = rate_bps(base_spread_bps, "spreadBps")?;
    let allocation = derive_day_open_tick_allocation(
        instrument_id,
        generation_id,
        day_id,
        ticks_per_day,
        frozen.tick_policy,
        base_volume_units,
    )?;
    let tick_budgets = quantities(allocation.tick_budgets(), "tick budgets")?;
    let first_tick_budget = *tick_budgets.first().ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "frozen day-open tick budgets are empty",
        )
    })?;
    let quote = calculate_market_day_open_quote_v1(reference_price.raw(), base_spread_bps)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("frozen day-open quote failed: {}", error.diagnostic_code()),
            )
        })?;
    let liquidity_policy_hash = length_prefixed_sha256(
        "SXB_LIQUIDITY_POLICY_V1",
        &[
            LIQUIDITY_POLICY_VERSION.to_string(),
            base_volume_units.to_string(),
            base_volume_units.to_string(),
        ],
    );
    let day = day_id.to_string();
    let generation = generation_id.to_owned();
    let base_volume = base_volume_units.to_string();
    let open_input_id = format!("participant-open-{generation_id}-{day_id}");
    let open_input_hash = length_prefixed_sha256(
        "SXB_PARTICIPANT_OPEN_INPUT_V1",
        &[
            instrument_id.to_owned(),
            generation.clone(),
            day.clone(),
            base_volume.clone(),
        ],
    );
    let liquidity_input_id = format!("participant-liquidity-{generation_id}-{day_id}");
    let liquidity_input_hash = length_prefixed_sha256(
        "SXB_PARTICIPANT_LIQUIDITY_INPUT_V1",
        &[
            instrument_id.to_owned(),
            generation,
            day,
            first_tick_budget.units().to_string(),
            base_volume.clone(),
        ],
    );
    let market_base_hash = length_prefixed_sha256(
        "SXB_MARKET_BASE_V1",
        &[
            instrument_id.to_owned(),
            reference_price.raw().to_string(),
            quote.bid().raw().to_string(),
            quote.ask().raw().to_string(),
            base_volume,
        ],
    );
    Ok(MarketDayOpenLaneInputV1 {
        instrument_id: instrument_id.to_owned(),
        reference_price,
        spread_bps,
        effective_spread_bps: spread_bps,
        base_volume_at_open: quantity(base_volume_units, "baseVolumeAtOpen")?,
        tick_budgets,
        liquidity_policy_version: LIQUIDITY_POLICY_VERSION,
        liquidity_policy_hash,
        tick_allocation_policy_version: allocation.policy_version(),
        tick_allocation_policy_hash: allocation.policy_hash().to_owned(),
        tick_allocation_curve_hash: allocation.curve_hash().to_owned(),
        participant_open_input_id: open_input_id,
        participant_open_input_hash: open_input_hash,
        participant_liquidity_input_id: liquidity_input_id,
        participant_liquidity_input_hash: liquidity_input_hash,
        market_base_snapshot_hash: market_base_hash,
        instrument_status,
        instrument_availability: InstrumentAvailability::Halted,
        participant_context: None,
    })
}

fn derive_observed_opening_reference(
    before: &FillStagedCommitMarketStateV1,
    external_reference: Price,
    instrument_id: &str,
    generation_id: &str,
    day_id: i64,
    daily_closes: &[i64],
) -> Result<Price, LiveRuntimeError> {
    let impact_move = project_player_market_impact(before.impact_state().inventory_pressure_bps())
        .open_price_move_raw_bps();
    let wave = derive_market_wave_move_v1(instrument_id, generation_id, day_id, daily_closes);
    let wave_raw_bps = wave.move_bps.saturating_mul(RATE_BPS_RAW_PER_BPS);
    apply_market_reference_move(
        before.snapshot().clean_mark(),
        external_reference,
        impact_move.saturating_add(wave_raw_bps),
    )
}

/// 将市场波形/玩家影响的原始基点位移与基本面锚收敛合成为开盘参考价。
///
/// 生产路径和离线仿真必须共用本函数：先把上一收盘按原始基点移动，再按价格相对
/// 基本面锚的位置决定向上/向下收敛比例。原始位移会限制在单日允许范围内，避免异常
/// 输入产生越界价格；收敛结果仍由价格值类型做最终边界校验。
pub fn apply_market_reference_move(
    reference: Price,
    external_reference: Price,
    raw_bps_move: i64,
) -> Result<Price, LiveRuntimeError> {
    let bounded_move = raw_bps_move.clamp(
        MAX_PARTICIPANT_PRICE_MOVE_RAW_BPS
            .checked_neg()
            .unwrap_or(i64::MIN),
        MAX_PARTICIPANT_PRICE_MOVE_RAW_BPS,
    );
    let moved = move_price_by_raw_bps(reference, bounded_move)?;
    let convergence_ppm = daily_anchor_convergence_ppm(moved.raw(), external_reference.raw());
    let converged =
        converge_fundamental_price(moved.raw(), external_reference.raw(), convergence_ppm)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!(
                        "fundamental anchor convergence failed: {}",
                        error.diagnostic_code()
                    ),
                )
            })?;
    Price::from_raw(converged).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("converged opening reference is invalid: {error}"),
        )
    })
}

#[allow(clippy::too_many_arguments)]
fn build_participant_inputs(
    day_id: u64,
    generation_id: &str,
    instrument_id: &str,
    company_evidence_hash: &str,
    valuation_evidence_hash: &str,
    participant: &MarketDayOpenParticipantObservationV1,
) -> Result<(ParticipantOpenInput, ParticipantLiquidityInput), LiveRuntimeError> {
    let seed = participant_seed(valuation_evidence_hash)?;
    let open = ParticipantOpenInput::new(
        MARKET_SCHEMA_VERSION,
        participant.open.input_id.clone(),
        instrument_id.to_owned(),
        company_evidence_hash.to_owned(),
        day_id,
        generation_id.to_owned(),
        seed,
        participant.open.config_hash.clone(),
        participant.open.participant_policy_version,
        participant.open.instrument_state_version,
        participant.open.participant_state_hash.clone(),
        participant.open.previous_day_summary_hash.clone(),
        valuation_evidence_hash.to_owned(),
        MARKET_CANONICAL_ENCODING_VERSION,
        participant.open.retail_activity_delta_ppm,
        participant.open.institution_activity_delta_ppm,
        participant.open.faction_activity_delta_ppm,
        participant.open.retail_participation_ppm,
        participant.open.institution_participation_ppm,
        participant.open.faction_participation_ppm,
        participant.open.external_flow_pressure_bps,
        participant.open.attention_ppm,
        participant.open.liquidity_stress_ppm,
        participant.open.borrow_supply_hint_units,
        participant.open.data_quality,
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("participant open input is invalid: {error}"),
        )
    })?;
    let liquidity = ParticipantLiquidityInput::new(
        MARKET_SCHEMA_VERSION,
        participant.liquidity.input_id.clone(),
        open.input_id().to_owned(),
        open.input_hash().to_owned(),
        instrument_id.to_owned(),
        day_id,
        0,
        generation_id.to_owned(),
        seed,
        open.config_hash().to_owned(),
        open.participant_policy_version(),
        open.instrument_state_version(),
        open.participant_state_hash().to_owned(),
        valuation_evidence_hash.to_owned(),
        participant.previous_liquidity_snapshot_hash.clone(),
        valuation_evidence_hash.to_owned(),
        MARKET_CANONICAL_ENCODING_VERSION,
        participant.liquidity.retail_flow_ppm,
        participant.liquidity.institution_flow_ppm,
        participant.liquidity.faction_flow_ppm,
        participant.liquidity.retail_participation_ppm,
        participant.liquidity.institution_participation_ppm,
        participant.liquidity.faction_participation_ppm,
        open.borrow_supply_hint_units(),
        participant.liquidity.flow_pressure_bps,
        open.attention_ppm(),
        open.liquidity_stress_ppm(),
        open.data_quality(),
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("participant liquidity input is invalid: {error}"),
        )
    })?;
    Ok((open, liquidity))
}

fn participant_seed(valuation_evidence_hash: &str) -> Result<i64, LiveRuntimeError> {
    let prefix = valuation_evidence_hash.get(..16).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "valuationEvidenceHash is too short for the participant seed",
        )
    })?;
    let unsigned = u64::from_str_radix(prefix, 16).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "valuationEvidenceHash prefix is not hexadecimal",
        )
    })?;
    Ok(i64::from_ne_bytes(unsigned.to_ne_bytes()))
}

fn bootstrap_policy(
    policy: sxb_market::MarketDayOpenLiquidityPolicyV1,
) -> Result<MarketLiquidityBootstrapPolicyV1, LiveRuntimeError> {
    MarketLiquidityBootstrapPolicyV1::new(
        policy.daily_liquidity_rate(),
        policy.total_spread_rate(),
        policy.maximum_daily_volume_units(),
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("liquidity policy is invalid: {}", error.diagnostic_code()),
        )
    })
}

fn derive_day_open_tick_allocation(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    ticks_per_day: u32,
    policy: sxb_market::MarketDayOpenTickPolicyV1,
    daily_player_budget_units: i64,
) -> Result<sxb_market::DerivedMarketTickAllocationV1, LiveRuntimeError> {
    let seed = derive_tick_allocation_seed_v1(instrument_id, generation_id, day_id, ticks_per_day)?;
    derive_market_tick_allocation_v1(MarketTickAllocationInputV1 {
        instrument_id: instrument_id.to_owned(),
        day_id,
        generation_id: generation_id.to_owned(),
        ticks_per_day,
        policy_version: policy.policy_version(),
        seed,
        daily_player_budget_units,
        tick_share_factor: policy.tick_share_factor(),
    })
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("tick allocation derivation failed: {error}"),
        )
    })
}

/// 将已提交参与者资金流压力和战争风险应用于开盘参考价。
///
/// 这是市场日开阶段对公开参与者行为的唯一价格映射，生产派生和离线仿真都必须调用
/// 本函数，避免测试模型复制一份不同步的冲击公式。战争风险只能为非负 RateBps；结果
/// 被限制在单日参与者影响上限内，超限不会溢出或产生无界价格跳变。
pub fn apply_participant_flow_pressure(
    reference: Price,
    flow_pressure_bps: RateBps,
    expected_war_risk_bps: RateBps,
) -> Result<Price, LiveRuntimeError> {
    let flow_pressure_raw_bps = flow_pressure_bps.minor_units();
    let expected_war_risk_raw_bps = expected_war_risk_bps.minor_units();
    if expected_war_risk_raw_bps < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "expectedWarRiskBps must be non-negative",
        ));
    }
    let net_pressure = flow_pressure_raw_bps
        .checked_sub(expected_war_risk_raw_bps)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "participant pressure subtraction overflow",
            )
        })?
        .clamp(
            MAX_PARTICIPANT_PRICE_MOVE_RAW_BPS
                .checked_neg()
                .unwrap_or(i64::MIN),
            MAX_PARTICIPANT_PRICE_MOVE_RAW_BPS,
        );
    move_price_by_raw_bps(reference, net_pressure)
}

fn move_price_by_raw_bps(reference: Price, raw_bps: i64) -> Result<Price, LiveRuntimeError> {
    let numerator = i128::from(reference.raw())
        .checked_mul(i128::from(raw_bps))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "raw basis-point price move overflow",
            )
        })?;
    let mut delta = numerator
        .checked_div(i128::from(sxb_types::RATE_BPS_RATIO_DENOMINATOR))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "raw basis-point price move division failed",
            )
        })?;
    if delta == 0 && raw_bps != 0 {
        delta = if raw_bps > 0 { 1 } else { -1 };
    }
    let moved = i128::from(reference.raw())
        .checked_add(delta)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "raw basis-point price move addition overflow",
            )
        })?
        .clamp(1, i128::from(sxb_types::MAX_PRICE_RAW));
    let raw = i64::try_from(moved).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "raw basis-point moved price exceeds signed long range",
        )
    })?;
    Price::from_raw(raw).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("moved price is invalid: {error}"),
        )
    })
}

fn effective_spread_bps(
    base_spread_bps: i64,
    stress_ppm: i64,
    expected_war_risk_raw_bps: i64,
) -> Result<i64, LiveRuntimeError> {
    let pressure_bps = stress_ppm.max(0).checked_div(10_000).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "stress spread conversion failed",
        )
    })?;
    let risk_premium_bps = expected_war_risk_raw_bps
        .max(0)
        .checked_div(RATE_BPS_RAW_PER_BPS)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "war-risk basis-point conversion failed",
            )
        })?
        .checked_div(2)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "war-risk premium division failed",
            )
        })?;
    let combined = base_spread_bps
        .max(0)
        .checked_add(pressure_bps)
        .and_then(|value| value.checked_add(risk_premium_bps))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "effective spread addition overflow",
            )
        })?;
    Ok(combined.min(MAX_EFFECTIVE_SPREAD_BPS))
}

fn multiply_ppm(value: i64, ppm: i64, label: &str) -> Result<i64, LiveRuntimeError> {
    let numerator = i128::from(value)
        .checked_mul(i128::from(ppm))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, format!("{label} overflow")))?;
    let result = numerator
        .checked_div(i128::from(PPM_DENOMINATOR))
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("{label} division failed"),
            )
        })?;
    i64::try_from(result).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("{label} exceeds i64"),
        )
    })
}

fn quantities(values: &[i64], label: &str) -> Result<Vec<Quantity>, LiveRuntimeError> {
    values
        .iter()
        .copied()
        .map(|value| quantity(value, label))
        .collect()
}

fn quantity(value: i64, label: &str) -> Result<Quantity, LiveRuntimeError> {
    Quantity::from_units(value).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("{label} is invalid: {error}"),
        )
    })
}

fn rate_bps(value: i64, label: &str) -> Result<RateBps, LiveRuntimeError> {
    RateBps::from_minor_units(value).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("{label} is invalid: {error}"),
        )
    })
}

fn frozen_status(current: InstrumentStatus) -> InstrumentStatus {
    match current {
        InstrumentStatus::DelistPending
        | InstrumentStatus::TerminationPending
        | InstrumentStatus::Settled => current,
        InstrumentStatus::Active
        | InstrumentStatus::Suspended
        | InstrumentStatus::LegacyPriceContract => InstrumentStatus::Suspended,
    }
}

fn length_prefixed_sha256(domain: &str, values: &[String]) -> String {
    let mut digest = Sha256::new();
    for value in std::iter::once(domain).chain(values.iter().map(String::as_str)) {
        let bytes = value.as_bytes();
        let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
        digest.update(length.to_be_bytes());
        digest.update(bytes);
    }
    let result = digest.finalize();
    let mut output = String::with_capacity(64);
    for byte in result {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

fn derive_tick_allocation_seed_v1(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    ticks_per_day: u32,
) -> Result<i64, LiveRuntimeError> {
    let digest = length_prefixed_sha256(
        "SXB_TICK_ALLOCATION_SEED_V1",
        &[
            instrument_id.to_owned(),
            generation_id.to_owned(),
            day_id.to_string(),
            ticks_per_day.to_string(),
        ],
    );
    let prefix = digest.get(..16).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "tick allocation seed digest is truncated",
        )
    })?;
    let unsigned = u64::from_str_radix(prefix, 16).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "tick allocation seed digest is not hexadecimal",
        )
    })?;
    Ok(i64::from_ne_bytes(unsigned.to_ne_bytes()))
}
