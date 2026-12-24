//! 玩家库存冲击开盘投影的无状态 ABI。
//!
//! 职责：严格解析规范库存压力原始单位并调用 `sxb-market` 单源投影。
//! 边界：不读取 live handle、成交、订单、账户或存档。

use serde::{Deserialize, Serialize};
use sxb_market::project_player_market_impact;
use sxb_types::RateBps;

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ImpactRequest {
    inventory_pressure_bps_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ImpactResult {
    schema_version: u32,
    status: &'static str,
    open_price_move_raw_bps: Option<i64>,
    open_price_move_bps: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl ImpactResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            open_price_move_raw_bps: None,
            open_price_move_bps: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: ImpactRequest) -> ImpactResult {
    let serialize = |value: ImpactResult| value;
    let pressure = match RateBps::from_minor_units(request.inventory_pressure_bps_minor_units) {
        Ok(value) => value,
        Err(_) => return serialize(ImpactResult::invalid("SXB-MARKET-IMPACT-INPUT")),
    };
    let projection = project_player_market_impact(pressure);
    serialize(ImpactResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        open_price_move_raw_bps: Some(projection.open_price_move_raw_bps()),
        open_price_move_bps: Some(projection.open_price_move_bps()),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ImpactResult::invalid("SXB-MARKET-IMPACT-CAPACITY"));
    }
    let request: ImpactRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ImpactResult::invalid("SXB-MARKET-IMPACT-REQUEST")),
    };
    let pressure = match RateBps::from_minor_units(request.inventory_pressure_bps_minor_units) {
        Ok(value) => value,
        Err(_) => return serialize(ImpactResult::invalid("SXB-MARKET-IMPACT-INPUT")),
    };
    let projection = project_player_market_impact(pressure);
    serialize(ImpactResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        open_price_move_raw_bps: Some(projection.open_price_move_raw_bps()),
        open_price_move_bps: Some(projection.open_price_move_bps()),
        diagnostic_code: None,
    })
}

#[cfg(test)]
fn serialize(result: ImpactResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"openPriceMoveRawBps\":null,\"openPriceMoveBps\":null,\"diagnosticCode\":\"SXB-MARKET-IMPACT-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_player_market_impact.rs
#[path = "wire_generated/live_runtime_player_market_impact.rs"]
mod _sxb_wire_generated_live_runtime_player_market_impact;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_player_market_impact::*;
// @sxb-wire-bindings-end live_runtime_player_market_impact.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_raw_and_whole_bps_and_rejects_invalid_input() {
        let projected = parse(&project_json(
            r#"{"inventoryPressureBpsMinorUnits":370000}"#,
        ));
        assert_eq!(projected["status"], "PROJECTED");
        assert_eq!(projected["openPriceMoveRawBps"], 370_000);
        assert_eq!(projected["openPriceMoveBps"], 37);
        assert!(projected["diagnosticCode"].is_null());

        let invalid_range = parse(&project_json(
            r#"{"inventoryPressureBpsMinorUnits":100000001}"#,
        ));
        assert_eq!(invalid_range["diagnosticCode"], "SXB-MARKET-IMPACT-INPUT");

        let extra = parse(&project_json(
            r#"{"inventoryPressureBpsMinorUnits":0,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-MARKET-IMPACT-REQUEST");
    }
}
