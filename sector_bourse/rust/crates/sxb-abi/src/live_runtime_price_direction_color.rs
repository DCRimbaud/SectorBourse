//! 涨跌配色配置解析的无状态 ABI。
//!
//! 职责：严格解析可空配置值并返回规范化约定枚举。
//! 边界：不访问 UI、市场、账户、存档或交易语义。

use serde::{Deserialize, Serialize};
use sxb_application::PriceDirectionColorConventionV1;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConventionRequest {
    value: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConventionResult {
    schema_version: u32,
    status: &'static str,
    convention: &'static str,
    diagnostic_code: Option<&'static str>,
}

fn parse_convention_typed(request: ConventionRequest) -> ConventionResult {
    let serialize = |value: ConventionResult| value;
    let convention = PriceDirectionColorConventionV1::from_setting(request.value.as_deref());
    serialize(ConventionResult {
        schema_version: SCHEMA_VERSION,
        status: "PARSED",
        convention: convention.persisted_name(),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn parse_convention_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return invalid_json();
    }
    let request: ConventionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return invalid_json(),
    };
    let convention = PriceDirectionColorConventionV1::from_setting(request.value.as_deref());
    serialize(ConventionResult {
        schema_version: SCHEMA_VERSION,
        status: "PARSED",
        convention: convention.persisted_name(),
        diagnostic_code: None,
    })
}

#[cfg(test)]
fn invalid_json() -> String {
    serialize(ConventionResult {
        schema_version: SCHEMA_VERSION,
        status: "INVALID_INPUT",
        convention: "",
        diagnostic_code: Some("SXB-COLOR-REQUEST"),
    })
}

#[cfg(test)]
fn serialize(result: ConventionResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"convention\":\"\",\"diagnosticCode\":\"SXB-COLOR-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_price_direction_color.rs
#[path = "wire_generated/live_runtime_price_direction_color.rs"]
mod _sxb_wire_generated_live_runtime_price_direction_color;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_price_direction_color::*;
// @sxb-wire-bindings-end live_runtime_price_direction_color.rs

#[cfg(test)]
mod tests {
    use super::parse_convention_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn returns_normalized_convention_for_known_aliases() {
        let chinese = parse(&parse_convention_json(r#"{"value":"red_up_green_down"}"#));
        assert_eq!(chinese["status"], "PARSED");
        assert_eq!(chinese["convention"], "CHINESE");
        assert!(chinese["diagnosticCode"].is_null());

        let auto = parse(&parse_convention_json(r#"{"value":"AUTO"}"#));
        assert_eq!(auto["convention"], "AUTO");
    }

    #[test]
    fn unknown_or_missing_falls_back_and_unknown_field_fails_closed() {
        let missing = parse(&parse_convention_json("{}"));
        assert_eq!(missing["convention"], "INTERNATIONAL");

        let unknown = parse(&parse_convention_json(r#"{"value":"x","extra":true}"#));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-COLOR-REQUEST");
    }
}
