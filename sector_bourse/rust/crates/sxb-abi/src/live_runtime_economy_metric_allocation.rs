//! 市场到行业指标分摊的无状态 ABI。
//!
//! 职责：严格解析可选市场总量和行业值列表，调用 `sxb-application` 单源分摊。
//! 边界：不读取 live handle、经济观察、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{allocate_economy_metric, EconomyMetricAllocationErrorV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AllocationRequest {
    market_total: Option<i64>,
    industry_values: Vec<Option<i64>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AllocationResult {
    schema_version: u32,
    status: &'static str,
    industry_values: Vec<Option<i64>>,
    diagnostic_code: Option<&'static str>,
}

impl AllocationResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            industry_values: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn allocate_typed(request: AllocationRequest) -> AllocationResult {
    let serialize = |value: AllocationResult| value;
    match allocate_economy_metric(request.market_total, &request.industry_values) {
        Ok(values) => serialize(AllocationResult {
            schema_version: SCHEMA_VERSION,
            status: "ALLOCATED",
            industry_values: values,
            diagnostic_code: None,
        }),
        Err(EconomyMetricAllocationErrorV1::ArithmeticOverflow) => {
            serialize(AllocationResult::invalid(
                EconomyMetricAllocationErrorV1::ArithmeticOverflow.diagnostic_code(),
            ))
        }
    }
}

#[cfg(test)]
pub(crate) fn allocate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(AllocationResult::invalid("SXB-ECONOMY-ALLOCATION-CAPACITY"));
    }
    let request: AllocationRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(AllocationResult::invalid("SXB-ECONOMY-ALLOCATION-REQUEST")),
    };
    match allocate_economy_metric(request.market_total, &request.industry_values) {
        Ok(values) => serialize(AllocationResult {
            schema_version: SCHEMA_VERSION,
            status: "ALLOCATED",
            industry_values: values,
            diagnostic_code: None,
        }),
        Err(EconomyMetricAllocationErrorV1::ArithmeticOverflow) => {
            serialize(AllocationResult::invalid(
                EconomyMetricAllocationErrorV1::ArithmeticOverflow.diagnostic_code(),
            ))
        }
    }
}

#[cfg(test)]
fn serialize(result: AllocationResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"industryValues\":[],\"diagnosticCode\":\"SXB-ECONOMY-ALLOCATION-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_economy_metric_allocation.rs
#[path = "wire_generated/live_runtime_economy_metric_allocation.rs"]
mod _sxb_wire_generated_live_runtime_economy_metric_allocation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_economy_metric_allocation::*;
// @sxb-wire-bindings-end live_runtime_economy_metric_allocation.rs

#[cfg(test)]
mod tests {
    use super::allocate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn allocates_stable_remainder_and_preserves_positive_values() {
        let zeroes = parse(&allocate_json(
            r#"{"marketTotal":10,"industryValues":[0,0,0]}"#,
        ));
        assert_eq!(zeroes["status"], "ALLOCATED");
        assert_eq!(zeroes["industryValues"], serde_json::json!([4, 3, 3]));
        assert!(zeroes["diagnosticCode"].is_null());

        let mixed = parse(&allocate_json(
            r#"{"marketTotal":1000,"industryValues":[300,null,0,null]}"#,
        ));
        assert_eq!(
            mixed["industryValues"],
            serde_json::json!([300, 350, 0, 350])
        );
    }

    #[test]
    fn overflow_and_unknown_fields_fail_closed() {
        let overflow = parse(&allocate_json(
            r#"{"marketTotal":9223372036854775807,"industryValues":[9223372036854775807,9223372036854775807,null]}"#,
        ));
        assert_eq!(
            overflow["diagnosticCode"],
            "SXB-ECONOMY-ALLOCATION-OVERFLOW"
        );

        let extra = parse(&allocate_json(
            r#"{"marketTotal":1,"industryValues":[null],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-ECONOMY-ALLOCATION-REQUEST");
    }
}
