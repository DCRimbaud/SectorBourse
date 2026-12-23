//! 股票强平价格估计的无状态 ABI。
//!
//! 职责：严格解析封闭风险快照原始事实并调用 `sxb-risk` 单源阈值交点估计。
//! 边界：不读取 live handle、账户、订单或存档，也不提交任何强平动作。

use serde::{Deserialize, Serialize};
use sxb_risk::{
    estimate_stock_liquidation_price, StockRiskLiquidationPositionInputV1,
    StockRiskLiquidationSnapshotInputV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PositionRequest {
    instrument_id: String,
    is_long: bool,
    mark_price_raw: i64,
    risk_notional_minor_units: i64,
    liquidation_margin_minor_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EstimateRequest {
    instrument_id: String,
    margin_equity_minor_units: i64,
    liquidation_margin_minor_units: i64,
    requires_liquidation: bool,
    positions: Vec<PositionRequest>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EstimateResult {
    schema_version: u32,
    status: &'static str,
    estimated_liquidation_price_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl EstimateResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            estimated_liquidation_price_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn estimate_typed(request: EstimateRequest) -> EstimateResult {
    let serialize = |value: EstimateResult| value;
    let mut positions = Vec::with_capacity(request.positions.len());
    for position in request.positions {
        match StockRiskLiquidationPositionInputV1::new(
            position.instrument_id,
            position.is_long,
            position.mark_price_raw,
            position.risk_notional_minor_units,
            position.liquidation_margin_minor_units,
        ) {
            Ok(position) => positions.push(position),
            Err(error) => return serialize(EstimateResult::invalid(error.diagnostic_code())),
        }
    }
    let snapshot = match StockRiskLiquidationSnapshotInputV1::new(
        request.margin_equity_minor_units,
        request.liquidation_margin_minor_units,
        request.requires_liquidation,
        positions,
    ) {
        Ok(snapshot) => snapshot,
        Err(error) => return serialize(EstimateResult::invalid(error.diagnostic_code())),
    };
    match estimate_stock_liquidation_price(&snapshot, &request.instrument_id) {
        Ok(Some(price)) => serialize(EstimateResult {
            schema_version: SCHEMA_VERSION,
            status: "ESTIMATED",
            estimated_liquidation_price_raw: Some(price.raw()),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(EstimateResult {
            schema_version: SCHEMA_VERSION,
            status: "UNAVAILABLE",
            estimated_liquidation_price_raw: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(EstimateResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn estimate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(EstimateResult::invalid("SXB-RISK-LIQUIDATION-CAPACITY"));
    }
    let request: EstimateRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(EstimateResult::invalid("SXB-RISK-LIQUIDATION-REQUEST")),
    };
    let mut positions = Vec::with_capacity(request.positions.len());
    for position in request.positions {
        match StockRiskLiquidationPositionInputV1::new(
            position.instrument_id,
            position.is_long,
            position.mark_price_raw,
            position.risk_notional_minor_units,
            position.liquidation_margin_minor_units,
        ) {
            Ok(position) => positions.push(position),
            Err(error) => return serialize(EstimateResult::invalid(error.diagnostic_code())),
        }
    }
    let snapshot = match StockRiskLiquidationSnapshotInputV1::new(
        request.margin_equity_minor_units,
        request.liquidation_margin_minor_units,
        request.requires_liquidation,
        positions,
    ) {
        Ok(snapshot) => snapshot,
        Err(error) => return serialize(EstimateResult::invalid(error.diagnostic_code())),
    };
    match estimate_stock_liquidation_price(&snapshot, &request.instrument_id) {
        Ok(Some(price)) => serialize(EstimateResult {
            schema_version: SCHEMA_VERSION,
            status: "ESTIMATED",
            estimated_liquidation_price_raw: Some(price.raw()),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(EstimateResult {
            schema_version: SCHEMA_VERSION,
            status: "UNAVAILABLE",
            estimated_liquidation_price_raw: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(EstimateResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: EstimateResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"estimatedLiquidationPriceRaw\":null,\"diagnosticCode\":\"SXB-RISK-LIQUIDATION-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_stock_liquidation_price.rs
#[path = "wire_generated/live_runtime_stock_liquidation_price.rs"]
mod _sxb_wire_generated_live_runtime_stock_liquidation_price;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_stock_liquidation_price::*;
// @sxb-wire-bindings-end live_runtime_stock_liquidation_price.rs

#[cfg(test)]
mod tests {
    use super::estimate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn estimates_long_and_short_thresholds_from_raw_snapshot_facts() {
        let long = parse(&estimate_json(
            r#"{"instrumentId":"eq.test","marginEquityMinorUnits":500000000,"liquidationMarginMinorUnits":230000000,"requiresLiquidation":false,"positions":[{"instrumentId":"eq.test","isLong":true,"markPriceRaw":1000000,"riskNotionalMinorUnits":1000000000,"liquidationMarginMinorUnits":230000000}]}"#,
        ));
        assert_eq!(long["status"], "ESTIMATED");
        assert_eq!(long["estimatedLiquidationPriceRaw"], 649_350);
        assert!(long["diagnosticCode"].is_null());

        let short = parse(&estimate_json(
            r#"{"instrumentId":"eq.test","marginEquityMinorUnits":500000000,"liquidationMarginMinorUnits":230000000,"requiresLiquidation":false,"positions":[{"instrumentId":"eq.test","isLong":false,"markPriceRaw":1000000,"riskNotionalMinorUnits":1000000000,"liquidationMarginMinorUnits":230000000}]}"#,
        ));
        assert_eq!(short["status"], "ESTIMATED");
        assert_eq!(short["estimatedLiquidationPriceRaw"], 1_219_512);
    }

    #[test]
    fn unavailable_and_invalid_input_are_distinct() {
        let unavailable = parse(&estimate_json(
            r#"{"instrumentId":"eq.test","marginEquityMinorUnits":2000000000,"liquidationMarginMinorUnits":920000000,"requiresLiquidation":true,"positions":[{"instrumentId":"eq.test","isLong":true,"markPriceRaw":10000000,"riskNotionalMinorUnits":10000000000,"liquidationMarginMinorUnits":920000000}]}"#,
        ));
        assert_eq!(unavailable["status"], "UNAVAILABLE");
        assert!(unavailable["estimatedLiquidationPriceRaw"].is_null());
        assert!(unavailable["diagnosticCode"].is_null());

        let invalid = parse(&estimate_json(
            r#"{"instrumentId":"eq.test","marginEquityMinorUnits":0,"liquidationMarginMinorUnits":0,"requiresLiquidation":false,"positions":[{"instrumentId":"eq.test","isLong":true,"markPriceRaw":0,"riskNotionalMinorUnits":1,"liquidationMarginMinorUnits":1}]}"#,
        ));
        assert_eq!(invalid["status"], "INVALID_INPUT");
        assert_eq!(invalid["diagnosticCode"], "SXB-RISK-LIQUIDATION-PRICE");

        let extra = parse(&estimate_json(
            r#"{"instrumentId":"eq.test","marginEquityMinorUnits":0,"liquidationMarginMinorUnits":0,"requiresLiquidation":false,"positions":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-RISK-LIQUIDATION-REQUEST");
    }
}
