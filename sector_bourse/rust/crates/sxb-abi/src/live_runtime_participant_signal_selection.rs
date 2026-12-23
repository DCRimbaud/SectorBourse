//! 参与者当日公开信号筛选的无状态 ABI。
//!
//! 职责：严格解析前日与源批次载荷，调用 `sxb-application` 返回应重新解释的源索引。
//! 边界：不读取运行时句柄、游戏 API、账户、订单、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    select_participant_market_signals, ParticipantSignalPayloadFactV1,
    ParticipantSignalSelectionErrorV1, ParticipantSignalSelectionFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SelectionRequest {
    day_id: i64,
    previous_signals: Vec<SignalRequest>,
    source_signals: Vec<SignalRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    kind: String,
    source_id: String,
    source_day: i64,
    market_id: String,
    faction_id: String,
    related_commodity_id: Option<String>,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
    capacity_loss_ppm: Option<i64>,
    output_loss_ppm: Option<i64>,
    route_disruption_ppm: Option<i64>,
    market_access_loss_ppm: Option<i64>,
    expected_damage_bps: Option<i64>,
    war_intensity_ppm: Option<i64>,
    expires_after_days: i64,
}

impl From<SignalRequest> for ParticipantSignalSelectionFactV1 {
    fn from(value: SignalRequest) -> Self {
        Self {
            source_id: value.source_id,
            source_day: value.source_day,
            payload: ParticipantSignalPayloadFactV1 {
                kind: value.kind,
                market_id: value.market_id,
                faction_id: value.faction_id,
                related_commodity_id: value.related_commodity_id,
                attention_delta_ppm: value.attention_delta_ppm,
                pressure_delta_bps: value.pressure_delta_bps,
                faction_activation_ppm: value.faction_activation_ppm,
                liquidity_reduction_ppm: value.liquidity_reduction_ppm,
                source_weight_ppm: value.source_weight_ppm,
                expires_after_days: value.expires_after_days,
                capacity_loss_ppm: value.capacity_loss_ppm,
                output_loss_ppm: value.output_loss_ppm,
                route_disruption_ppm: value.route_disruption_ppm,
                market_access_loss_ppm: value.market_access_loss_ppm,
                expected_damage_bps: value.expected_damage_bps,
                war_intensity_ppm: value.war_intensity_ppm,
            },
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SelectionResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    selected_indices: Option<Vec<u64>>,
}

impl SelectionResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            selected_indices: None,
        }
    }

    fn selected(indices: Vec<usize>) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "SELECTED",
            diagnostic_code: None,
            selected_indices: Some(
                indices
                    .into_iter()
                    .map(|index| u64::try_from(index).unwrap_or(u64::MAX))
                    .collect(),
            ),
        }
    }
}

fn select_typed(request: SelectionRequest) -> SelectionResponse {
    let serialize = |value: SelectionResponse| value;
    let previous = request
        .previous_signals
        .into_iter()
        .map(Into::into)
        .collect::<Vec<_>>();
    let source_signals = request
        .source_signals
        .into_iter()
        .map(Into::into)
        .collect::<Vec<_>>();
    match select_participant_market_signals(request.day_id, &previous, &source_signals) {
        Ok(indices) => serialize(SelectionResponse::selected(indices)),
        Err(error) => serialize(SelectionResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn select_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(SelectionResponse::invalid(
            "SXB-PARTICIPANT-SIGNAL-SELECT-CAPACITY",
        ));
    }
    let request: SelectionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(SelectionResponse::invalid(
                "SXB-PARTICIPANT-SIGNAL-SELECT-REQUEST",
            ));
        }
    };
    let previous = request
        .previous_signals
        .into_iter()
        .map(Into::into)
        .collect::<Vec<_>>();
    let source_signals = request
        .source_signals
        .into_iter()
        .map(Into::into)
        .collect::<Vec<_>>();
    match select_participant_market_signals(request.day_id, &previous, &source_signals) {
        Ok(indices) => serialize(SelectionResponse::selected(indices)),
        Err(error) => serialize(SelectionResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: ParticipantSignalSelectionErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: SelectionResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-SIGNAL-SELECT-SERIALIZE\",\"selectedIndices\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_signal_selection.rs
#[path = "wire_generated/live_runtime_participant_signal_selection.rs"]
mod _sxb_wire_generated_live_runtime_participant_signal_selection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_signal_selection::*;
// @sxb-wire-bindings-end live_runtime_participant_signal_selection.rs

#[cfg(test)]
mod tests {
    use super::select_json;
    use serde_json::{json, Value};

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn selects_changed_source_and_preserves_order() {
        let response = parse(&select_json(
            &json!({
                "dayId": 10_i64,
                "previousSignals": [signal("event-a", 9, -1_000_000)],
                "sourceSignals": [
                    signal("event-a", 10, -1_000_000),
                    signal("event-b", 10, -2_000_000),
                    signal("event-a", 10, -3_000_000)
                ]
            })
            .to_string(),
        ));
        assert_eq!(response["status"], "SELECTED");
        assert_eq!(response["selectedIndices"], json!([1, 2]));
        assert!(response["diagnosticCode"].is_null());
    }

    #[test]
    fn empty_selection_and_invalid_payload_are_explicit() {
        let empty = parse(&select_json(
            &json!({
                "dayId": 10_i64,
                "previousSignals": [signal("event-a", 9, -1_000_000)],
                "sourceSignals": [signal("event-a", 10, -1_000_000)]
            })
            .to_string(),
        ));
        assert_eq!(empty["status"], "SELECTED");
        assert_eq!(empty["selectedIndices"], json!([]));

        let invalid = parse(&select_json(
            &json!({
                "dayId": 10_i64,
                "previousSignals": [],
                "sourceSignals": [signal("event-a", 10, -1_000_000)]
            })
            .to_string()
            .replace("\"kind\":\"COMMODITY_DEFICIT\"", "\"kind\":\"UNKNOWN\""),
        ));
        assert_eq!(
            invalid["diagnosticCode"],
            "SXB-PARTICIPANT-SIGNAL-SELECT-INPUT"
        );
        assert!(invalid["selectedIndices"].is_null());
    }

    #[test]
    fn unknown_fields_fail_as_request_errors() {
        let response = parse(&select_json(
            r#"{"dayId":10,"previousSignals":[],"sourceSignals":[],"extra":true}"#,
        ));
        assert_eq!(
            response["diagnosticCode"],
            "SXB-PARTICIPANT-SIGNAL-SELECT-REQUEST"
        );
    }

    fn signal(source_id: &str, source_day: i64, pressure_delta_bps: i64) -> Value {
        json!({
            "kind": "COMMODITY_DEFICIT",
            "sourceId": source_id,
            "sourceDay": source_day,
            "marketId": "market-a",
            "factionId": "faction-a",
            "relatedCommodityId": "commodity-a",
            "attentionDeltaPpm": 30_000_i64,
            "pressureDeltaBps": pressure_delta_bps,
            "factionActivationPpm": 250_000_i64,
            "liquidityReductionPpm": 50_000_i64,
            "sourceWeightPpm": 800_000_i64,
            "capacityLossPpm": null,
            "outputLossPpm": null,
            "routeDisruptionPpm": null,
            "marketAccessLossPpm": null,
            "expectedDamageBps": null,
            "warIntensityPpm": null,
            "expiresAfterDays": 3_i64
        })
    }
}
