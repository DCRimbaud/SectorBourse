//! 成交冲击状态转移的无状态 ABI108。
//!
//! 职责：严格重建冲击策略、成交前冲击状态和成交参数，调用 `sxb-market` 的单一冲击数学并返回完整下一状态。
//! 边界：不读取 live handle、存档、游戏 API 或其他可写状态；失败不返回部分状态。
//! 失败语义：未知字段、策略哈希不符、非法数量/版本、数学版本分歧或算术溢出均返回稳定诊断。

use serde::{Deserialize, Serialize};
use sxb_market::{FillImpactTransitionPolicyV1, ImpactState};
use sxb_types::{OrderSide, Quantity, RateBps, RatePpm};

use super::live_runtime_market_lane_transition::ImpactStateRequest;

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-FILL-IMPACT-REQUEST";
const POLICY_DIAGNOSTIC: &str = "SXB-FILL-IMPACT-POLICY";
const INPUT_DIAGNOSTIC: &str = "SXB-FILL-IMPACT-INPUT";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-FILL-IMPACT-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-FILL-IMPACT-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    schema_version: u32,
    policy: PolicyRequest,
    before_state: ImpactStateRequest,
    side: String,
    fill_quantity_units: i64,
    base_volume_at_open_units: i64,
    participant_input_hash: String,
    fill_id: String,
    tick: u64,
    fill_sequence: u64,
    realized_permanent_impact_bps: i64,
    next_state_version: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
    policy_hash: String,
}

impl PolicyRequest {
    fn into_domain(self) -> ApiResult<FillImpactTransitionPolicyV1> {
        let retention = RatePpm::from_unit_interval(self.pressure_retention_ppm)
            .map_err(|_| POLICY_DIAGNOSTIC)?;
        let per_turnover = rate(self.pressure_per_turnover_bps).map_err(|_| POLICY_DIAGNOSTIC)?;
        let player_cap = rate(self.player_pressure_cap_bps).map_err(|_| POLICY_DIAGNOSTIC)?;
        let target = rate(self.regime_pressure_target_bps).map_err(|_| POLICY_DIAGNOSTIC)?;
        FillImpactTransitionPolicyV1::with_declared_hash(
            retention,
            per_turnover,
            player_cap,
            target,
            self.math_algorithm_version,
            self.policy_hash,
        )
        .map_err(|_| POLICY_DIAGNOSTIC)
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    impact_schema_version: Option<u32>,
    canonical_encoding_version: Option<u32>,
    instrument_id: Option<String>,
    permanent_impact: Option<i64>,
    permanent_impact_cap_bps: Option<i64>,
    inventory_pressure_bps: Option<i64>,
    inventory_pressure_cap_bps: Option<i64>,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: Option<u64>,
    last_fill_seq: Option<u64>,
    math_algorithm_version: Option<String>,
    state_version: Option<u64>,
    impact_state_hash: Option<String>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            impact_schema_version: None,
            canonical_encoding_version: None,
            instrument_id: None,
            permanent_impact: None,
            permanent_impact_cap_bps: None,
            inventory_pressure_bps: None,
            inventory_pressure_cap_bps: None,
            last_pressure_input_hash: None,
            last_pressure_fill_id: None,
            last_decay_tick: None,
            last_fill_seq: None,
            math_algorithm_version: None,
            state_version: None,
            impact_state_hash: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }

    fn transitioned(state: &ImpactState) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            impact_schema_version: Some(state.schema_version()),
            canonical_encoding_version: Some(state.canonical_encoding_version()),
            instrument_id: Some(state.instrument_id().to_owned()),
            permanent_impact: Some(state.permanent_impact().minor_units()),
            permanent_impact_cap_bps: Some(state.permanent_impact_cap_bps().minor_units()),
            inventory_pressure_bps: Some(state.inventory_pressure_bps().minor_units()),
            inventory_pressure_cap_bps: Some(state.inventory_pressure_cap_bps().minor_units()),
            last_pressure_input_hash: state.last_pressure_input_hash().map(str::to_owned),
            last_pressure_fill_id: state.last_pressure_fill_id().map(str::to_owned),
            last_decay_tick: Some(state.last_decay_tick()),
            last_fill_seq: Some(state.last_fill_seq()),
            math_algorithm_version: Some(state.math_algorithm_version().to_owned()),
            state_version: Some(state.state_version()),
            impact_state_hash: Some(state.impact_state_hash().to_owned()),
            diagnostic_code: None,
        }
    }
}

fn evaluate_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(state) => serialize(Response::transitioned(&state)),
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
        Ok(state) => serialize(Response::transitioned(&state)),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: Request) -> ApiResult<ImpactState> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(REQUEST_DIAGNOSTIC);
    }
    let policy = request.policy.into_domain()?;
    let before_state = request.before_state.into_domain()?;
    let side = match request.side.as_str() {
        "BUY" => OrderSide::Buy,
        "SELL" => OrderSide::Sell,
        _ => return Err(INPUT_DIAGNOSTIC),
    };
    let fill_quantity =
        Quantity::from_units(request.fill_quantity_units).map_err(|_| INPUT_DIAGNOSTIC)?;
    let base_volume =
        Quantity::from_units(request.base_volume_at_open_units).map_err(|_| INPUT_DIAGNOSTIC)?;
    let realized_permanent_impact =
        rate(request.realized_permanent_impact_bps).map_err(|_| INPUT_DIAGNOSTIC)?;
    policy
        .transition(
            &before_state,
            side,
            fill_quantity,
            base_volume,
            request.participant_input_hash,
            request.fill_id,
            request.tick,
            request.fill_sequence,
            realized_permanent_impact,
            request.next_state_version,
        )
        .map_err(|_| INPUT_DIAGNOSTIC)
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"impactSchemaVersion\":null,\"canonicalEncodingVersion\":null,\"instrumentId\":null,\"permanentImpact\":null,\"permanentImpactCapBps\":null,\"inventoryPressureBps\":null,\"inventoryPressureCapBps\":null,\"lastPressureInputHash\":null,\"lastPressureFillId\":null,\"lastDecayTick\":null,\"lastFillSeq\":null,\"mathAlgorithmVersion\":null,\"stateVersion\":null,\"impactStateHash\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

fn rate(minor_units: i64) -> ApiResult<RateBps> {
    RateBps::from_minor_units(minor_units).map_err(|_| INPUT_DIAGNOSTIC)
}

// @sxb-wire-bindings-begin live_runtime_fill_impact_transition.rs
#[path = "wire_generated/live_runtime_fill_impact_transition.rs"]
mod _sxb_wire_generated_live_runtime_fill_impact_transition;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_fill_impact_transition::*;
// @sxb-wire-bindings-end live_runtime_fill_impact_transition.rs

#[cfg(test)]
mod tests {
    use super::{evaluate_json, ImpactStateRequest};
    use serde_json::{json, Value};
    use sxb_market::{FillImpactTransitionPolicyV1, ImpactState};
    use sxb_types::{RateBps, RatePpm};

    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const MATH_VERSION: &str = "market-math-liquidity-v2";

    fn policy() -> FillImpactTransitionPolicyV1 {
        FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(500_000).expect("retention"),
            RateBps::from_minor_units(25_000).expect("amplitude"),
            RateBps::from_minor_units(1_000_000).expect("player cap"),
            RateBps::from_minor_units(0).expect("target"),
            MATH_VERSION.to_owned(),
        )
        .expect("policy")
    }

    fn before_state() -> ImpactState {
        ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(0).expect("permanent impact"),
            RateBps::from_minor_units(8_000_000).expect("permanent cap"),
            RateBps::from_minor_units(0).expect("pressure"),
            RateBps::from_minor_units(8_000_000).expect("pressure cap"),
            Some(HASH_A.to_owned()),
            Some("fill.pressure.0001".to_owned()),
            0,
            1,
            MATH_VERSION.to_owned(),
            1,
        )
        .expect("before state")
    }

    fn request() -> Value {
        let policy = policy();
        let before = before_state();
        json!({
            "schemaVersion": 1,
            "policy": {
                "pressureRetentionPpm": policy.pressure_retention_ppm().ppm(),
                "pressurePerTurnoverBps": policy.pressure_per_turnover_bps().minor_units(),
                "playerPressureCapBps": policy.player_pressure_cap_bps().minor_units(),
                "regimePressureTargetBps": policy.regime_pressure_target_bps().minor_units(),
                "mathAlgorithmVersion": policy.math_algorithm_version(),
                "policyHash": policy.policy_hash()
            },
            "beforeState": serde_json::to_value(ImpactStateRequest::from_domain(&before))
                .expect("before state JSON"),
            "side": "BUY",
            "fillQuantityUnits": 100,
            "baseVolumeAtOpenUnits": 1000,
            "participantInputHash": HASH_A,
            "fillId": "fill.0001",
            "tick": 3,
            "fillSequence": 2,
            "realizedPermanentImpactBps": 50_000,
            "nextStateVersion": 2
        })
    }

    #[test]
    fn abi108_transitions_the_complete_impact_state() {
        let request = request();
        let response: Value =
            serde_json::from_str(&evaluate_json(&request.to_string())).expect("response JSON");
        let expected = policy()
            .transition(
                &before_state(),
                sxb_types::OrderSide::Buy,
                sxb_types::Quantity::from_units(100).expect("quantity"),
                sxb_types::Quantity::from_units(1000).expect("volume"),
                HASH_A.to_owned(),
                "fill.0001".to_owned(),
                3,
                2,
                RateBps::from_minor_units(50_000).expect("realized"),
                2,
            )
            .expect("transition");
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "TRANSITIONED");
        assert_eq!(response["instrumentId"], expected.instrument_id());
        assert_eq!(response["impactStateHash"], expected.impact_state_hash());
        assert_eq!(
            response["inventoryPressureBps"],
            expected.inventory_pressure_bps().minor_units()
        );
        assert_eq!(response["diagnosticCode"], Value::Null);
    }

    #[test]
    fn abi108_fails_closed_for_unknown_fields_and_bad_policy_hash() {
        let mut unknown = request();
        unknown["extra"] = json!(true);
        let rejected: Value =
            serde_json::from_str(&evaluate_json(&unknown.to_string())).expect("response JSON");
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-FILL-IMPACT-REQUEST");
        assert_eq!(rejected["impactStateHash"], Value::Null);

        let mut bad_hash = request();
        bad_hash["policy"]["policyHash"] =
            json!("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        let rejected: Value =
            serde_json::from_str(&evaluate_json(&bad_hash.to_string())).expect("response JSON");
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-FILL-IMPACT-POLICY");
        assert_eq!(rejected["stateVersion"], Value::Null);
    }
}
