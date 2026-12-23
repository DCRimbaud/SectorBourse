//! 信用点展示格式化的无状态 ABI。
//!
//! 职责：严格解析定点金额、缩写开关和输出模式，返回 Rust 计算的稳定文本。
//! 边界：只用于展示，不读取或修改账户、订单、账本或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{format_credit_amount, CreditAmountFormatModeV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct FormatRequest {
    minor_units: i64,
    abbreviate_large_amounts: bool,
    mode: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct FormatResult {
    schema_version: u32,
    status: &'static str,
    text: Option<String>,
    diagnostic_code: Option<&'static str>,
}

impl FormatResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            text: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

pub(crate) fn format_typed(request: FormatRequest) -> FormatResult {
    let serialize = |value: FormatResult| value;
    let mode = match request.mode.as_str() {
        "COMPACT" => CreditAmountFormatModeV1::Compact,
        "COMPACT_CREDITS" => CreditAmountFormatModeV1::CompactCredits,
        "FULL" => CreditAmountFormatModeV1::Full,
        _ => return serialize(FormatResult::invalid("SXB-FORMAT-MODE")),
    };
    serialize(FormatResult {
        schema_version: SCHEMA_VERSION,
        status: "FORMATTED",
        text: Some(format_credit_amount(
            request.minor_units,
            request.abbreviate_large_amounts,
            mode,
        )),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn format_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(FormatResult::invalid("SXB-FORMAT-CAPACITY"));
    }
    let request: FormatRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(FormatResult::invalid("SXB-FORMAT-REQUEST")),
    };
    serialize(format_typed(request))
}

#[cfg(test)]
fn serialize(result: FormatResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"text\":null,\"diagnosticCode\":\"SXB-FORMAT-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_credit_amount_format.rs
#[path = "wire_generated/live_runtime_credit_amount_format.rs"]
mod _sxb_wire_generated_live_runtime_credit_amount_format;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_credit_amount_format::*;
// @sxb-wire-bindings-end live_runtime_credit_amount_format.rs

#[cfg(test)]
mod tests {
    use super::format_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn compact_credits_matches_exact_rust_policy() {
        let result = parse(&format_json(
            r#"{"minorUnits":21500000000000,"abbreviateLargeAmounts":true,"mode":"COMPACT_CREDITS"}"#,
        ));
        assert_eq!(result["status"], "FORMATTED");
        assert_eq!(result["text"], "2.15B cr");
        assert!(result["diagnosticCode"].is_null());
    }

    #[test]
    fn full_long_min_and_invalid_mode_fail_closed() {
        let full = parse(&format_json(
            r#"{"minorUnits":-9223372036854775808,"abbreviateLargeAmounts":true,"mode":"FULL"}"#,
        ));
        assert_eq!(full["text"], "-922337203685477.5808");

        let invalid = parse(&format_json(
            r#"{"minorUnits":1,"abbreviateLargeAmounts":true,"mode":"OTHER"}"#,
        ));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-FORMAT-MODE");
    }
}
