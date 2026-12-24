//! 钱包信用额度策略的无状态 ABI。
//!
//! 职责：严格解析额度配置与余额判定请求，调用 `sxb-application` 的冻结策略并返回闭合结果。
//! 边界：不读取活体句柄、游戏钱包、LunaLib、文件、存档或账本。

use serde::{Deserialize, Serialize};
use sxb_application::{
    resolve_wallet_credit_limit_policy, wallet_credit_limit_allows,
    WALLET_CREDIT_LIMIT_POLICY_VERSION_V1,
};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-WALLET-CREDIT-LIMIT-REQUEST";
const POLICY_DIAGNOSTIC: &str = "SXB-WALLET-CREDIT-LIMIT-POLICY";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-WALLET-CREDIT-LIMIT-CAPACITY";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ResolveRequest {
    #[serde(default)]
    configured_extended: Option<bool>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EvaluateRequest {
    policy_version: String,
    extended: bool,
    balance_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ResolveResponse {
    schema_version: u32,
    status: &'static str,
    policy_version: Option<&'static str>,
    extended: Option<bool>,
    maximum_balance_minor_units: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl ResolveResponse {
    #[cfg(test)]
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            policy_version: None,
            extended: None,
            maximum_balance_minor_units: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EvaluateResponse {
    schema_version: u32,
    status: &'static str,
    policy_version: Option<&'static str>,
    allowed: Option<bool>,
    diagnostic_code: Option<&'static str>,
}

impl EvaluateResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            policy_version: None,
            allowed: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

/// 解析钱包信用额度策略并返回严格 JSON。
fn resolve_typed(request: ResolveRequest) -> ResolveResponse {
    let serialize_resolve = |value: ResolveResponse| value;
    let policy = resolve_wallet_credit_limit_policy(request.configured_extended);
    serialize_resolve(ResolveResponse {
        schema_version: SCHEMA_VERSION,
        status: "RESOLVED",
        policy_version: Some(WALLET_CREDIT_LIMIT_POLICY_VERSION_V1),
        extended: Some(policy.is_extended()),
        maximum_balance_minor_units: Some(policy.maximum_balance_minor_units()),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn resolve_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_resolve(ResolveResponse::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: ResolveRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_resolve(ResolveResponse::invalid(REQUEST_DIAGNOSTIC)),
    };
    let policy = resolve_wallet_credit_limit_policy(request.configured_extended);
    serialize_resolve(ResolveResponse {
        schema_version: SCHEMA_VERSION,
        status: "RESOLVED",
        policy_version: Some(WALLET_CREDIT_LIMIT_POLICY_VERSION_V1),
        extended: Some(policy.is_extended()),
        maximum_balance_minor_units: Some(policy.maximum_balance_minor_units()),
        diagnostic_code: None,
    })
}

/// 判定一个余额是否符合冻结的钱包信用额度策略，并返回严格 JSON。
fn evaluate_typed(request: EvaluateRequest) -> EvaluateResponse {
    let serialize_evaluate = |value: EvaluateResponse| value;
    if request.policy_version != WALLET_CREDIT_LIMIT_POLICY_VERSION_V1 {
        return serialize_evaluate(EvaluateResponse::invalid(POLICY_DIAGNOSTIC));
    }
    let policy = resolve_wallet_credit_limit_policy(Some(request.extended));
    serialize_evaluate(EvaluateResponse {
        schema_version: SCHEMA_VERSION,
        status: "EVALUATED",
        policy_version: Some(WALLET_CREDIT_LIMIT_POLICY_VERSION_V1),
        allowed: Some(wallet_credit_limit_allows(
            &policy,
            request.balance_minor_units,
        )),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_evaluate(EvaluateResponse::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: EvaluateRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_evaluate(EvaluateResponse::invalid(REQUEST_DIAGNOSTIC)),
    };
    if request.policy_version != WALLET_CREDIT_LIMIT_POLICY_VERSION_V1 {
        return serialize_evaluate(EvaluateResponse::invalid(POLICY_DIAGNOSTIC));
    }
    let policy = resolve_wallet_credit_limit_policy(Some(request.extended));
    serialize_evaluate(EvaluateResponse {
        schema_version: SCHEMA_VERSION,
        status: "EVALUATED",
        policy_version: Some(WALLET_CREDIT_LIMIT_POLICY_VERSION_V1),
        allowed: Some(wallet_credit_limit_allows(
            &policy,
            request.balance_minor_units,
        )),
        diagnostic_code: None,
    })
}

#[cfg(test)]
fn serialize_resolve(response: ResolveResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"policyVersion\":null,\"extended\":null,\"maximumBalanceMinorUnits\":null,\"diagnosticCode\":\"SXB-WALLET-CREDIT-LIMIT-REQUEST\"}".to_owned()
    })
}

#[cfg(test)]
fn serialize_evaluate(response: EvaluateResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"policyVersion\":null,\"allowed\":null,\"diagnosticCode\":\"SXB-WALLET-CREDIT-LIMIT-REQUEST\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_wallet_credit_limit_policy.rs
#[path = "wire_generated/live_runtime_wallet_credit_limit_policy.rs"]
mod _sxb_wire_generated_live_runtime_wallet_credit_limit_policy;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_wallet_credit_limit_policy::*;
// @sxb-wire-bindings-end live_runtime_wallet_credit_limit_policy.rs

#[cfg(test)]
mod tests {
    use super::{evaluate_json, resolve_json};
    use serde_json::Value;
    use sxb_application::{
        EXTENDED_MAX_BALANCE_MINOR_UNITS, ORIGINAL_MAX_BALANCE_MINOR_UNITS,
        WALLET_CREDIT_LIMIT_POLICY_VERSION_V1,
    };

    fn parse(source: String) -> Value {
        serde_json::from_str(&source).expect("JSON")
    }

    #[test]
    fn resolves_missing_true_false_and_invalid_configuration() {
        let missing = parse(resolve_json("{}"));
        assert_eq!(missing["status"], "RESOLVED");
        assert_eq!(
            missing["policyVersion"],
            WALLET_CREDIT_LIMIT_POLICY_VERSION_V1
        );
        assert_eq!(missing["extended"], true);
        assert_eq!(
            missing["maximumBalanceMinorUnits"],
            EXTENDED_MAX_BALANCE_MINOR_UNITS
        );

        let original = parse(resolve_json(r#"{"configuredExtended":false}"#));
        assert_eq!(original["extended"], false);
        assert_eq!(
            original["maximumBalanceMinorUnits"],
            ORIGINAL_MAX_BALANCE_MINOR_UNITS
        );

        let invalid = parse(resolve_json(r#"{"configuredExtended":"false"}"#));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-WALLET-CREDIT-LIMIT-REQUEST");
        assert!(invalid["extended"].is_null());
    }

    #[test]
    fn evaluates_balance_and_rejects_unknown_policy_version() {
        let allowed = parse(evaluate_json(
            r#"{"policyVersion":"wallet-credit-limit-v1","extended":false,"balanceMinorUnits":21474836470000}"#,
        ));
        assert_eq!(allowed["status"], "EVALUATED");
        assert_eq!(allowed["allowed"], true);

        let rejected = parse(evaluate_json(
            r#"{"policyVersion":"wallet-credit-limit-v1","extended":false,"balanceMinorUnits":21474836480000}"#,
        ));
        assert_eq!(rejected["allowed"], false);

        let fractional = parse(evaluate_json(
            r#"{"policyVersion":"wallet-credit-limit-v1","extended":true,"balanceMinorUnits":1}"#,
        ));
        assert_eq!(fractional["allowed"], false);

        let unknown = parse(evaluate_json(
            r#"{"policyVersion":"wallet-credit-limit-v2","extended":true,"balanceMinorUnits":0}"#,
        ));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-WALLET-CREDIT-LIMIT-POLICY");
    }
}
