//! 股票每日流动性策略的无状态 ABI。
//!
//! 职责：严格解析公司市值和经济证据，调用 `sxb-application` 返回归一流动性参数。
//! 边界：不读取公司对象、运行时句柄、游戏 API、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{project_equity_market_liquidity_policy, EquityMarketLiquidityPolicyErrorV1};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    market_cap_credits: i64,
    income_minor_units: i64,
    upkeep_minor_units: i64,
    disruption_minor_units: i64,
    market_count: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PolicyResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    policy: Option<PolicyView>,
}

impl PolicyResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            policy: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PolicyView {
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(PolicyResponse::invalid("SXB-EQUITY-LIQUIDITY-CAPACITY"));
    }
    let request: PolicyRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(PolicyResponse::invalid("SXB-EQUITY-LIQUIDITY-REQUEST")),
    };
    let projection = match project_equity_market_liquidity_policy(
        request.market_cap_credits,
        request.income_minor_units,
        request.upkeep_minor_units,
        request.disruption_minor_units,
        request.market_count,
    ) {
        Ok(projection) => projection,
        Err(error) => return serialize(PolicyResponse::invalid(diagnostic_code(error))),
    };
    serialize(PolicyResponse {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        diagnostic_code: None,
        policy: Some(PolicyView {
            daily_liquidity_rate_ppm: projection.daily_liquidity_rate_ppm,
            total_spread_rate_ppm: projection.total_spread_rate_ppm,
            maximum_daily_volume_units: projection.maximum_daily_volume_units,
        }),
    })
}

fn diagnostic_code(error: EquityMarketLiquidityPolicyErrorV1) -> &'static str {
    error.diagnostic_code()
}

fn serialize(response: PolicyResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-EQUITY-LIQUIDITY-SERIALIZE\",\"policy\":null}".to_owned()
    })
}

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_bounded_policy_with_exact_rates() {
        let response = parse(&project_json(
            r#"{"marketCapCredits":6300000000,"incomeMinorUnits":1000000,"upkeepMinorUnits":1000000,"disruptionMinorUnits":0,"marketCount":1}"#,
        ));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["policy"]["dailyLiquidityRatePpm"], 10_000);
        assert_eq!(response["policy"]["totalSpreadRatePpm"], 7_000);
        assert_eq!(
            response["policy"]["maximumDailyVolumeUnits"],
            1_000_000_000_i64
        );
    }

    #[test]
    fn invalid_input_and_unknown_fields_fail_closed_without_policy() {
        let invalid = parse(&project_json(
            r#"{"marketCapCredits":0,"incomeMinorUnits":0,"upkeepMinorUnits":0,"disruptionMinorUnits":0,"marketCount":1}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-EQUITY-LIQUIDITY-INPUT");
        assert!(invalid["policy"].is_null());
        let unknown = parse(&project_json(
            r#"{"marketCapCredits":1,"incomeMinorUnits":0,"upkeepMinorUnits":0,"disruptionMinorUnits":0,"marketCount":1,"extra":true}"#,
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-EQUITY-LIQUIDITY-REQUEST");
    }
}
