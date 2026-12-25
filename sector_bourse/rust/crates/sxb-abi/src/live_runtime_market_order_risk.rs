//! 市场、订单与风险契约的无状态 ABI154 聚合投影。
//!
//! 职责：在 Rust 单源内校验规范字段、计算跨语言哈希与派生金额，并把结果映射为生成式
//! typed DTO；覆盖市场规范对象、订单预占策略、股票风险策略与预占汇总。
//! 边界：不读取 live handle、游戏对象、存档或宿主 UI 状态；Java 只编码请求、映射不可变 DTO。

#![allow(clippy::arithmetic_side_effects)]

use serde::{Deserialize, Serialize};
use sxb_market::{
    DataQuality, ImpactState, InstrumentAvailability, InstrumentKind, InstrumentSpec,
    InstrumentStatus, LiquidityDayState, LiquiditySnapshot, MarketBaseSnapshot,
    ParticipantLiquidityInput, ParticipantOpenInput, SettlementMode, VolatilityState,
};
use sxb_orders::{OrderReservationPolicyV1, ReservationKind, ReservationState, ReservationV1};
use sxb_risk::StockRiskPolicyV1 as RustStockRiskPolicyV1;
use sxb_types::{
    GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps, RatePpm,
    DEFAULT_LEVERAGE_HALF_UNITS, MIN_LEVERAGE_HALF_UNITS,
};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_SCHEMA: &str = "SXB-MARKET-ORDER-RISK-SCHEMA";
const DIAGNOSTIC_KIND: &str = "SXB-MARKET-ORDER-RISK-KIND";
const DIAGNOSTIC_INPUT: &str = "SXB-MARKET-ORDER-RISK-INPUT";

const KIND_PROJECT_INSTRUMENT_SPEC: &str = "PROJECT_INSTRUMENT_SPEC";
const KIND_PROJECT_MARKET_BASE_SNAPSHOT: &str = "PROJECT_MARKET_BASE_SNAPSHOT";
const KIND_PROJECT_PARTICIPANT_OPEN_INPUT: &str = "PROJECT_PARTICIPANT_OPEN_INPUT";
const KIND_PROJECT_PARTICIPANT_LIQUIDITY_INPUT: &str = "PROJECT_PARTICIPANT_LIQUIDITY_INPUT";
const KIND_PROJECT_IMPACT_STATE: &str = "PROJECT_IMPACT_STATE";
const KIND_PROJECT_LIQUIDITY_SNAPSHOT: &str = "PROJECT_LIQUIDITY_SNAPSHOT";
const KIND_PROJECT_LIQUIDITY_DAY_STATE: &str = "PROJECT_LIQUIDITY_DAY_STATE";
const KIND_PROJECT_ORDER_RESERVATION_POLICY: &str = "PROJECT_ORDER_RESERVATION_POLICY";
const KIND_PROJECT_STOCK_RISK_POLICY: &str = "PROJECT_STOCK_RISK_POLICY";
const KIND_STOCK_RISK_POLICY_DEFAULT: &str = "STOCK_RISK_POLICY_DEFAULT";
const KIND_PROJECT_RESERVATION: &str = "PROJECT_RESERVATION";
const KIND_PROJECT_RATE_BPS_FROM_BPS: &str = "PROJECT_RATE_BPS_FROM_BPS";

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct Request {
    pub(super) schema_version: u32,
    pub(super) kind: String,
    #[serde(default)]
    pub(super) instrument_spec: Option<InstrumentSpecProjection>,
    #[serde(default)]
    pub(super) market_base_snapshot: Option<MarketBaseSnapshotProjection>,
    #[serde(default)]
    pub(super) participant_open_input: Option<ParticipantOpenInputProjection>,
    #[serde(default)]
    pub(super) participant_liquidity_input: Option<ParticipantLiquidityInputProjection>,
    #[serde(default)]
    pub(super) impact_state: Option<ImpactStateProjection>,
    #[serde(default)]
    pub(super) liquidity_snapshot: Option<LiquiditySnapshotProjection>,
    #[serde(default)]
    pub(super) liquidity_day_state: Option<LiquidityDayStateProjection>,
    #[serde(default)]
    pub(super) order_reservation_policy: Option<OrderReservationPolicyProjection>,
    #[serde(default)]
    pub(super) stock_risk_policy: Option<StockRiskPolicyProjection>,
    #[serde(default)]
    pub(super) reservation: Option<ReservationProjection>,
    #[serde(default)]
    pub(super) bps: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct InstrumentSpecProjection {
    pub(super) schema_version: u32,
    pub(super) canonical_encoding_version: u32,
    pub(super) instrument_id: String,
    pub(super) kind: String,
    pub(super) code: String,
    pub(super) lot_size_units: i64,
    pub(super) tick_size: i64,
    pub(super) expiry_day: Option<i64>,
    pub(super) settlement_mode: String,
    pub(super) margin_policy_id: String,
    pub(super) liquidity_policy_id: String,
    pub(super) display_name_key: String,
    pub(super) status: String,
    pub(super) termination_policy_id: Option<String>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MarketBaseSnapshotProjection {
    pub(super) instrument_id: String,
    pub(super) instrument_spec_hash: String,
    pub(super) day_id: i64,
    pub(super) tick: i64,
    pub(super) generation_id: String,
    pub(super) clean_mark: i64,
    pub(super) volatility_state: String,
    pub(super) event_tags: Vec<String>,
    pub(super) instrument_availability: String,
    pub(super) previous_market_base_snapshot_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ParticipantOpenInputProjection {
    pub(super) schema_version: u32,
    pub(super) input_id: String,
    pub(super) instrument_id: String,
    pub(super) instrument_spec_hash: String,
    pub(super) day_id: i64,
    pub(super) generation_id: String,
    pub(super) seed: i64,
    pub(super) config_hash: String,
    pub(super) participant_policy_version: i64,
    pub(super) instrument_state_version: i64,
    pub(super) participant_state_hash: String,
    pub(super) previous_day_summary_hash: Option<String>,
    pub(super) market_open_base_snapshot_hash: String,
    pub(super) canonical_encoding_version: u32,
    pub(super) retail_activity_delta_ppm: i64,
    pub(super) institution_activity_delta_ppm: i64,
    pub(super) faction_activity_delta_ppm: i64,
    pub(super) retail_participation_ppm: i64,
    pub(super) institution_participation_ppm: i64,
    pub(super) faction_participation_ppm: i64,
    pub(super) external_flow_pressure_bps: i64,
    pub(super) attention_ppm: i64,
    pub(super) liquidity_stress_ppm: i64,
    pub(super) borrow_supply_hint_units: i64,
    pub(super) data_quality: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ParticipantLiquidityInputProjection {
    pub(super) schema_version: u32,
    pub(super) input_id: String,
    pub(super) open_input_id: String,
    pub(super) open_input_hash: String,
    pub(super) instrument_id: String,
    pub(super) day_id: i64,
    pub(super) tick: i64,
    pub(super) generation_id: String,
    pub(super) seed: i64,
    pub(super) config_hash: String,
    pub(super) participant_policy_version: i64,
    pub(super) instrument_state_version: i64,
    pub(super) participant_state_hash: String,
    pub(super) market_base_snapshot_hash: String,
    pub(super) previous_liquidity_snapshot_hash: String,
    pub(super) task_set_hash: String,
    pub(super) canonical_encoding_version: u32,
    pub(super) retail_flow_ppm: i64,
    pub(super) institution_flow_ppm: i64,
    pub(super) faction_flow_ppm: i64,
    pub(super) retail_participation_ppm: i64,
    pub(super) institution_participation_ppm: i64,
    pub(super) faction_participation_ppm: i64,
    pub(super) borrow_supply_hint_units: i64,
    pub(super) flow_pressure_bps: i64,
    pub(super) attention_ppm: i64,
    pub(super) liquidity_stress_ppm: i64,
    pub(super) data_quality: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ImpactStateProjection {
    pub(super) schema_version: u32,
    pub(super) canonical_encoding_version: u32,
    pub(super) instrument_id: String,
    pub(super) permanent_impact: i64,
    pub(super) permanent_impact_cap_bps: i64,
    pub(super) inventory_pressure_bps: i64,
    pub(super) inventory_pressure_cap_bps: i64,
    pub(super) last_pressure_input_hash: Option<String>,
    pub(super) last_pressure_fill_id: Option<String>,
    pub(super) last_decay_tick: i64,
    pub(super) last_fill_seq: i64,
    pub(super) math_algorithm_version: String,
    pub(super) state_version: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LiquiditySnapshotProjection {
    pub(super) schema_version: u32,
    pub(super) canonical_encoding_version: u32,
    pub(super) instrument_id: String,
    pub(super) tick: i64,
    pub(super) day_id: i64,
    pub(super) generation_id: String,
    pub(super) clean_mark: i64,
    pub(super) bid: i64,
    pub(super) ask: i64,
    pub(super) spread_bps: i64,
    pub(super) effective_spread_bps: i64,
    pub(super) lot_size_units: i64,
    pub(super) base_volume_at_open: i64,
    pub(super) tick_budget: i64,
    pub(super) daily_player_budget: i64,
    pub(super) daily_player_consumed: i64,
    pub(super) permanent_impact: i64,
    pub(super) temporary_impact_cap_bps: i64,
    pub(super) permanent_impact_cap_bps: i64,
    pub(super) inventory_pressure_bps: i64,
    pub(super) inventory_pressure_cap_bps: i64,
    pub(super) impact_state_version: i64,
    pub(super) impact_state_hash: String,
    pub(super) liquidity_policy_version: i64,
    pub(super) liquidity_policy_hash: String,
    pub(super) market_base_snapshot_hash: String,
    pub(super) participant_open_input_id: String,
    pub(super) participant_open_input_hash: String,
    pub(super) participant_liquidity_input_id: String,
    pub(super) participant_liquidity_input_hash: String,
    pub(super) state_version: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LiquidityDayStateProjection {
    pub(super) schema_version: u32,
    pub(super) canonical_encoding_version: u32,
    pub(super) instrument_id: String,
    pub(super) day_id: i64,
    pub(super) generation_id: String,
    pub(super) liquidity_policy_version: i64,
    pub(super) liquidity_policy_hash: String,
    pub(super) participant_open_input_id: String,
    pub(super) participant_open_input_hash: String,
    pub(super) base_volume_at_open: i64,
    pub(super) ticks_per_day: i32,
    pub(super) tick_allocation_policy_version: i64,
    pub(super) tick_allocation_policy_hash: String,
    pub(super) tick_cumulative_budget: Vec<i64>,
    pub(super) tick_budget: Vec<i64>,
    pub(super) tick_allocation_curve_hash: String,
    pub(super) effective_player_participation_ppm: i64,
    pub(super) daily_player_budget: i64,
    pub(super) daily_player_consumed: i64,
    pub(super) tick_consumed: Vec<i64>,
    pub(super) tick_cursor: i64,
    pub(super) last_committed_fill_seq: i64,
    pub(super) state_version: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct OrderReservationPolicyProjection {
    pub(super) policy_id: String,
    pub(super) price_buffer_bps: i64,
    pub(super) impact_buffer_bps: i64,
    pub(super) fee_rate_bps: i64,
    pub(super) minimum_fee: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct StockRiskPolicyProjection {
    pub(super) policy_id: String,
    pub(super) initial_margin_rate_ppm: i64,
    pub(super) maintenance_margin_rate_ppm: i64,
    pub(super) warning_margin_rate_ppm: i64,
    pub(super) liquidation_margin_rate_ppm: i64,
    pub(super) liquidation_target_margin_rate_ppm: i64,
    pub(super) maximum_mark_age_ticks: i64,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ReservationProjection {
    pub(super) reservation_id: String,
    pub(super) account_id: String,
    pub(super) generation_id: String,
    pub(super) order_id: String,
    pub(super) instrument_id: String,
    pub(super) kind: String,
    pub(super) reserved_quantity: i64,
    pub(super) reference_price: i64,
    pub(super) margin_amount: i64,
    pub(super) fee_buffer: i64,
    pub(super) impact_buffer: i64,
    pub(super) cash_buffer: i64,
    pub(super) margin_leverage_half_units: Option<i32>,
    pub(super) risk_policy_id: String,
    pub(super) risk_policy_hash: String,
    pub(super) reservation_version: i64,
    pub(super) created_moment: i64,
    pub(super) state: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct StockRiskPolicyResult {
    pub(super) policy_id: String,
    pub(super) initial_margin_rate_ppm: i64,
    pub(super) maintenance_margin_rate_ppm: i64,
    pub(super) warning_margin_rate_ppm: i64,
    pub(super) liquidation_margin_rate_ppm: i64,
    pub(super) liquidation_target_margin_rate_ppm: i64,
    pub(super) maximum_mark_age_ticks: i64,
    pub(super) policy_hash: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ReservationSummary {
    pub(super) margin_capacity_amount: i64,
    pub(super) total_cash_reservation: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Response {
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) projected_hash: String,
    pub(super) policy_result: Option<StockRiskPolicyResult>,
    pub(super) reservation_summary: Option<ReservationSummary>,
    pub(super) rate_bps_minor_units: Option<i64>,
}

impl Response {
    fn projected() -> Self {
        Self {
            status: "PROJECTED",
            diagnostic_code: None,
            projected_hash: String::new(),
            policy_result: None,
            reservation_summary: None,
            rate_bps_minor_units: None,
        }
    }

    fn invalid(code: &'static str) -> Self {
        Self {
            status: "INVALID_INPUT",
            diagnostic_code: Some(code),
            ..Self::default()
        }
    }
}

pub(crate) fn project_typed(request: Request) -> Response {
    if request.schema_version != SCHEMA_VERSION {
        return Response::invalid(DIAGNOSTIC_SCHEMA);
    }
    let result = match request.kind.as_str() {
        KIND_PROJECT_INSTRUMENT_SPEC => request
            .instrument_spec
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_instrument_spec),
        KIND_PROJECT_MARKET_BASE_SNAPSHOT => request
            .market_base_snapshot
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_market_base_snapshot),
        KIND_PROJECT_PARTICIPANT_OPEN_INPUT => request
            .participant_open_input
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_participant_open_input),
        KIND_PROJECT_PARTICIPANT_LIQUIDITY_INPUT => request
            .participant_liquidity_input
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_participant_liquidity_input),
        KIND_PROJECT_IMPACT_STATE => request
            .impact_state
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_impact_state),
        KIND_PROJECT_LIQUIDITY_SNAPSHOT => request
            .liquidity_snapshot
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_liquidity_snapshot),
        KIND_PROJECT_LIQUIDITY_DAY_STATE => request
            .liquidity_day_state
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_liquidity_day_state),
        KIND_PROJECT_ORDER_RESERVATION_POLICY => request
            .order_reservation_policy
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_order_reservation_policy),
        KIND_PROJECT_STOCK_RISK_POLICY => request
            .stock_risk_policy
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_stock_risk_policy),
        KIND_STOCK_RISK_POLICY_DEFAULT => project_stock_risk_policy_default(),
        KIND_PROJECT_RESERVATION => request
            .reservation
            .as_ref()
            .ok_or(DIAGNOSTIC_INPUT)
            .and_then(project_reservation),
        KIND_PROJECT_RATE_BPS_FROM_BPS => RateBps::from_bps(request.bps)
            .map(|rate| {
                let mut response = Response::projected();
                response.rate_bps_minor_units = Some(rate.minor_units());
                response
            })
            .map_err(|_| DIAGNOSTIC_INPUT),
        _ => return Response::invalid(DIAGNOSTIC_KIND),
    };
    result.unwrap_or_else(Response::invalid)
}

fn project_instrument_spec(request: &InstrumentSpecProjection) -> Result<Response, &'static str> {
    let spec = InstrumentSpec::new(
        request.schema_version,
        request.canonical_encoding_version,
        request.instrument_id.clone(),
        parse_instrument_kind(&request.kind).ok_or(DIAGNOSTIC_INPUT)?,
        request.code.clone(),
        Quantity::from_units(request.lot_size_units).map_err(|_| DIAGNOSTIC_INPUT)?,
        Price::from_raw(request.tick_size).map_err(|_| DIAGNOSTIC_INPUT)?,
        request
            .expiry_day
            .map(|value| to_u64(value, DIAGNOSTIC_INPUT))
            .transpose()?,
        parse_settlement_mode(&request.settlement_mode).ok_or(DIAGNOSTIC_INPUT)?,
        request.margin_policy_id.clone(),
        request.liquidity_policy_id.clone(),
        request.display_name_key.clone(),
        InstrumentStatus::from_persisted_name(&request.status).ok_or(DIAGNOSTIC_INPUT)?,
        request.termination_policy_id.clone(),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(spec.instrument_spec_hash()))
}

fn project_market_base_snapshot(
    request: &MarketBaseSnapshotProjection,
) -> Result<Response, &'static str> {
    let snapshot = MarketBaseSnapshot::new(
        request.instrument_id.clone(),
        request.instrument_spec_hash.clone(),
        to_u64(request.day_id, DIAGNOSTIC_INPUT)?,
        to_u64(request.tick, DIAGNOSTIC_INPUT)?,
        request.generation_id.clone(),
        Price::from_raw(request.clean_mark).map_err(|_| DIAGNOSTIC_INPUT)?,
        parse_volatility_state(&request.volatility_state).ok_or(DIAGNOSTIC_INPUT)?,
        request.event_tags.clone(),
        InstrumentAvailability::from_persisted_name(&request.instrument_availability)
            .ok_or(DIAGNOSTIC_INPUT)?,
        request.previous_market_base_snapshot_hash.clone(),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(snapshot.market_base_snapshot_hash()))
}

fn project_participant_open_input(
    request: &ParticipantOpenInputProjection,
) -> Result<Response, &'static str> {
    let input = ParticipantOpenInput::new(
        request.schema_version,
        request.input_id.clone(),
        request.instrument_id.clone(),
        request.instrument_spec_hash.clone(),
        to_u64(request.day_id, DIAGNOSTIC_INPUT)?,
        request.generation_id.clone(),
        request.seed,
        request.config_hash.clone(),
        to_u64(request.participant_policy_version, DIAGNOSTIC_INPUT)?,
        to_u64(request.instrument_state_version, DIAGNOSTIC_INPUT)?,
        request.participant_state_hash.clone(),
        request.previous_day_summary_hash.clone(),
        request.market_open_base_snapshot_hash.clone(),
        request.canonical_encoding_version,
        RatePpm::from_ppm(request.retail_activity_delta_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_ppm(request.institution_activity_delta_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_ppm(request.faction_activity_delta_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.retail_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.institution_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.faction_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.external_flow_pressure_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.attention_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.liquidity_stress_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.borrow_supply_hint_units).map_err(|_| DIAGNOSTIC_INPUT)?,
        DataQuality::from_persisted_name(&request.data_quality).ok_or(DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(input.input_hash()))
}

fn project_participant_liquidity_input(
    request: &ParticipantLiquidityInputProjection,
) -> Result<Response, &'static str> {
    let input = ParticipantLiquidityInput::new(
        request.schema_version,
        request.input_id.clone(),
        request.open_input_id.clone(),
        request.open_input_hash.clone(),
        request.instrument_id.clone(),
        to_u64(request.day_id, DIAGNOSTIC_INPUT)?,
        to_u64(request.tick, DIAGNOSTIC_INPUT)?,
        request.generation_id.clone(),
        request.seed,
        request.config_hash.clone(),
        to_u64(request.participant_policy_version, DIAGNOSTIC_INPUT)?,
        to_u64(request.instrument_state_version, DIAGNOSTIC_INPUT)?,
        request.participant_state_hash.clone(),
        request.market_base_snapshot_hash.clone(),
        request.previous_liquidity_snapshot_hash.clone(),
        request.task_set_hash.clone(),
        request.canonical_encoding_version,
        RatePpm::from_ppm(request.retail_flow_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_ppm(request.institution_flow_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_ppm(request.faction_flow_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.retail_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.institution_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.faction_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.borrow_supply_hint_units).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.flow_pressure_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.attention_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.liquidity_stress_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        DataQuality::from_persisted_name(&request.data_quality).ok_or(DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(input.input_hash()))
}

fn project_impact_state(request: &ImpactStateProjection) -> Result<Response, &'static str> {
    let state = ImpactState::new(
        request.schema_version,
        request.canonical_encoding_version,
        request.instrument_id.clone(),
        RateBps::from_minor_units(request.permanent_impact).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.permanent_impact_cap_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.inventory_pressure_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.inventory_pressure_cap_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        request.last_pressure_input_hash.clone(),
        request.last_pressure_fill_id.clone(),
        to_u64(request.last_decay_tick, DIAGNOSTIC_INPUT)?,
        to_u64(request.last_fill_seq, DIAGNOSTIC_INPUT)?,
        request.math_algorithm_version.clone(),
        to_u64(request.state_version, DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(state.impact_state_hash()))
}

fn project_liquidity_snapshot(
    request: &LiquiditySnapshotProjection,
) -> Result<Response, &'static str> {
    let snapshot = LiquiditySnapshot::new(
        request.schema_version,
        request.canonical_encoding_version,
        request.instrument_id.clone(),
        to_u64(request.tick, DIAGNOSTIC_INPUT)?,
        to_u64(request.day_id, DIAGNOSTIC_INPUT)?,
        request.generation_id.clone(),
        Price::from_raw(request.clean_mark).map_err(|_| DIAGNOSTIC_INPUT)?,
        Price::from_raw(request.bid).map_err(|_| DIAGNOSTIC_INPUT)?,
        Price::from_raw(request.ask).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.spread_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.effective_spread_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.lot_size_units).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.base_volume_at_open).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.tick_budget).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.daily_player_budget).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.daily_player_consumed).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.permanent_impact).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.temporary_impact_cap_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.permanent_impact_cap_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.inventory_pressure_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.inventory_pressure_cap_bps)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        to_u64(request.impact_state_version, DIAGNOSTIC_INPUT)?,
        request.impact_state_hash.clone(),
        to_u64(request.liquidity_policy_version, DIAGNOSTIC_INPUT)?,
        request.liquidity_policy_hash.clone(),
        request.market_base_snapshot_hash.clone(),
        request.participant_open_input_id.clone(),
        request.participant_open_input_hash.clone(),
        request.participant_liquidity_input_id.clone(),
        request.participant_liquidity_input_hash.clone(),
        to_u64(request.state_version, DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(snapshot.snapshot_hash()))
}

fn project_liquidity_day_state(
    request: &LiquidityDayStateProjection,
) -> Result<Response, &'static str> {
    let ticks_per_day = u32::try_from(request.ticks_per_day).map_err(|_| DIAGNOSTIC_INPUT)?;
    let state = LiquidityDayState::new(
        request.schema_version,
        request.canonical_encoding_version,
        request.instrument_id.clone(),
        to_u64(request.day_id, DIAGNOSTIC_INPUT)?,
        request.generation_id.clone(),
        to_u64(request.liquidity_policy_version, DIAGNOSTIC_INPUT)?,
        request.liquidity_policy_hash.clone(),
        request.participant_open_input_id.clone(),
        request.participant_open_input_hash.clone(),
        Quantity::from_units(request.base_volume_at_open).map_err(|_| DIAGNOSTIC_INPUT)?,
        ticks_per_day,
        to_u64(request.tick_allocation_policy_version, DIAGNOSTIC_INPUT)?,
        request.tick_allocation_policy_hash.clone(),
        quantities(&request.tick_cumulative_budget)?,
        quantities(&request.tick_budget)?,
        request.tick_allocation_curve_hash.clone(),
        RatePpm::from_unit_interval(request.effective_player_participation_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.daily_player_budget).map_err(|_| DIAGNOSTIC_INPUT)?,
        Quantity::from_units(request.daily_player_consumed).map_err(|_| DIAGNOSTIC_INPUT)?,
        quantities(&request.tick_consumed)?,
        to_u64(request.tick_cursor, DIAGNOSTIC_INPUT)?,
        to_u64(request.last_committed_fill_seq, DIAGNOSTIC_INPUT)?,
        to_u64(request.state_version, DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(state.liquidity_day_state_hash()))
}

fn project_order_reservation_policy(
    request: &OrderReservationPolicyProjection,
) -> Result<Response, &'static str> {
    let policy = OrderReservationPolicyV1::new(
        request.policy_id.clone(),
        RateBps::from_minor_units(request.price_buffer_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.impact_buffer_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        RateBps::from_minor_units(request.fee_rate_bps).map_err(|_| DIAGNOSTIC_INPUT)?,
        Money::from_minor_units(request.minimum_fee),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(hash_response(policy.policy_hash()))
}

fn project_stock_risk_policy(
    request: &StockRiskPolicyProjection,
) -> Result<Response, &'static str> {
    let policy = RustStockRiskPolicyV1::new(
        request.policy_id.clone(),
        RatePpm::from_unit_interval(request.initial_margin_rate_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.maintenance_margin_rate_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.warning_margin_rate_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.liquidation_margin_rate_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(request.liquidation_target_margin_rate_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        request.maximum_mark_age_ticks,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(policy_response(&policy))
}

fn project_stock_risk_policy_default() -> Result<Response, &'static str> {
    let policy = RustStockRiskPolicyV1::current_retail_default().map_err(|_| DIAGNOSTIC_INPUT)?;
    Ok(policy_response(&policy))
}

fn policy_response(policy: &RustStockRiskPolicyV1) -> Response {
    let mut response = Response::projected();
    response.projected_hash = policy.policy_hash().to_owned();
    response.policy_result = Some(StockRiskPolicyResult {
        policy_id: policy.policy_id().to_owned(),
        initial_margin_rate_ppm: policy.initial_margin_rate().ppm(),
        maintenance_margin_rate_ppm: policy.maintenance_margin_rate().ppm(),
        warning_margin_rate_ppm: policy.warning_margin_rate().ppm(),
        liquidation_margin_rate_ppm: policy.liquidation_margin_rate().ppm(),
        liquidation_target_margin_rate_ppm: policy.liquidation_target_margin_rate().ppm(),
        maximum_mark_age_ticks: policy.maximum_mark_age_ticks(),
        policy_hash: policy.policy_hash().to_owned(),
    });
    response
}

fn project_reservation(request: &ReservationProjection) -> Result<Response, &'static str> {
    let generation = GenerationId::parse(&request.generation_id).map_err(|_| DIAGNOSTIC_INPUT)?;
    let kind = parse_reservation_kind(&request.kind).ok_or(DIAGNOSTIC_INPUT)?;
    let state = parse_reservation_state(&request.state).ok_or(DIAGNOSTIC_INPUT)?;
    let leverage = match request.margin_leverage_half_units {
        Some(value) => {
            MarginLeverageV1::from_half_units(i64::from(value)).map_err(|_| DIAGNOSTIC_INPUT)?
        }
        None => default_leverage(kind),
    };
    let reservation = ReservationV1::new_with_leverage(
        request.reservation_id.clone(),
        request.account_id.clone(),
        generation,
        request.order_id.clone(),
        request.instrument_id.clone(),
        kind,
        Quantity::from_units(request.reserved_quantity).map_err(|_| DIAGNOSTIC_INPUT)?,
        Price::from_raw(request.reference_price).map_err(|_| DIAGNOSTIC_INPUT)?,
        Money::from_minor_units(request.margin_amount),
        Money::from_minor_units(request.fee_buffer),
        Money::from_minor_units(request.impact_buffer),
        Money::from_minor_units(request.cash_buffer),
        leverage,
        request.risk_policy_id.clone(),
        request.risk_policy_hash.clone(),
        to_u64(request.reservation_version, DIAGNOSTIC_INPUT)?,
        to_u64(request.created_moment, DIAGNOSTIC_INPUT)?,
        state,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    let total_cash_reservation = reservation
        .total_cash_reservation()
        .map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.reservation_summary = Some(ReservationSummary {
        margin_capacity_amount: reservation.margin_capacity_amount().minor_units(),
        total_cash_reservation: total_cash_reservation.minor_units(),
    });
    Ok(response)
}

fn hash_response(hash: &str) -> Response {
    let mut response = Response::projected();
    response.projected_hash = hash.to_owned();
    response
}

fn default_leverage(kind: ReservationKind) -> MarginLeverageV1 {
    if kind.is_margin_open() {
        MarginLeverageV1::from_half_units(DEFAULT_LEVERAGE_HALF_UNITS)
            .unwrap_or_else(|_| MarginLeverageV1::defaults())
    } else {
        MarginLeverageV1::from_half_units(MIN_LEVERAGE_HALF_UNITS)
            .unwrap_or_else(|_| MarginLeverageV1::cash())
    }
}

fn parse_instrument_kind(value: &str) -> Option<InstrumentKind> {
    match value {
        "STOCK" => Some(InstrumentKind::Stock),
        "INDEX" => Some(InstrumentKind::Index),
        _ => None,
    }
}

fn parse_settlement_mode(value: &str) -> Option<SettlementMode> {
    match value {
        "NONE" => Some(SettlementMode::None),
        "CASH_ONLY" => Some(SettlementMode::CashOnly),
        "MARKET_THEN_CASH" => Some(SettlementMode::MarketThenCash),
        _ => None,
    }
}

fn parse_volatility_state(value: &str) -> Option<VolatilityState> {
    match value {
        "LOW" => Some(VolatilityState::Low),
        "NORMAL" => Some(VolatilityState::Normal),
        "HIGH" => Some(VolatilityState::High),
        "EXTREME" => Some(VolatilityState::Extreme),
        _ => None,
    }
}

fn parse_reservation_kind(value: &str) -> Option<ReservationKind> {
    match value {
        "OPEN_CASH_BUY" => Some(ReservationKind::OpenCashBuy),
        "OPEN_MARGIN_LONG" => Some(ReservationKind::OpenMarginLong),
        "OPEN_SHORT" => Some(ReservationKind::OpenShort),
        "CLOSE_LONG" => Some(ReservationKind::CloseLong),
        "CLOSE_SHORT" => Some(ReservationKind::CloseShort),
        _ => None,
    }
}

fn parse_reservation_state(value: &str) -> Option<ReservationState> {
    match value {
        "HELD" => Some(ReservationState::Held),
        "CONSUMED" => Some(ReservationState::Consumed),
        "RELEASED" => Some(ReservationState::Released),
        "QUARANTINED" => Some(ReservationState::Quarantined),
        _ => None,
    }
}

fn quantities(values: &[i64]) -> Result<Vec<Quantity>, &'static str> {
    values
        .iter()
        .map(|value| Quantity::from_units(*value).map_err(|_| DIAGNOSTIC_INPUT))
        .collect()
}

fn to_u64(value: i64, error_code: &'static str) -> Result<u64, &'static str> {
    u64::try_from(value).map_err(|_| error_code)
}

// @sxb-wire-bindings-begin live_runtime_market_order_risk.rs
#[path = "wire_generated/live_runtime_market_order_risk.rs"]
mod _sxb_wire_generated_live_runtime_market_order_risk;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_order_risk::*;
// @sxb-wire-bindings-end live_runtime_market_order_risk.rs

#[cfg(test)]
mod tests {
    use super::{
        project_typed, ImpactStateProjection, InstrumentSpecProjection,
        LiquidityDayStateProjection, LiquiditySnapshotProjection, MarketBaseSnapshotProjection,
        OrderReservationPolicyProjection, ParticipantLiquidityInputProjection,
        ParticipantOpenInputProjection, Request, ReservationProjection, StockRiskPolicyProjection,
        KIND_PROJECT_IMPACT_STATE, KIND_PROJECT_INSTRUMENT_SPEC, KIND_PROJECT_LIQUIDITY_DAY_STATE,
        KIND_PROJECT_LIQUIDITY_SNAPSHOT, KIND_PROJECT_MARKET_BASE_SNAPSHOT,
        KIND_PROJECT_ORDER_RESERVATION_POLICY, KIND_PROJECT_PARTICIPANT_LIQUIDITY_INPUT,
        KIND_PROJECT_PARTICIPANT_OPEN_INPUT, KIND_PROJECT_RATE_BPS_FROM_BPS,
        KIND_PROJECT_RESERVATION, KIND_PROJECT_STOCK_RISK_POLICY, KIND_STOCK_RISK_POLICY_DEFAULT,
        SCHEMA_VERSION,
    };

    fn hash(byte: u8) -> String {
        format!("{byte:02x}").repeat(32)
    }

    fn genesis_hash() -> String {
        "0".repeat(64)
    }

    fn request(kind: &str) -> Request {
        Request {
            schema_version: SCHEMA_VERSION,
            kind: kind.to_owned(),
            ..Request::default()
        }
    }

    #[test]
    fn projects_rate_bps_and_default_stock_risk_policy() {
        let rate = project_typed(Request {
            bps: 20,
            ..request(KIND_PROJECT_RATE_BPS_FROM_BPS)
        });
        assert_eq!(rate.status, "PROJECTED");
        assert_eq!(rate.rate_bps_minor_units, Some(200_000));

        let policy = project_typed(request(KIND_STOCK_RISK_POLICY_DEFAULT));
        assert_eq!(policy.status, "PROJECTED");
        let result = policy.policy_result.unwrap_or_default();
        assert_eq!(result.policy_id, "stock-risk-retail-2x-v1");
        assert_eq!(result.initial_margin_rate_ppm, 500_000);
        assert_eq!(result.policy_hash, policy.projected_hash);
    }

    #[test]
    fn projects_market_contract_hashes_from_rust_core() {
        let mut spec = request(KIND_PROJECT_INSTRUMENT_SPEC);
        spec.instrument_spec = Some(InstrumentSpecProjection {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:test".to_owned(),
            kind: "STOCK".to_owned(),
            code: "TEST".to_owned(),
            lot_size_units: 1,
            tick_size: 10_000,
            expiry_day: None,
            settlement_mode: "NONE".to_owned(),
            margin_policy_id: "margin-policy".to_owned(),
            liquidity_policy_id: "liquidity-policy".to_owned(),
            display_name_key: "sxb.market.equity.test".to_owned(),
            status: "ACTIVE".to_owned(),
            termination_policy_id: None,
        });
        let spec_response = project_typed(spec);
        assert_eq!(spec_response.status, "PROJECTED");
        assert_eq!(spec_response.projected_hash.len(), 64);

        let mut base = request(KIND_PROJECT_MARKET_BASE_SNAPSHOT);
        base.market_base_snapshot = Some(MarketBaseSnapshotProjection {
            instrument_id: "equity:test".to_owned(),
            instrument_spec_hash: spec_response.projected_hash.clone(),
            day_id: 1,
            tick: 0,
            generation_id: "0000000001".to_owned(),
            clean_mark: 10_000,
            volatility_state: "LOW".to_owned(),
            event_tags: vec!["DIVIDEND".to_owned(), "SPLIT".to_owned()],
            instrument_availability: "TRADABLE".to_owned(),
            previous_market_base_snapshot_hash: genesis_hash(),
        });
        let base_response = project_typed(base);
        assert_eq!(base_response.status, "PROJECTED");
        assert_eq!(base_response.projected_hash.len(), 64);

        let mut open = request(KIND_PROJECT_PARTICIPANT_OPEN_INPUT);
        open.participant_open_input = Some(ParticipantOpenInputProjection {
            schema_version: 1,
            input_id: "open-input".to_owned(),
            instrument_id: "equity:test".to_owned(),
            instrument_spec_hash: spec_response.projected_hash,
            day_id: 1,
            generation_id: "0000000001".to_owned(),
            seed: 7,
            config_hash: hash(2),
            participant_policy_version: 1,
            instrument_state_version: 1,
            participant_state_hash: hash(3),
            previous_day_summary_hash: None,
            market_open_base_snapshot_hash: base_response.projected_hash.clone(),
            canonical_encoding_version: 1,
            retail_activity_delta_ppm: 0,
            institution_activity_delta_ppm: 0,
            faction_activity_delta_ppm: 0,
            retail_participation_ppm: 100_000,
            institution_participation_ppm: 200_000,
            faction_participation_ppm: 300_000,
            external_flow_pressure_bps: 0,
            attention_ppm: 400_000,
            liquidity_stress_ppm: 500_000,
            borrow_supply_hint_units: 10,
            data_quality: "VALID".to_owned(),
        });
        let open_response = project_typed(open.clone());
        assert_eq!(open_response.status, "PROJECTED");
        assert_eq!(open_response.projected_hash.len(), 64);

        let mut liquidity = request(KIND_PROJECT_PARTICIPANT_LIQUIDITY_INPUT);
        liquidity.participant_liquidity_input = Some(ParticipantLiquidityInputProjection {
            schema_version: 1,
            input_id: "liquidity-input".to_owned(),
            open_input_id: "open-input".to_owned(),
            open_input_hash: open_response.projected_hash.clone(),
            instrument_id: "equity:test".to_owned(),
            day_id: 1,
            tick: 0,
            generation_id: "0000000001".to_owned(),
            seed: 7,
            config_hash: hash(2),
            participant_policy_version: 1,
            instrument_state_version: 1,
            participant_state_hash: hash(3),
            market_base_snapshot_hash: base_response.projected_hash.clone(),
            previous_liquidity_snapshot_hash: genesis_hash(),
            task_set_hash: hash(4),
            canonical_encoding_version: 1,
            retail_flow_ppm: 100_000,
            institution_flow_ppm: 200_000,
            faction_flow_ppm: 0,
            retail_participation_ppm: 100_000,
            institution_participation_ppm: 200_000,
            faction_participation_ppm: 300_000,
            borrow_supply_hint_units: 10,
            flow_pressure_bps: 0,
            attention_ppm: 400_000,
            liquidity_stress_ppm: 500_000,
            data_quality: "VALID".to_owned(),
        });
        let liquidity_response = project_typed(liquidity);
        assert_eq!(liquidity_response.status, "PROJECTED");
        assert_eq!(liquidity_response.projected_hash.len(), 64);
        assert_ne!(
            open_response.projected_hash,
            liquidity_response.projected_hash
        );
    }

    #[test]
    fn projects_market_snapshot_day_state_and_order_policy() {
        let mut impact = request(KIND_PROJECT_IMPACT_STATE);
        impact.impact_state = Some(ImpactStateProjection {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:test".to_owned(),
            permanent_impact: 100,
            permanent_impact_cap_bps: 200_000,
            inventory_pressure_bps: -100,
            inventory_pressure_cap_bps: 200_000,
            last_pressure_input_hash: None,
            last_pressure_fill_id: None,
            last_decay_tick: 0,
            last_fill_seq: 0,
            math_algorithm_version: "fixedpoint-v1.strictmath-exp-q30-v1.strictmath-sqrt-q30-v1"
                .to_owned(),
            state_version: 1,
        });
        let impact_response = project_typed(impact);
        assert_eq!(impact_response.status, "PROJECTED");

        let mut snapshot = request(KIND_PROJECT_LIQUIDITY_SNAPSHOT);
        snapshot.liquidity_snapshot = Some(LiquiditySnapshotProjection {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:test".to_owned(),
            tick: 0,
            day_id: 1,
            generation_id: "0000000001".to_owned(),
            clean_mark: 10_000,
            bid: 9_900,
            ask: 10_100,
            spread_bps: 200_000,
            effective_spread_bps: 200_000,
            lot_size_units: 1,
            base_volume_at_open: 100,
            tick_budget: 100,
            daily_player_budget: 100,
            daily_player_consumed: 0,
            permanent_impact: 0,
            temporary_impact_cap_bps: 1_000_000,
            permanent_impact_cap_bps: 1_000_000,
            inventory_pressure_bps: 0,
            inventory_pressure_cap_bps: 1_000_000,
            impact_state_version: 1,
            impact_state_hash: impact_response.projected_hash.clone(),
            liquidity_policy_version: 1,
            liquidity_policy_hash: hash(5),
            market_base_snapshot_hash: hash(6),
            participant_open_input_id: "open-input".to_owned(),
            participant_open_input_hash: hash(7),
            participant_liquidity_input_id: "liquidity-input".to_owned(),
            participant_liquidity_input_hash: hash(8),
            state_version: 1,
        });
        let snapshot_response = project_typed(snapshot);
        assert_eq!(snapshot_response.status, "PROJECTED");

        let mut day = request(KIND_PROJECT_LIQUIDITY_DAY_STATE);
        day.liquidity_day_state = Some(LiquidityDayStateProjection {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:test".to_owned(),
            day_id: 1,
            generation_id: "0000000001".to_owned(),
            liquidity_policy_version: 1,
            liquidity_policy_hash: hash(5),
            participant_open_input_id: "open-input".to_owned(),
            participant_open_input_hash: hash(7),
            base_volume_at_open: 100,
            ticks_per_day: 1,
            tick_allocation_policy_version: 1,
            tick_allocation_policy_hash: hash(9),
            tick_cumulative_budget: vec![100],
            tick_budget: vec![100],
            tick_allocation_curve_hash: hash(10),
            effective_player_participation_ppm: 100_000,
            daily_player_budget: 100,
            daily_player_consumed: 0,
            tick_consumed: vec![0],
            tick_cursor: 0,
            last_committed_fill_seq: 0,
            state_version: 1,
        });
        assert_eq!(project_typed(day).status, "PROJECTED");

        let mut order_policy = request(KIND_PROJECT_ORDER_RESERVATION_POLICY);
        order_policy.order_reservation_policy = Some(OrderReservationPolicyProjection {
            policy_id: "cash-reservation-v1".to_owned(),
            price_buffer_bps: 0,
            impact_buffer_bps: 0,
            fee_rate_bps: 0,
            minimum_fee: 0,
        });
        assert_eq!(project_typed(order_policy).status, "PROJECTED");
    }

    #[test]
    fn projects_stock_risk_policy_reservation_and_rejects_invalid_input() {
        let mut policy = request(KIND_PROJECT_STOCK_RISK_POLICY);
        policy.stock_risk_policy = Some(StockRiskPolicyProjection {
            policy_id: "stock-risk-retail-2x-v1".to_owned(),
            initial_margin_rate_ppm: 500_000,
            maintenance_margin_rate_ppm: 300_000,
            warning_margin_rate_ppm: 350_000,
            liquidation_margin_rate_ppm: 230_000,
            liquidation_target_margin_rate_ppm: 400_000,
            maximum_mark_age_ticks: 2,
        });
        let explicit = project_typed(policy);
        let default = project_typed(request(KIND_STOCK_RISK_POLICY_DEFAULT));
        assert_eq!(explicit.projected_hash, default.projected_hash);

        let mut reservation = request(KIND_PROJECT_RESERVATION);
        reservation.reservation = Some(ReservationProjection {
            reservation_id: "reservation".to_owned(),
            account_id: "account".to_owned(),
            generation_id: "0000000001".to_owned(),
            order_id: "order".to_owned(),
            instrument_id: "equity:test".to_owned(),
            kind: "OPEN_CASH_BUY".to_owned(),
            reserved_quantity: 1,
            reference_price: 10_000,
            margin_amount: 1_000,
            fee_buffer: 10,
            impact_buffer: 20,
            cash_buffer: 5,
            margin_leverage_half_units: None,
            risk_policy_id: "risk-policy".to_owned(),
            risk_policy_hash: hash(11),
            reservation_version: 1,
            created_moment: 0,
            state: "HELD".to_owned(),
        });
        let summary = project_typed(reservation)
            .reservation_summary
            .unwrap_or_default();
        assert_eq!(summary.margin_capacity_amount, 0);
        assert_eq!(summary.total_cash_reservation, 1_035);

        let invalid = project_typed(request("UNKNOWN"));
        assert_eq!(invalid.status, "INVALID_INPUT");
        assert_eq!(invalid.diagnostic_code, Some("SXB-MARKET-ORDER-RISK-KIND"));
    }
}
