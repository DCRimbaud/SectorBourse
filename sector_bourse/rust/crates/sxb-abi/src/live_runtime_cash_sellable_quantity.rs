//! 现金多头整仓可卖数量的无状态 ABI。
//!
//! 职责：严格解析持仓批次原始字段并调用 `sxb-application` 汇总可卖多头数量。
//! 边界：不读取 live handle、账户、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::cash_sellable_long_units;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LotRequest {
    instrument_id: String,
    signed_quantity: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SellableRequest {
    instrument_id: String,
    positions: Vec<LotRequest>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SellableResult {
    schema_version: u32,
    status: &'static str,
    sellable_long_units: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl SellableResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            sellable_long_units: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn sellable_typed(request: SellableRequest) -> SellableResult {
    let serialize = |value: SellableResult| value;
    let positions = request
        .positions
        .iter()
        .map(|lot| (lot.instrument_id.as_str(), lot.signed_quantity));
    match cash_sellable_long_units(&request.instrument_id, positions) {
        Ok(Some(units)) => serialize(SellableResult {
            schema_version: SCHEMA_VERSION,
            status: "AVAILABLE",
            sellable_long_units: Some(units),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(SellableResult {
            schema_version: SCHEMA_VERSION,
            status: "EMPTY",
            sellable_long_units: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(SellableResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn sellable_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(SellableResult::invalid("SXB-CASH-SELLABLE-CAPACITY"));
    }
    let request: SellableRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(SellableResult::invalid("SXB-CASH-SELLABLE-REQUEST")),
    };
    let positions = request
        .positions
        .iter()
        .map(|lot| (lot.instrument_id.as_str(), lot.signed_quantity));
    match cash_sellable_long_units(&request.instrument_id, positions) {
        Ok(Some(units)) => serialize(SellableResult {
            schema_version: SCHEMA_VERSION,
            status: "AVAILABLE",
            sellable_long_units: Some(units),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(SellableResult {
            schema_version: SCHEMA_VERSION,
            status: "EMPTY",
            sellable_long_units: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(SellableResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: SellableResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"sellableLongUnits\":null,\"diagnosticCode\":\"SXB-CASH-SELLABLE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_cash_sellable_quantity.rs
#[path = "wire_generated/live_runtime_cash_sellable_quantity.rs"]
mod _sxb_wire_generated_live_runtime_cash_sellable_quantity;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_cash_sellable_quantity::*;
// @sxb-wire-bindings-end live_runtime_cash_sellable_quantity.rs

#[cfg(test)]
mod tests {
    use super::sellable_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn sums_only_matching_lots_and_preserves_empty_state() {
        let available = parse(&sellable_json(
            r#"{"instrumentId":"equity:a","positions":[{"instrumentId":"equity:a","signedQuantity":7},{"instrumentId":"equity:a","signedQuantity":5},{"instrumentId":"equity:b","signedQuantity":11}]}"#,
        ));
        assert_eq!(available["status"], "AVAILABLE");
        assert_eq!(available["sellableLongUnits"], 12);
        assert!(available["diagnosticCode"].is_null());

        let empty = parse(&sellable_json(
            r#"{"instrumentId":"equity:a","positions":[{"instrumentId":"equity:b","signedQuantity":5}]}"#,
        ));
        assert_eq!(empty["status"], "EMPTY");
        assert!(empty["sellableLongUnits"].is_null());
        assert!(empty["diagnosticCode"].is_null());
    }

    #[test]
    fn negative_overflow_and_unknown_fields_fail_closed() {
        let negative = parse(&sellable_json(
            r#"{"instrumentId":"equity:a","positions":[{"instrumentId":"equity:a","signedQuantity":-1}]}"#,
        ));
        assert_eq!(negative["diagnosticCode"], "SXB-CASH-SELLABLE-NEGATIVE-LOT");

        let overflow = parse(&sellable_json(
            r#"{"instrumentId":"equity:a","positions":[{"instrumentId":"equity:a","signedQuantity":9223372036854775807},{"instrumentId":"equity:a","signedQuantity":1}]}"#,
        ));
        assert_eq!(overflow["diagnosticCode"], "SXB-CASH-SELLABLE-OVERFLOW");

        let extra = parse(&sellable_json(
            r#"{"instrumentId":"equity:a","positions":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-CASH-SELLABLE-REQUEST");
    }
}
