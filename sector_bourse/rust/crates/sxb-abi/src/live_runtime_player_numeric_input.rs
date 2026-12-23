//! 玩家数值输入解析的无状态 ABI。
//!
//! 职责：按输入类别严格分派到 `sxb-application` 整数、价格和百分比解析。
//! 边界：不读取 live handle、市场、账户、订单或存档，也不执行命令。

use serde::{Deserialize, Serialize};
use sxb_application::{
    parse_player_credits, parse_player_percent_bps, parse_player_price_raw, parse_player_quantity,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct NumericRequest {
    kind: String,
    text: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct NumericResult {
    schema_version: u32,
    status: &'static str,
    long_value: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl NumericResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            long_value: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn parse_typed(request: NumericRequest) -> NumericResult {
    let serialize = |value: NumericResult| value;
    let parsed = match request.kind.as_str() {
        "CREDITS" => parse_player_credits(&request.text),
        "QUANTITY" => parse_player_quantity(&request.text),
        "PRICE" => parse_player_price_raw(&request.text),
        "PERCENT_BPS" => parse_player_percent_bps(&request.text),
        _ => return serialize(NumericResult::invalid("SXB-NUMERIC-KIND")),
    };
    match parsed {
        Ok(value) => serialize(NumericResult {
            schema_version: SCHEMA_VERSION,
            status: "PARSED",
            long_value: Some(value),
            diagnostic_code: None,
        }),
        Err(error) => serialize(NumericResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn parse_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(NumericResult::invalid("SXB-NUMERIC-CAPACITY"));
    }
    let request: NumericRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(NumericResult::invalid("SXB-NUMERIC-REQUEST")),
    };
    let parsed = match request.kind.as_str() {
        "CREDITS" => parse_player_credits(&request.text),
        "QUANTITY" => parse_player_quantity(&request.text),
        "PRICE" => parse_player_price_raw(&request.text),
        "PERCENT_BPS" => parse_player_percent_bps(&request.text),
        _ => return serialize(NumericResult::invalid("SXB-NUMERIC-KIND")),
    };
    match parsed {
        Ok(value) => serialize(NumericResult {
            schema_version: SCHEMA_VERSION,
            status: "PARSED",
            long_value: Some(value),
            diagnostic_code: None,
        }),
        Err(error) => serialize(NumericResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: NumericResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"longValue\":null,\"diagnosticCode\":\"SXB-NUMERIC-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_player_numeric_input.rs
#[path = "wire_generated/live_runtime_player_numeric_input.rs"]
mod _sxb_wire_generated_live_runtime_player_numeric_input;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_player_numeric_input::*;
// @sxb-wire-bindings-end live_runtime_player_numeric_input.rs

#[cfg(test)]
mod tests {
    use super::parse_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn dispatches_all_numeric_input_kinds() {
        let credits = parse(&parse_json(r#"{"kind":"CREDITS","text":" 1000 "}"#));
        assert_eq!(credits["status"], "PARSED");
        assert_eq!(credits["longValue"], 1_000);

        let quantity = parse(&parse_json(r#"{"kind":"QUANTITY","text":"5503100"}"#));
        assert_eq!(quantity["longValue"], 5_503_100);

        let price = parse(&parse_json(r#"{"kind":"PRICE","text":"1.2345"}"#));
        assert_eq!(price["longValue"], 12_345);

        let percent = parse(&parse_json(r#"{"kind":"PERCENT_BPS","text":"10.5"}"#));
        assert_eq!(percent["longValue"], 1_050);
    }

    #[test]
    fn invalid_kind_text_and_extra_fields_fail_closed() {
        let zero = parse(&parse_json(r#"{"kind":"QUANTITY","text":"0"}"#));
        assert_eq!(zero["diagnosticCode"], "SXB-NUMERIC-RANGE");

        let precision = parse(&parse_json(r#"{"kind":"PRICE","text":"0.00001"}"#));
        assert_eq!(precision["diagnosticCode"], "SXB-NUMERIC-FORMAT");

        let kind = parse(&parse_json(r#"{"kind":"OTHER","text":"1"}"#));
        assert_eq!(kind["diagnosticCode"], "SXB-NUMERIC-KIND");

        let extra = parse(&parse_json(r#"{"kind":"CREDITS","text":"1","extra":true}"#));
        assert_eq!(extra["diagnosticCode"], "SXB-NUMERIC-REQUEST");
    }
}
