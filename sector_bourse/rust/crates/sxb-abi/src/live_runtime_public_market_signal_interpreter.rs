//! 公开市场信号解释器的无状态 ABI。
//!
//! 职责：严格解析标的、日、tick 与来源批次，调用 `sxb-application` 单源解释器。
//! 边界：不读取 live handle、市场状态、账户、游戏 API 或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    interpret_public_market_signal, PublicMarketSignalBatchInputV1, PublicMarketSignalEventV1,
    PublicMarketSignalInputV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct InterpreterRequest {
    instrument_id: String,
    day_id: i64,
    tick: i64,
    batch: BatchRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BatchRequest {
    instrument_id: String,
    batch_hash: String,
    signals: Vec<SignalRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    source_day: i64,
    expires_after_days: i64,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct InterpreterResult {
    schema_version: u32,
    status: &'static str,
    event: Option<EventResult>,
    diagnostic_code: Option<&'static str>,
}

impl InterpreterResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            event: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EventResult {
    event_id: String,
    instrument_id: String,
    day_id: i64,
    tick: i64,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    input_hash: String,
}

impl EventResult {
    fn from_event(value: PublicMarketSignalEventV1) -> Result<Self, ()> {
        let input_hash =
            sxb_application::public_market_signal_event_hash(&value).map_err(|_| ())?;
        Ok(Self {
            event_id: value.event_id,
            instrument_id: value.instrument_id,
            day_id: value.day_id,
            tick: value.tick,
            attention_delta_ppm: value.attention_delta_ppm,
            pressure_delta_bps: value.pressure_delta_bps,
            faction_activation_ppm: value.faction_activation_ppm,
            liquidity_reduction_ppm: value.liquidity_reduction_ppm,
            input_hash,
        })
    }
}

fn interpret_typed(request: InterpreterRequest) -> InterpreterResult {
    let serialize = |value: InterpreterResult| value;
    let batch = PublicMarketSignalBatchInputV1 {
        instrument_id: request.batch.instrument_id,
        batch_hash: request.batch.batch_hash,
        signals: request
            .batch
            .signals
            .into_iter()
            .map(|signal| PublicMarketSignalInputV1 {
                source_day: signal.source_day,
                expires_after_days: signal.expires_after_days,
                attention_delta_ppm: signal.attention_delta_ppm,
                pressure_delta_bps: signal.pressure_delta_bps,
                faction_activation_ppm: signal.faction_activation_ppm,
                liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
                source_weight_ppm: signal.source_weight_ppm,
            })
            .collect(),
    };
    match interpret_public_market_signal(
        &request.instrument_id,
        request.day_id,
        request.tick,
        &batch,
    ) {
        Ok(Some(event)) => match EventResult::from_event(event) {
            Ok(event) => serialize(InterpreterResult {
                schema_version: SCHEMA_VERSION,
                status: "INTERPRETED",
                event: Some(event),
                diagnostic_code: None,
            }),
            Err(()) => serialize(InterpreterResult::invalid("SXB-PUBLIC-SIGNAL-FIELD")),
        },
        Ok(None) => serialize(InterpreterResult {
            schema_version: SCHEMA_VERSION,
            status: "EMPTY",
            event: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(InterpreterResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn interpret_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(InterpreterResult::invalid("SXB-PUBLIC-SIGNAL-CAPACITY"));
    }
    let request: InterpreterRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(InterpreterResult::invalid("SXB-PUBLIC-SIGNAL-REQUEST")),
    };
    let batch = PublicMarketSignalBatchInputV1 {
        instrument_id: request.batch.instrument_id,
        batch_hash: request.batch.batch_hash,
        signals: request
            .batch
            .signals
            .into_iter()
            .map(|signal| PublicMarketSignalInputV1 {
                source_day: signal.source_day,
                expires_after_days: signal.expires_after_days,
                attention_delta_ppm: signal.attention_delta_ppm,
                pressure_delta_bps: signal.pressure_delta_bps,
                faction_activation_ppm: signal.faction_activation_ppm,
                liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
                source_weight_ppm: signal.source_weight_ppm,
            })
            .collect(),
    };
    match interpret_public_market_signal(
        &request.instrument_id,
        request.day_id,
        request.tick,
        &batch,
    ) {
        Ok(Some(event)) => match EventResult::from_event(event) {
            Ok(event) => serialize(InterpreterResult {
                schema_version: SCHEMA_VERSION,
                status: "INTERPRETED",
                event: Some(event),
                diagnostic_code: None,
            }),
            Err(()) => serialize(InterpreterResult::invalid("SXB-PUBLIC-SIGNAL-FIELD")),
        },
        Ok(None) => serialize(InterpreterResult {
            schema_version: SCHEMA_VERSION,
            status: "EMPTY",
            event: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(InterpreterResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: InterpreterResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"event\":null,\"diagnosticCode\":\"SXB-PUBLIC-SIGNAL-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_public_market_signal_interpreter.rs
#[path = "wire_generated/live_runtime_public_market_signal_interpreter.rs"]
mod _sxb_wire_generated_live_runtime_public_market_signal_interpreter;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_public_market_signal_interpreter::*;
// @sxb-wire-bindings-end live_runtime_public_market_signal_interpreter.rs

#[cfg(test)]
mod tests {
    use super::interpret_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn interprets_active_signal_and_matches_assignment_id() {
        let result = parse(&interpret_json(
            r#"{"instrumentId":"equity:a","dayId":5,"tick":0,"batch":{"instrumentId":"equity:a","batchHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","signals":[{"sourceDay":0,"expiresAfterDays":5,"attentionDeltaPpm":-5000,"pressureDeltaBps":-20000,"factionActivationPpm":250000,"liquidityReductionPpm":50000,"sourceWeightPpm":250000}]}}"#,
        ));
        assert_eq!(result["status"], "INTERPRETED");
        assert_eq!(
            result["event"]["eventId"],
            "public-26a433baceb1afbc14bb73aedf0b35fe"
        );
        assert_eq!(result["event"]["attentionDeltaPpm"], -1_250);
        assert_eq!(result["event"]["pressureDeltaBps"], -5_000);
    }

    #[test]
    fn inactive_signal_returns_empty_without_event() {
        let result = parse(&interpret_json(
            r#"{"instrumentId":"equity:a","dayId":2,"tick":0,"batch":{"instrumentId":"equity:a","batchHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","signals":[{"sourceDay":0,"expiresAfterDays":0,"attentionDeltaPpm":1000,"pressureDeltaBps":1000,"factionActivationPpm":250000,"liquidityReductionPpm":50000,"sourceWeightPpm":1000000}]}}"#,
        ));
        assert_eq!(result["status"], "EMPTY");
        assert!(result["event"].is_null());
        assert!(result["diagnosticCode"].is_null());
    }

    #[test]
    fn invalid_hash_batch_and_extra_fields_fail_closed() {
        let bad_hash = parse(&interpret_json(
            r#"{"instrumentId":"equity:a","dayId":0,"tick":0,"batch":{"instrumentId":"equity:a","batchHash":"bad","signals":[{"sourceDay":0,"expiresAfterDays":0,"attentionDeltaPpm":0,"pressureDeltaBps":0,"factionActivationPpm":0,"liquidityReductionPpm":0,"sourceWeightPpm":0}]}}"#,
        ));
        assert_eq!(bad_hash["diagnosticCode"], "SXB-PUBLIC-SIGNAL-BATCH-HASH");
        let extra = parse(&interpret_json(
            r#"{"instrumentId":"equity:a","dayId":0,"tick":0,"batch":{"instrumentId":"equity:a","batchHash":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc","signals":[]},"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-PUBLIC-SIGNAL-REQUEST");
        assert!(extra["event"].is_null());
    }
}
