//! 市场会话、冲击策略与推进回执的严格持久化编解码。

use crate::{
    ApplicationError, ApplicationErrorCode, LiveMarketAdvanceReceiptV1,
    LiveMarketIntradayHistoryV1, LiveMarketPriceHistoryV1, LiveMarketPricePathStateV1,
    LiveMarketStateV1,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_market::{
    decode_participant_market_context_v1_binary, encode_participant_market_context_v1_binary,
    FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1, ImpactState,
    InstrumentAvailability, InstrumentStatus, LiquidityDayState, LiquiditySnapshot,
    MarketLaneSetV1, MarketSessionClockV1, MARKET_CANONICAL_ENCODING_VERSION,
    MARKET_SCHEMA_VERSION,
};
use sxb_types::{Price, Quantity, RateBps, RatePpm};

const CLOCK_CODEC_VERSION: u32 = 1;
const POLICY_CODEC_VERSION: u32 = 1;
const MARKET_STATE_CODEC_VERSION: u32 = 3;
const LEGACY_MARKET_STATE_CODEC_VERSION_V1: u32 = 1;
const LEGACY_MARKET_STATE_CODEC_VERSION_V2: u32 = 2;
const MARKET_STATE_BINARY_CODEC_VERSION: u32 = 5;
const LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V4: u32 = 4;
const LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V3: u32 = 3;

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClockDocument {
    codec_version: u32,
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    day_id: u64,
    local_tick: u32,
    ticks_per_day: u32,
    phase: String,
    lanes: Vec<LaneDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LaneDocument {
    instrument_status: String,
    availability: String,
    executable_price_raw: i64,
    snapshot: SnapshotDocument,
    day_state: DayStateDocument,
    impact_state: ImpactStateDocument,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    participant_context_payload: Option<String>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SnapshotDocument {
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

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DayStateDocument {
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

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ImpactStateDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
    impact_state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyDocument {
    codec_version: u32,
    schema_version: u32,
    canonical_encoding_version: u32,
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
    policy_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketStateDocument {
    codec_version: u32,
    clock_json: String,
    impact_policy_json: String,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_json: String,
    #[serde(default)]
    price_history_json: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    price_path_json: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    intraday_history_json: Option<String>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ClockBinaryDocument {
    codec_version: u32,
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    day_id: u64,
    local_tick: u32,
    ticks_per_day: u32,
    closed: bool,
    lanes: Vec<LaneBinaryDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LaneBinaryDocument {
    instrument_status: String,
    availability: String,
    executable_price_raw: i64,
    snapshot: SnapshotDocument,
    day_state: DayStateDocument,
    impact_state: ImpactStateDocument,
    participant_context_binary: Option<Vec<u8>>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MarketStateBinaryDocument {
    codec_version: u32,
    clock_binary: Vec<u8>,
    impact_policy_binary: Vec<u8>,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_binary: Vec<u8>,
    price_history_binary: Vec<u8>,
    intraday_history_binary: Vec<u8>,
    price_path_json: Option<String>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LegacyMarketStateBinaryDocumentV4 {
    codec_version: u32,
    clock_binary: Vec<u8>,
    impact_policy_binary: Vec<u8>,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_binary: Vec<u8>,
    price_history_binary: Vec<u8>,
    price_path_json: Option<String>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LegacyMarketStateBinaryDocumentV3 {
    codec_version: u32,
    clock_binary: Vec<u8>,
    impact_policy_binary: Vec<u8>,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_binary: Vec<u8>,
    price_history_binary: Vec<u8>,
    state_hash: String,
}

// 旧 v1 持久化文本没有 priceHistoryJson；独立字段集用于拒绝空白、重排和额外空字段。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LegacyMarketStateDocumentV1 {
    codec_version: u32,
    clock_json: String,
    impact_policy_json: String,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_json: String,
    state_hash: String,
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}

fn quantities(values: &[Quantity]) -> Vec<i64> {
    values.iter().map(|value| value.units()).collect()
}

fn parse_quantities(values: Vec<i64>) -> Result<Vec<Quantity>, ApplicationError> {
    values
        .into_iter()
        .map(|value| Quantity::from_units(value).map_err(|error| failure(error.to_string())))
        .collect()
}

impl From<&LiquiditySnapshot> for SnapshotDocument {
    fn from(value: &LiquiditySnapshot) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            tick: value.tick(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            clean_mark_raw: value.clean_mark().raw(),
            bid_raw: value.bid().raw(),
            ask_raw: value.ask().raw(),
            spread_bps: value.spread_bps().minor_units(),
            effective_spread_bps: value.effective_spread_bps().minor_units(),
            lot_size_units: value.lot_size_units().units(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            tick_budget_units: value.tick_budget().units(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            permanent_impact: value.permanent_impact().minor_units(),
            temporary_impact_cap_bps: value.temporary_impact_cap_bps().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            impact_state_version: value.impact_state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: value.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            state_version: value.state_version(),
            snapshot_hash: value.snapshot_hash().to_owned(),
        }
    }
}

impl SnapshotDocument {
    fn into_domain(self) -> Result<LiquiditySnapshot, ApplicationError> {
        let snapshot_hash = self.snapshot_hash;
        let value = LiquiditySnapshot::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            self.tick,
            self.day_id,
            self.generation_id,
            Price::from_raw(self.clean_mark_raw).map_err(|e| failure(e.to_string()))?,
            Price::from_raw(self.bid_raw).map_err(|e| failure(e.to_string()))?,
            Price::from_raw(self.ask_raw).map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.spread_bps).map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.effective_spread_bps)
                .map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.lot_size_units).map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.base_volume_at_open_units)
                .map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.tick_budget_units).map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.daily_player_budget_units)
                .map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.daily_player_consumed_units)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.permanent_impact).map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.temporary_impact_cap_bps)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.permanent_impact_cap_bps)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_bps)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_cap_bps)
                .map_err(|e| failure(e.to_string()))?,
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
        .map_err(|e| failure(e.to_string()))?;
        if value.snapshot_hash() != snapshot_hash {
            return Err(failure("liquidity snapshot hash does not re-derive"));
        }
        Ok(value)
    }
}

impl From<&LiquidityDayState> for DayStateDocument {
    fn from(value: &LiquidityDayState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            ticks_per_day: value.ticks_per_day(),
            tick_allocation_policy_version: value.tick_allocation_policy_version(),
            tick_allocation_policy_hash: value.tick_allocation_policy_hash().to_owned(),
            tick_cumulative_budget_units: quantities(value.tick_cumulative_budget()),
            tick_budget_units: quantities(value.tick_budget()),
            tick_allocation_curve_hash: value.tick_allocation_curve_hash().to_owned(),
            effective_player_participation_ppm: value.effective_player_participation_ppm().ppm(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            tick_consumed_units: quantities(value.tick_consumed()),
            tick_cursor: value.tick_cursor(),
            last_committed_fill_seq: value.last_committed_fill_seq(),
            state_version: value.state_version(),
            liquidity_day_state_hash: value.liquidity_day_state_hash().to_owned(),
        }
    }
}

impl DayStateDocument {
    fn into_domain(self) -> Result<LiquidityDayState, ApplicationError> {
        let state_hash = self.liquidity_day_state_hash;
        let value = LiquidityDayState::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            self.day_id,
            self.generation_id,
            self.liquidity_policy_version,
            self.liquidity_policy_hash,
            self.participant_open_input_id,
            self.participant_open_input_hash,
            Quantity::from_units(self.base_volume_at_open_units)
                .map_err(|e| failure(e.to_string()))?,
            self.ticks_per_day,
            self.tick_allocation_policy_version,
            self.tick_allocation_policy_hash,
            parse_quantities(self.tick_cumulative_budget_units)?,
            parse_quantities(self.tick_budget_units)?,
            self.tick_allocation_curve_hash,
            RatePpm::from_unit_interval(self.effective_player_participation_ppm)
                .map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.daily_player_budget_units)
                .map_err(|e| failure(e.to_string()))?,
            Quantity::from_units(self.daily_player_consumed_units)
                .map_err(|e| failure(e.to_string()))?,
            parse_quantities(self.tick_consumed_units)?,
            self.tick_cursor,
            self.last_committed_fill_seq,
            self.state_version,
        )
        .map_err(|e| failure(e.to_string()))?;
        if value.liquidity_day_state_hash() != state_hash {
            return Err(failure("liquidity day state hash does not re-derive"));
        }
        Ok(value)
    }
}

impl From<&ImpactState> for ImpactStateDocument {
    fn from(value: &ImpactState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            permanent_impact: value.permanent_impact().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            last_pressure_input_hash: value.last_pressure_input_hash().map(str::to_owned),
            last_pressure_fill_id: value.last_pressure_fill_id().map(str::to_owned),
            last_decay_tick: value.last_decay_tick(),
            last_fill_seq: value.last_fill_seq(),
            math_algorithm_version: value.math_algorithm_version().to_owned(),
            state_version: value.state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
        }
    }
}

impl ImpactStateDocument {
    fn into_domain(self) -> Result<ImpactState, ApplicationError> {
        let state_hash = self.impact_state_hash;
        let value = ImpactState::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id,
            RateBps::from_minor_units(self.permanent_impact).map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.permanent_impact_cap_bps)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_bps)
                .map_err(|e| failure(e.to_string()))?,
            RateBps::from_minor_units(self.inventory_pressure_cap_bps)
                .map_err(|e| failure(e.to_string()))?,
            self.last_pressure_input_hash,
            self.last_pressure_fill_id,
            self.last_decay_tick,
            self.last_fill_seq,
            self.math_algorithm_version,
            self.state_version,
        )
        .map_err(|e| failure(e.to_string()))?;
        if value.impact_state_hash() != state_hash {
            return Err(failure("impact state hash does not re-derive"));
        }
        Ok(value)
    }
}

/// 编码完整市场会话时钟。
pub fn encode_market_session_clock(
    clock: &MarketSessionClockV1,
) -> Result<String, ApplicationError> {
    if clock.recompute_hash().map_err(|e| failure(e.to_string()))? != clock.state_hash() {
        return Err(failure(
            "market session clock state hash does not re-derive",
        ));
    }
    let mut lanes = Vec::new();
    for (instrument_id, state) in clock.lanes().markets() {
        sxb_market::validate_market_lane_state_v1(state).map_err(|e| failure(e.to_string()))?;
        if instrument_id != state.snapshot().instrument_id() {
            return Err(failure(
                "market lane key differs from snapshot instrumentId",
            ));
        }
        lanes.push(LaneDocument {
            instrument_status: state.instrument_status().persisted_name().to_owned(),
            availability: state.availability().persisted_name().to_owned(),
            executable_price_raw: state.executable_price().raw(),
            snapshot: state.snapshot().into(),
            day_state: state.day_state().into(),
            impact_state: state.impact_state().into(),
            participant_context_payload: state
                .participant_context()
                .map(|context| context.canonical_payload().to_owned()),
        });
    }
    serde_json::to_string(&ClockDocument {
        codec_version: CLOCK_CODEC_VERSION,
        schema_version: MARKET_SCHEMA_VERSION,
        canonical_encoding_version: MARKET_CANONICAL_ENCODING_VERSION,
        generation_id: clock.generation_id().to_string(),
        day_id: clock.day_id(),
        local_tick: clock.local_tick(),
        ticks_per_day: clock.ticks_per_day(),
        phase: if clock.is_closed() { "CLOSED" } else { "OPEN" }.to_owned(),
        lanes,
        state_hash: clock.state_hash().to_owned(),
    })
    .map_err(|e| failure(e.to_string()))
}

/// 解码并复核完整市场会话时钟。
pub fn decode_market_session_clock(source: &str) -> Result<MarketSessionClockV1, ApplicationError> {
    let document: ClockDocument =
        serde_json::from_str(source).map_err(|e| failure(e.to_string()))?;
    if document.codec_version != CLOCK_CODEC_VERSION
        || document.schema_version != MARKET_SCHEMA_VERSION
        || document.canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            "market session clock codec or domain version mismatch",
        ));
    }
    let mut lanes = BTreeMap::new();
    for lane in document.lanes {
        let snapshot = lane.snapshot.into_domain()?;
        let instrument_id = snapshot.instrument_id().to_owned();
        if lanes.contains_key(&instrument_id) {
            return Err(failure(
                "market session clock lanes contain duplicate instrumentId",
            ));
        }
        let status = InstrumentStatus::from_persisted_name(&lane.instrument_status)
            .ok_or_else(|| failure("unknown persisted instrument status"))?;
        let availability = InstrumentAvailability::from_persisted_name(&lane.availability)
            .ok_or_else(|| failure("unknown persisted instrument availability"))?;
        let executable =
            Price::from_raw(lane.executable_price_raw).map_err(|e| failure(e.to_string()))?;
        let state = FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            lane.day_state.into_domain()?,
            lane.impact_state.into_domain()?,
            status,
            availability,
            executable,
        )
        .map_err(|e| failure(e.to_string()))?;
        let state = match lane.participant_context_payload {
            Some(payload) => {
                let context = sxb_market::decode_participant_market_context_v1(&payload).map_err(
                    |error| failure(format!("participant context payload invalid: {error}")),
                )?;
                state
                    .with_participant_context(Some(context))
                    .map_err(|e| failure(e.to_string()))?
            }
            None => state,
        };
        sxb_market::validate_market_lane_state_v1(&state).map_err(|e| failure(e.to_string()))?;
        lanes.insert(instrument_id, state);
    }
    let lane_set = MarketLaneSetV1::new(lanes).map_err(|e| failure(e.to_string()))?;
    if document.phase != "OPEN" && document.phase != "CLOSED" {
        return Err(failure("unknown persisted market clock phase"));
    }
    let clock = MarketSessionClockV1::from_lanes_with_closed(lane_set, document.phase == "CLOSED")
        .map_err(|e| failure(e.to_string()))?;
    if clock.generation_id().to_string() != document.generation_id
        || clock.day_id() != document.day_id
        || clock.local_tick() != document.local_tick
        || clock.ticks_per_day() != document.ticks_per_day
        || (document.phase == "CLOSED") != clock.is_closed()
        || (document.phase != "OPEN" && document.phase != "CLOSED")
        || clock.state_hash() != document.state_hash
    {
        return Err(failure(
            "market session clock projection or state hash mismatch",
        ));
    }
    if encode_market_session_clock(&clock)? != source {
        return Err(failure("market session clock JSON is not canonical"));
    }
    Ok(clock)
}

/// 将完整市场会话时钟编码为版本化强类型二进制快照。
pub fn encode_market_session_clock_binary(
    clock: &MarketSessionClockV1,
) -> Result<Vec<u8>, ApplicationError> {
    let document = clock_binary_document(clock)?;
    encode_binary_snapshot(
        BinarySnapshotKind::MarketSessionClock,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))
}

/// 解码并复核版本化强类型二进制市场会话时钟。
pub fn decode_market_session_clock_binary(
    source: &[u8],
) -> Result<MarketSessionClockV1, ApplicationError> {
    let document: ClockBinaryDocument = decode_binary_snapshot(
        BinarySnapshotKind::MarketSessionClock,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))?;
    decode_clock_binary_document(document, source)
}

fn clock_binary_document(
    clock: &MarketSessionClockV1,
) -> Result<ClockBinaryDocument, ApplicationError> {
    if clock.recompute_hash().map_err(|e| failure(e.to_string()))? != clock.state_hash() {
        return Err(failure(
            "market session clock state hash does not re-derive",
        ));
    }
    let mut lanes = Vec::new();
    for (instrument_id, state) in clock.lanes().markets() {
        sxb_market::validate_market_lane_state_v1(state).map_err(|e| failure(e.to_string()))?;
        if instrument_id != state.snapshot().instrument_id() {
            return Err(failure(
                "market lane key differs from snapshot instrumentId",
            ));
        }
        lanes.push(LaneBinaryDocument {
            instrument_status: state.instrument_status().persisted_name().to_owned(),
            availability: state.availability().persisted_name().to_owned(),
            executable_price_raw: state.executable_price().raw(),
            snapshot: state.snapshot().into(),
            day_state: state.day_state().into(),
            impact_state: state.impact_state().into(),
            participant_context_binary: state
                .participant_context()
                .map(encode_participant_market_context_v1_binary)
                .transpose()
                .map_err(|error| failure(error.to_string()))?,
        });
    }
    Ok(ClockBinaryDocument {
        codec_version: CLOCK_CODEC_VERSION,
        schema_version: MARKET_SCHEMA_VERSION,
        canonical_encoding_version: MARKET_CANONICAL_ENCODING_VERSION,
        generation_id: clock.generation_id().to_string(),
        day_id: clock.day_id(),
        local_tick: clock.local_tick(),
        ticks_per_day: clock.ticks_per_day(),
        closed: clock.is_closed(),
        lanes,
        state_hash: clock.state_hash().to_owned(),
    })
}

fn decode_clock_binary_document(
    document: ClockBinaryDocument,
    source: &[u8],
) -> Result<MarketSessionClockV1, ApplicationError> {
    if document.codec_version != CLOCK_CODEC_VERSION
        || document.schema_version != MARKET_SCHEMA_VERSION
        || document.canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            "market session clock binary codec or domain version mismatch",
        ));
    }
    let mut lanes = BTreeMap::new();
    for lane in document.lanes {
        let snapshot = lane.snapshot.into_domain()?;
        let instrument_id = snapshot.instrument_id().to_owned();
        if lanes.contains_key(&instrument_id) {
            return Err(failure(
                "market session clock lanes contain duplicate instrumentId",
            ));
        }
        let status = InstrumentStatus::from_persisted_name(&lane.instrument_status)
            .ok_or_else(|| failure("unknown persisted instrument status"))?;
        let availability = InstrumentAvailability::from_persisted_name(&lane.availability)
            .ok_or_else(|| failure("unknown persisted instrument availability"))?;
        let executable =
            Price::from_raw(lane.executable_price_raw).map_err(|e| failure(e.to_string()))?;
        let state = FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            lane.day_state.into_domain()?,
            lane.impact_state.into_domain()?,
            status,
            availability,
            executable,
        )
        .map_err(|e| failure(e.to_string()))?;
        let state = match lane.participant_context_binary {
            Some(payload) => {
                let context =
                    decode_participant_market_context_v1_binary(&payload).map_err(|error| {
                        failure(format!("participant context payload invalid: {error}"))
                    })?;
                state
                    .with_participant_context(Some(context))
                    .map_err(|e| failure(e.to_string()))?
            }
            None => state,
        };
        sxb_market::validate_market_lane_state_v1(&state).map_err(|e| failure(e.to_string()))?;
        lanes.insert(instrument_id, state);
    }
    let lane_set = MarketLaneSetV1::new(lanes).map_err(|e| failure(e.to_string()))?;
    let clock = MarketSessionClockV1::from_lanes_with_closed(lane_set, document.closed)
        .map_err(|e| failure(e.to_string()))?;
    if clock.generation_id().to_string() != document.generation_id
        || clock.day_id() != document.day_id
        || clock.local_tick() != document.local_tick
        || clock.ticks_per_day() != document.ticks_per_day
        || document.closed != clock.is_closed()
        || clock.state_hash() != document.state_hash
    {
        return Err(failure(
            "market session clock binary projection or state hash mismatch",
        ));
    }
    if encode_market_session_clock_binary(&clock)? != source {
        return Err(failure("market session clock binary is not canonical"));
    }
    Ok(clock)
}

/// 编码成交冲击策略。
pub fn encode_market_impact_policy(
    policy: &FillImpactTransitionPolicyV1,
) -> Result<String, ApplicationError> {
    serde_json::to_string(&PolicyDocument {
        codec_version: POLICY_CODEC_VERSION,
        schema_version: policy.schema_version(),
        canonical_encoding_version: policy.canonical_encoding_version(),
        pressure_retention_ppm: policy.pressure_retention_ppm().ppm(),
        pressure_per_turnover_bps: policy.pressure_per_turnover_bps().minor_units(),
        player_pressure_cap_bps: policy.player_pressure_cap_bps().minor_units(),
        regime_pressure_target_bps: policy.regime_pressure_target_bps().minor_units(),
        math_algorithm_version: policy.math_algorithm_version().to_owned(),
        policy_hash: policy.policy_hash().to_owned(),
    })
    .map_err(|e| failure(e.to_string()))
}

/// 解码成交冲击策略并复核策略哈希。
pub fn decode_market_impact_policy(
    source: &str,
) -> Result<FillImpactTransitionPolicyV1, ApplicationError> {
    let document: PolicyDocument =
        serde_json::from_str(source).map_err(|e| failure(e.to_string()))?;
    if document.codec_version != POLICY_CODEC_VERSION
        || document.schema_version != MARKET_SCHEMA_VERSION
        || document.canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            "market impact policy codec or domain version mismatch",
        ));
    }
    let policy = FillImpactTransitionPolicyV1::with_declared_hash(
        RatePpm::from_unit_interval(document.pressure_retention_ppm)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.pressure_per_turnover_bps)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.player_pressure_cap_bps)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.regime_pressure_target_bps)
            .map_err(|e| failure(e.to_string()))?,
        document.math_algorithm_version,
        document.policy_hash,
    )
    .map_err(|e| failure(e.to_string()))?;
    if encode_market_impact_policy(&policy)? != source {
        return Err(failure("market impact policy JSON is not canonical"));
    }
    Ok(policy)
}

/// 将成交冲击策略编码为版本化强类型二进制快照。
pub fn encode_market_impact_policy_binary(
    policy: &FillImpactTransitionPolicyV1,
) -> Result<Vec<u8>, ApplicationError> {
    encode_binary_snapshot(
        BinarySnapshotKind::MarketImpactPolicy,
        &policy_document(policy),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))
}

/// 解码并复核版本化强类型二进制成交冲击策略。
pub fn decode_market_impact_policy_binary(
    source: &[u8],
) -> Result<FillImpactTransitionPolicyV1, ApplicationError> {
    let document: PolicyDocument = decode_binary_snapshot(
        BinarySnapshotKind::MarketImpactPolicy,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))?;
    decode_impact_policy_document(document)
}

fn policy_document(policy: &FillImpactTransitionPolicyV1) -> PolicyDocument {
    PolicyDocument {
        codec_version: POLICY_CODEC_VERSION,
        schema_version: policy.schema_version(),
        canonical_encoding_version: policy.canonical_encoding_version(),
        pressure_retention_ppm: policy.pressure_retention_ppm().ppm(),
        pressure_per_turnover_bps: policy.pressure_per_turnover_bps().minor_units(),
        player_pressure_cap_bps: policy.player_pressure_cap_bps().minor_units(),
        regime_pressure_target_bps: policy.regime_pressure_target_bps().minor_units(),
        math_algorithm_version: policy.math_algorithm_version().to_owned(),
        policy_hash: policy.policy_hash().to_owned(),
    }
}

fn decode_impact_policy_document(
    document: PolicyDocument,
) -> Result<FillImpactTransitionPolicyV1, ApplicationError> {
    if document.codec_version != POLICY_CODEC_VERSION
        || document.schema_version != MARKET_SCHEMA_VERSION
        || document.canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            "market impact policy codec or domain version mismatch",
        ));
    }
    FillImpactTransitionPolicyV1::with_declared_hash(
        RatePpm::from_unit_interval(document.pressure_retention_ppm)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.pressure_per_turnover_bps)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.player_pressure_cap_bps)
            .map_err(|e| failure(e.to_string()))?,
        RateBps::from_minor_units(document.regime_pressure_target_bps)
            .map_err(|e| failure(e.to_string()))?,
        document.math_algorithm_version,
        document.policy_hash,
    )
    .map_err(|e| failure(e.to_string()))
}

/// 编码完整 committed 市场 owner。
pub fn encode_live_market_state(state: &LiveMarketStateV1) -> Result<String, ApplicationError> {
    state
        .validate()
        .map_err(|error| failure(error.to_string()))?;
    let document = MarketStateDocument {
        codec_version: MARKET_STATE_CODEC_VERSION,
        clock_json: encode_market_session_clock(state.clock())?,
        impact_policy_json: encode_market_impact_policy(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_json: state
            .official_close_history()
            .encode_canonical()
            .map_err(|error| failure(error.to_string()))?,
        price_history_json: Some(
            state
                .price_history()
                .encode_canonical()
                .map_err(|error| failure(error.to_string()))?,
        ),
        price_path_json: state
            .price_path()
            .map(LiveMarketPricePathStateV1::encode_canonical)
            .transpose()?,
        intraday_history_json: if state.intraday_history().is_empty() {
            None
        } else {
            Some(
                state
                    .intraday_history()
                    .encode_canonical()
                    .map_err(|error| failure(error.to_string()))?,
            )
        },
        state_hash: state.state_hash().to_owned(),
    };
    serde_json::to_string(&document).map_err(|error| failure(error.to_string()))
}

fn encode_live_market_state_v1_canonical(
    state: &LiveMarketStateV1,
    legacy_state_hash: &str,
    legacy_official_close_hash: Option<&str>,
) -> Result<String, ApplicationError> {
    let official_close_history_json = match legacy_official_close_hash {
        Some(hash) => state
            .official_close_history()
            .encode_canonical_legacy_v1(hash)
            .map_err(|error| failure(error.to_string()))?,
        None => state
            .official_close_history()
            .encode_canonical()
            .map_err(|error| failure(error.to_string()))?,
    };
    let document = LegacyMarketStateDocumentV1 {
        codec_version: 1,
        clock_json: encode_market_session_clock(state.clock())?,
        impact_policy_json: encode_market_impact_policy(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_json,
        state_hash: legacy_state_hash.to_owned(),
    };
    serde_json::to_string(&document).map_err(|error| failure(error.to_string()))
}

fn encode_live_market_state_v2_canonical(
    state: &LiveMarketStateV1,
    legacy_state_hash: &str,
    legacy_official_close_hash: Option<&str>,
) -> Result<String, ApplicationError> {
    let official_close_history_json = match legacy_official_close_hash {
        Some(hash) => state
            .official_close_history()
            .encode_canonical_legacy_v1(hash)
            .map_err(|error| failure(error.to_string()))?,
        None => state
            .official_close_history()
            .encode_canonical()
            .map_err(|error| failure(error.to_string()))?,
    };
    let document = MarketStateDocument {
        codec_version: LEGACY_MARKET_STATE_CODEC_VERSION_V2,
        clock_json: encode_market_session_clock(state.clock())?,
        impact_policy_json: encode_market_impact_policy(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_json,
        price_history_json: Some(
            state
                .price_history()
                .encode_canonical()
                .map_err(|error| failure(error.to_string()))?,
        ),
        price_path_json: None,
        intraday_history_json: None,
        state_hash: legacy_state_hash.to_owned(),
    };
    serde_json::to_string(&document).map_err(|error| failure(error.to_string()))
}

fn encode_live_market_state_v3_legacy_official_canonical(
    state: &LiveMarketStateV1,
    legacy_state_hash: &str,
    legacy_official_close_hash: &str,
) -> Result<String, ApplicationError> {
    let document = MarketStateDocument {
        codec_version: MARKET_STATE_CODEC_VERSION,
        clock_json: encode_market_session_clock(state.clock())?,
        impact_policy_json: encode_market_impact_policy(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_json: state
            .official_close_history()
            .encode_canonical_legacy_v1(legacy_official_close_hash)
            .map_err(|error| failure(error.to_string()))?,
        price_history_json: Some(
            state
                .price_history()
                .encode_canonical()
                .map_err(|error| failure(error.to_string()))?,
        ),
        price_path_json: state
            .price_path()
            .map(LiveMarketPricePathStateV1::encode_canonical)
            .transpose()?,
        intraday_history_json: if state.intraday_history().is_empty() {
            None
        } else {
            Some(
                state
                    .intraday_history()
                    .encode_canonical()
                    .map_err(|error| failure(error.to_string()))?,
            )
        },
        state_hash: legacy_state_hash.to_owned(),
    };
    serde_json::to_string(&document).map_err(|error| failure(error.to_string()))
}

/// 解码并复核完整 committed 市场 owner。
pub fn decode_live_market_state(source: &str) -> Result<LiveMarketStateV1, ApplicationError> {
    let document: MarketStateDocument =
        serde_json::from_str(source).map_err(|error| failure(error.to_string()))?;
    if document.codec_version != LEGACY_MARKET_STATE_CODEC_VERSION_V1
        && document.codec_version != LEGACY_MARKET_STATE_CODEC_VERSION_V2
        && document.codec_version != MARKET_STATE_CODEC_VERSION
    {
        return Err(failure("live market state codec version mismatch"));
    }
    if document.codec_version == LEGACY_MARKET_STATE_CODEC_VERSION_V1
        && (document.price_history_json.is_some()
            || document.price_path_json.is_some()
            || document.intraday_history_json.is_some())
    {
        return Err(failure(
            "legacy live market state must not carry price history or price path",
        ));
    }
    if document.codec_version == LEGACY_MARKET_STATE_CODEC_VERSION_V2
        && (document.price_path_json.is_some() || document.intraday_history_json.is_some())
    {
        return Err(failure(
            "legacy v2 live market state must not carry pricePathJson",
        ));
    }
    let clock = decode_market_session_clock(&document.clock_json)?;
    let impact_policy = decode_market_impact_policy(&document.impact_policy_json)?;
    let (history, legacy_official_close_hash) =
        crate::OfficialCloseHistoryV1::decode_canonical_with_legacy_state_hash(
            &document.official_close_history_json,
        )
        .map_err(|error| failure(error.to_string()))?;
    let mut receipts = BTreeMap::new();
    for receipt in document.receipts {
        if receipts
            .insert(receipt.request_id().to_owned(), receipt)
            .is_some()
        {
            return Err(failure(
                "live market state contains duplicate requestId receipts",
            ));
        }
    }
    if document.codec_version == LEGACY_MARKET_STATE_CODEC_VERSION_V1 {
        let legacy_state_hash = document.state_hash.clone();
        let state = LiveMarketStateV1::new_legacy_without_price_path(
            clock,
            impact_policy,
            document.ledger_tick,
            receipts,
            history,
        )
        .map_err(|error| failure(error.to_string()))?;
        let official_hash = legacy_official_close_hash
            .as_deref()
            .unwrap_or_else(|| state.official_close_history().state_hash());
        if state
            .compute_legacy_v1_hash_with_official_close(official_hash)
            .map_err(|error| failure(error.to_string()))?
            != legacy_state_hash
        {
            return Err(failure("legacy live market state hash does not re-derive"));
        }
        if encode_live_market_state_v1_canonical(
            &state,
            &legacy_state_hash,
            legacy_official_close_hash.as_deref(),
        )? != source
        {
            return Err(failure("legacy live market state JSON is not canonical"));
        }
        return Ok(state);
    }
    let price_history_source = document
        .price_history_json
        .ok_or_else(|| failure("live market state requires priceHistoryJson"))?;
    let price_history = LiveMarketPriceHistoryV1::decode_canonical(&price_history_source)
        .map_err(|error| failure(error.to_string()))?;
    if document.codec_version == LEGACY_MARKET_STATE_CODEC_VERSION_V2 {
        let state = LiveMarketStateV1::new_with_price_history(
            clock,
            impact_policy,
            document.ledger_tick,
            receipts,
            history,
            price_history,
        )
        .map_err(|error| failure(error.to_string()))?;
        if let Some(official_hash) = legacy_official_close_hash.as_deref() {
            if state
                .compute_legacy_v2_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
                != document.state_hash
            {
                return Err(failure(
                    "legacy v2 live market state hash does not re-derive",
                ));
            }
        } else if state.state_hash() != document.state_hash {
            return Err(failure(
                "legacy v2 live market state hash does not re-derive",
            ));
        }
        if encode_live_market_state_v2_canonical(
            &state,
            &document.state_hash,
            legacy_official_close_hash.as_deref(),
        )? != source
        {
            return Err(failure("legacy v2 live market state JSON is not canonical"));
        }
        return Ok(state);
    }
    let price_path = document
        .price_path_json
        .map(|source| LiveMarketPricePathStateV1::decode_canonical(&source))
        .transpose()?;
    let intraday_history = match document.intraday_history_json {
        Some(source) => LiveMarketIntradayHistoryV1::decode_canonical(&source)?,
        None => LiveMarketIntradayHistoryV1::empty()?,
    };
    let state = LiveMarketStateV1::new_with_price_history_path_and_intraday(
        clock,
        impact_policy,
        document.ledger_tick,
        receipts,
        history,
        price_history,
        intraday_history,
        price_path,
    )
    .map_err(|error| failure(error.to_string()))?;
    if let Some(official_hash) = legacy_official_close_hash.as_deref() {
        let legacy_hash = if state.price_path().is_some() {
            state
                .compute_legacy_v3_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        } else {
            state
                .compute_legacy_v2_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        };
        if legacy_hash != document.state_hash
            || encode_live_market_state_v3_legacy_official_canonical(
                &state,
                &document.state_hash,
                official_hash,
            )? != source
        {
            return Err(failure(
                "legacy official close live market state is not canonical",
            ));
        }
    } else {
        if state.state_hash() != document.state_hash {
            return Err(failure("live market state hash does not re-derive"));
        }
        if encode_live_market_state(&state)? != source {
            return Err(failure("live market state JSON is not canonical"));
        }
    }
    Ok(state)
}

/// 将完整 committed 市场 owner 编码为版本化强类型二进制快照。
pub fn encode_live_market_state_binary(
    state: &LiveMarketStateV1,
) -> Result<Vec<u8>, ApplicationError> {
    state
        .validate()
        .map_err(|error| failure(error.to_string()))?;
    let document = MarketStateBinaryDocument {
        codec_version: MARKET_STATE_BINARY_CODEC_VERSION,
        clock_binary: encode_market_session_clock_binary(state.clock())?,
        impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_binary: state
            .official_close_history()
            .encode_binary()
            .map_err(|error| failure(error.to_string()))?,
        price_history_binary: state
            .price_history()
            .encode_binary()
            .map_err(|error| failure(error.to_string()))?,
        intraday_history_binary: state
            .intraday_history()
            .encode_binary()
            .map_err(|error| failure(error.to_string()))?,
        price_path_json: state
            .price_path()
            .map(LiveMarketPricePathStateV1::encode_canonical)
            .transpose()?,
        state_hash: state.state_hash().to_owned(),
    };
    encode_binary_snapshot(
        BinarySnapshotKind::LiveMarketState,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))
}

/// 解码版本化强类型二进制 committed 市场 owner 并复核状态哈希。
pub fn decode_live_market_state_binary(
    source: &[u8],
) -> Result<LiveMarketStateV1, ApplicationError> {
    decode_live_market_state_binary_with_state_hash_candidates(source).map(|(state, _)| state)
}

/// 解码二进制市场 owner，并返回由原始内容重算的当前/历史状态哈希候选。
///
/// 首项始终为当前 V4 哈希；旧市场编码或旧官方收盘摘要校验通过时，追加该格式原先写出的
/// 市场哈希，供 committed 快照按历史组合规则验证。
pub fn decode_live_market_state_binary_with_state_hash_candidates(
    source: &[u8],
) -> Result<(LiveMarketStateV1, Vec<String>), ApplicationError> {
    match decode_binary_snapshot::<MarketStateBinaryDocument>(
        BinarySnapshotKind::LiveMarketState,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    ) {
        Ok(document) => decode_live_market_state_binary_modern(document, source),
        Err(modern_error) => {
            if let Ok(legacy_v4) = decode_binary_snapshot::<LegacyMarketStateBinaryDocumentV4>(
                BinarySnapshotKind::LiveMarketState,
                source,
                BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
            ) {
                return decode_live_market_state_binary_legacy_v4(legacy_v4, source);
            }
            let legacy: LegacyMarketStateBinaryDocumentV3 = decode_binary_snapshot(
                BinarySnapshotKind::LiveMarketState,
                source,
                BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
            )
            .map_err(|_| failure(modern_error.to_string()))?;
            decode_live_market_state_binary_legacy_v3(legacy, source)
        }
    }
}

fn decode_live_market_state_binary_modern(
    document: MarketStateBinaryDocument,
    source: &[u8],
) -> Result<(LiveMarketStateV1, Vec<String>), ApplicationError> {
    if document.codec_version != MARKET_STATE_BINARY_CODEC_VERSION {
        return Err(failure("live market binary state codec version mismatch"));
    }
    let clock = decode_market_session_clock_binary(&document.clock_binary)?;
    let impact_policy = decode_market_impact_policy_binary(&document.impact_policy_binary)?;
    let (history, legacy_official_close_hash) =
        crate::OfficialCloseHistoryV1::decode_binary_with_legacy_state_hash(
            &document.official_close_history_binary,
        )
        .map_err(|error| failure(error.to_string()))?;
    let price_history = LiveMarketPriceHistoryV1::decode_binary(&document.price_history_binary)?;
    let intraday_history =
        LiveMarketIntradayHistoryV1::decode_binary(&document.intraday_history_binary)?;
    let mut receipts = BTreeMap::new();
    for receipt in document.receipts {
        if receipts
            .insert(receipt.request_id().to_owned(), receipt)
            .is_some()
        {
            return Err(failure(
                "live market binary state contains duplicate requestId receipts",
            ));
        }
    }
    let price_path = document
        .price_path_json
        .map(|value| LiveMarketPricePathStateV1::decode_canonical(&value))
        .transpose()?;
    let state = LiveMarketStateV1::new_with_price_history_path_and_intraday(
        clock,
        impact_policy,
        document.ledger_tick,
        receipts,
        history,
        price_history,
        intraday_history,
        price_path,
    )
    .map_err(|error| failure(error.to_string()))?;
    if let Some(official_hash) = legacy_official_close_hash.as_deref() {
        let legacy_hash = if state.price_path().is_some() {
            state
                .compute_legacy_v3_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        } else {
            state
                .compute_legacy_v2_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        };
        if legacy_hash != document.state_hash {
            return Err(failure(
                "legacy official close live market binary state hash does not re-derive",
            ));
        }
        let legacy_state_hash = document.state_hash.clone();
        let legacy_document = MarketStateBinaryDocument {
            codec_version: MARKET_STATE_BINARY_CODEC_VERSION,
            clock_binary: encode_market_session_clock_binary(state.clock())?,
            impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
            ledger_tick: state.ledger_tick(),
            receipts: state.receipts().values().cloned().collect(),
            official_close_history_binary: state
                .official_close_history()
                .encode_binary_legacy_v1(official_hash)
                .map_err(|error| failure(error.to_string()))?,
            price_history_binary: state.price_history().encode_binary()?,
            intraday_history_binary: state.intraday_history().encode_binary()?,
            price_path_json: state
                .price_path()
                .map(LiveMarketPricePathStateV1::encode_canonical)
                .transpose()?,
            state_hash: legacy_state_hash.clone(),
        };
        let encoded = encode_binary_snapshot(
            BinarySnapshotKind::LiveMarketState,
            &legacy_document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| failure(error.to_string()))?;
        if encoded != source {
            return Err(failure(
                "legacy official close live market binary state is not canonical",
            ));
        }
        let current_state_hash = state.state_hash().to_owned();
        Ok((state, vec![current_state_hash, legacy_state_hash]))
    } else {
        if state.state_hash() != document.state_hash {
            return Err(failure("live market binary state hash does not re-derive"));
        }
        if encode_live_market_state_binary(&state)? != source {
            return Err(failure("live market binary state is not canonical"));
        }
        let current_state_hash = state.state_hash().to_owned();
        Ok((state, vec![current_state_hash]))
    }
}

fn decode_live_market_state_binary_legacy_v4(
    document: LegacyMarketStateBinaryDocumentV4,
    source: &[u8],
) -> Result<(LiveMarketStateV1, Vec<String>), ApplicationError> {
    if document.codec_version != LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V4 {
        return Err(failure("live market binary state codec version mismatch"));
    }
    let clock = decode_market_session_clock_binary(&document.clock_binary)?;
    let impact_policy = decode_market_impact_policy_binary(&document.impact_policy_binary)?;
    let (history, legacy_official_close_hash) =
        crate::OfficialCloseHistoryV1::decode_binary_with_legacy_state_hash(
            &document.official_close_history_binary,
        )
        .map_err(|error| failure(error.to_string()))?;
    let price_history = LiveMarketPriceHistoryV1::decode_binary(&document.price_history_binary)?;
    let mut receipts = BTreeMap::new();
    for receipt in document.receipts {
        if receipts
            .insert(receipt.request_id().to_owned(), receipt)
            .is_some()
        {
            return Err(failure(
                "live market binary state contains duplicate requestId receipts",
            ));
        }
    }
    let price_path = document
        .price_path_json
        .map(|value| LiveMarketPricePathStateV1::decode_canonical(&value))
        .transpose()?;
    let state = LiveMarketStateV1::new_with_price_history_and_path(
        clock,
        impact_policy,
        document.ledger_tick,
        receipts,
        history,
        price_history,
        price_path,
    )
    .map_err(|error| failure(error.to_string()))?;
    if let Some(official_hash) = legacy_official_close_hash.as_deref() {
        let legacy_hash = if state.price_path().is_some() {
            state
                .compute_legacy_v3_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        } else {
            state
                .compute_legacy_v2_hash_with_official_close(official_hash)
                .map_err(|error| failure(error.to_string()))?
        };
        if legacy_hash != document.state_hash {
            return Err(failure(
                "legacy official close live market binary state hash does not re-derive",
            ));
        }
        let legacy_document = LegacyMarketStateBinaryDocumentV4 {
            codec_version: LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V4,
            clock_binary: encode_market_session_clock_binary(state.clock())?,
            impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
            ledger_tick: state.ledger_tick(),
            receipts: state.receipts().values().cloned().collect(),
            official_close_history_binary: state
                .official_close_history()
                .encode_binary_legacy_v1(official_hash)
                .map_err(|error| failure(error.to_string()))?,
            price_history_binary: state.price_history().encode_binary()?,
            price_path_json: state
                .price_path()
                .map(LiveMarketPricePathStateV1::encode_canonical)
                .transpose()?,
            state_hash: document.state_hash.clone(),
        };
        let encoded = encode_binary_snapshot(
            BinarySnapshotKind::LiveMarketState,
            &legacy_document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| failure(error.to_string()))?;
        if encoded != source {
            return Err(failure(
                "legacy v4 live market binary state is not canonical",
            ));
        }
        let current = state.state_hash().to_owned();
        Ok((state, vec![current, document.state_hash]))
    } else {
        if state.state_hash() != document.state_hash {
            return Err(failure("legacy v4 live market binary state hash mismatch"));
        }
        let legacy_document = LegacyMarketStateBinaryDocumentV4 {
            codec_version: LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V4,
            clock_binary: encode_market_session_clock_binary(state.clock())?,
            impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
            ledger_tick: state.ledger_tick(),
            receipts: state.receipts().values().cloned().collect(),
            official_close_history_binary: state
                .official_close_history()
                .encode_binary()
                .map_err(|error| failure(error.to_string()))?,
            price_history_binary: state.price_history().encode_binary()?,
            price_path_json: state
                .price_path()
                .map(LiveMarketPricePathStateV1::encode_canonical)
                .transpose()?,
            state_hash: document.state_hash.clone(),
        };
        let encoded = encode_binary_snapshot(
            BinarySnapshotKind::LiveMarketState,
            &legacy_document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| failure(error.to_string()))?;
        if encoded != source {
            return Err(failure(
                "legacy v4 live market binary state is not canonical",
            ));
        }
        let current = state.state_hash().to_owned();
        Ok((state, vec![current]))
    }
}

fn decode_live_market_state_binary_legacy_v3(
    document: LegacyMarketStateBinaryDocumentV3,
    source: &[u8],
) -> Result<(LiveMarketStateV1, Vec<String>), ApplicationError> {
    if document.codec_version != LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V3 {
        return Err(failure("live market binary state codec version mismatch"));
    }
    let clock = decode_market_session_clock_binary(&document.clock_binary)?;
    let impact_policy = decode_market_impact_policy_binary(&document.impact_policy_binary)?;
    let (history, legacy_official_close_hash) =
        crate::OfficialCloseHistoryV1::decode_binary_with_legacy_state_hash(
            &document.official_close_history_binary,
        )
        .map_err(|error| failure(error.to_string()))?;
    let price_history = LiveMarketPriceHistoryV1::decode_binary(&document.price_history_binary)?;
    let mut receipts = BTreeMap::new();
    for receipt in document.receipts {
        if receipts
            .insert(receipt.request_id().to_owned(), receipt)
            .is_some()
        {
            return Err(failure(
                "live market binary state contains duplicate requestId receipts",
            ));
        }
    }
    let state = LiveMarketStateV1::new_with_price_history(
        clock,
        impact_policy,
        document.ledger_tick,
        receipts,
        history,
        price_history,
    )
    .map_err(|error| failure(error.to_string()))?;
    let official_hash = legacy_official_close_hash
        .as_deref()
        .unwrap_or_else(|| state.official_close_history().state_hash());
    if state
        .compute_legacy_v2_hash_with_official_close(official_hash)
        .map_err(|error| failure(error.to_string()))?
        != document.state_hash
    {
        return Err(failure(
            "legacy v3 live market binary state hash does not re-derive",
        ));
    }
    let legacy_state_hash = document.state_hash.clone();
    let legacy = LegacyMarketStateBinaryDocumentV3 {
        codec_version: LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V3,
        clock_binary: encode_market_session_clock_binary(state.clock())?,
        impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_binary: state
            .official_close_history()
            .encode_binary_legacy_v1(official_hash)
            .map_err(|error| failure(error.to_string()))?,
        price_history_binary: state.price_history().encode_binary_legacy_v1()?,
        state_hash: legacy_state_hash.clone(),
    };
    let encoded = encode_binary_snapshot(
        BinarySnapshotKind::LiveMarketState,
        &legacy,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))?;
    if encoded != source {
        return Err(failure(
            "legacy v3 live market binary state is not canonical",
        ));
    }
    let current_state_hash = state.state_hash().to_owned();
    Ok((state, vec![current_state_hash, legacy_state_hash]))
}

/// 对严格市场推进请求 DTO 的规范序列化计算 SHA-256 幂等哈希。
pub fn market_advance_request_hash<T: Serialize>(request: &T) -> Result<String, ApplicationError> {
    let bytes = encode_binary_snapshot(
        BinarySnapshotKind::MarketAdvanceRequest,
        request,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| failure(error.to_string()))?;
    let digest = Sha256::digest(&bytes);
    let mut output = String::with_capacity(64);
    for byte in digest {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    Ok(output)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::live_market_session_tests::bootstrap;
    use crate::{
        project_market_activity_tick_units_v1, LiveMarketPriceSampleV1, LiveRuntimeErrorCode,
    };

    fn encode_legacy_binary_v3(state: &LiveMarketStateV1) -> Result<Vec<u8>, ApplicationError> {
        let official_hash = state
            .official_close_history()
            .compute_legacy_v1_state_hash()
            .map_err(|error| failure(error.to_string()))?;
        let legacy_state_hash = state
            .compute_legacy_v2_hash_with_official_close(&official_hash)
            .map_err(|error| failure(error.to_string()))?;
        let document = LegacyMarketStateBinaryDocumentV3 {
            codec_version: LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V3,
            clock_binary: encode_market_session_clock_binary(state.clock())?,
            impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
            ledger_tick: state.ledger_tick(),
            receipts: state.receipts().values().cloned().collect(),
            official_close_history_binary: state
                .official_close_history()
                .encode_binary_legacy_v1(&official_hash)
                .map_err(|error| failure(error.to_string()))?,
            price_history_binary: state.price_history().encode_binary_legacy_v1()?,
            state_hash: legacy_state_hash,
        };
        encode_binary_snapshot(
            BinarySnapshotKind::LiveMarketState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| failure(error.to_string()))
    }

    fn encode_legacy_binary_v4_with_official_v1(
        state: &LiveMarketStateV1,
    ) -> Result<(Vec<u8>, String), ApplicationError> {
        let official_hash = state
            .official_close_history()
            .compute_legacy_v1_state_hash()
            .map_err(|error| failure(error.to_string()))?;
        let legacy_state_hash = if state.price_path().is_some() {
            state
                .compute_legacy_v3_hash_with_official_close(&official_hash)
                .map_err(|error| failure(error.to_string()))?
        } else {
            state
                .compute_legacy_v2_hash_with_official_close(&official_hash)
                .map_err(|error| failure(error.to_string()))?
        };
        let document = LegacyMarketStateBinaryDocumentV4 {
            codec_version: LEGACY_MARKET_STATE_BINARY_CODEC_VERSION_V4,
            clock_binary: encode_market_session_clock_binary(state.clock())?,
            impact_policy_binary: encode_market_impact_policy_binary(state.impact_policy())?,
            ledger_tick: state.ledger_tick(),
            receipts: state.receipts().values().cloned().collect(),
            official_close_history_binary: state
                .official_close_history()
                .encode_binary_legacy_v1(&official_hash)
                .map_err(|error| failure(error.to_string()))?,
            price_history_binary: state.price_history().encode_binary()?,
            price_path_json: state
                .price_path()
                .map(LiveMarketPricePathStateV1::encode_canonical)
                .transpose()?,
            state_hash: legacy_state_hash.clone(),
        };
        let encoded = encode_binary_snapshot(
            BinarySnapshotKind::LiveMarketState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| failure(error.to_string()))?;
        Ok((encoded, legacy_state_hash))
    }

    #[test]
    fn legacy_v2_json_and_v3_binary_decode_without_retroactive_path(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base = bootstrap(2)?;
        let view = base.market_state.view();
        let snapshot = view
            .quote("equity:aaa")
            .ok_or("bootstrap quote is missing")?;
        let activity = project_market_activity_tick_units_v1(snapshot, view.ticks_per_day())
            .ok_or("market activity projection failed")?;
        let sample = LiveMarketPriceSampleV1::new(
            snapshot.day_id(),
            snapshot.tick(),
            snapshot.clean_mark(),
            activity,
        )?;
        let history = LiveMarketPriceHistoryV1::from_ordered_samples("equity:aaa", &[sample])?;
        let legacy = LiveMarketStateV1::new_with_price_history(
            base.market_state.clock().clone(),
            base.market_state.impact_policy().clone(),
            base.market_state.ledger_tick(),
            base.market_state
                .receipts()
                .values()
                .cloned()
                .map(|receipt| (receipt.request_id().to_owned(), receipt))
                .collect(),
            base.market_state.official_close_history().clone(),
            history,
        )?;
        assert!(legacy.price_path().is_none());

        let json = encode_live_market_state_v2_canonical(&legacy, legacy.state_hash(), None)?;
        let decoded_json = decode_live_market_state(&json)?;
        assert!(decoded_json.price_path().is_none());
        assert_eq!(decoded_json.state_hash(), legacy.state_hash());
        assert_eq!(
            encode_live_market_state_v2_canonical(&decoded_json, decoded_json.state_hash(), None)?,
            json
        );

        let binary = encode_legacy_binary_v3(&legacy)?;
        let decoded_binary = decode_live_market_state_binary(&binary)?;
        assert!(decoded_binary.price_path().is_none());
        assert_eq!(decoded_binary.state_hash(), legacy.state_hash());
        assert_eq!(encode_legacy_binary_v3(&decoded_binary)?, binary);

        let mut next = decoded_json;
        let error = next
            .close_day()
            .err()
            .ok_or("legacy market snapshot must remain read-only")?;
        assert_eq!(error.code(), LiveRuntimeErrorCode::InvalidMarketState);
        assert!(next.price_path().is_none());
        assert_eq!(next.state_hash(), legacy.state_hash());
        let impact_error = next
            .project_fill_impact(
                "equity:aaa",
                sxb_types::OrderSide::Buy,
                Quantity::from_units(1)?,
            )
            .err()
            .ok_or("legacy snapshot must not execute fixed-quote impact")?;
        assert_eq!(
            impact_error.code(),
            LiveRuntimeErrorCode::InvalidMarketState
        );
        Ok(())
    }

    #[test]
    fn legacy_official_close_market_returns_old_hash_candidate_for_committed_restore(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base = bootstrap(2)?;
        let state = &LiveMarketStateV1::new_with_price_history_and_path(
            base.market_state.clock().clone(),
            base.market_state.impact_policy().clone(),
            base.market_state.ledger_tick(),
            base.market_state
                .receipts()
                .values()
                .cloned()
                .map(|receipt| (receipt.request_id().to_owned(), receipt))
                .collect(),
            base.market_state.official_close_history().clone(),
            base.market_state.price_history().clone(),
            base.market_state.price_path().cloned(),
        )?;
        let (binary, legacy_state_hash) = encode_legacy_binary_v4_with_official_v1(state)?;
        let (decoded, candidates) =
            decode_live_market_state_binary_with_state_hash_candidates(&binary)?;
        assert_eq!(decoded.state_hash(), state.state_hash());
        assert_eq!(
            candidates,
            vec![state.state_hash().to_owned(), legacy_state_hash]
        );
        assert_ne!(candidates[0], candidates[1]);
        Ok(())
    }
}
