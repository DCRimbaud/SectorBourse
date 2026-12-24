//! 参与者市场归因投影的无状态 ABI。
//!
//! 职责：严格解析参与者上下文原始字段并调用 `sxb-application` 完成活动日筛选、
//! 加权压力计算、稳定排序和有界可见窗口。边界：不读取 live handle、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    participant_attribution_projection, ParticipantAttributionInputV1,
    ParticipantAttributionProjectionV1, ParticipantAttributionSignalV1,
    ParticipantAttributionSourceV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    kind: String,
    source_day: i64,
    market_id: String,
    related_commodity_id: Option<String>,
    pressure_delta_bps: i64,
    attention_delta_ppm: i64,
    source_weight_ppm: i64,
    expires_after_days: i64,
    source_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProjectionRequest {
    instrument_id: String,
    game_day: i64,
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    external_flow_pressure_bps: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    borrow_supply_hint_units: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    faction_strategic_pressure_bps: i64,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    source_signals: Vec<SignalRequest>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SourceView {
    kind: String,
    source_day: i64,
    market_id: String,
    related_commodity_id: Option<String>,
    pressure_delta_bps: i64,
    effective_pressure_delta_bps: i64,
    attention_delta_ppm: i64,
    source_weight_ppm: i64,
    expires_after_days: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ModelView {
    instrument_id: String,
    game_day: i64,
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    external_flow_pressure_bps: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    borrow_supply_hint_units: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    faction_strategic_pressure_bps: i64,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    active_source_count: i64,
    sources: Vec<SourceView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionResult {
    schema_version: u32,
    status: &'static str,
    model: Option<ModelView>,
    diagnostic_code: Option<&'static str>,
}

impl ProjectionResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            model: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: ProjectionRequest) -> ProjectionResult {
    let serialize = |value: ProjectionResult| value;
    let input = ParticipantAttributionInputV1 {
        instrument_id: request.instrument_id,
        game_day: request.game_day,
        retail_flow_ppm: request.retail_flow_ppm,
        institution_flow_ppm: request.institution_flow_ppm,
        faction_flow_ppm: request.faction_flow_ppm,
        retail_participation_ppm: request.retail_participation_ppm,
        institution_participation_ppm: request.institution_participation_ppm,
        faction_participation_ppm: request.faction_participation_ppm,
        external_flow_pressure_bps: request.external_flow_pressure_bps,
        attention_ppm: request.attention_ppm,
        liquidity_stress_ppm: request.liquidity_stress_ppm,
        borrow_supply_hint_units: request.borrow_supply_hint_units,
        retail_sentiment_ppm: request.retail_sentiment_ppm,
        institution_valuation_gap_ppm: request.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: request.institution_target_exposure_ppm,
        faction_strategic_pressure_bps: request.faction_strategic_pressure_bps,
        war_intensity_ppm: request.war_intensity_ppm,
        expected_war_risk_bps: request.expected_war_risk_bps,
        war_adaptation_ppm: request.war_adaptation_ppm,
        war_fatigue_ppm: request.war_fatigue_ppm,
        material_damage_surprise_bps: request.material_damage_surprise_bps,
        source_signals: request
            .source_signals
            .into_iter()
            .map(|signal| ParticipantAttributionSignalV1 {
                kind: signal.kind,
                source_day: signal.source_day,
                market_id: signal.market_id,
                related_commodity_id: signal.related_commodity_id,
                pressure_delta_bps: signal.pressure_delta_bps,
                attention_delta_ppm: signal.attention_delta_ppm,
                source_weight_ppm: signal.source_weight_ppm,
                expires_after_days: signal.expires_after_days,
                source_hash: signal.source_hash,
            })
            .collect(),
    };
    match participant_attribution_projection(&input) {
        Ok(projection) => serialize(ProjectionResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            model: Some(model_view(projection)),
            diagnostic_code: None,
        }),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ProjectionResult::invalid("SXB-ATTRIBUTION-CAPACITY"));
    }
    let request: ProjectionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ProjectionResult::invalid("SXB-ATTRIBUTION-REQUEST")),
    };
    let input = ParticipantAttributionInputV1 {
        instrument_id: request.instrument_id,
        game_day: request.game_day,
        retail_flow_ppm: request.retail_flow_ppm,
        institution_flow_ppm: request.institution_flow_ppm,
        faction_flow_ppm: request.faction_flow_ppm,
        retail_participation_ppm: request.retail_participation_ppm,
        institution_participation_ppm: request.institution_participation_ppm,
        faction_participation_ppm: request.faction_participation_ppm,
        external_flow_pressure_bps: request.external_flow_pressure_bps,
        attention_ppm: request.attention_ppm,
        liquidity_stress_ppm: request.liquidity_stress_ppm,
        borrow_supply_hint_units: request.borrow_supply_hint_units,
        retail_sentiment_ppm: request.retail_sentiment_ppm,
        institution_valuation_gap_ppm: request.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: request.institution_target_exposure_ppm,
        faction_strategic_pressure_bps: request.faction_strategic_pressure_bps,
        war_intensity_ppm: request.war_intensity_ppm,
        expected_war_risk_bps: request.expected_war_risk_bps,
        war_adaptation_ppm: request.war_adaptation_ppm,
        war_fatigue_ppm: request.war_fatigue_ppm,
        material_damage_surprise_bps: request.material_damage_surprise_bps,
        source_signals: request
            .source_signals
            .into_iter()
            .map(|signal| ParticipantAttributionSignalV1 {
                kind: signal.kind,
                source_day: signal.source_day,
                market_id: signal.market_id,
                related_commodity_id: signal.related_commodity_id,
                pressure_delta_bps: signal.pressure_delta_bps,
                attention_delta_ppm: signal.attention_delta_ppm,
                source_weight_ppm: signal.source_weight_ppm,
                expires_after_days: signal.expires_after_days,
                source_hash: signal.source_hash,
            })
            .collect(),
    };
    match participant_attribution_projection(&input) {
        Ok(projection) => serialize(ProjectionResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            model: Some(model_view(projection)),
            diagnostic_code: None,
        }),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

fn model_view(projection: ParticipantAttributionProjectionV1) -> ModelView {
    ModelView {
        instrument_id: projection.instrument_id,
        game_day: projection.game_day,
        retail_flow_ppm: projection.retail_flow_ppm,
        institution_flow_ppm: projection.institution_flow_ppm,
        faction_flow_ppm: projection.faction_flow_ppm,
        retail_participation_ppm: projection.retail_participation_ppm,
        institution_participation_ppm: projection.institution_participation_ppm,
        faction_participation_ppm: projection.faction_participation_ppm,
        external_flow_pressure_bps: projection.external_flow_pressure_bps,
        attention_ppm: projection.attention_ppm,
        liquidity_stress_ppm: projection.liquidity_stress_ppm,
        borrow_supply_hint_units: projection.borrow_supply_hint_units,
        retail_sentiment_ppm: projection.retail_sentiment_ppm,
        institution_valuation_gap_ppm: projection.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: projection.institution_target_exposure_ppm,
        faction_strategic_pressure_bps: projection.faction_strategic_pressure_bps,
        war_intensity_ppm: projection.war_intensity_ppm,
        expected_war_risk_bps: projection.expected_war_risk_bps,
        war_adaptation_ppm: projection.war_adaptation_ppm,
        war_fatigue_ppm: projection.war_fatigue_ppm,
        material_damage_surprise_bps: projection.material_damage_surprise_bps,
        active_source_count: projection.active_source_count,
        sources: projection.sources.into_iter().map(source_view).collect(),
    }
}

fn source_view(source: ParticipantAttributionSourceV1) -> SourceView {
    SourceView {
        kind: source.kind,
        source_day: source.source_day,
        market_id: source.market_id,
        related_commodity_id: source.related_commodity_id,
        pressure_delta_bps: source.pressure_delta_bps,
        effective_pressure_delta_bps: source.effective_pressure_delta_bps,
        attention_delta_ppm: source.attention_delta_ppm,
        source_weight_ppm: source.source_weight_ppm,
        expires_after_days: source.expires_after_days,
    }
}

#[cfg(test)]
fn serialize(result: ProjectionResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"model\":null,\"diagnosticCode\":\"SXB-ATTRIBUTION-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_attribution.rs
#[path = "wire_generated/live_runtime_participant_attribution.rs"]
mod _sxb_wire_generated_live_runtime_participant_attribution;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_attribution::*;
// @sxb-wire-bindings-end live_runtime_participant_attribution.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn request(hash: &str, day: i64, pressure: i64) -> String {
        format!(
            r#"{{"instrumentId":"equity:a","gameDay":11,"retailFlowPpm":10000,"institutionFlowPpm":20000,"factionFlowPpm":30000,"retailParticipationPpm":100000,"institutionParticipationPpm":200000,"factionParticipationPpm":300000,"externalFlowPressureBps":40000,"attentionPpm":500000,"liquidityStressPpm":100000,"borrowSupplyHintUnits":2,"retailSentimentPpm":50000,"institutionValuationGapPpm":-25000,"institutionTargetExposurePpm":400000,"factionStrategicPressureBps":30000,"warIntensityPpm":100000,"expectedWarRiskBps":20000,"warAdaptationPpm":30000,"warFatiguePpm":40000,"materialDamageSurpriseBps":10000,"sourceSignals":[{{"kind":"INDUSTRY_DISRUPTION","sourceDay":{day},"marketId":"market-a","relatedCommodityId":"commodity-a","pressureDeltaBps":{pressure},"attentionDeltaPpm":100000,"sourceWeightPpm":800000,"expiresAfterDays":5,"sourceHash":"{hash}"}}]}}"#
        )
    }

    #[test]
    fn projects_weighted_source_and_preserves_context_fields() {
        let result = parse(&project_json(&request(&"a".repeat(64), 10, -3_000_000)));
        assert_eq!(result["status"], "PROJECTED");
        assert!(result["diagnosticCode"].is_null());
        assert_eq!(result["model"]["instrumentId"], "equity:a");
        assert_eq!(result["model"]["activeSourceCount"], 1);
        assert_eq!(
            result["model"]["sources"][0]["pressureDeltaBps"],
            -3_000_000
        );
        assert_eq!(
            result["model"]["sources"][0]["effectivePressureDeltaBps"],
            -2_400_000
        );
        assert!(result["model"]["sources"][0].get("sourceHash").is_none());
    }

    #[test]
    fn unknown_field_and_out_of_range_weight_fail_closed() {
        let extra =
            project_json(&request(&"a".repeat(64), 10, 100).replacen('{', "{\"extra\":true,", 1));
        let extra_value = parse(&extra);
        assert_eq!(extra_value["status"], "INVALID_INPUT");
        assert_eq!(extra_value["diagnosticCode"], "SXB-ATTRIBUTION-REQUEST");

        let invalid_weight = project_json(
            &request(&"a".repeat(64), 10, 100)
                .replace("\"sourceWeightPpm\":800000", "\"sourceWeightPpm\":1000001"),
        );
        let weight_value = parse(&invalid_weight);
        assert_eq!(weight_value["status"], "INVALID_INPUT");
        assert_eq!(
            weight_value["diagnosticCode"],
            "SXB-ATTRIBUTION-INVALID-INPUT"
        );
    }
}
