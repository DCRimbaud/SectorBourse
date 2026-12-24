//! 参与者收盘日累积的无状态 ABI。
//!
//! 职责：严格解析开盘状态、策略与有序 tick 条目，调用 `sxb-application` 返回下一日状态。
//! 边界：不读取运行时句柄、游戏 API、市场、账户、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    accumulate_participant_day, ParticipantDayAccumulatedStateV1,
    ParticipantDayAccumulationEntryFactV1, ParticipantDayAccumulationErrorV1,
    ParticipantDayAccumulationOpeningStateFactV1, ParticipantDayAccumulationPolicyFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AccumulationRequest {
    opening: OpeningRequest,
    policy: PolicyRequest,
    entries: Vec<EntryRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OpeningRequest {
    instrument_id: String,
    day_id: i64,
    state_version: i64,
    source_generation: String,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    institution_rebalance_rate_ppm: i64,
    faction_budget_units: i64,
    faction_strategic_target_ppm: i64,
    faction_strategic_pressure_bps: i64,
    external_savings_rate_ppm: i64,
    external_withdrawal_rate_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    participant_model_version: String,
    external_flow_influence_ppm: i64,
    institution_rebalance_rate_cap_ppm: i64,
    faction_budget_cap_units: i64,
    policy_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EntryRequest {
    attention_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    event_pressure_delta_bps: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccumulationResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    state: Option<StateView>,
}

impl AccumulationResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            state: None,
        }
    }

    fn accumulated(state: StateView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "ACCUMULATED",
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
    participant_model_version: String,
    source_generation: String,
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    institution_rebalance_rate_ppm: i64,
    faction_budget_units: i64,
    faction_strategic_target_ppm: i64,
    faction_strategic_pressure_bps: i64,
    external_savings_rate_ppm: i64,
    external_withdrawal_rate_ppm: i64,
    policy_hash: String,
}

impl From<ParticipantDayAccumulatedStateV1> for StateView {
    fn from(value: ParticipantDayAccumulatedStateV1) -> Self {
        Self {
            instrument_id: value.instrument_id,
            day_id: value.day_id,
            state_version: value.state_version,
            participant_model_version: value.participant_model_version,
            source_generation: value.source_generation,
            retail_attention_ppm: value.retail_attention_ppm,
            retail_sentiment_ppm: value.retail_sentiment_ppm,
            institution_valuation_gap_ppm: value.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: value.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: value.institution_rebalance_rate_ppm,
            faction_budget_units: value.faction_budget_units,
            faction_strategic_target_ppm: value.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: value.faction_strategic_pressure_bps,
            external_savings_rate_ppm: value.external_savings_rate_ppm,
            external_withdrawal_rate_ppm: value.external_withdrawal_rate_ppm,
            policy_hash: value.policy_hash,
        }
    }
}

fn accumulate_typed(request: AccumulationRequest) -> AccumulationResponse {
    let serialize = |value: AccumulationResponse| value;
    let opening = ParticipantDayAccumulationOpeningStateFactV1 {
        instrument_id: request.opening.instrument_id,
        day_id: request.opening.day_id,
        state_version: request.opening.state_version,
        source_generation: request.opening.source_generation,
        retail_sentiment_ppm: request.opening.retail_sentiment_ppm,
        institution_valuation_gap_ppm: request.opening.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: request.opening.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: request.opening.institution_rebalance_rate_ppm,
        faction_budget_units: request.opening.faction_budget_units,
        faction_strategic_target_ppm: request.opening.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: request.opening.faction_strategic_pressure_bps,
        external_savings_rate_ppm: request.opening.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: request.opening.external_withdrawal_rate_ppm,
    };
    let policy = ParticipantDayAccumulationPolicyFactV1 {
        participant_model_version: request.policy.participant_model_version,
        external_flow_influence_ppm: request.policy.external_flow_influence_ppm,
        institution_rebalance_rate_cap_ppm: request.policy.institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units: request.policy.faction_budget_cap_units,
        policy_hash: request.policy.policy_hash,
    };
    let entries = request
        .entries
        .into_iter()
        .map(|entry| ParticipantDayAccumulationEntryFactV1 {
            attention_ppm: entry.attention_ppm,
            institution_flow_ppm: entry.institution_flow_ppm,
            faction_flow_ppm: entry.faction_flow_ppm,
            event_pressure_delta_bps: entry.event_pressure_delta_bps,
        })
        .collect::<Vec<_>>();
    match accumulate_participant_day(&opening, &policy, &entries) {
        Ok(state) => serialize(AccumulationResponse::accumulated(state.into())),
        Err(error) => serialize(AccumulationResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn accumulate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(AccumulationResponse::invalid(
            "SXB-PARTICIPANT-DAY-CAPACITY",
        ));
    }
    let request: AccumulationRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(AccumulationResponse::invalid("SXB-PARTICIPANT-DAY-REQUEST"));
        }
    };
    let opening = ParticipantDayAccumulationOpeningStateFactV1 {
        instrument_id: request.opening.instrument_id,
        day_id: request.opening.day_id,
        state_version: request.opening.state_version,
        source_generation: request.opening.source_generation,
        retail_sentiment_ppm: request.opening.retail_sentiment_ppm,
        institution_valuation_gap_ppm: request.opening.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: request.opening.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: request.opening.institution_rebalance_rate_ppm,
        faction_budget_units: request.opening.faction_budget_units,
        faction_strategic_target_ppm: request.opening.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: request.opening.faction_strategic_pressure_bps,
        external_savings_rate_ppm: request.opening.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: request.opening.external_withdrawal_rate_ppm,
    };
    let policy = ParticipantDayAccumulationPolicyFactV1 {
        participant_model_version: request.policy.participant_model_version,
        external_flow_influence_ppm: request.policy.external_flow_influence_ppm,
        institution_rebalance_rate_cap_ppm: request.policy.institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units: request.policy.faction_budget_cap_units,
        policy_hash: request.policy.policy_hash,
    };
    let entries = request
        .entries
        .into_iter()
        .map(|entry| ParticipantDayAccumulationEntryFactV1 {
            attention_ppm: entry.attention_ppm,
            institution_flow_ppm: entry.institution_flow_ppm,
            faction_flow_ppm: entry.faction_flow_ppm,
            event_pressure_delta_bps: entry.event_pressure_delta_bps,
        })
        .collect::<Vec<_>>();
    match accumulate_participant_day(&opening, &policy, &entries) {
        Ok(state) => serialize(AccumulationResponse::accumulated(state.into())),
        Err(error) => serialize(AccumulationResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ParticipantDayAccumulationErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: AccumulationResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-DAY-SERIALIZE\",\"state\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_day_accumulator.rs
#[path = "wire_generated/live_runtime_participant_day_accumulator.rs"]
mod _sxb_wire_generated_live_runtime_participant_day_accumulator;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_day_accumulator::*;
// @sxb-wire-bindings-end live_runtime_participant_day_accumulator.rs

#[cfg(test)]
mod tests {
    use super::accumulate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn request(entries: &str) -> String {
        format!(
            "{{\"opening\":{{\"instrumentId\":\"stock-001\",\"dayId\":0,\
             \"stateVersion\":0,\"sourceGeneration\":\"0000000001\",\
             \"retailSentimentPpm\":400000,\"institutionValuationGapPpm\":-200000,\
             \"institutionTargetExposurePpm\":800000,\
             \"institutionRebalanceRatePpm\":100000,\"factionBudgetUnits\":10000,\
             \"factionStrategicTargetPpm\":750000,\
             \"factionStrategicPressureBps\":25000,\
             \"externalSavingsRatePpm\":200000,\
             \"externalWithdrawalRatePpm\":50000}},\
             \"policy\":{{\"participantModelVersion\":\"participant-flow-v1\",\
             \"externalFlowInfluencePpm\":500000,\
             \"institutionRebalanceRateCapPpm\":100000,\
             \"factionBudgetCapUnits\":10000,\
             \"policyHash\":\"fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a\"}},\
             \"entries\":{entries}}}"
        )
    }

    #[test]
    fn matches_java_cross_language_full_state_vector() {
        let response = parse(&accumulate_json(&request(
            "[{\"attentionPpm\":600891,\"institutionFlowPpm\":6269,\
             \"factionFlowPpm\":876,\"eventPressureDeltaBps\":10000},\
             {\"attentionPpm\":599631,\"institutionFlowPpm\":34750,\
             \"factionFlowPpm\":876,\"eventPressureDeltaBps\":-30000}]",
        )));
        assert_eq!(response["status"], "ACCUMULATED");
        let state = &response["state"];
        assert_eq!(state["dayId"], 1);
        assert_eq!(state["stateVersion"], 1);
        assert_eq!(state["retailAttentionPpm"], 600_261);
        assert_eq!(state["retailSentimentPpm"], 475_000);
        assert_eq!(state["institutionTargetExposurePpm"], 801_025);
        assert_eq!(state["factionStrategicTargetPpm"], 750_043);
        assert_eq!(state["factionStrategicPressureBps"], 15_000);
        assert_eq!(
            state["policyHash"],
            "fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a"
        );
    }

    #[test]
    fn empty_day_and_overflow_return_stable_diagnostics() {
        let empty = parse(&accumulate_json(&request("[]")));
        assert_eq!(empty["diagnosticCode"], "SXB-PARTICIPANT-DAY-EMPTY");
        assert!(empty["state"].is_null());

        let overflow = parse(&accumulate_json(&request(
            "[{\"attentionPpm\":9223372036854775807,\"institutionFlowPpm\":0,\
             \"factionFlowPpm\":0,\"eventPressureDeltaBps\":null},\
             {\"attentionPpm\":1,\"institutionFlowPpm\":0,\
             \"factionFlowPpm\":0,\"eventPressureDeltaBps\":null}]",
        )));
        assert_eq!(overflow["diagnosticCode"], "SXB-PARTICIPANT-DAY-OVERFLOW");
        assert!(overflow["state"].is_null());
    }

    #[test]
    fn unknown_fields_fail_closed() {
        let unknown = parse(&accumulate_json(&request(
            "[{\"attentionPpm\":0,\"institutionFlowPpm\":0,\
             \"factionFlowPpm\":0,\"eventPressureDeltaBps\":null,\"extra\":true}]",
        )));
        assert_eq!(unknown["diagnosticCode"], "SXB-PARTICIPANT-DAY-REQUEST");
    }
}
