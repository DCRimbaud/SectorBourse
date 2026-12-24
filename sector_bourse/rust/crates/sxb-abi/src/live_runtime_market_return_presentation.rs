//! 行情周期收益展示投影的无状态 ABI。
//!
//! 职责：严格解析展示价、可选参考价和证据状态，调用 `sxb-application` 单源投影。
//! 边界：不读取 live handle、市场、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{project_market_return_presentation, MarketReturnPresentationV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReturnRequest {
    display_price_raw: i64,
    reference_price_raw: Option<i64>,
    presentation_status: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReturnResult {
    schema_version: u32,
    status: &'static str,
    presentation_status: Option<&'static str>,
    display_price_raw: Option<i64>,
    reference_price_raw: Option<i64>,
    change_ppm: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl ReturnResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            presentation_status: None,
            display_price_raw: None,
            reference_price_raw: None,
            change_ppm: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: ReturnRequest) -> ReturnResult {
    let serialize = |value: ReturnResult| value;
    match project_market_return_presentation(
        request.display_price_raw,
        request.reference_price_raw,
        &request.presentation_status,
    ) {
        Ok(projection) => serialize(project_result(projection)),
        Err(_) => serialize(ReturnResult::invalid("SXB-RETURN-PRESENTATION-INPUT")),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ReturnResult::invalid("SXB-RETURN-PRESENTATION-CAPACITY"));
    }
    let request: ReturnRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ReturnResult::invalid("SXB-RETURN-PRESENTATION-REQUEST")),
    };
    match project_market_return_presentation(
        request.display_price_raw,
        request.reference_price_raw,
        &request.presentation_status,
    ) {
        Ok(projection) => serialize(project_result(projection)),
        Err(_) => serialize(ReturnResult::invalid("SXB-RETURN-PRESENTATION-INPUT")),
    }
}

fn project_result(projection: MarketReturnPresentationV1) -> ReturnResult {
    ReturnResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        presentation_status: Some(projection.status().as_str()),
        display_price_raw: Some(projection.display_price_raw()),
        reference_price_raw: projection.reference_price_raw(),
        change_ppm: projection.change_ppm(),
        diagnostic_code: None,
    }
}

#[cfg(test)]
fn serialize(result: ReturnResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"presentationStatus\":null,\"displayPriceRaw\":null,\"referencePriceRaw\":null,\"changePpm\":null,\"diagnosticCode\":\"SXB-RETURN-PRESENTATION-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_return_presentation.rs
#[path = "wire_generated/live_runtime_market_return_presentation.rs"]
mod _sxb_wire_generated_live_runtime_market_return_presentation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_return_presentation::*;
// @sxb-wire-bindings-end live_runtime_market_return_presentation.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_available_and_missing_history_states() {
        let available = parse(&project_json(
            r#"{"displayPriceRaw":10500,"referencePriceRaw":10000,"presentationStatus":"AVAILABLE"}"#,
        ));
        assert_eq!(available["status"], "PROJECTED");
        assert_eq!(available["presentationStatus"], "AVAILABLE");
        assert_eq!(available["changePpm"], 50_000);

        let pending = parse(&project_json(
            r#"{"displayPriceRaw":10000,"referencePriceRaw":null,"presentationStatus":"INSUFFICIENT_HISTORY"}"#,
        ));
        assert_eq!(pending["presentationStatus"], "INSUFFICIENT_HISTORY");
        assert!(pending["referencePriceRaw"].is_null());
        assert!(pending["changePpm"].is_null());
    }

    #[test]
    fn invalid_input_and_extra_fields_fail_closed() {
        let invalid = parse(&project_json(
            r#"{"displayPriceRaw":1,"referencePriceRaw":null,"presentationStatus":"AVAILABLE"}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-RETURN-PRESENTATION-INPUT");

        let extra = parse(&project_json(
            r#"{"displayPriceRaw":1,"referencePriceRaw":1,"presentationStatus":"AVAILABLE","extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-RETURN-PRESENTATION-REQUEST");
    }
}
