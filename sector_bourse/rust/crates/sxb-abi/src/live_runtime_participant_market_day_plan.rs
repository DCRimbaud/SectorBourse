//! 参与者市场日初规划的无状态 ABI。
//!
//! 职责：严格解析前日上下文、当前事件与基础数量，调用 `sxb-application` 返回日初原始投影。
//! 边界：不读取运行时句柄、游戏 API、账户、订单、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    prepare_participant_market_day_plan, ParticipantMarketDayPlanErrorV1,
    ParticipantMarketDayPlanFactV1, ParticipantMarketDayPlanProjectionV1,
    ParticipantMarketEventFactV1, ParticipantPreviousFlowStateFactV1,
    ParticipantPreviousMarketContextFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DayPlanRequest {
    generation_id: String,
    instrument_id: String,
    day_id: i64,
    shares_outstanding_units: i64,
    previous_day_summary_hash: Option<String>,
    previous_context: Option<PreviousContextRequest>,
    event: Option<EventRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PreviousContextRequest {
    open_day_id: i64,
    instrument_state_version: i64,
    context_hash: String,
    state_version: i64,
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    faction_strategic_pressure_bps: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EventRequest {
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DayPlanResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    plan: Option<DayPlanView>,
}

impl DayPlanResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            plan: None,
        }
    }

    fn projected(plan: DayPlanView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            plan: Some(plan),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DayPlanView {
    state_version: i64,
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
    instrument_state_version: i64,
    prior_summary_hash: Option<String>,
    open_input_id: String,
    tick_input_id: String,
    open_retail_activity_delta_ppm: i64,
    open_institution_activity_delta_ppm: i64,
    open_faction_activity_delta_ppm: i64,
    open_retail_participation_ppm: i64,
    open_institution_participation_ppm: i64,
    open_faction_participation_ppm: i64,
    open_external_flow_pressure_bps: i64,
    open_attention_ppm: i64,
    open_liquidity_stress_ppm: i64,
    open_borrow_supply_hint_units: i64,
}

impl From<ParticipantMarketDayPlanProjectionV1> for DayPlanView {
    fn from(value: ParticipantMarketDayPlanProjectionV1) -> Self {
        Self {
            state_version: value.state_version,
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
            instrument_state_version: value.instrument_state_version,
            prior_summary_hash: value.prior_summary_hash,
            open_input_id: value.open_input_id,
            tick_input_id: value.tick_input_id,
            open_retail_activity_delta_ppm: value.open_retail_activity_delta_ppm,
            open_institution_activity_delta_ppm: value.open_institution_activity_delta_ppm,
            open_faction_activity_delta_ppm: value.open_faction_activity_delta_ppm,
            open_retail_participation_ppm: value.open_retail_participation_ppm,
            open_institution_participation_ppm: value.open_institution_participation_ppm,
            open_faction_participation_ppm: value.open_faction_participation_ppm,
            open_external_flow_pressure_bps: value.open_external_flow_pressure_bps,
            open_attention_ppm: value.open_attention_ppm,
            open_liquidity_stress_ppm: value.open_liquidity_stress_ppm,
            open_borrow_supply_hint_units: value.open_borrow_supply_hint_units,
        }
    }
}

fn prepare_typed(request: DayPlanRequest) -> DayPlanResponse {
    let serialize = |value: DayPlanResponse| value;
    let fact = ParticipantMarketDayPlanFactV1 {
        generation_id: request.generation_id,
        instrument_id: request.instrument_id,
        day_id: request.day_id,
        shares_outstanding_units: request.shares_outstanding_units,
        previous_day_summary_hash: request.previous_day_summary_hash,
        previous_context: request.previous_context.map(|context| {
            ParticipantPreviousMarketContextFactV1 {
                open_day_id: context.open_day_id,
                instrument_state_version: context.instrument_state_version,
                context_hash: context.context_hash,
                state: ParticipantPreviousFlowStateFactV1 {
                    state_version: context.state_version,
                    retail_attention_ppm: context.retail_attention_ppm,
                    retail_sentiment_ppm: context.retail_sentiment_ppm,
                    institution_valuation_gap_ppm: context.institution_valuation_gap_ppm,
                    faction_strategic_pressure_bps: context.faction_strategic_pressure_bps,
                },
            }
        }),
        event: request.event.map(|event| ParticipantMarketEventFactV1 {
            attention_delta_ppm: event.attention_delta_ppm,
            pressure_delta_bps: event.pressure_delta_bps,
            faction_activation_ppm: event.faction_activation_ppm,
            liquidity_reduction_ppm: event.liquidity_reduction_ppm,
        }),
    };
    match prepare_participant_market_day_plan(&fact) {
        Ok(plan) => serialize(DayPlanResponse::projected(plan.into())),
        Err(error) => serialize(DayPlanResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn prepare_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(DayPlanResponse::invalid("SXB-PARTICIPANT-DAY-CAPACITY"));
    }
    let request: DayPlanRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(DayPlanResponse::invalid("SXB-PARTICIPANT-DAY-REQUEST"));
        }
    };
    let fact = ParticipantMarketDayPlanFactV1 {
        generation_id: request.generation_id,
        instrument_id: request.instrument_id,
        day_id: request.day_id,
        shares_outstanding_units: request.shares_outstanding_units,
        previous_day_summary_hash: request.previous_day_summary_hash,
        previous_context: request.previous_context.map(|context| {
            ParticipantPreviousMarketContextFactV1 {
                open_day_id: context.open_day_id,
                instrument_state_version: context.instrument_state_version,
                context_hash: context.context_hash,
                state: ParticipantPreviousFlowStateFactV1 {
                    state_version: context.state_version,
                    retail_attention_ppm: context.retail_attention_ppm,
                    retail_sentiment_ppm: context.retail_sentiment_ppm,
                    institution_valuation_gap_ppm: context.institution_valuation_gap_ppm,
                    faction_strategic_pressure_bps: context.faction_strategic_pressure_bps,
                },
            }
        }),
        event: request.event.map(|event| ParticipantMarketEventFactV1 {
            attention_delta_ppm: event.attention_delta_ppm,
            pressure_delta_bps: event.pressure_delta_bps,
            faction_activation_ppm: event.faction_activation_ppm,
            liquidity_reduction_ppm: event.liquidity_reduction_ppm,
        }),
    };
    match prepare_participant_market_day_plan(&fact) {
        Ok(plan) => serialize(DayPlanResponse::projected(plan.into())),
        Err(error) => serialize(DayPlanResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ParticipantMarketDayPlanErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: DayPlanResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-DAY-SERIALIZE\",\"plan\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_market_day_plan.rs
#[path = "wire_generated/live_runtime_participant_market_day_plan.rs"]
mod _sxb_wire_generated_live_runtime_participant_market_day_plan;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_market_day_plan::*;
// @sxb-wire-bindings-end live_runtime_participant_market_day_plan.rs

#[cfg(test)]
mod tests {
    use super::prepare_json;
    use serde_json::{json, Value};

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_initial_day_and_stable_ids() {
        let response = parse(&prepare_json(
            &json!({
                "generationId": "0000000001",
                "instrumentId": "equity:a",
                "dayId": 10_i64,
                "sharesOutstandingUnits": 10_000_000_i64,
                "previousDaySummaryHash": null,
                "previousContext": null,
                "event": null
            })
            .to_string(),
        ));
        assert_eq!(response["status"], "PROJECTED");
        let plan = &response["plan"];
        assert_eq!(plan["stateVersion"], 1);
        assert_eq!(
            plan["openInputId"],
            "participant-open-c1149868a834e38cde49609e"
        );
        assert_eq!(
            plan["tickInputId"],
            "participant-tick-8346da1e3565f7e76bbdc999"
        );
        assert_eq!(plan["openRetailParticipationPpm"], 300_000);
        assert_eq!(plan["openBorrowSupplyHintUnits"], 100_000);
        assert!(plan["priorSummaryHash"].is_null());
    }

    #[test]
    fn projects_previous_context_and_event_deltas() {
        let response = parse(&prepare_json(
            r#"{"generationId":"0000000001","instrumentId":"equity:a","dayId":11,"sharesOutstandingUnits":10000000,"previousDaySummaryHash":null,"previousContext":{"openDayId":10,"instrumentStateVersion":1,"contextHash":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc","stateVersion":1,"retailAttentionPpm":0,"retailSentimentPpm":0,"institutionValuationGapPpm":0,"factionStrategicPressureBps":0},"event":{"attentionDeltaPpm":50000,"pressureDeltaBps":10000,"factionActivationPpm":1000000,"liquidityReductionPpm":250000}}"#,
        ));
        let plan = &response["plan"];
        assert_eq!(plan["stateVersion"], 2);
        assert_eq!(plan["retailAttentionPpm"], 50_000);
        assert_eq!(plan["retailSentimentPpm"], 100);
        assert_eq!(plan["institutionTargetExposurePpm"], 500_025);
        assert_eq!(plan["factionStrategicTargetPpm"], 1_000_000);
        assert_eq!(plan["instrumentStateVersion"], 2);
        assert_eq!(plan["priorSummaryHash"], "c".repeat(64));
        assert_eq!(plan["openLiquidityStressPpm"], 250_000);
    }

    #[test]
    fn invalid_overflow_and_unknown_fields_fail_closed() {
        let invalid = parse(&prepare_json(
            r#"{"generationId":"bad","instrumentId":"equity:a","dayId":10,"sharesOutstandingUnits":10000000,"previousDaySummaryHash":null,"previousContext":null,"event":null}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-PARTICIPANT-DAY-INPUT");
        assert!(invalid["plan"].is_null());

        let overflow = parse(&prepare_json(
            r#"{"generationId":"0000000001","instrumentId":"equity:a","dayId":11,"sharesOutstandingUnits":10000000,"previousDaySummaryHash":null,"previousContext":{"openDayId":10,"instrumentStateVersion":1,"contextHash":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc","stateVersion":9223372036854775807,"retailAttentionPpm":0,"retailSentimentPpm":0,"institutionValuationGapPpm":0,"factionStrategicPressureBps":0},"event":null}"#,
        ));
        assert_eq!(overflow["diagnosticCode"], "SXB-PARTICIPANT-DAY-OVERFLOW");

        let unknown = parse(&prepare_json(
            r#"{"generationId":"0000000001","instrumentId":"equity:a","dayId":10,"sharesOutstandingUnits":10000000,"previousDaySummaryHash":null,"previousContext":null,"event":null,"extra":true}"#,
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-PARTICIPANT-DAY-REQUEST");
    }
}
