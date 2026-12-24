//! 参与者资金流默认策略的无状态 ABI。
//!
//! 职责：严格解析空请求，调用 `sxb-application` 返回默认策略字段和规范哈希。
//! 边界：不读取运行时句柄、游戏 API、账户、订单、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    default_participant_flow_policy, ParticipantFlowPolicyErrorV1,
    ParticipantFlowPolicyProjectionV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct DefaultPolicyRequest {}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DefaultPolicyResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    policy: Option<PolicyView>,
}

impl DefaultPolicyResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            policy: None,
        }
    }

    fn resolved(policy: PolicyView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RESOLVED",
            diagnostic_code: None,
            policy: Some(policy),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PolicyView {
    schema_version: u32,
    canonical_encoding_version: u32,
    participant_policy_version: i64,
    model_version: String,
    retail_sentiment_weight_ppm: i64,
    institution_rebalance_weight_ppm: i64,
    faction_activation_weight_ppm: i64,
    retail_pressure_weight_bps: i64,
    institution_pressure_weight_bps: i64,
    faction_pressure_weight_bps: i64,
    pressure_cap_bps: i64,
    base_liquidity_stress_ppm: i64,
    retail_stress_weight_ppm: i64,
    institution_stress_weight_ppm: i64,
    faction_stress_weight_ppm: i64,
    stress_cap_ppm: i64,
    institution_rebalance_rate_cap_ppm: i64,
    faction_budget_cap_units: i64,
    external_flow_influence_ppm: i64,
    policy_hash: String,
}

impl From<ParticipantFlowPolicyProjectionV1> for PolicyView {
    fn from(value: ParticipantFlowPolicyProjectionV1) -> Self {
        Self {
            schema_version: value.schema_version,
            canonical_encoding_version: value.canonical_encoding_version,
            participant_policy_version: value.participant_policy_version,
            model_version: value.model_version,
            retail_sentiment_weight_ppm: value.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: value.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: value.faction_activation_weight_ppm,
            retail_pressure_weight_bps: value.retail_pressure_weight_bps,
            institution_pressure_weight_bps: value.institution_pressure_weight_bps,
            faction_pressure_weight_bps: value.faction_pressure_weight_bps,
            pressure_cap_bps: value.pressure_cap_bps,
            base_liquidity_stress_ppm: value.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: value.retail_stress_weight_ppm,
            institution_stress_weight_ppm: value.institution_stress_weight_ppm,
            faction_stress_weight_ppm: value.faction_stress_weight_ppm,
            stress_cap_ppm: value.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: value.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: value.faction_budget_cap_units,
            external_flow_influence_ppm: value.external_flow_influence_ppm,
            policy_hash: value.policy_hash,
        }
    }
}

fn default_typed(_request: DefaultPolicyRequest) -> DefaultPolicyResponse {
    match default_participant_flow_policy() {
        Ok(policy) => DefaultPolicyResponse::resolved(policy.into()),
        Err(error) => DefaultPolicyResponse::invalid(diagnostic_code(error)),
    }
}

#[cfg(test)]
pub(crate) fn default_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(DefaultPolicyResponse::invalid(
            "SXB-PARTICIPANT-FLOW-POLICY-CAPACITY",
        ));
    }
    let Ok(value) = serde_json::from_str::<serde_json::Value>(source) else {
        return serialize(DefaultPolicyResponse::invalid(
            "SXB-PARTICIPANT-FLOW-POLICY-REQUEST",
        ));
    };
    if !value.is_object() || serde_json::from_value::<DefaultPolicyRequest>(value).is_err() {
        return serialize(DefaultPolicyResponse::invalid(
            "SXB-PARTICIPANT-FLOW-POLICY-REQUEST",
        ));
    }
    match default_participant_flow_policy() {
        Ok(policy) => serialize(DefaultPolicyResponse::resolved(policy.into())),
        Err(error) => serialize(DefaultPolicyResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ParticipantFlowPolicyErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: DefaultPolicyResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-FLOW-POLICY-SERIALIZE\",\"policy\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_flow_policy.rs
#[path = "wire_generated/live_runtime_participant_flow_policy.rs"]
mod _sxb_wire_generated_live_runtime_participant_flow_policy;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_flow_policy::*;
// @sxb-wire-bindings-end live_runtime_participant_flow_policy.rs

#[cfg(test)]
mod tests {
    use super::default_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn returns_frozen_default_policy_hash() {
        let response = parse(&default_json("{}"));
        assert_eq!(response["status"], "RESOLVED");
        let policy = &response["policy"];
        assert_eq!(policy["schemaVersion"], 1);
        assert_eq!(policy["canonicalEncodingVersion"], 1);
        assert_eq!(policy["participantPolicyVersion"], 2);
        assert_eq!(policy["modelVersion"], "participant-flow-v2");
        assert_eq!(
            policy["policyHash"],
            "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d"
        );
    }

    #[test]
    fn unknown_fields_and_non_objects_fail_closed() {
        let extra = parse(&default_json("{\"extra\":true}"));
        assert_eq!(
            extra["diagnosticCode"],
            "SXB-PARTICIPANT-FLOW-POLICY-REQUEST"
        );
        let array = parse(&default_json("[]"));
        assert_eq!(
            array["diagnosticCode"],
            "SXB-PARTICIPANT-FLOW-POLICY-REQUEST"
        );
    }
}
