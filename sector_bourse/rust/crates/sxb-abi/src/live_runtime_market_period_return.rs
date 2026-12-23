//! 市场周期收益参考价的无状态 ABI。
//!
//! 职责：严格解析 committed 价格样本并调用 `sxb-application` 单源窗口算法。
//! 边界：不访问 live handle、市场、UI 或持久化。

use serde::{Deserialize, Serialize};
use sxb_application::{market_period_reference_price_raw, MarketPeriodPriceSampleV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SampleRequest {
    day_id: i64,
    tick: i64,
    price_raw: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReferenceRequest {
    samples: Vec<SampleRequest>,
    current_day_id: i64,
    lookback_days: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReferenceResult {
    schema_version: u32,
    status: &'static str,
    reference_price_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl ReferenceResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            reference_price_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn reference_price_typed(request: ReferenceRequest) -> ReferenceResult {
    let serialize = |value: ReferenceResult| value;
    let mut samples = Vec::with_capacity(request.samples.len());
    for sample in request.samples {
        match MarketPeriodPriceSampleV1::new(sample.day_id, sample.tick, sample.price_raw) {
            Ok(sample) => samples.push(sample),
            Err(error) => {
                return serialize(ReferenceResult::invalid(error.diagnostic_code()));
            }
        }
    }
    match market_period_reference_price_raw(&samples, request.current_day_id, request.lookback_days)
    {
        Ok(reference_price_raw) => serialize(ReferenceResult {
            schema_version: SCHEMA_VERSION,
            status: "AVAILABLE",
            reference_price_raw,
            diagnostic_code: None,
        }),
        Err(error) => serialize(ReferenceResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn reference_price_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ReferenceResult::invalid("SXB-RETURN-CAPACITY"));
    }
    let request: ReferenceRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ReferenceResult::invalid("SXB-RETURN-REQUEST")),
    };
    let mut samples = Vec::with_capacity(request.samples.len());
    for sample in request.samples {
        match MarketPeriodPriceSampleV1::new(sample.day_id, sample.tick, sample.price_raw) {
            Ok(sample) => samples.push(sample),
            Err(error) => {
                return serialize(ReferenceResult::invalid(error.diagnostic_code()));
            }
        }
    }
    match market_period_reference_price_raw(&samples, request.current_day_id, request.lookback_days)
    {
        Ok(reference_price_raw) => serialize(ReferenceResult {
            schema_version: SCHEMA_VERSION,
            status: "AVAILABLE",
            reference_price_raw,
            diagnostic_code: None,
        }),
        Err(error) => serialize(ReferenceResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: ReferenceResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"referencePriceRaw\":null,\"diagnosticCode\":\"SXB-RETURN-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_period_return.rs
#[path = "wire_generated/live_runtime_market_period_return.rs"]
mod _sxb_wire_generated_live_runtime_market_period_return;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_period_return::*;
// @sxb-wire-bindings-end live_runtime_market_period_return.rs

#[cfg(test)]
mod tests {
    use super::reference_price_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn selects_target_window_or_earliest_history() {
        let target = parse(&reference_price_json(
            r#"{"samples":[{"dayId":69,"tick":1,"priceRaw":690},{"dayId":70,"tick":0,"priceRaw":700},{"dayId":70,"tick":1,"priceRaw":701},{"dayId":100,"tick":0,"priceRaw":1000}],"currentDayId":100,"lookbackDays":30}"#,
        ));
        assert_eq!(target["status"], "AVAILABLE");
        assert_eq!(target["referencePriceRaw"], 701);

        let short = parse(&reference_price_json(
            r#"{"samples":[{"dayId":1,"tick":0,"priceRaw":100},{"dayId":2,"tick":0,"priceRaw":101}],"currentDayId":2,"lookbackDays":365}"#,
        ));
        assert_eq!(short["referencePriceRaw"], 100);
    }

    #[test]
    fn empty_is_available_none_and_invalid_input_fails_closed() {
        let empty = parse(&reference_price_json(
            r#"{"samples":[],"currentDayId":10,"lookbackDays":30}"#,
        ));
        assert_eq!(empty["status"], "AVAILABLE");
        assert!(empty["referencePriceRaw"].is_null());

        let invalid = parse(&reference_price_json(
            r#"{"samples":[],"currentDayId":10,"lookbackDays":0}"#,
        ));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-RETURN-LOOKBACK");
    }
}
