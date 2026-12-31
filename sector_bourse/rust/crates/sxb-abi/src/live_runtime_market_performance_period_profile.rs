//! 行情周期回看窗口与历史样本预算的无状态 ABI。
//!
//! 职责：严格解析周期枚举名，并从 Rust 单源返回回看天数与历史样本预算。
//! 边界：不读取 live handle、市场、价格、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::parse_market_performance_period;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PeriodProfileRequest {
    period: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PeriodProfileResult {
    schema_version: u32,
    status: &'static str,
    lookback_days: Option<i64>,
    history_sample_limit: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl PeriodProfileResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            lookback_days: None,
            history_sample_limit: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_profile_typed(request: PeriodProfileRequest) -> PeriodProfileResult {
    let serialize = |value: PeriodProfileResult| value;
    match parse_market_performance_period(&request.period) {
        Some(period) => serialize(PeriodProfileResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            lookback_days: period.lookback_days(),
            history_sample_limit: period.history_sample_limit(),
            diagnostic_code: None,
        }),
        None => serialize(PeriodProfileResult::invalid("SXB-PERIOD-UNKNOWN")),
    }
}

#[cfg(test)]
pub(crate) fn project_profile_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(PeriodProfileResult::invalid("SXB-PERIOD-CAPACITY"));
    }
    let request: PeriodProfileRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(PeriodProfileResult::invalid("SXB-PERIOD-REQUEST")),
    };
    match parse_market_performance_period(&request.period) {
        Some(period) => serialize(PeriodProfileResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            lookback_days: period.lookback_days(),
            history_sample_limit: period.history_sample_limit(),
            diagnostic_code: None,
        }),
        None => serialize(PeriodProfileResult::invalid("SXB-PERIOD-UNKNOWN")),
    }
}

#[cfg(test)]
fn serialize(result: PeriodProfileResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"lookbackDays\":null,\"historySampleLimit\":null,\"diagnosticCode\":\"SXB-PERIOD-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_performance_period_profile.rs
#[path = "wire_generated/live_runtime_market_performance_period_profile.rs"]
mod _sxb_wire_generated_live_runtime_market_performance_period_profile;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_performance_period_profile::*;
// @sxb-wire-bindings-end live_runtime_market_performance_period_profile.rs

#[cfg(test)]
mod tests {
    use super::{project_profile_json, SCHEMA_VERSION};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_every_periods_lookback_and_history_budget() {
        for (period, lookback_days, history_sample_limit) in [
            ("WEEK", Some(7), Some(14)),
            ("MONTH", Some(30), Some(31)),
            ("QUARTER", Some(90), Some(91)),
            ("HALF_YEAR", Some(180), Some(181)),
            ("YEAR", Some(365), Some(366)),
            ("THREE_YEAR", Some(1095), Some(1096)),
            ("SINCE_START", None, None),
        ] {
            let result = parse(&project_profile_json(&format!(
                r#"{{"period":"{period}"}}"#
            )));
            assert_eq!(result["schemaVersion"], SCHEMA_VERSION);
            assert_eq!(result["status"], "PROJECTED");
            if let Some(value) = lookback_days {
                assert_eq!(result["lookbackDays"], value);
            } else {
                assert!(result["lookbackDays"].is_null());
            }
            if let Some(value) = history_sample_limit {
                assert_eq!(result["historySampleLimit"], value);
            } else {
                assert!(result["historySampleLimit"].is_null());
            }
            assert!(result["diagnosticCode"].is_null());
        }
    }

    #[test]
    fn rejects_unknown_malformed_and_oversized_requests() {
        let unknown = parse(&project_profile_json(r#"{"period":"OTHER"}"#));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-PERIOD-UNKNOWN");
        assert!(unknown["lookbackDays"].is_null());
        assert!(unknown["historySampleLimit"].is_null());

        let extra = parse(&project_profile_json(r#"{"period":"WEEK","extra":true}"#));
        assert_eq!(extra["diagnosticCode"], "SXB-PERIOD-REQUEST");

        let oversized = parse(&project_profile_json(
            &"x".repeat(super::super::MAX_LIVE_RUNTIME_REQUEST_BYTES + 1),
        ));
        assert_eq!(oversized["diagnosticCode"], "SXB-PERIOD-CAPACITY");
    }
}
