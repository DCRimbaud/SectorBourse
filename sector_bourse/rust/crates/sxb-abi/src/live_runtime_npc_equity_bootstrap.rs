//! NPC 股票 bootstrap 市值政策与单公司评估的无状态 ABI。
//!
//! 职责：严格解析政策范围、经营指标和停产暴露，调用 `sxb-application` 单源计算并返回
//! 版本化结果。边界：不访问 live handle、市场、UI 或持久化。

use serde::{Deserialize, Serialize};
use sxb_application::{
    market_cap_credits, reference_price, reprice_disruption, CompanyValuationMetricV1,
    CompanyValuationSectorRoleV1, NpcEquityBootstrapValuationPolicyV1,
    DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS, INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION,
    NPC_EQUITY_BOOTSTRAP_POLICY_VERSION,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    minimum_market_cap_credits: Option<i64>,
    maximum_market_cap_credits: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PolicyResult {
    schema_version: u32,
    status: &'static str,
    policy_version: Option<&'static str>,
    minimum_market_cap_credits: Option<i64>,
    maximum_market_cap_credits: Option<i64>,
    policy_hash: Option<String>,
    diagnostic_code: Option<&'static str>,
}

impl PolicyResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            policy_version: None,
            minimum_market_cap_credits: None,
            maximum_market_cap_credits: None,
            policy_hash: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MetricRequest {
    known_sum_minor_units: i64,
    source_count: u32,
    present_source_count: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DisruptionRequest {
    fully_complete: bool,
    known_total_exposure_minor_units: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EvaluateRequest {
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    role: String,
    income: MetricRequest,
    upkeep: MetricRequest,
    candidate_mark_available: bool,
    shares_outstanding_units: i64,
    tick_size_raw: i64,
    disruption: DisruptionRequest,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EvaluateResult {
    schema_version: u32,
    status: &'static str,
    policy_version: Option<&'static str>,
    policy_hash: Option<String>,
    market_cap_credits: Option<i64>,
    adjusted_market_cap_credits: Option<i64>,
    repricing_policy_version: Option<&'static str>,
    repricing_deduction_credits: Option<i64>,
    repricing_applied: bool,
    repricing_floored_at_minimum: bool,
    fundamental_reference_price_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl EvaluateResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            policy_version: None,
            policy_hash: None,
            market_cap_credits: None,
            adjusted_market_cap_credits: None,
            repricing_policy_version: None,
            repricing_deduction_credits: None,
            repricing_applied: false,
            repricing_floored_at_minimum: false,
            fundamental_reference_price_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

/// 返回配置范围的版本化政策元数据。
pub(crate) fn read_policy_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_policy(PolicyResult::invalid("SXB-BOOTSTRAP-CAPACITY"));
    }
    let request: PolicyRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_policy(PolicyResult::invalid("SXB-BOOTSTRAP-REQUEST")),
    };
    let minimum = request
        .minimum_market_cap_credits
        .unwrap_or(DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS);
    let maximum = request
        .maximum_market_cap_credits
        .unwrap_or(DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS);
    let policy = match NpcEquityBootstrapValuationPolicyV1::new(minimum, maximum) {
        Ok(policy) => policy,
        Err(error) => {
            return serialize_policy(PolicyResult::invalid(error.diagnostic_code()));
        }
    };
    serialize_policy(PolicyResult {
        schema_version: SCHEMA_VERSION,
        status: "POLICY_AVAILABLE",
        policy_version: Some(NPC_EQUITY_BOOTSTRAP_POLICY_VERSION),
        minimum_market_cap_credits: Some(policy.minimum_market_cap_credits()),
        maximum_market_cap_credits: Some(policy.maximum_market_cap_credits()),
        policy_hash: Some(policy.policy_hash().to_owned()),
        diagnostic_code: None,
    })
}

/// 计算单个公司的模型市值、停产重定价和可选基本面参考价。
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_evaluate(EvaluateResult::invalid("SXB-BOOTSTRAP-CAPACITY"));
    }
    let request: EvaluateRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_evaluate(EvaluateResult::invalid("SXB-BOOTSTRAP-REQUEST")),
    };
    let policy = match NpcEquityBootstrapValuationPolicyV1::new(
        request.minimum_market_cap_credits,
        request.maximum_market_cap_credits,
    ) {
        Ok(policy) => policy,
        Err(error) => {
            return serialize_evaluate(EvaluateResult::invalid(error.diagnostic_code()));
        }
    };
    let role = match parse_role(&request.role) {
        Some(role) => role,
        None => return serialize_evaluate(EvaluateResult::invalid("SXB-BOOTSTRAP-ROLE")),
    };
    let income = match metric(&request.income) {
        Some(metric) => metric,
        None => return serialize_evaluate(EvaluateResult::invalid("SXB-BOOTSTRAP-INCOME")),
    };
    let upkeep = match metric(&request.upkeep) {
        Some(metric) => metric,
        None => return serialize_evaluate(EvaluateResult::invalid("SXB-BOOTSTRAP-UPKEEP")),
    };
    let Some(market_cap) = market_cap_credits(
        role,
        income,
        upkeep,
        policy.minimum_market_cap_credits(),
        policy.maximum_market_cap_credits(),
    ) else {
        return serialize_evaluate(EvaluateResult {
            schema_version: SCHEMA_VERSION,
            status: "EVALUATED",
            policy_version: Some(NPC_EQUITY_BOOTSTRAP_POLICY_VERSION),
            policy_hash: Some(policy.policy_hash().to_owned()),
            market_cap_credits: None,
            adjusted_market_cap_credits: None,
            repricing_policy_version: None,
            repricing_deduction_credits: None,
            repricing_applied: false,
            repricing_floored_at_minimum: false,
            fundamental_reference_price_raw: None,
            diagnostic_code: None,
        });
    };
    let repricing = match reprice_disruption(
        market_cap,
        request.disruption.fully_complete,
        request.disruption.known_total_exposure_minor_units,
    ) {
        Ok(result) => result,
        Err(error) => {
            return serialize_evaluate(EvaluateResult::invalid(error.diagnostic_code()));
        }
    };
    let adjusted = repricing.adjusted_market_cap_credits();
    let fundamental = if request.candidate_mark_available {
        match reference_price(
            adjusted,
            request.shares_outstanding_units,
            request.tick_size_raw,
        ) {
            Ok(price) => price,
            Err(error) => {
                return serialize_evaluate(EvaluateResult::invalid(error.diagnostic_code()));
            }
        }
    } else {
        None
    };
    serialize_evaluate(EvaluateResult {
        schema_version: SCHEMA_VERSION,
        status: "EVALUATED",
        policy_version: Some(NPC_EQUITY_BOOTSTRAP_POLICY_VERSION),
        policy_hash: Some(policy.policy_hash().to_owned()),
        market_cap_credits: Some(market_cap),
        adjusted_market_cap_credits: Some(adjusted),
        repricing_policy_version: if repricing.applied() {
            Some(INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION)
        } else {
            None
        },
        repricing_deduction_credits: repricing.deduction_credits(),
        repricing_applied: repricing.applied(),
        repricing_floored_at_minimum: repricing.floored_at_minimum(),
        fundamental_reference_price_raw: fundamental,
        diagnostic_code: None,
    })
}

fn metric(request: &MetricRequest) -> Option<CompanyValuationMetricV1> {
    CompanyValuationMetricV1::new(
        request.known_sum_minor_units,
        request.source_count,
        request.present_source_count,
    )
    .ok()
}

fn parse_role(role: &str) -> Option<CompanyValuationSectorRoleV1> {
    match role {
        "PRODUCTIVE" => Some(CompanyValuationSectorRoleV1::Productive),
        "PROCESSING" => Some(CompanyValuationSectorRoleV1::Processing),
        "MANUFACTURING" => Some(CompanyValuationSectorRoleV1::Manufacturing),
        "LOGISTICS" => Some(CompanyValuationSectorRoleV1::Logistics),
        "SERVICES" => Some(CompanyValuationSectorRoleV1::Services),
        "DEFENSE" => Some(CompanyValuationSectorRoleV1::Defense),
        "GOVERNANCE" => Some(CompanyValuationSectorRoleV1::Governance),
        "SOCIAL" => Some(CompanyValuationSectorRoleV1::Social),
        "CAPITAL_PROJECT" => Some(CompanyValuationSectorRoleV1::CapitalProject),
        "RESEARCH" => Some(CompanyValuationSectorRoleV1::Research),
        "FINANCE" => Some(CompanyValuationSectorRoleV1::Finance),
        "UNCLASSIFIED" => Some(CompanyValuationSectorRoleV1::Unclassified),
        _ => None,
    }
}

fn serialize_policy(result: PolicyResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"policyVersion\":null,\"minimumMarketCapCredits\":null,\"maximumMarketCapCredits\":null,\"policyHash\":null,\"diagnosticCode\":\"SXB-BOOTSTRAP-SERIALIZE\"}".to_owned()
    })
}

fn serialize_evaluate(result: EvaluateResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"policyVersion\":null,\"policyHash\":null,\"marketCapCredits\":null,\"adjustedMarketCapCredits\":null,\"repricingPolicyVersion\":null,\"repricingDeductionCredits\":null,\"repricingApplied\":false,\"repricingFlooredAtMinimum\":false,\"fundamentalReferencePriceRaw\":null,\"diagnosticCode\":\"SXB-BOOTSTRAP-SERIALIZE\"}".to_owned()
    })
}

#[cfg(test)]
mod tests {
    use super::{evaluate_json, read_policy_json};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn policy_metadata_matches_rust_owner_hash() {
        let result = parse(&read_policy_json("{}"));
        assert_eq!(result["status"], "POLICY_AVAILABLE");
        assert_eq!(result["policyVersion"], "npc-equity-market-cap-anchor-v4");
        assert_eq!(
            result["policyHash"],
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1"
        );
    }

    #[test]
    fn evaluate_returns_bounded_cap_reprice_and_optional_reference_price() {
        let request = r#"{
            "minimumMarketCapCredits":6300000000,
            "maximumMarketCapCredits":20000000000,
            "role":"MANUFACTURING",
            "income":{"knownSumMinorUnits":3600000000,"sourceCount":1,"presentSourceCount":1},
            "upkeep":{"knownSumMinorUnits":1200000000,"sourceCount":1,"presentSourceCount":1},
            "candidateMarkAvailable":true,
            "sharesOutstandingUnits":10000000,
            "tickSizeRaw":100,
            "disruption":{"fullyComplete":true,"knownTotalExposureMinorUnits":60000}
        }"#;
        let result = parse(&evaluate_json(request));
        assert_eq!(result["status"], "EVALUATED");
        assert!(result["marketCapCredits"].as_i64().unwrap_or(0) >= 6_300_000_000);
        assert!(result["repricingApplied"].as_bool().unwrap_or(false));
        assert!(result["fundamentalReferencePriceRaw"].as_i64().unwrap_or(0) > 0);

        let no_mark = parse(&evaluate_json(&request.replace("true,", "false,")));
        assert!(no_mark["fundamentalReferencePriceRaw"].is_null());
    }
}
