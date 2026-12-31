//! 行情周期历史样本预算的无状态 ABI。
//!
//! 职责：严格解析周期枚举名并返回 `sxb-application` 计算的历史样本预算。
//! 边界：不读取 live handle、市场、价格、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::parse_market_performance_period;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PeriodRequest {
    period: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PeriodResult {
    schema_version: u32,
    status: &'static str,
    history_sample_limit: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl PeriodResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            history_sample_limit: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: PeriodRequest) -> PeriodResult {
    let serialize = |value: PeriodResult| value;
    match parse_market_performance_period(&request.period) {
        Some(period) => serialize(PeriodResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            history_sample_limit: period.history_sample_limit(),
            diagnostic_code: None,
        }),
        None => serialize(PeriodResult::invalid("SXB-PERIOD-UNKNOWN")),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(PeriodResult::invalid("SXB-PERIOD-CAPACITY"));
    }
    let request: PeriodRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(PeriodResult::invalid("SXB-PERIOD-REQUEST")),
    };
    match parse_market_performance_period(&request.period) {
        Some(period) => serialize(PeriodResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            history_sample_limit: period.history_sample_limit(),
            diagnostic_code: None,
        }),
        None => serialize(PeriodResult::invalid("SXB-PERIOD-UNKNOWN")),
    }
}

#[cfg(test)]
fn serialize(result: PeriodResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"historySampleLimit\":null,\"diagnosticCode\":\"SXB-PERIOD-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_performance_period.rs
#[path = "wire_generated/live_runtime_market_performance_period.rs"]
mod _sxb_wire_generated_live_runtime_market_performance_period;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_performance_period::*;
// @sxb-wire-bindings-end live_runtime_market_performance_period.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_all_known_periods_and_rejects_unknown_or_extra_fields() {
        for (period, expected) in [
            ("WEEK", Some(14)),
            ("MONTH", Some(31)),
            ("QUARTER", Some(91)),
            ("HALF_YEAR", Some(181)),
            ("YEAR", Some(366)),
            ("THREE_YEAR", Some(1096)),
            ("SINCE_START", None),
        ] {
            let result = parse(&project_json(&format!(r#"{{"period":"{period}"}}"#)));
            assert_eq!(result["status"], "PROJECTED");
            if let Some(value) = expected {
                assert_eq!(result["historySampleLimit"], value);
            } else {
                assert!(result["historySampleLimit"].is_null());
            }
            assert!(result["diagnosticCode"].is_null());
        }

        let unknown = parse(&project_json(r#"{"period":"OTHER"}"#));
        assert_eq!(unknown["diagnosticCode"], "SXB-PERIOD-UNKNOWN");
        let extra = parse(&project_json(r#"{"period":"WEEK","extra":true}"#));
        assert_eq!(extra["diagnosticCode"], "SXB-PERIOD-REQUEST");
    }
}
