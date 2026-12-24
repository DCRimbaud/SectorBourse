//! 市场 tick 价格转移的无状态 ABI103。
//!
//! 职责：严格解析规范市场身份、tick、当前价格、活动预算与价差，并调用 `sxb-market` 单源算法。
//! 边界：不读取 live handle、游戏 API、订单、成交、账户或存档；畸形请求与非法价格稳定拒绝。
//! 最近修改：2026-12-19。

use serde::{Deserialize, Serialize};
use sxb_market::{transition_market_price_v1, MarketPriceTransitionInputV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TransitionRequest {
    instrument_id: String,
    generation_id: String,
    day_id: i64,
    next_tick: i64,
    current_clean_mark_raw: i64,
    tick_budget_units: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransitionResponse {
    schema_version: u32,
    status: &'static str,
    clean_mark_raw: Option<i64>,
    bid_raw: Option<i64>,
    ask_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl TransitionResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            clean_mark_raw: None,
            bid_raw: None,
            ask_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn evaluate_typed(request: TransitionRequest) -> TransitionResponse {
    let serialize = |value: TransitionResponse| value;
    let input = MarketPriceTransitionInputV1 {
        instrument_id: &request.instrument_id,
        generation_id: &request.generation_id,
        day_id: request.day_id,
        next_tick: request.next_tick,
        current_clean_mark_raw: request.current_clean_mark_raw,
        tick_budget_units: request.tick_budget_units,
        spread_bps: request.spread_bps,
        effective_spread_bps: request.effective_spread_bps,
    };
    match transition_market_price_v1(input) {
        Ok(result) => serialize(TransitionResponse {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            clean_mark_raw: Some(result.clean_mark().raw()),
            bid_raw: Some(result.bid().raw()),
            ask_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(TransitionResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(TransitionResponse::invalid("SXB-PRICE-TRANSITION-CAPACITY"));
    }
    let request: TransitionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(TransitionResponse::invalid("SXB-PRICE-TRANSITION-REQUEST")),
    };
    let input = MarketPriceTransitionInputV1 {
        instrument_id: &request.instrument_id,
        generation_id: &request.generation_id,
        day_id: request.day_id,
        next_tick: request.next_tick,
        current_clean_mark_raw: request.current_clean_mark_raw,
        tick_budget_units: request.tick_budget_units,
        spread_bps: request.spread_bps,
        effective_spread_bps: request.effective_spread_bps,
    };
    match transition_market_price_v1(input) {
        Ok(result) => serialize(TransitionResponse {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            clean_mark_raw: Some(result.clean_mark().raw()),
            bid_raw: Some(result.bid().raw()),
            ask_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(TransitionResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: TransitionResponse) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"cleanMarkRaw\":null,\"bidRaw\":null,\"askRaw\":null,\"diagnosticCode\":\"SXB-PRICE-TRANSITION-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_price_transition.rs
#[path = "wire_generated/live_runtime_market_price_transition.rs"]
mod _sxb_wire_generated_live_runtime_market_price_transition;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_price_transition::*;
// @sxb-wire-bindings-end live_runtime_market_price_transition.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_clean_mark_bid_and_ask_with_closed_schema() {
        let result = parse(&evaluate_json(
            r#"{"instrumentId":"equity:aaa","generationId":"0000000001","dayId":101,"nextTick":3,"currentCleanMarkRaw":100000,"tickBudgetUnits":800,"spreadBps":100,"effectiveSpreadBps":100}"#,
        ));
        assert_eq!(result["schemaVersion"], 1);
        assert_eq!(result["status"], "TRANSITIONED");
        assert_eq!(result["cleanMarkRaw"], 99_980);
        assert_eq!(result["bidRaw"], 99_480);
        assert_eq!(result["askRaw"], 100_480);
        assert!(result["diagnosticCode"].is_null());
    }

    #[test]
    fn invalid_price_and_unknown_fields_fail_closed() {
        let invalid = parse(&evaluate_json(
            r#"{"instrumentId":"equity:aaa","generationId":"0000000001","dayId":101,"nextTick":3,"currentCleanMarkRaw":0,"tickBudgetUnits":800,"spreadBps":100,"effectiveSpreadBps":100}"#,
        ));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-PRICE-TRANSITION-PRICE");
        assert!(invalid["cleanMarkRaw"].is_null());

        let extra = parse(&evaluate_json(
            r#"{"instrumentId":"equity:aaa","generationId":"0000000001","dayId":101,"nextTick":3,"currentCleanMarkRaw":100000,"tickBudgetUnits":800,"spreadBps":100,"effectiveSpreadBps":100,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-PRICE-TRANSITION-REQUEST");
    }
}
