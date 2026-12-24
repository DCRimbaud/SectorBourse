//! 市场 lane 推进与闭市的无状态 ABI107。
//!
//! 职责：严格重建完整市场复合状态，调用 `sxb-market` 单源 lane 状态机并只返回派生标量。
//! 边界：不读取 live handle、游戏 API、存档或其他可写状态；失败不返回部分转换。
//! 失败语义：未知字段、哈希不一致、时钟分歧、日界未满足、版本溢出或价格失败均返回稳定诊断。

use serde::{Deserialize, Serialize};
use sxb_market::{
    advance_snapshot_to_next_tick_v1, close_day_v1, FillStagedCommitMarketStateV1, ImpactState,
    InstrumentAvailability, InstrumentStatus, LiquidityDayState, LiquiditySnapshot,
};
use sxb_types::{Price, Quantity, RateBps, RatePpm};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-MARKET-LANE-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-MARKET-LANE-CAPACITY";
const INPUT_DIAGNOSTIC: &str = "SXB-MARKET-LANE-INPUT";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-MARKET-LANE-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
struct Nullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for Nullable<T>
where
    T: Deserialize<'de>,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[derive(Deserialize, Serialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RequestJson {
    AdvanceTick { state: MarketStateRequest },
    CloseDay { state: MarketStateRequest },
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct MarketStateRequest {
    snapshot: SnapshotRequest,
    day_state: DayStateRequest,
    impact_state: ImpactStateRequest,
    instrument_status: String,
    availability: String,
    executable_price_raw: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    participant_context_payload: Option<String>,
}

impl MarketStateRequest {
    pub(super) fn into_domain(self) -> ApiResult<FillStagedCommitMarketStateV1> {
        let snapshot = self.snapshot.into_domain()?;
        let day_state = self.day_state.into_domain()?;
        let impact_state = self.impact_state.into_domain()?;
        let instrument_status = InstrumentStatus::from_persisted_name(&self.instrument_status)
            .ok_or(INPUT_DIAGNOSTIC)?;
        let availability = InstrumentAvailability::from_persisted_name(&self.availability)
            .ok_or(INPUT_DIAGNOSTIC)?;
        let executable_price =
            Price::from_raw(self.executable_price_raw).map_err(|_| INPUT_DIAGNOSTIC)?;
        let state = FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day_state,
            impact_state,
            instrument_status,
            availability,
            executable_price,
        )
        .map_err(|_| INPUT_DIAGNOSTIC)?;
        let participant_context = self
            .participant_context_payload
            .as_deref()
            .map(sxb_market::decode_participant_market_context_v1)
            .transpose()
            .map_err(|_| INPUT_DIAGNOSTIC)?;
        state
            .with_participant_context(participant_context)
            .map_err(|_| INPUT_DIAGNOSTIC)
    }

    #[cfg(test)]
    pub(super) fn from_domain(state: &FillStagedCommitMarketStateV1) -> Self {
        Self {
            snapshot: SnapshotRequest::from_domain(state.snapshot()),
            day_state: DayStateRequest::from_domain(state.day_state()),
            impact_state: ImpactStateRequest::from_domain(state.impact_state()),
            instrument_status: state.instrument_status().persisted_name().to_owned(),
            availability: state.availability().persisted_name().to_owned(),
            executable_price_raw: state.executable_price().raw(),
            participant_context_payload: state
                .participant_context()
                .map(|context| context.canonical_payload().to_owned()),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SnapshotRequest {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open_units: i64,
    tick_budget_units: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    permanent_impact: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
    snapshot_hash: String,
}

impl SnapshotRequest {
    fn into_domain(self) -> ApiResult<LiquiditySnapshot> {
        let snapshot = LiquiditySnapshot::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            self.tick,
            self.day_id,
            self.generation_id,
            price(self.clean_mark_raw)?,
            price(self.bid_raw)?,
            price(self.ask_raw)?,
            rate(self.spread_bps)?,
            rate(self.effective_spread_bps)?,
            quantity(self.lot_size_units)?,
            quantity(self.base_volume_at_open_units)?,
            quantity(self.tick_budget_units)?,
            quantity(self.daily_player_budget_units)?,
            quantity(self.daily_player_consumed_units)?,
            rate(self.permanent_impact)?,
            rate(self.temporary_impact_cap_bps)?,
            rate(self.permanent_impact_cap_bps)?,
            rate(self.inventory_pressure_bps)?,
            rate(self.inventory_pressure_cap_bps)?,
            self.impact_state_version,
            self.impact_state_hash,
            self.liquidity_policy_version,
            self.liquidity_policy_hash,
            self.market_base_snapshot_hash,
            self.participant_open_input_id,
            self.participant_open_input_hash,
            self.participant_liquidity_input_id,
            self.participant_liquidity_input_hash,
            self.state_version,
        )
        .map_err(|_| INPUT_DIAGNOSTIC)?;
        if snapshot.snapshot_hash() != self.snapshot_hash {
            return Err(INPUT_DIAGNOSTIC);
        }
        Ok(snapshot)
    }

    #[cfg(test)]
    fn from_domain(snapshot: &LiquiditySnapshot) -> Self {
        Self {
            schema_version: snapshot.schema_version(),
            canonical_encoding_version: snapshot.canonical_encoding_version(),
            instrument_id: snapshot.instrument_id().to_owned(),
            tick: snapshot.tick(),
            day_id: snapshot.day_id(),
            generation_id: snapshot.generation_id().to_owned(),
            clean_mark_raw: snapshot.clean_mark().raw(),
            bid_raw: snapshot.bid().raw(),
            ask_raw: snapshot.ask().raw(),
            spread_bps: snapshot.spread_bps().minor_units(),
            effective_spread_bps: snapshot.effective_spread_bps().minor_units(),
            lot_size_units: snapshot.lot_size_units().units(),
            base_volume_at_open_units: snapshot.base_volume_at_open().units(),
            tick_budget_units: snapshot.tick_budget().units(),
            daily_player_budget_units: snapshot.daily_player_budget().units(),
            daily_player_consumed_units: snapshot.daily_player_consumed().units(),
            permanent_impact: snapshot.permanent_impact().minor_units(),
            temporary_impact_cap_bps: snapshot.temporary_impact_cap_bps().minor_units(),
            permanent_impact_cap_bps: snapshot.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: snapshot.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: snapshot.inventory_pressure_cap_bps().minor_units(),
            impact_state_version: snapshot.impact_state_version(),
            impact_state_hash: snapshot.impact_state_hash().to_owned(),
            liquidity_policy_version: snapshot.liquidity_policy_version(),
            liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
            market_base_snapshot_hash: snapshot.market_base_snapshot_hash().to_owned(),
            participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
            participant_open_input_hash: snapshot.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: snapshot.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: snapshot
                .participant_liquidity_input_hash()
                .to_owned(),
            state_version: snapshot.state_version(),
            snapshot_hash: snapshot.snapshot_hash().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DayStateRequest {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    day_id: u64,
    generation_id: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    base_volume_at_open_units: i64,
    ticks_per_day: u32,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_cumulative_budget_units: Vec<i64>,
    tick_budget_units: Vec<i64>,
    tick_allocation_curve_hash: String,
    effective_player_participation_ppm: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    tick_consumed_units: Vec<i64>,
    tick_cursor: u64,
    last_committed_fill_seq: u64,
    state_version: u64,
    liquidity_day_state_hash: String,
}

impl DayStateRequest {
    fn into_domain(self) -> ApiResult<LiquidityDayState> {
        let cumulative = self
            .tick_cumulative_budget_units
            .into_iter()
            .map(quantity)
            .collect::<ApiResult<Vec<_>>>()?;
        let budgets = self
            .tick_budget_units
            .into_iter()
            .map(quantity)
            .collect::<ApiResult<Vec<_>>>()?;
        let consumed = self
            .tick_consumed_units
            .into_iter()
            .map(quantity)
            .collect::<ApiResult<Vec<_>>>()?;
        let ppm = RatePpm::from_unit_interval(self.effective_player_participation_ppm)
            .map_err(|_| INPUT_DIAGNOSTIC)?;
        let state = LiquidityDayState::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            self.day_id,
            self.generation_id,
            self.liquidity_policy_version,
            self.liquidity_policy_hash,
            self.participant_open_input_id,
            self.participant_open_input_hash,
            quantity(self.base_volume_at_open_units)?,
            self.ticks_per_day,
            self.tick_allocation_policy_version,
            self.tick_allocation_policy_hash,
            cumulative,
            budgets,
            self.tick_allocation_curve_hash,
            ppm,
            quantity(self.daily_player_budget_units)?,
            quantity(self.daily_player_consumed_units)?,
            consumed,
            self.tick_cursor,
            self.last_committed_fill_seq,
            self.state_version,
        )
        .map_err(|_| INPUT_DIAGNOSTIC)?;
        if state.liquidity_day_state_hash() != self.liquidity_day_state_hash {
            return Err(INPUT_DIAGNOSTIC);
        }
        Ok(state)
    }

    #[cfg(test)]
    fn from_domain(state: &LiquidityDayState) -> Self {
        Self {
            schema_version: state.schema_version(),
            canonical_encoding_version: state.canonical_encoding_version(),
            instrument_id: state.instrument_id().to_owned(),
            day_id: state.day_id(),
            generation_id: state.generation_id().to_owned(),
            liquidity_policy_version: state.liquidity_policy_version(),
            liquidity_policy_hash: state.liquidity_policy_hash().to_owned(),
            participant_open_input_id: state.participant_open_input_id().to_owned(),
            participant_open_input_hash: state.participant_open_input_hash().to_owned(),
            base_volume_at_open_units: state.base_volume_at_open().units(),
            ticks_per_day: state.ticks_per_day(),
            tick_allocation_policy_version: state.tick_allocation_policy_version(),
            tick_allocation_policy_hash: state.tick_allocation_policy_hash().to_owned(),
            tick_cumulative_budget_units: state
                .tick_cumulative_budget()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_budget_units: state
                .tick_budget()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_allocation_curve_hash: state.tick_allocation_curve_hash().to_owned(),
            effective_player_participation_ppm: state.effective_player_participation_ppm().ppm(),
            daily_player_budget_units: state.daily_player_budget().units(),
            daily_player_consumed_units: state.daily_player_consumed().units(),
            tick_consumed_units: state
                .tick_consumed()
                .iter()
                .map(|quantity| quantity.units())
                .collect(),
            tick_cursor: state.tick_cursor(),
            last_committed_fill_seq: state.last_committed_fill_seq(),
            state_version: state.state_version(),
            liquidity_day_state_hash: state.liquidity_day_state_hash().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ImpactStateRequest {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Nullable<String>,
    last_pressure_fill_id: Nullable<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
    impact_state_hash: String,
}

impl ImpactStateRequest {
    pub(super) fn into_domain(self) -> ApiResult<ImpactState> {
        let state = ImpactState::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            rate(self.permanent_impact)?,
            rate(self.permanent_impact_cap_bps)?,
            rate(self.inventory_pressure_bps)?,
            rate(self.inventory_pressure_cap_bps)?,
            self.last_pressure_input_hash.0,
            self.last_pressure_fill_id.0,
            self.last_decay_tick,
            self.last_fill_seq,
            self.math_algorithm_version,
            self.state_version,
        )
        .map_err(|_| INPUT_DIAGNOSTIC)?;
        if state.impact_state_hash() != self.impact_state_hash {
            return Err(INPUT_DIAGNOSTIC);
        }
        Ok(state)
    }

    /// 把已校验的冲击状态转换为共享 ABI 编码形状，供无状态结果复用。
    #[cfg(test)]
    pub(super) fn from_domain(state: &ImpactState) -> Self {
        Self {
            schema_version: state.schema_version(),
            canonical_encoding_version: state.canonical_encoding_version(),
            instrument_id: state.instrument_id().to_owned(),
            permanent_impact: state.permanent_impact().minor_units(),
            permanent_impact_cap_bps: state.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: state.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: state.inventory_pressure_cap_bps().minor_units(),
            last_pressure_input_hash: Nullable(state.last_pressure_input_hash().map(str::to_owned)),
            last_pressure_fill_id: Nullable(state.last_pressure_fill_id().map(str::to_owned)),
            last_decay_tick: state.last_decay_tick(),
            last_fill_seq: state.last_fill_seq(),
            math_algorithm_version: state.math_algorithm_version().to_owned(),
            state_version: state.state_version(),
            impact_state_hash: state.impact_state_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    snapshot_tick: Option<u64>,
    day_tick_cursor: Option<u64>,
    snapshot_state_version: Option<u64>,
    day_state_version: Option<u64>,
    tick_budget_units: Option<i64>,
    clean_mark_raw: Option<i64>,
    bid_raw: Option<i64>,
    ask_raw: Option<i64>,
    executable_price_raw: Option<i64>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self::empty("INVALID_INPUT", Some(diagnostic_code))
    }

    fn no_transition() -> Self {
        Self::empty("NO_TRANSITION", None)
    }

    fn empty(status: &'static str, diagnostic_code: Option<Diagnostic>) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status,
            snapshot_tick: None,
            day_tick_cursor: None,
            snapshot_state_version: None,
            day_state_version: None,
            tick_budget_units: None,
            clean_mark_raw: None,
            bid_raw: None,
            ask_raw: None,
            executable_price_raw: None,
            diagnostic_code,
        }
    }

    fn transitioned(state: &FillStagedCommitMarketStateV1) -> Self {
        let snapshot = state.snapshot();
        let day_state = state.day_state();
        Self {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            snapshot_tick: Some(snapshot.tick()),
            day_tick_cursor: Some(day_state.tick_cursor()),
            snapshot_state_version: Some(snapshot.state_version()),
            day_state_version: Some(day_state.state_version()),
            tick_budget_units: Some(snapshot.tick_budget().units()),
            clean_mark_raw: Some(snapshot.clean_mark().raw()),
            bid_raw: Some(snapshot.bid().raw()),
            ask_raw: Some(snapshot.ask().raw()),
            executable_price_raw: Some(state.executable_price().raw()),
            diagnostic_code: None,
        }
    }
}

fn evaluate_typed(request: RequestJson) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(Some(next)) => serialize(Response::transitioned(&next)),
        Ok(None) => serialize(Response::no_transition()),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: RequestJson = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(Some(next)) => serialize(Response::transitioned(&next)),
        Ok(None) => serialize(Response::no_transition()),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: RequestJson) -> ApiResult<Option<FillStagedCommitMarketStateV1>> {
    match request {
        RequestJson::AdvanceTick { state } => {
            let state = state.into_domain()?;
            advance_snapshot_to_next_tick_v1(&state).map_err(|error| error.diagnostic_code())
        }
        RequestJson::CloseDay { state } => {
            let state = state.into_domain()?;
            close_day_v1(&state).map_err(|error| error.diagnostic_code())
        }
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"snapshotTick\":null,\"dayTickCursor\":null,\"snapshotStateVersion\":null,\"dayStateVersion\":null,\"tickBudgetUnits\":null,\"cleanMarkRaw\":null,\"bidRaw\":null,\"askRaw\":null,\"executablePriceRaw\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

fn price(raw: i64) -> ApiResult<Price> {
    Price::from_raw(raw).map_err(|_| INPUT_DIAGNOSTIC)
}

fn rate(minor_units: i64) -> ApiResult<RateBps> {
    RateBps::from_minor_units(minor_units).map_err(|_| INPUT_DIAGNOSTIC)
}

fn quantity(units: i64) -> ApiResult<Quantity> {
    Quantity::from_units(units).map_err(|_| INPUT_DIAGNOSTIC)
}

// @sxb-wire-bindings-begin live_runtime_market_lane_transition.rs
#[path = "wire_generated/live_runtime_market_lane_transition.rs"]
mod _sxb_wire_generated_live_runtime_market_lane_transition;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_lane_transition::*;
// @sxb-wire-bindings-end live_runtime_market_lane_transition.rs

#[cfg(test)]
mod tests {
    use super::{
        evaluate_json, DayStateRequest, ImpactStateRequest, MarketStateRequest, Nullable,
        RequestJson, SnapshotRequest,
    };
    use serde_json::Value;
    use sxb_market::{
        FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
        LiquidityDayState, LiquiditySnapshot,
    };
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const HASH_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const HASH_C: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const HASH_D: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const HASH_F: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn state(tick: u64, tick_cursor: u64) -> FillStagedCommitMarketStateV1 {
        let impact = ImpactState::new(
            1,
            1,
            "equity:a".to_owned(),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            None,
            None,
            0,
            0,
            "fixedpoint-v1".to_owned(),
            1,
        )
        .expect("impact");
        let budgets = vec![Quantity::from_units(100).expect("quantity"); 4];
        let cumulative = vec![
            Quantity::from_units(100).expect("quantity"),
            Quantity::from_units(200).expect("quantity"),
            Quantity::from_units(300).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
        ];
        let day = LiquidityDayState::new(
            1,
            1,
            "equity:a".to_owned(),
            7,
            "0000000001".to_owned(),
            1,
            HASH_A.to_owned(),
            "participant-open".to_owned(),
            HASH_B.to_owned(),
            Quantity::from_units(400).expect("quantity"),
            4,
            1,
            HASH_C.to_owned(),
            cumulative,
            budgets,
            HASH_D.to_owned(),
            RatePpm::from_unit_interval(1_000_000).expect("ppm"),
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(0).expect("quantity"),
            vec![Quantity::from_units(0).expect("quantity"); 4],
            tick_cursor,
            0,
            1,
        )
        .expect("day");
        let tick_budget = day.tick_budget()[usize::try_from(tick).expect("index")];
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            "equity:a".to_owned(),
            tick,
            7,
            "0000000001".to_owned(),
            Price::from_raw(100_000).expect("price"),
            Price::from_raw(99_500).expect("price"),
            Price::from_raw(100_500).expect("price"),
            RateBps::from_minor_units(100 * 10_000).expect("rate"),
            RateBps::from_minor_units(100 * 10_000).expect("rate"),
            Quantity::from_units(1).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
            tick_budget,
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(0).expect("quantity"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            1,
            impact.impact_state_hash().to_owned(),
            1,
            HASH_A.to_owned(),
            HASH_F.to_owned(),
            "participant-open".to_owned(),
            HASH_B.to_owned(),
            "participant-liquidity".to_owned(),
            HASH_C.to_owned(),
            1,
        )
        .expect("snapshot");
        FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day,
            impact,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            Price::from_raw(100_500).expect("price"),
        )
        .expect("state")
    }

    fn request(state: &FillStagedCommitMarketStateV1, close: bool) -> String {
        let snapshot = state.snapshot();
        let day = state.day_state();
        let impact = state.impact_state();
        let body = MarketStateRequest {
            snapshot: SnapshotRequest {
                schema_version: snapshot.schema_version(),
                canonical_encoding_version: snapshot.canonical_encoding_version(),
                instrument_id: snapshot.instrument_id().to_owned(),
                tick: snapshot.tick(),
                day_id: snapshot.day_id(),
                generation_id: snapshot.generation_id().to_owned(),
                clean_mark_raw: snapshot.clean_mark().raw(),
                bid_raw: snapshot.bid().raw(),
                ask_raw: snapshot.ask().raw(),
                spread_bps: snapshot.spread_bps().minor_units(),
                effective_spread_bps: snapshot.effective_spread_bps().minor_units(),
                lot_size_units: snapshot.lot_size_units().units(),
                base_volume_at_open_units: snapshot.base_volume_at_open().units(),
                tick_budget_units: snapshot.tick_budget().units(),
                daily_player_budget_units: snapshot.daily_player_budget().units(),
                daily_player_consumed_units: snapshot.daily_player_consumed().units(),
                permanent_impact: snapshot.permanent_impact().minor_units(),
                temporary_impact_cap_bps: snapshot.temporary_impact_cap_bps().minor_units(),
                permanent_impact_cap_bps: snapshot.permanent_impact_cap_bps().minor_units(),
                inventory_pressure_bps: snapshot.inventory_pressure_bps().minor_units(),
                inventory_pressure_cap_bps: snapshot.inventory_pressure_cap_bps().minor_units(),
                impact_state_version: snapshot.impact_state_version(),
                impact_state_hash: snapshot.impact_state_hash().to_owned(),
                liquidity_policy_version: snapshot.liquidity_policy_version(),
                liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
                market_base_snapshot_hash: snapshot.market_base_snapshot_hash().to_owned(),
                participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
                participant_open_input_hash: snapshot.participant_open_input_hash().to_owned(),
                participant_liquidity_input_id: snapshot
                    .participant_liquidity_input_id()
                    .to_owned(),
                participant_liquidity_input_hash: snapshot
                    .participant_liquidity_input_hash()
                    .to_owned(),
                state_version: snapshot.state_version(),
                snapshot_hash: snapshot.snapshot_hash().to_owned(),
            },
            day_state: DayStateRequest {
                schema_version: day.schema_version(),
                canonical_encoding_version: day.canonical_encoding_version(),
                instrument_id: day.instrument_id().to_owned(),
                day_id: day.day_id(),
                generation_id: day.generation_id().to_owned(),
                liquidity_policy_version: day.liquidity_policy_version(),
                liquidity_policy_hash: day.liquidity_policy_hash().to_owned(),
                participant_open_input_id: day.participant_open_input_id().to_owned(),
                participant_open_input_hash: day.participant_open_input_hash().to_owned(),
                base_volume_at_open_units: day.base_volume_at_open().units(),
                ticks_per_day: day.ticks_per_day(),
                tick_allocation_policy_version: day.tick_allocation_policy_version(),
                tick_allocation_policy_hash: day.tick_allocation_policy_hash().to_owned(),
                tick_cumulative_budget_units: day
                    .tick_cumulative_budget()
                    .iter()
                    .map(|value| value.units())
                    .collect(),
                tick_budget_units: day
                    .tick_budget()
                    .iter()
                    .map(|value| value.units())
                    .collect(),
                tick_allocation_curve_hash: day.tick_allocation_curve_hash().to_owned(),
                effective_player_participation_ppm: day.effective_player_participation_ppm().ppm(),
                daily_player_budget_units: day.daily_player_budget().units(),
                daily_player_consumed_units: day.daily_player_consumed().units(),
                tick_consumed_units: day
                    .tick_consumed()
                    .iter()
                    .map(|value| value.units())
                    .collect(),
                tick_cursor: day.tick_cursor(),
                last_committed_fill_seq: day.last_committed_fill_seq(),
                state_version: day.state_version(),
                liquidity_day_state_hash: day.liquidity_day_state_hash().to_owned(),
            },
            impact_state: ImpactStateRequest {
                schema_version: impact.schema_version(),
                canonical_encoding_version: impact.canonical_encoding_version(),
                instrument_id: impact.instrument_id().to_owned(),
                permanent_impact: impact.permanent_impact().minor_units(),
                permanent_impact_cap_bps: impact.permanent_impact_cap_bps().minor_units(),
                inventory_pressure_bps: impact.inventory_pressure_bps().minor_units(),
                inventory_pressure_cap_bps: impact.inventory_pressure_cap_bps().minor_units(),
                last_pressure_input_hash: Nullable(
                    impact.last_pressure_input_hash().map(str::to_owned),
                ),
                last_pressure_fill_id: Nullable(impact.last_pressure_fill_id().map(str::to_owned)),
                last_decay_tick: impact.last_decay_tick(),
                last_fill_seq: impact.last_fill_seq(),
                math_algorithm_version: impact.math_algorithm_version().to_owned(),
                state_version: impact.state_version(),
                impact_state_hash: impact.impact_state_hash().to_owned(),
            },
            instrument_status: state.instrument_status().persisted_name().to_owned(),
            availability: state.availability().persisted_name().to_owned(),
            executable_price_raw: state.executable_price().raw(),
            participant_context_payload: state
                .participant_context()
                .map(|context| context.canonical_payload().to_owned()),
        };
        serde_json::to_string(&if close {
            RequestJson::CloseDay { state: body }
        } else {
            RequestJson::AdvanceTick { state: body }
        })
        .expect("request")
    }

    #[test]
    fn advances_tick_and_closes_day_through_frozen_lane_machine() {
        let initial = state(0, 0);
        let advanced = parse(&evaluate_json(&request(&initial, false)));
        assert_eq!(advanced["status"], "TRANSITIONED");
        assert_eq!(advanced["snapshotTick"], 1);
        assert_eq!(advanced["dayTickCursor"], 1);
        assert_eq!(advanced["snapshotStateVersion"], 2);
        assert_eq!(advanced["dayStateVersion"], 2);

        let close_ready = state(3, 3);
        let closed = parse(&evaluate_json(&request(&close_ready, true)));
        assert_eq!(closed["status"], "TRANSITIONED");
        assert_eq!(closed["snapshotTick"], 3);
        assert_eq!(closed["dayTickCursor"], 4);
        assert_eq!(closed["snapshotStateVersion"], 2);
        assert_eq!(closed["dayStateVersion"], 2);
    }

    #[test]
    fn returns_no_transition_at_overflow_or_already_closed_boundary() {
        let advanced_end = parse(&evaluate_json(&request(&state(3, 3), false)));
        assert_eq!(advanced_end["status"], "NO_TRANSITION");
        let closed_end = parse(&evaluate_json(&request(&state(3, 4), true)));
        assert_eq!(closed_end["status"], "NO_TRANSITION");
    }

    #[test]
    fn rejects_malformed_request_and_mismatched_hashes() {
        let malformed = parse(&evaluate_json("{\"operation\":\"ADVANCE_TICK\"}"));
        assert_eq!(malformed["diagnosticCode"], "SXB-MARKET-LANE-REQUEST");
        let initial = state(0, 0);
        let mut request: Value = serde_json::from_str(&request(&initial, false)).expect("request");
        request["state"]["snapshot"]["snapshotHash"] = Value::String(HASH_A.to_owned());
        let rejected = parse(&evaluate_json(&request.to_string()));
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-MARKET-LANE-INPUT");
    }
}
