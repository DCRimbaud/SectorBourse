//! 成交后市场 lane 状态转移的无状态 ABI109。
//!
//! 职责：严格重建成交前市场复合状态与成交后冲击状态，应用 tick/日消耗、成交序列、游标和版本推进。
//! 边界：不读取 live handle、存档、游戏 API 或其他可写状态；失败不返回部分状态。
//! 失败语义：未知字段、哈希不一致、预算越界、版本溢出或身份分歧均返回稳定诊断。

use serde::{Deserialize, Serialize};
use sxb_market::{apply_fill_to_market_lane_v1, FillStagedCommitMarketStateV1};
use sxb_types::Quantity;

use super::live_runtime_market_lane_transition::{ImpactStateRequest, MarketStateRequest};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-FILL-STATE-REQUEST";
const INPUT_DIAGNOSTIC: &str = "SXB-FILL-STATE-INPUT";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-FILL-STATE-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-FILL-STATE-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    schema_version: u32,
    state: MarketStateRequest,
    before_budget_tick: u64,
    after_tick_consumed_units: i64,
    after_day_consumed_units: i64,
    fill_sequence: u64,
    after_impact_state: ImpactStateRequest,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    snapshot_state_version: Option<u64>,
    snapshot_hash: Option<String>,
    day_state_version: Option<u64>,
    day_tick_cursor: Option<u64>,
    liquidity_day_state_hash: Option<String>,
    tick_consumed_units: Option<Vec<i64>>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            snapshot_state_version: None,
            snapshot_hash: None,
            day_state_version: None,
            day_tick_cursor: None,
            liquidity_day_state_hash: None,
            tick_consumed_units: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }

    fn transitioned(state: &FillStagedCommitMarketStateV1) -> Self {
        let snapshot = state.snapshot();
        let day = state.day_state();
        Self {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            snapshot_state_version: Some(snapshot.state_version()),
            snapshot_hash: Some(snapshot.snapshot_hash().to_owned()),
            day_state_version: Some(day.state_version()),
            day_tick_cursor: Some(day.tick_cursor()),
            liquidity_day_state_hash: Some(day.liquidity_day_state_hash().to_owned()),
            tick_consumed_units: Some(
                day.tick_consumed()
                    .iter()
                    .map(|quantity| quantity.units())
                    .collect(),
            ),
            diagnostic_code: None,
        }
    }
}

fn evaluate_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(next) => serialize(Response::transitioned(&next)),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(next) => serialize(Response::transitioned(&next)),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: Request) -> ApiResult<FillStagedCommitMarketStateV1> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(REQUEST_DIAGNOSTIC);
    }
    let before = request.state.into_domain().map_err(|_| INPUT_DIAGNOSTIC)?;
    let after_impact = request
        .after_impact_state
        .into_domain()
        .map_err(|_| INPUT_DIAGNOSTIC)?;
    let after_tick_consumed =
        Quantity::from_units(request.after_tick_consumed_units).map_err(|_| INPUT_DIAGNOSTIC)?;
    let after_day_consumed =
        Quantity::from_units(request.after_day_consumed_units).map_err(|_| INPUT_DIAGNOSTIC)?;
    apply_fill_to_market_lane_v1(
        &before,
        request.before_budget_tick,
        after_tick_consumed,
        after_day_consumed,
        request.fill_sequence,
        &after_impact,
    )
    .map_err(|error| error.diagnostic_code())
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"snapshotStateVersion\":null,\"snapshotHash\":null,\"dayStateVersion\":null,\"dayTickCursor\":null,\"liquidityDayStateHash\":null,\"tickConsumedUnits\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_fill_market_state_transition.rs
#[path = "wire_generated/live_runtime_fill_market_state_transition.rs"]
mod _sxb_wire_generated_live_runtime_fill_market_state_transition;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_fill_market_state_transition::*;
// @sxb-wire-bindings-end live_runtime_fill_market_state_transition.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use crate::live_runtime_market_lane_transition::{ImpactStateRequest, MarketStateRequest};
    use serde_json::{json, Value};
    use sxb_market::{
        FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
        LiquidityDayState, LiquiditySnapshot,
    };
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    const INSTRUMENT: &str = "equity:a";
    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const HASH_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const HASH_C: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const HASH_D: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const HASH_F: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    fn before_state() -> FillStagedCommitMarketStateV1 {
        let impact = ImpactState::new(
            1,
            1,
            INSTRUMENT.to_owned(),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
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
            INSTRUMENT.to_owned(),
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
            0,
            0,
            1,
        )
        .expect("day");
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            INSTRUMENT.to_owned(),
            0,
            7,
            "0000000001".to_owned(),
            Price::from_raw(100_000).expect("price"),
            Price::from_raw(99_500).expect("price"),
            Price::from_raw(100_500).expect("price"),
            RateBps::from_minor_units(100).expect("rate"),
            RateBps::from_minor_units(100).expect("rate"),
            Quantity::from_units(1).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(100).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(0).expect("quantity"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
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

    fn after_impact() -> ImpactState {
        ImpactState::new(
            1,
            1,
            INSTRUMENT.to_owned(),
            RateBps::from_minor_units(5).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
            RateBps::from_minor_units(1).expect("rate"),
            RateBps::from_minor_units(10_000).expect("rate"),
            Some(HASH_D.to_owned()),
            Some("fill-0001".to_owned()),
            0,
            1,
            "fixedpoint-v1".to_owned(),
            2,
        )
        .expect("impact")
    }

    fn request() -> Value {
        json!({
            "schemaVersion": 1,
            "state": serde_json::to_value(MarketStateRequest::from_domain(&before_state()))
                .expect("state JSON"),
            "beforeBudgetTick": 0,
            "afterTickConsumedUnits": 10,
            "afterDayConsumedUnits": 10,
            "fillSequence": 1,
            "afterImpactState": serde_json::to_value(
                ImpactStateRequest::from_domain(&after_impact())
            )
            .expect("impact JSON")
        })
    }

    #[test]
    fn abi109_applies_fill_state_and_returns_closed_hashes() {
        let response: Value =
            serde_json::from_str(&evaluate_json(&request().to_string())).expect("response JSON");
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "TRANSITIONED");
        assert_eq!(response["snapshotStateVersion"], 2);
        assert_eq!(response["dayStateVersion"], 2);
        assert_eq!(response["dayTickCursor"], 1);
        assert_eq!(response["diagnosticCode"], Value::Null);
        assert_eq!(response["tickConsumedUnits"], json!([10, 0, 0, 0]));
        assert_eq!(response["snapshotHash"].as_str().expect("hash").len(), 64);
        assert_eq!(
            response["liquidityDayStateHash"]
                .as_str()
                .expect("hash")
                .len(),
            64
        );
    }

    #[test]
    fn abi109_rejects_unknown_fields_budget_overflow_and_tick_mismatch() {
        let mut unknown = request();
        unknown["extra"] = json!(true);
        let rejected: Value =
            serde_json::from_str(&evaluate_json(&unknown.to_string())).expect("response JSON");
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-FILL-STATE-REQUEST");
        assert_eq!(rejected["snapshotHash"], Value::Null);

        let mut overflow = request();
        overflow["afterTickConsumedUnits"] = json!(101);
        overflow["afterDayConsumedUnits"] = json!(101);
        let rejected: Value =
            serde_json::from_str(&evaluate_json(&overflow.to_string())).expect("response JSON");
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-MARKET-LANE-STATE");
        assert_eq!(rejected["tickConsumedUnits"], Value::Null);

        let mut wrong_tick = request();
        wrong_tick["beforeBudgetTick"] = json!(1);
        let rejected: Value =
            serde_json::from_str(&evaluate_json(&wrong_tick.to_string())).expect("response JSON");
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-MARKET-LANE-STATE");
    }
}
