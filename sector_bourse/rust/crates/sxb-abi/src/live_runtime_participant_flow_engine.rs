//! 参与者单 tick 流投影的无状态 ABI。
//!
//! 职责：严格解析开盘参与度、状态、策略与可选事件，调用 `sxb-application` 返回流指标。
//! 边界：不读取运行时句柄、游戏 API、账户、订单、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowMetricsV1,
    ParticipantFlowOpenFactV1, ParticipantFlowPolicyFactV1, ParticipantFlowProjectionErrorV1,
    ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FlowRequest {
    open: OpenRequest,
    state: StateRequest,
    policy: PolicyRequest,
    event: Option<EventRequest>,
    tick: i64,
    synthetic_activity_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OpenRequest {
    input_hash: String,
    instrument_id: String,
    day_id: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct StateRequest {
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    institution_rebalance_rate_ppm: i64,
    faction_budget_units: i64,
    faction_strategic_target_ppm: i64,
    faction_strategic_pressure_bps: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    policy_hash: String,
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
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EventRequest {
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FlowResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    metrics: Option<MetricsView>,
}

impl FlowResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            metrics: None,
        }
    }

    fn projected(metrics: MetricsView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            metrics: Some(metrics),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MetricsView {
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    flow_pressure_bps: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    coverage_id: String,
    event_input_count: i64,
}

impl From<ParticipantFlowMetricsV1> for MetricsView {
    fn from(value: ParticipantFlowMetricsV1) -> Self {
        Self {
            retail_flow_ppm: value.retail_flow_ppm,
            institution_flow_ppm: value.institution_flow_ppm,
            faction_flow_ppm: value.faction_flow_ppm,
            retail_participation_ppm: value.retail_participation_ppm,
            institution_participation_ppm: value.institution_participation_ppm,
            faction_participation_ppm: value.faction_participation_ppm,
            flow_pressure_bps: value.flow_pressure_bps,
            attention_ppm: value.attention_ppm,
            liquidity_stress_ppm: value.liquidity_stress_ppm,
            coverage_id: value.coverage_id,
            event_input_count: value.event_input_count,
        }
    }
}

fn project_typed(request: FlowRequest) -> FlowResponse {
    let serialize = |value: FlowResponse| value;
    let fact = ParticipantFlowProjectionFactV1 {
        open: ParticipantFlowOpenFactV1 {
            input_hash: request.open.input_hash,
            instrument_id: request.open.instrument_id,
            day_id: request.open.day_id,
            retail_participation_ppm: request.open.retail_participation_ppm,
            institution_participation_ppm: request.open.institution_participation_ppm,
            faction_participation_ppm: request.open.faction_participation_ppm,
        },
        state: ParticipantFlowStateFactV1 {
            retail_attention_ppm: request.state.retail_attention_ppm,
            retail_sentiment_ppm: request.state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: request.state.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: request.state.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: request.state.institution_rebalance_rate_ppm,
            faction_budget_units: request.state.faction_budget_units,
            faction_strategic_target_ppm: request.state.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: request.state.faction_strategic_pressure_bps,
        },
        policy: ParticipantFlowPolicyFactV1 {
            policy_hash: request.policy.policy_hash,
            retail_sentiment_weight_ppm: request.policy.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: request.policy.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: request.policy.faction_activation_weight_ppm,
            retail_pressure_weight_bps: request.policy.retail_pressure_weight_bps,
            institution_pressure_weight_bps: request.policy.institution_pressure_weight_bps,
            faction_pressure_weight_bps: request.policy.faction_pressure_weight_bps,
            pressure_cap_bps: request.policy.pressure_cap_bps,
            base_liquidity_stress_ppm: request.policy.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: request.policy.retail_stress_weight_ppm,
            institution_stress_weight_ppm: request.policy.institution_stress_weight_ppm,
            faction_stress_weight_ppm: request.policy.faction_stress_weight_ppm,
            stress_cap_ppm: request.policy.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: request.policy.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: request.policy.faction_budget_cap_units,
        },
        event: request.event.map(|event| ParticipantFlowEventFactV1 {
            attention_delta_ppm: event.attention_delta_ppm,
            pressure_delta_bps: event.pressure_delta_bps,
            faction_activation_ppm: event.faction_activation_ppm,
        }),
        tick: request.tick,
        synthetic_activity_units: request.synthetic_activity_units,
    };
    match project_participant_flow(&fact) {
        Ok(metrics) => serialize(FlowResponse::projected(metrics.into())),
        Err(error) => serialize(FlowResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(FlowResponse::invalid("SXB-PARTICIPANT-FLOW-CAPACITY"));
    }
    let request: FlowRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(FlowResponse::invalid("SXB-PARTICIPANT-FLOW-REQUEST"));
        }
    };
    let fact = ParticipantFlowProjectionFactV1 {
        open: ParticipantFlowOpenFactV1 {
            input_hash: request.open.input_hash,
            instrument_id: request.open.instrument_id,
            day_id: request.open.day_id,
            retail_participation_ppm: request.open.retail_participation_ppm,
            institution_participation_ppm: request.open.institution_participation_ppm,
            faction_participation_ppm: request.open.faction_participation_ppm,
        },
        state: ParticipantFlowStateFactV1 {
            retail_attention_ppm: request.state.retail_attention_ppm,
            retail_sentiment_ppm: request.state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: request.state.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: request.state.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: request.state.institution_rebalance_rate_ppm,
            faction_budget_units: request.state.faction_budget_units,
            faction_strategic_target_ppm: request.state.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: request.state.faction_strategic_pressure_bps,
        },
        policy: ParticipantFlowPolicyFactV1 {
            policy_hash: request.policy.policy_hash,
            retail_sentiment_weight_ppm: request.policy.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: request.policy.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: request.policy.faction_activation_weight_ppm,
            retail_pressure_weight_bps: request.policy.retail_pressure_weight_bps,
            institution_pressure_weight_bps: request.policy.institution_pressure_weight_bps,
            faction_pressure_weight_bps: request.policy.faction_pressure_weight_bps,
            pressure_cap_bps: request.policy.pressure_cap_bps,
            base_liquidity_stress_ppm: request.policy.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: request.policy.retail_stress_weight_ppm,
            institution_stress_weight_ppm: request.policy.institution_stress_weight_ppm,
            faction_stress_weight_ppm: request.policy.faction_stress_weight_ppm,
            stress_cap_ppm: request.policy.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: request.policy.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: request.policy.faction_budget_cap_units,
        },
        event: request.event.map(|event| ParticipantFlowEventFactV1 {
            attention_delta_ppm: event.attention_delta_ppm,
            pressure_delta_bps: event.pressure_delta_bps,
            faction_activation_ppm: event.faction_activation_ppm,
        }),
        tick: request.tick,
        synthetic_activity_units: request.synthetic_activity_units,
    };
    match project_participant_flow(&fact) {
        Ok(metrics) => serialize(FlowResponse::projected(metrics.into())),
        Err(error) => serialize(FlowResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ParticipantFlowProjectionErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: FlowResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-FLOW-SERIALIZE\",\"metrics\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_flow_engine.rs
#[path = "wire_generated/live_runtime_participant_flow_engine.rs"]
mod _sxb_wire_generated_live_runtime_participant_flow_engine;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_flow_engine::*;
// @sxb-wire-bindings-end live_runtime_participant_flow_engine.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn request(event: &str) -> String {
        format!(
            "{{\"open\":{{\"inputHash\":\"5e321f033676{}\",\
             \"instrumentId\":\"stock-001\",\"dayId\":0,\
             \"retailParticipationPpm\":300000,\
             \"institutionParticipationPpm\":400000,\
             \"factionParticipationPpm\":100000}},\
             \"state\":{{\"retailAttentionPpm\":600000,\
             \"retailSentimentPpm\":400000,\
             \"institutionValuationGapPpm\":-200000,\
             \"institutionTargetExposurePpm\":800000,\
             \"institutionRebalanceRatePpm\":0,\"factionBudgetUnits\":5000,\
             \"factionStrategicTargetPpm\":750000,\
             \"factionStrategicPressureBps\":25000}},\
             \"policy\":{{\"policyHash\":\
             \"02e6479b5a6bb2235adff698a8fd4c096886a41dd5a0673dc64e6a3d417b0ea3\",\
             \"retailSentimentWeightPpm\":500000,\
             \"institutionRebalanceWeightPpm\":800000,\
             \"factionActivationWeightPpm\":700000,\
             \"retailPressureWeightBps\":5000,\
             \"institutionPressureWeightBps\":4000,\
             \"factionPressureWeightBps\":3000,\"pressureCapBps\":100000,\
             \"baseLiquidityStressPpm\":50000,\"retailStressWeightPpm\":200000,\
             \"institutionStressWeightPpm\":250000,\
             \"factionStressWeightPpm\":150000,\"stressCapPpm\":900000,\
             \"institutionRebalanceRateCapPpm\":100000,\
             \"factionBudgetCapUnits\":10000}},\
             \"event\":{event},\"tick\":2,\"syntheticActivityUnits\":1000000}}",
            "0".repeat(52)
        )
    }

    #[test]
    fn matches_java_baseline_and_event_vectors() {
        let baseline = parse(&project_json(&request("null")));
        assert_eq!(baseline["status"], "PROJECTED");
        let metrics = &baseline["metrics"];
        assert_eq!(metrics["retailFlowPpm"], 179_316);
        assert_eq!(metrics["institutionFlowPpm"], 23_957);
        assert_eq!(metrics["factionFlowPpm"], 0);
        assert_eq!(metrics["flowPressureBps"], 993);
        assert_eq!(metrics["attentionPpm"], 600_629);
        assert_eq!(metrics["liquidityStressPpm"], 91_852);
        assert_eq!(metrics["coverageId"], "coverage-5e321f033676-2");
        assert_eq!(metrics["eventInputCount"], 0);

        let active = parse(&project_json(&request(
            "{\"attentionDeltaPpm\":50000,\"pressureDeltaBps\":10000,\
             \"factionActivationPpm\":1000000}",
        )));
        let metrics = &active["metrics"];
        assert_eq!(metrics["factionFlowPpm"], 876);
        assert_eq!(metrics["factionParticipationPpm"], 100_043);
        assert_eq!(metrics["flowPressureBps"], 10_996);
        assert_eq!(metrics["attentionPpm"], 650_629);
        assert_eq!(metrics["liquidityStressPpm"], 92_083);
        assert_eq!(metrics["eventInputCount"], 1);
    }

    #[test]
    fn unknown_fields_and_invalid_tick_fail_closed() {
        let unknown = parse(&project_json(
            &request("null").replace("\"tick\":2", "\"tick\":2,\"extra\":true"),
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-PARTICIPANT-FLOW-REQUEST");
        let invalid = parse(&project_json(
            &request("null").replace("\"tick\":2", "\"tick\":-1"),
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-PARTICIPANT-FLOW-INPUT");
        assert!(invalid["metrics"].is_null());
    }
}
