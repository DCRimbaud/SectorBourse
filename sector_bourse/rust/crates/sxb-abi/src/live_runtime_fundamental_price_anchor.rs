//! 基本面价格锚收敛的 ABI 边界。
//!
//! 职责：严格解析无状态请求，调用 `sxb-application` 的单一 Rust 算法并返回版本化结果。
//!
//! 边界：不访问 handle、市场状态或持久化；非法输入返回稳定诊断，不静默钳制。

use serde::{Deserialize, Serialize};
use sxb_application::{
    converge_fundamental_price, FundamentalPriceAnchorErrorV1,
    DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConvergeFundamentalPriceRequest {
    observed_price_raw: i64,
    fundamental_price_raw: i64,
    convergence_ppm: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConvergeFundamentalPriceResult {
    schema_version: u32,
    status: &'static str,
    price_raw: Option<i64>,
    applied_convergence_ppm: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl ConvergeFundamentalPriceResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            price_raw: None,
            applied_convergence_ppm: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

/// 执行一次基本面锚收敛，返回版本化 JSON，不修改任何运行时状态。
fn converge_fundamental_price_typed(
    request: ConvergeFundamentalPriceRequest,
) -> ConvergeFundamentalPriceResult {
    let serialize_result = |value: ConvergeFundamentalPriceResult| value;
    let convergence_ppm = request
        .convergence_ppm
        .unwrap_or(DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM);
    match converge_fundamental_price(
        request.observed_price_raw,
        request.fundamental_price_raw,
        convergence_ppm,
    ) {
        Ok(price_raw) => serialize_result(ConvergeFundamentalPriceResult {
            schema_version: SCHEMA_VERSION,
            status: "CONVERGED",
            price_raw: Some(price_raw),
            applied_convergence_ppm: Some(convergence_ppm),
            diagnostic_code: None,
        }),
        Err(error) => serialize_result(ConvergeFundamentalPriceResult::invalid(anchor_error_code(
            error,
        ))),
    }
}

#[cfg(test)]
pub(crate) fn converge_fundamental_price_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_result(ConvergeFundamentalPriceResult::invalid(
            "SXB-ANCHOR-CAPACITY",
        ));
    }
    let request: ConvergeFundamentalPriceRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize_result(ConvergeFundamentalPriceResult::invalid(
                "SXB-ANCHOR-REQUEST",
            ));
        }
    };
    let convergence_ppm = request
        .convergence_ppm
        .unwrap_or(DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM);
    match converge_fundamental_price(
        request.observed_price_raw,
        request.fundamental_price_raw,
        convergence_ppm,
    ) {
        Ok(price_raw) => serialize_result(ConvergeFundamentalPriceResult {
            schema_version: SCHEMA_VERSION,
            status: "CONVERGED",
            price_raw: Some(price_raw),
            applied_convergence_ppm: Some(convergence_ppm),
            diagnostic_code: None,
        }),
        Err(error) => serialize_result(ConvergeFundamentalPriceResult::invalid(anchor_error_code(
            error,
        ))),
    }
}

const fn anchor_error_code(error: FundamentalPriceAnchorErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize_result(result: ConvergeFundamentalPriceResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"priceRaw\":null,\"appliedConvergencePpm\":null,\"diagnosticCode\":\"SXB-ANCHOR-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_fundamental_price_anchor.rs
#[path = "wire_generated/live_runtime_fundamental_price_anchor.rs"]
mod _sxb_wire_generated_live_runtime_fundamental_price_anchor;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_fundamental_price_anchor::*;
// @sxb-wire-bindings-end live_runtime_fundamental_price_anchor.rs

#[cfg(test)]
mod tests {
    use super::converge_fundamental_price_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("result JSON")
    }

    #[test]
    fn default_request_uses_shared_rust_policy_and_returns_exact_price() {
        let result = parse(&converge_fundamental_price_json(
            r#"{"observedPriceRaw":100,"fundamentalPriceRaw":200}"#,
        ));
        assert_eq!(result["schemaVersion"], 1);
        assert_eq!(result["status"], "CONVERGED");
        assert_eq!(result["priceRaw"], 105);
        assert_eq!(result["appliedConvergencePpm"], 50_000);
        assert!(result["diagnosticCode"].is_null());
    }

    #[test]
    fn invalid_or_unknown_input_fails_closed_with_stable_code() {
        let invalid = parse(&converge_fundamental_price_json(
            r#"{"observedPriceRaw":100,"fundamentalPriceRaw":200,"convergencePpm":0}"#,
        ));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-ANCHOR-CONVERGENCE");
        assert!(invalid["priceRaw"].is_null());

        let unknown = parse(&converge_fundamental_price_json(
            r#"{"observedPriceRaw":100,"fundamentalPriceRaw":200,"extra":true}"#,
        ));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-ANCHOR-REQUEST");
    }
}
