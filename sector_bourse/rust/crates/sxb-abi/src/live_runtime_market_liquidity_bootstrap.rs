//! 开盘日流动性引导数学的无状态 ABI。
//!
//! 职责：严格解析股本、tick、参考价和策略，调用 `sxb-market` 单源计算。
//! 边界：不读取 live handle、市场、订单、账户或存档。

use serde::{Deserialize, Serialize};
use sxb_market::{calculate_market_liquidity_bootstrap, MarketLiquidityBootstrapPolicyV1};
use sxb_types::{Price, RatePpm};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidityRequest {
    shares_outstanding_units: i64,
    ticks_per_day: i64,
    reference_price_raw: i64,
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LiquidityResult {
    schema_version: u32,
    status: &'static str,
    base_volume_units: Option<i64>,
    tick_budget_units: Option<i64>,
    player_budget_units: Option<i64>,
    bid_price_raw: Option<i64>,
    ask_price_raw: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

impl LiquidityResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            base_volume_units: None,
            tick_budget_units: None,
            player_budget_units: None,
            bid_price_raw: None,
            ask_price_raw: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn calculate_typed(request: LiquidityRequest) -> LiquidityResult {
    let serialize = |value: LiquidityResult| value;
    let reference_price = match Price::from_raw(request.reference_price_raw) {
        Ok(price) => price,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-PRICE")),
    };
    let daily_rate = match RatePpm::from_unit_interval(request.daily_liquidity_rate_ppm) {
        Ok(rate) => rate,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-POLICY")),
    };
    let spread_rate = match RatePpm::from_unit_interval(request.total_spread_rate_ppm) {
        Ok(rate) => rate,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-POLICY")),
    };
    let policy = match MarketLiquidityBootstrapPolicyV1::new(
        daily_rate,
        spread_rate,
        request.maximum_daily_volume_units,
    ) {
        Ok(policy) => policy,
        Err(error) => return serialize(LiquidityResult::invalid(error.diagnostic_code())),
    };
    match calculate_market_liquidity_bootstrap(
        request.shares_outstanding_units,
        request.ticks_per_day,
        reference_price,
        &policy,
    ) {
        Ok(result) => serialize(LiquidityResult {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            base_volume_units: Some(result.base_volume_units()),
            tick_budget_units: Some(result.tick_budget_units()),
            player_budget_units: Some(result.player_budget_units()),
            bid_price_raw: Some(result.bid().raw()),
            ask_price_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(LiquidityResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn calculate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-CAPACITY"));
    }
    let request: LiquidityRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-REQUEST")),
    };
    let reference_price = match Price::from_raw(request.reference_price_raw) {
        Ok(price) => price,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-PRICE")),
    };
    let daily_rate = match RatePpm::from_unit_interval(request.daily_liquidity_rate_ppm) {
        Ok(rate) => rate,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-POLICY")),
    };
    let spread_rate = match RatePpm::from_unit_interval(request.total_spread_rate_ppm) {
        Ok(rate) => rate,
        Err(_) => return serialize(LiquidityResult::invalid("SXB-LIQUIDITY-POLICY")),
    };
    let policy = match MarketLiquidityBootstrapPolicyV1::new(
        daily_rate,
        spread_rate,
        request.maximum_daily_volume_units,
    ) {
        Ok(policy) => policy,
        Err(error) => return serialize(LiquidityResult::invalid(error.diagnostic_code())),
    };
    match calculate_market_liquidity_bootstrap(
        request.shares_outstanding_units,
        request.ticks_per_day,
        reference_price,
        &policy,
    ) {
        Ok(result) => serialize(LiquidityResult {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            base_volume_units: Some(result.base_volume_units()),
            tick_budget_units: Some(result.tick_budget_units()),
            player_budget_units: Some(result.player_budget_units()),
            bid_price_raw: Some(result.bid().raw()),
            ask_price_raw: Some(result.ask().raw()),
            diagnostic_code: None,
        }),
        Err(error) => serialize(LiquidityResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: LiquidityResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"baseVolumeUnits\":null,\"tickBudgetUnits\":null,\"playerBudgetUnits\":null,\"bidPriceRaw\":null,\"askPriceRaw\":null,\"diagnosticCode\":\"SXB-LIQUIDITY-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_market_liquidity_bootstrap.rs
#[path = "wire_generated/live_runtime_market_liquidity_bootstrap.rs"]
mod _sxb_wire_generated_live_runtime_market_liquidity_bootstrap;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_liquidity_bootstrap::*;
// @sxb-wire-bindings-end live_runtime_market_liquidity_bootstrap.rs

#[cfg(test)]
mod tests {
    use super::calculate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn calculates_default_and_custom_liquidity_vectors() {
        let default = parse(&calculate_json(
            r#"{"sharesOutstandingUnits":1000000,"ticksPerDay":12,"referencePriceRaw":10000,"dailyLiquidityRatePpm":10000,"totalSpreadRatePpm":10000,"maximumDailyVolumeUnits":1000000000}"#,
        ));
        assert_eq!(default["status"], "CALCULATED");
        assert_eq!(default["baseVolumeUnits"], 9_996);
        assert_eq!(default["tickBudgetUnits"], 833);
        assert_eq!(default["playerBudgetUnits"], 9_996);
        assert_eq!(default["bidPriceRaw"], 9_950);
        assert_eq!(default["askPriceRaw"], 10_050);
        assert!(default["diagnosticCode"].is_null());

        let custom = parse(&calculate_json(
            r#"{"sharesOutstandingUnits":10000000,"ticksPerDay":8,"referencePriceRaw":1000000,"dailyLiquidityRatePpm":100000,"totalSpreadRatePpm":20000,"maximumDailyVolumeUnits":1000}"#,
        ));
        assert_eq!(custom["baseVolumeUnits"], 1_000);
        assert_eq!(custom["tickBudgetUnits"], 125);
        assert_eq!(custom["bidPriceRaw"], 990_000);
        assert_eq!(custom["askPriceRaw"], 1_010_000);
    }

    #[test]
    fn invalid_policy_and_unknown_fields_fail_closed() {
        let invalid = parse(&calculate_json(
            r#"{"sharesOutstandingUnits":1000000,"ticksPerDay":12,"referencePriceRaw":10000,"dailyLiquidityRatePpm":10000,"totalSpreadRatePpm":10000,"maximumDailyVolumeUnits":11}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-LIQUIDITY-INVALID-INPUT");

        let extra = parse(&calculate_json(
            r#"{"sharesOutstandingUnits":1,"ticksPerDay":1,"referencePriceRaw":1,"dailyLiquidityRatePpm":1,"totalSpreadRatePpm":1,"maximumDailyVolumeUnits":1,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-LIQUIDITY-REQUEST");
    }
}
