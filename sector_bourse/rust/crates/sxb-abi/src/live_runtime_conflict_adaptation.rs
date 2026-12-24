//! 冲突适应状态机的无状态 ABI。
//!
//! 职责：严格解析初始化或推进请求，调用 `sxb-application` 返回下一日冲突状态。
//! 边界：不读取运行时句柄、游戏 API、账户、订单、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    advance_conflict_adaptation, initialize_conflict_adaptation, ConflictAdaptationErrorV1,
    ConflictAdaptationPolicyFactV1, ConflictAdaptationProjectionV1, ConflictAdaptationStateFactV1,
    ConflictPublicSignalFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum ConflictAdaptationRequest {
    Initialize {
        policy: PolicyRequest,
        instrument_id: String,
        day_id: i64,
        signals: Vec<SignalRequest>,
    },
    Advance {
        previous: StateRequest,
        policy: PolicyRequest,
        day_id: i64,
        signals: Vec<SignalRequest>,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    policy_hash: String,
    background_risk_weight_bps: i64,
    material_damage_weight_bps: i64,
    adaptation_gain_ppm: i64,
    adaptation_decay_ppm: i64,
    fatigue_gain_ppm: i64,
    fatigue_decay_ppm: i64,
    maximum_expected_war_risk_bps: i64,
    maximum_applied_damage_sources: i64,
}

impl From<PolicyRequest> for ConflictAdaptationPolicyFactV1 {
    fn from(value: PolicyRequest) -> Self {
        Self {
            policy_hash: value.policy_hash,
            background_risk_weight_bps: value.background_risk_weight_bps,
            material_damage_weight_bps: value.material_damage_weight_bps,
            adaptation_gain_ppm: value.adaptation_gain_ppm,
            adaptation_decay_ppm: value.adaptation_decay_ppm,
            fatigue_gain_ppm: value.fatigue_gain_ppm,
            fatigue_decay_ppm: value.fatigue_decay_ppm,
            maximum_expected_war_risk_bps: value.maximum_expected_war_risk_bps,
            maximum_applied_damage_sources: value.maximum_applied_damage_sources,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct StateRequest {
    instrument_id: String,
    day_id: i64,
    state_version: i64,
    policy_hash: String,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    applied_damage_source_hashes: Vec<String>,
}

impl From<StateRequest> for ConflictAdaptationStateFactV1 {
    fn from(value: StateRequest) -> Self {
        Self {
            instrument_id: value.instrument_id,
            day_id: value.day_id,
            state_version: value.state_version,
            policy_hash: value.policy_hash,
            war_intensity_ppm: value.war_intensity_ppm,
            expected_war_risk_bps: value.expected_war_risk_bps,
            war_adaptation_ppm: value.war_adaptation_ppm,
            war_fatigue_ppm: value.war_fatigue_ppm,
            material_damage_surprise_bps: value.material_damage_surprise_bps,
            applied_damage_source_hashes: value.applied_damage_source_hashes,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    recovery: bool,
    source_id: String,
    source_day: i64,
    expires_after_days: i64,
    pressure_delta_bps: i64,
    source_weight_ppm: i64,
    capacity_loss_ppm: Option<i64>,
    output_loss_ppm: Option<i64>,
    route_disruption_ppm: Option<i64>,
    market_access_loss_ppm: Option<i64>,
    expected_damage_bps: Option<i64>,
    war_intensity_ppm: Option<i64>,
}

impl From<SignalRequest> for ConflictPublicSignalFactV1 {
    fn from(value: SignalRequest) -> Self {
        Self {
            recovery: value.recovery,
            source_id: value.source_id,
            source_day: value.source_day,
            expires_after_days: value.expires_after_days,
            pressure_delta_bps: value.pressure_delta_bps,
            source_weight_ppm: value.source_weight_ppm,
            capacity_loss_ppm: value.capacity_loss_ppm,
            output_loss_ppm: value.output_loss_ppm,
            route_disruption_ppm: value.route_disruption_ppm,
            market_access_loss_ppm: value.market_access_loss_ppm,
            expected_damage_bps: value.expected_damage_bps,
            war_intensity_ppm: value.war_intensity_ppm,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConflictAdaptationResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    state: Option<StateView>,
}

impl ConflictAdaptationResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            state: None,
        }
    }

    fn projected(state: StateView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            state: Some(state),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct StateView {
    instrument_id: String,
    day_id: i64,
    state_version: i64,
    policy_hash: String,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    applied_damage_source_hashes: Vec<String>,
}

impl From<ConflictAdaptationProjectionV1> for StateView {
    fn from(value: ConflictAdaptationProjectionV1) -> Self {
        Self {
            instrument_id: value.instrument_id,
            day_id: value.day_id,
            state_version: value.state_version,
            policy_hash: value.policy_hash,
            war_intensity_ppm: value.war_intensity_ppm,
            expected_war_risk_bps: value.expected_war_risk_bps,
            war_adaptation_ppm: value.war_adaptation_ppm,
            war_fatigue_ppm: value.war_fatigue_ppm,
            material_damage_surprise_bps: value.material_damage_surprise_bps,
            applied_damage_source_hashes: value.applied_damage_source_hashes,
        }
    }
}

fn project_typed(request: ConflictAdaptationRequest) -> ConflictAdaptationResponse {
    let serialize = |value: ConflictAdaptationResponse| value;
    let result = match request {
        ConflictAdaptationRequest::Initialize {
            policy,
            instrument_id,
            day_id,
            signals,
        } => {
            let policy = policy.into();
            let signals = signals.into_iter().map(Into::into).collect::<Vec<_>>();
            initialize_conflict_adaptation(&policy, &instrument_id, day_id, &signals)
        }
        ConflictAdaptationRequest::Advance {
            previous,
            policy,
            day_id,
            signals,
        } => {
            let previous = previous.into();
            let policy = policy.into();
            let signals = signals.into_iter().map(Into::into).collect::<Vec<_>>();
            advance_conflict_adaptation(&previous, &policy, day_id, &signals)
        }
    };
    match result {
        Ok(state) => serialize(ConflictAdaptationResponse::projected(state.into())),
        Err(error) => serialize(ConflictAdaptationResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ConflictAdaptationResponse::invalid("SXB-CONFLICT-CAPACITY"));
    }
    let request: ConflictAdaptationRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(ConflictAdaptationResponse::invalid("SXB-CONFLICT-REQUEST"));
        }
    };
    let result = match request {
        ConflictAdaptationRequest::Initialize {
            policy,
            instrument_id,
            day_id,
            signals,
        } => {
            let policy = policy.into();
            let signals = signals.into_iter().map(Into::into).collect::<Vec<_>>();
            initialize_conflict_adaptation(&policy, &instrument_id, day_id, &signals)
        }
        ConflictAdaptationRequest::Advance {
            previous,
            policy,
            day_id,
            signals,
        } => {
            let previous = previous.into();
            let policy = policy.into();
            let signals = signals.into_iter().map(Into::into).collect::<Vec<_>>();
            advance_conflict_adaptation(&previous, &policy, day_id, &signals)
        }
    };
    match result {
        Ok(state) => serialize(ConflictAdaptationResponse::projected(state.into())),
        Err(error) => serialize(ConflictAdaptationResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ConflictAdaptationErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: ConflictAdaptationResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-CONFLICT-SERIALIZE\",\"state\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_conflict_adaptation.rs
#[path = "wire_generated/live_runtime_conflict_adaptation.rs"]
mod _sxb_wire_generated_live_runtime_conflict_adaptation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_conflict_adaptation::*;
// @sxb-wire-bindings-end live_runtime_conflict_adaptation.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::{json, Value};

    const POLICY_HASH: &str = "e7a5582e058535a0d44036c630ba52be56e58ae38074b96c362838cd57d64fd2";
    const DAMAGE_A_HASH: &str = "8c4e8bea1284ba04c6634a7247b3f4610e490411b1e9d56e71b8006a673e6299";
    const DAMAGE_B_HASH: &str = "a790c1ffc77e429fbacce251b8bf71593fd091b192bf5d68cf1d6d3748d8b5d2";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn policy(maximum_applied_damage_sources: i64) -> Value {
        json!({
            "policyHash": POLICY_HASH,
            "backgroundRiskWeightBps": 25_000_000_i64,
            "materialDamageWeightBps": 100_000_000_i64,
            "adaptationGainPpm": 10_000_i64,
            "adaptationDecayPpm": 20_000_i64,
            "fatigueGainPpm": 5_000_i64,
            "fatigueDecayPpm": 10_000_i64,
            "maximumExpectedWarRiskBps": 30_000_000_i64,
            "maximumAppliedDamageSources": maximum_applied_damage_sources
        })
    }

    fn state(
        day_id: i64,
        state_version: i64,
        expected_war_risk_bps: i64,
        war_intensity_ppm: i64,
        war_adaptation_ppm: i64,
        war_fatigue_ppm: i64,
        applied_damage_source_hashes: &[&str],
    ) -> Value {
        json!({
            "instrumentId": "equity:a",
            "dayId": day_id,
            "stateVersion": state_version,
            "policyHash": POLICY_HASH,
            "warIntensityPpm": war_intensity_ppm,
            "expectedWarRiskBps": expected_war_risk_bps,
            "warAdaptationPpm": war_adaptation_ppm,
            "warFatiguePpm": war_fatigue_ppm,
            "materialDamageSurpriseBps": if day_id == 0 { 0_i64 } else { 15_014_000_i64 },
            "appliedDamageSourceHashes": applied_damage_source_hashes
        })
    }

    fn war(source_id: &str, source_day: i64, expires_after_days: i64) -> Value {
        json!({
            "recovery": false,
            "sourceId": source_id,
            "sourceDay": source_day,
            "expiresAfterDays": expires_after_days,
            "pressureDeltaBps": 0_i64,
            "sourceWeightPpm": 250_000_i64,
            "capacityLossPpm": null,
            "outputLossPpm": null,
            "routeDisruptionPpm": null,
            "marketAccessLossPpm": null,
            "expectedDamageBps": null,
            "warIntensityPpm": 800_000_i64
        })
    }

    fn damage(source_id: &str, source_day: i64, expires_after_days: i64) -> Value {
        json!({
            "recovery": false,
            "sourceId": source_id,
            "sourceDay": source_day,
            "expiresAfterDays": expires_after_days,
            "pressureDeltaBps": -5_000_000_i64,
            "sourceWeightPpm": 1_000_000_i64,
            "capacityLossPpm": 400_000_i64,
            "outputLossPpm": 500_000_i64,
            "routeDisruptionPpm": 300_000_i64,
            "marketAccessLossPpm": 200_000_i64,
            "expectedDamageBps": 15_000_000_i64,
            "warIntensityPpm": null
        })
    }

    #[test]
    fn initialize_and_advance_match_java_vectors() {
        let initialized = parse(&project_json(
            &json!({
                "operation": "INITIALIZE",
                "policy": policy(64),
                "instrumentId": "equity:a",
                "dayId": 1_i64,
                "signals": [damage("damage-a", 1, 5), war("war-a-1", 1, 1)]
            })
            .to_string(),
        ));
        assert_eq!(initialized["status"], "PROJECTED");
        assert_eq!(initialized["state"]["dayId"], 1);
        assert_eq!(initialized["state"]["stateVersion"], 1);
        assert_eq!(initialized["state"]["warIntensityPpm"], 800_000);
        assert_eq!(initialized["state"]["expectedWarRiskBps"], 15_015_970);
        assert_eq!(initialized["state"]["warAdaptationPpm"], 10_000);
        assert_eq!(initialized["state"]["warFatiguePpm"], 5_000);
        assert_eq!(
            initialized["state"]["materialDamageSurpriseBps"],
            15_014_000
        );
        assert_eq!(
            initialized["state"]["appliedDamageSourceHashes"],
            json!([DAMAGE_A_HASH])
        );

        let advanced = parse(&project_json(
            &json!({
                "operation": "ADVANCE",
                "previous": state(
                    1,
                    1,
                    15_015_970,
                    800_000,
                    10_000,
                    5_000,
                    &[DAMAGE_A_HASH]
                ),
                "policy": policy(64),
                "dayId": 2_i64,
                "signals": [damage("damage-a", 1, 5), war("war-a-2", 2, 1)]
            })
            .to_string(),
        ));
        assert_eq!(advanced["status"], "PROJECTED");
        assert_eq!(advanced["state"]["dayId"], 2);
        assert_eq!(advanced["state"]["stateVersion"], 2);
        assert_eq!(advanced["state"]["expectedWarRiskBps"], 1_940);
        assert_eq!(advanced["state"]["warAdaptationPpm"], 20_000);
        assert_eq!(advanced["state"]["warFatiguePpm"], 10_000);
        assert_eq!(advanced["state"]["materialDamageSurpriseBps"], 0);
        assert_eq!(
            advanced["state"]["appliedDamageSourceHashes"],
            json!([DAMAGE_A_HASH])
        );
    }

    #[test]
    fn capacity_overflow_backward_day_and_invalid_order_fail_closed() {
        let capacity = parse(&project_json(
            &json!({
                "operation": "ADVANCE",
                "previous": state(1, 1, 0, 0, 0, 0, &[DAMAGE_A_HASH]),
                "policy": policy(1),
                "dayId": 2_i64,
                "signals": [damage("damage-b", 2, 1)]
            })
            .to_string(),
        ));
        assert_eq!(capacity["diagnosticCode"], "SXB-CONFLICT-CAPACITY");
        assert!(capacity["state"].is_null());

        let overflow = parse(&project_json(
            &json!({
                "operation": "ADVANCE",
                "previous": state(0, i64::MAX, 0, 0, 0, 0, &[]),
                "policy": policy(64),
                "dayId": 1_i64,
                "signals": []
            })
            .to_string(),
        ));
        assert_eq!(overflow["diagnosticCode"], "SXB-CONFLICT-OVERFLOW");

        let backward = parse(&project_json(
            &json!({
                "operation": "ADVANCE",
                "previous": state(2, 2, 0, 0, 0, 0, &[]),
                "policy": policy(64),
                "dayId": 2_i64,
                "signals": []
            })
            .to_string(),
        ));
        assert_eq!(backward["diagnosticCode"], "SXB-CONFLICT-INPUT");

        let unordered = parse(&project_json(
            &json!({
                "operation": "ADVANCE",
                "previous": state(1, 1, 0, 0, 0, 0, &[DAMAGE_B_HASH, DAMAGE_A_HASH]),
                "policy": policy(64),
                "dayId": 2_i64,
                "signals": []
            })
            .to_string(),
        ));
        assert_eq!(unordered["diagnosticCode"], "SXB-CONFLICT-INPUT");
    }

    #[test]
    fn unknown_fields_and_wrong_types_are_request_failures() {
        let extra = parse(&project_json(
            &json!({
                "operation": "INITIALIZE",
                "policy": policy(64),
                "instrumentId": "equity:a",
                "dayId": 1_i64,
                "signals": [],
                "extra": true
            })
            .to_string(),
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-CONFLICT-REQUEST");

        let wrong_type = parse(&project_json(
            r#"{"operation":"INITIALIZE","policy":{},"instrumentId":"equity:a","dayId":"1","signals":[]}"#,
        ));
        assert_eq!(wrong_type["diagnosticCode"], "SXB-CONFLICT-REQUEST");
    }
}
