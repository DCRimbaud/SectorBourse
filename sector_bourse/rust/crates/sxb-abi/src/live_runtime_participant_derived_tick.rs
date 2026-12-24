//! 参与者派生 tick 投影的无状态 ABI141。
//!
//! 职责：严格解析可空参与者上下文载荷与市场字段，解码规范上下文，委托
//! `sxb-application` 单源完成信号筛选、事件解释、流投影与规范哈希，并返回闭合结果。
//! 边界：只接受 handle 0；不读取 live handle、游戏 API、账户、订单、文件或持久化状态。
//! 失败语义：缺失、未知、重复、错误类型、非法上下文、数量或哈希拒绝均返回稳定诊断，不返回部分结果。

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    project_participant_derived_tick, ParticipantDerivedTickContextFactV1,
    ParticipantDerivedTickProjectionV1, ParticipantFlowMetricsV1,
};
use sxb_market::decode_participant_market_context_v1;

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-PARTICIPANT-DERIVED-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PARTICIPANT-DERIVED-CAPACITY";
const CONTEXT_DIAGNOSTIC: &str = "SXB-PARTICIPANT-DERIVED-CONTEXT";

#[derive(Clone, Copy, Debug)]
struct PresentNullable<T>(Option<T>);

fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DerivedTickRequest {
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    participant_context_payload: Option<PresentNullable<String>>,
    market_base_snapshot_hash: String,
    previous_liquidity_snapshot_hash: String,
    synthetic_activity_units: i64,
    tick: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DerivedTickResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    result: Option<DerivedTickResultView>,
}

impl DerivedTickResponse {
    fn unavailable() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "UNAVAILABLE",
            diagnostic_code: None,
            result: None,
        }
    }

    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            result: None,
        }
    }

    fn projected(result: DerivedTickResultView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            result: Some(result),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DerivedTickResultView {
    tick_input_id: String,
    active_source_count: u32,
    event_applied: bool,
    flow_metrics: FlowMetricsView,
    coverage_hash: String,
    observation_hash: String,
    liquidity_input_hash: String,
}

impl From<ParticipantDerivedTickProjectionV1> for DerivedTickResultView {
    fn from(value: ParticipantDerivedTickProjectionV1) -> Self {
        Self {
            tick_input_id: value.tick_input_id,
            active_source_count: value.active_source_count,
            event_applied: value.event_applied,
            flow_metrics: value.flow_metrics.into(),
            coverage_hash: value.coverage_hash,
            observation_hash: value.observation_hash,
            liquidity_input_hash: value.liquidity_input_hash,
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct FlowMetricsView {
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

impl From<ParticipantFlowMetricsV1> for FlowMetricsView {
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

fn project_typed(request: DerivedTickRequest) -> DerivedTickResponse {
    let serialize = |value: DerivedTickResponse| value;
    let Some(PresentNullable(payload)) = request.participant_context_payload else {
        return serialize(DerivedTickResponse::invalid(REQUEST_DIAGNOSTIC));
    };
    let Some(payload) = payload else {
        return serialize(DerivedTickResponse::unavailable());
    };
    let context = match decode_participant_market_context_v1(&payload) {
        Ok(context) => context,
        Err(_) => return serialize(DerivedTickResponse::invalid(CONTEXT_DIAGNOSTIC)),
    };
    let context = ParticipantDerivedTickContextFactV1::from_market_context(&context);
    match project_participant_derived_tick(
        &context,
        &request.market_base_snapshot_hash,
        &request.previous_liquidity_snapshot_hash,
        request.synthetic_activity_units,
        request.tick,
    ) {
        Ok(Some(result)) => serialize(DerivedTickResponse::projected(result.into())),
        Ok(None) => serialize(DerivedTickResponse::unavailable()),
        Err(error) => serialize(DerivedTickResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(DerivedTickResponse::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: DerivedTickRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(DerivedTickResponse::invalid(REQUEST_DIAGNOSTIC)),
    };
    let Some(PresentNullable(payload)) = request.participant_context_payload else {
        return serialize(DerivedTickResponse::invalid(REQUEST_DIAGNOSTIC));
    };
    let Some(payload) = payload else {
        return serialize(DerivedTickResponse::unavailable());
    };
    let context = match decode_participant_market_context_v1(&payload) {
        Ok(context) => context,
        Err(_) => return serialize(DerivedTickResponse::invalid(CONTEXT_DIAGNOSTIC)),
    };
    let context = ParticipantDerivedTickContextFactV1::from_market_context(&context);
    match project_participant_derived_tick(
        &context,
        &request.market_base_snapshot_hash,
        &request.previous_liquidity_snapshot_hash,
        request.synthetic_activity_units,
        request.tick,
    ) {
        Ok(Some(result)) => serialize(DerivedTickResponse::projected(result.into())),
        Ok(None) => serialize(DerivedTickResponse::unavailable()),
        Err(error) => serialize(DerivedTickResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(response: DerivedTickResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-DERIVED-SERIALIZE\",\"result\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_derived_tick.rs
#[path = "wire_generated/live_runtime_participant_derived_tick.rs"]
mod _sxb_wire_generated_live_runtime_participant_derived_tick;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_derived_tick::*;
// @sxb-wire-bindings-end live_runtime_participant_derived_tick.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::{json, Value};

    const FIXED_CONTEXT_PAYLOAD: &str = concat!(
        "SXB-PMC-1:U0JYUAAAAAEAAAABAAl0ZXN0LW9wZW4ACGVxdWl0eTphAEBhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYW",
        "FhYWFhYWFhYWFhYWFhYWFhAAAAAAAAAAoACjAwMDAwMDAwMDEAAAAAAAAAKgBAMDA0ZDhlMDc1YWMxMzA0YzJhYWU1YzMyMTQ0YWNmMmRiYzMyOTE3YTE3OG",
        "RlZGU1ZTZhMWRiNDVjMTc4Y2Q4ZAAAAAAAAAACAAAAAAAAAAEAQDFjOTgzMjhkYWRhNjA0NWYzMTBiZTFkNDU3NzA4NTljM2ZhMWU1YzkzYjY5MTgzYTE0Yz",
        "hlYzhiMTIxNWRjYmIAAEBiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiAAAAAQAAAAAAAA",
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAABJPgAAAAAAAGGoAAAAAAAAGGoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAYagAAVWQUxJRAAAAAEAAAABAA",
        "hlcXVpdHk6YQAAAAAAAAAKAAAAAAAAAAEAE3BhcnRpY2lwYW50LWZsb3ctdjIACjAwMDAwMDAwMDEAAAAAAAAAAP///////7HgAAAAAAAAAAAAAAAAAAehIA",
        "AAAAAAAYagAAAAAAABhqAAAAAAAAehIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAMDA0ZDhlMDc1YWMxMzA0YzJhYWU1YzMyMTQ0YWNmMmRiYzMyOTE3YT",
        "E3OGRlZGU1ZTZhMWRiNDVjMTc4Y2Q4ZAAAAAEAAAABAAAAAAAAAAIAE3BhcnRpY2lwYW50LWZsb3ctdjIAAAAAAAehIAAAAAAADDUAAAAAAAAKrmAAAAAAAA",
        "ATiAAAAAAAAA+gAAAAAAAAC7gAAAAAAAGGoAAAAAAAAMNQAAAAAAADDUAAAAAAAAPQkAAAAAAAAknwAAAAAAANu6AAAAAAAAGGoAAAAAAAACcQAAAAAAABhq",
        "AAAAABAAAAAQAIZXF1aXR5OmEAAAAAAAAACgAAAAAAAAABAEBlN2E1NTgyZTA1ODUzNWEwZDQ0MDM2YzYzMGJhNTJiZTU2ZTU4YWUzODA3NGI5NmMzNjI4Mz",
        "hjZDU3ZDY0ZmQyAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAAAQAAAAEAE0lORFVTVFJZX0RJU1JVUFRJT04AD3",
        "JlYWRhYmxlLXNvdXJjZQAAAAAAAAAKAAhtYXJrZXQtYQAIaGVnZW1vbnkBAAt2YW5pbGxhOm9yZQAAAAAAAw1A///////he4AAAAAAAAPQkAAAAAAAAMNQAA",
        "AAAAAMNQAAAAAAAAAAAAAH",
    );

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    fn valid_request() -> String {
        json!({
            "participantContextPayload": FIXED_CONTEXT_PAYLOAD,
            "marketBaseSnapshotHash": "5".repeat(64),
            "previousLiquiditySnapshotHash": "6".repeat(64),
            "syntheticActivityUnits": 1_000_000_i64,
            "tick": 2_i64
        })
        .to_string()
    }

    #[test]
    fn projects_frozen_vector_and_repeats_byte_deterministically() {
        let source = valid_request();
        let first = project_json(&source);
        let second = project_json(&source);
        assert_eq!(first, second);

        let response = parse(&first);
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "PROJECTED", "{response}");
        assert!(response["diagnosticCode"].is_null());
        let result = &response["result"];
        assert_eq!(result["tickInputId"], "derived-02bc6258c32abd9d53451f5b-2");
        assert_eq!(result["activeSourceCount"], 1);
        assert_eq!(result["eventApplied"], true);
        let metrics = &result["flowMetrics"];
        assert_eq!(metrics["retailFlowPpm"], -55_068);
        assert_eq!(metrics["institutionFlowPpm"], -14_272);
        assert_eq!(metrics["factionFlowPpm"], 0);
        assert_eq!(metrics["retailParticipationPpm"], 297_247);
        assert_eq!(metrics["institutionParticipationPpm"], 399_287);
        assert_eq!(metrics["factionParticipationPpm"], 100_000);
        assert_eq!(metrics["flowPressureBps"], -100_000);
        assert_eq!(metrics["attentionPpm"], 160_395);
        assert_eq!(metrics["liquidityStressPpm"], 80_582);
        assert_eq!(metrics["coverageId"], "coverage-61be5f4873d7-2");
        assert_eq!(metrics["eventInputCount"], 1);
        assert_eq!(
            result["coverageHash"],
            "01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e"
        );
        assert_eq!(
            result["observationHash"],
            "f5f7d8a298a38d5e5ab251a31ba0ad4f39c67168f3b098d3eac5b25a70dd17da"
        );
        assert_eq!(
            result["liquidityInputHash"],
            "019ef2cd072e0d4ca876a001e95677511d4444e344acfc5162094726cf723e11"
        );
    }

    #[test]
    fn null_context_returns_unavailable_without_diagnostic() {
        let source = json!({
            "participantContextPayload": null,
            "marketBaseSnapshotHash": "5".repeat(64),
            "previousLiquiditySnapshotHash": "6".repeat(64),
            "syntheticActivityUnits": 1_000_000_i64,
            "tick": 2_i64
        })
        .to_string();
        let response = parse(&project_json(&source));
        assert_eq!(response["status"], "UNAVAILABLE");
        assert!(response["diagnosticCode"].is_null());
        assert!(response["result"].is_null());
    }

    #[test]
    fn malformed_requests_contexts_ticks_and_activity_fail_closed() {
        let missing = parse(&project_json(
            r#"{"marketBaseSnapshotHash":"5555555555555555555555555555555555555555555555555555555555555555","previousLiquiditySnapshotHash":"6666666666666666666666666666666666666666666666666666666666666666","syntheticActivityUnits":1000000,"tick":2}"#,
        ));
        assert_eq!(missing["status"], "INVALID_INPUT", "{missing}");
        assert_eq!(missing["diagnosticCode"], "SXB-PARTICIPANT-DERIVED-REQUEST");

        let extra = parse(&project_json(
            &valid_request().replace("}", ",\"extra\":true}"),
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-PARTICIPANT-DERIVED-REQUEST");

        let bad_context = parse(&project_json(
            &valid_request().replace("SXB-PMC-1:", "SXB-PMC-2:"),
        ));
        assert_eq!(
            bad_context["diagnosticCode"],
            "SXB-PARTICIPANT-DERIVED-CONTEXT"
        );

        let negative_tick = parse(&project_json(
            &valid_request().replace("\"tick\":2", "\"tick\":-1"),
        ));
        assert_eq!(
            negative_tick["diagnosticCode"],
            "SXB-PARTICIPANT-DERIVED-TICK"
        );

        let negative_activity = parse(&project_json(&valid_request().replace(
            "\"syntheticActivityUnits\":1000000",
            "\"syntheticActivityUnits\":-1",
        )));
        assert_eq!(
            negative_activity["diagnosticCode"],
            "SXB-PARTICIPANT-DERIVED-ACTIVITY"
        );
    }
}
