//! 市场开日双边报价的无状态 ABI104。
//!
//! 职责：严格解析参考价与基点价差并调用 `sxb-market` 单源报价算法。
//! 边界：不读取 live handle、订单、游戏 API 或存档；非法输入稳定拒绝。
//! 最近修改：2026-12-19。

use serde::{Deserialize, Serialize};
use sxb_market::calculate_market_day_open_quote_v1;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuoteRequest {
    reference_price_raw: i64,
    spread_bps: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct QuoteResponse {
    schema_version: u32,
    status: &'static str,
    bid_price_raw: Option<i64>,
    ask_price_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl QuoteResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            bid_price_raw: None,
            ask_price_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn evaluate_typed(request: QuoteRequest) -> QuoteResponse {
    let serialize = |value: QuoteResponse| value;
    match calculate_market_day_open_quote_v1(request.reference_price_raw, request.spread_bps) {
        Ok(result) => serialize(QuoteResponse {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            bid_price_raw: Some(result.bid().raw()),
            ask_price_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(QuoteResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(QuoteResponse::invalid("SXB-DAY-OPEN-QUOTE-CAPACITY"));
    }
    let request: QuoteRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(QuoteResponse::invalid("SXB-DAY-OPEN-QUOTE-REQUEST")),
    };
    match calculate_market_day_open_quote_v1(request.reference_price_raw, request.spread_bps) {
        Ok(result) => serialize(QuoteResponse {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            bid_price_raw: Some(result.bid().raw()),
            ask_price_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(QuoteResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: QuoteResponse) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"bidPriceRaw\":null,\"askPriceRaw\":null,\"diagnosticCode\":\"SXB-DAY-OPEN-QUOTE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_day_open_quote.rs
#[path = "wire_generated/live_runtime_market_day_open_quote.rs"]
mod _sxb_wire_generated_live_runtime_market_day_open_quote;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_day_open_quote::*;
// @sxb-wire-bindings-end live_runtime_market_day_open_quote.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn calculates_closed_bid_and_ask() {
        let result = parse(&evaluate_json(
            r#"{"referencePriceRaw":100000,"spreadBps":100}"#,
        ));
        assert_eq!(result["status"], "CALCULATED");
        assert_eq!(result["bidPriceRaw"], 99_500);
        assert_eq!(result["askPriceRaw"], 100_500);
        assert!(result["diagnosticCode"].is_null());
    }

    #[test]
    fn rejects_invalid_price_and_extra_fields() {
        let invalid = parse(&evaluate_json(r#"{"referencePriceRaw":0,"spreadBps":100}"#));
        assert_eq!(invalid["diagnosticCode"], "SXB-DAY-OPEN-QUOTE-PRICE");
        let extra = parse(&evaluate_json(
            r#"{"referencePriceRaw":100000,"spreadBps":100,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-DAY-OPEN-QUOTE-REQUEST");
    }
}
