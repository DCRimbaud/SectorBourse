//! 参与者确定性噪声信号的无状态 ABI。
//!
//! 职责：严格解析策略哈希、标的、游戏日和 tick，调用 `sxb-application` 返回三个 ppm 通道。
//! 边界：不读取运行时句柄、游戏 API、报价、账户、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{participant_channel_signals, ParticipantChannelSignalsV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    policy_hash: String,
    instrument_id: String,
    day_id: i64,
    tick: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SignalResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    signals: Option<SignalView>,
}

impl SignalResponse {
    #[cfg(test)]
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            signals: None,
        }
    }

    fn projected(signals: ParticipantChannelSignalsV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            signals: Some(SignalView {
                retail_noise_ppm: signals.retail_noise_ppm,
                institution_noise_ppm: signals.institution_noise_ppm,
                attention_noise_ppm: signals.attention_noise_ppm,
            }),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SignalView {
    retail_noise_ppm: i64,
    institution_noise_ppm: i64,
    attention_noise_ppm: i64,
}

fn project_typed(request: SignalRequest) -> SignalResponse {
    let serialize = |value: SignalResponse| value;
    serialize(SignalResponse::projected(participant_channel_signals(
        &request.policy_hash,
        &request.instrument_id,
        request.day_id,
        request.tick,
    )))
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(SignalResponse::invalid("SXB-PARTICIPANT-SIGNAL-CAPACITY"));
    }
    let request: SignalRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(SignalResponse::invalid("SXB-PARTICIPANT-SIGNAL-REQUEST"));
        }
    };
    serialize(SignalResponse::projected(participant_channel_signals(
        &request.policy_hash,
        &request.instrument_id,
        request.day_id,
        request.tick,
    )))
}

#[cfg(test)]
fn serialize(response: SignalResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PARTICIPANT-SIGNAL-SERIALIZE\",\"signals\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_deterministic_signal.rs
#[path = "wire_generated/live_runtime_participant_deterministic_signal.rs"]
mod _sxb_wire_generated_live_runtime_participant_deterministic_signal;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_deterministic_signal::*;
// @sxb-wire-bindings-end live_runtime_participant_deterministic_signal.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_java_compatible_noise_channels() {
        let response = parse(&project_json(&format!(
            "{{\"policyHash\":\"{}\",\"instrumentId\":\"eq.test\",\"dayId\":12,\"tick\":0}}",
            "a".repeat(64)
        )));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["signals"]["retailNoisePpm"], 63_873);
        assert_eq!(response["signals"]["institutionNoisePpm"], 12_815);
        assert_eq!(response["signals"]["attentionNoisePpm"], 55_566);

        let negative = parse(&project_json(&format!(
            "{{\"policyHash\":\"{}\",\"instrumentId\":\"instrument\",\"dayId\":-1,\"tick\":-9}}",
            "c".repeat(64)
        )));
        assert_eq!(negative["signals"]["retailNoisePpm"], 87_900);
        assert_eq!(negative["signals"]["institutionNoisePpm"], 94_836);
        assert_eq!(negative["signals"]["attentionNoisePpm"], 27_389);
    }

    #[test]
    fn rejects_unknown_or_missing_fields_closed() {
        let unknown = parse(&project_json(
            "{\"policyHash\":\"p\",\"instrumentId\":\"eq.x\",\"dayId\":1,\"tick\":0,\"extra\":true}",
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-PARTICIPANT-SIGNAL-REQUEST");
        assert!(unknown["signals"].is_null());
        let missing = parse(&project_json(
            "{\"policyHash\":\"p\",\"instrumentId\":\"eq.x\",\"dayId\":1}",
        ));
        assert_eq!(missing["diagnosticCode"], "SXB-PARTICIPANT-SIGNAL-REQUEST");
    }
}
