//! 持仓平均成本显示文本的无状态 ABI。
//!
//! 职责：严格解析带符号成本与股数并返回 Rust 计算的平均成本文本。
//! 边界：只用于显示，不读取或修改持仓、账本、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::holding_average_cost_price_text;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct HoldingPriceRequest {
    signed_cost_minor: i64,
    signed_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HoldingPriceResult {
    schema_version: u32,
    status: &'static str,
    text: Option<String>,
    diagnostic_code: Option<&'static str>,
}

impl HoldingPriceResult {
    #[cfg(test)]
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            text: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn format_typed(request: HoldingPriceRequest) -> HoldingPriceResult {
    let serialize = |value: HoldingPriceResult| value;
    serialize(HoldingPriceResult {
        schema_version: SCHEMA_VERSION,
        status: "FORMATTED",
        text: Some(holding_average_cost_price_text(
            request.signed_cost_minor,
            request.signed_units,
        )),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn format_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(HoldingPriceResult::invalid("SXB-HOLDING-PRICE-CAPACITY"));
    }
    let request: HoldingPriceRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(HoldingPriceResult::invalid("SXB-HOLDING-PRICE-REQUEST")),
    };
    serialize(HoldingPriceResult {
        schema_version: SCHEMA_VERSION,
        status: "FORMATTED",
        text: Some(holding_average_cost_price_text(
            request.signed_cost_minor,
            request.signed_units,
        )),
        diagnostic_code: None,
    })
}

#[cfg(test)]
fn serialize(result: HoldingPriceResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"text\":null,\"diagnosticCode\":\"SXB-HOLDING-PRICE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_holding_price_display.rs
#[path = "wire_generated/live_runtime_holding_price_display.rs"]
mod _sxb_wire_generated_live_runtime_holding_price_display;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_holding_price_display::*;
// @sxb-wire-bindings-end live_runtime_holding_price_display.rs

#[cfg(test)]
mod tests {
    use super::format_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn formats_fixed_point_average_price_and_invalid_display() {
        let value = parse(&format_json(
            r#"{"signedCostMinor":1283329100,"signedUnits":100}"#,
        ));
        assert_eq!(value["status"], "FORMATTED");
        assert_eq!(value["text"], "1283.3291");
        assert!(value["diagnosticCode"].is_null());

        let invalid_average = parse(&format_json(r#"{"signedCostMinor":-100,"signedUnits":10}"#));
        assert_eq!(invalid_average["text"], "-");

        let extra = parse(&format_json(
            r#"{"signedCostMinor":1,"signedUnits":1,"extra":true}"#,
        ));
        assert_eq!(extra["status"], "INVALID_INPUT");
        assert_eq!(extra["diagnosticCode"], "SXB-HOLDING-PRICE-REQUEST");
    }
}
