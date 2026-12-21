//! 玩家运行时配置策略的无状态 ABI。
//!
//! 职责：严格解析合并设置 JSON 中对应节的原始字段，调用 `sxb-application` 归一策略并返回闭合结果。
//! 边界：不读取活体句柄、文件、LunaLib、游戏 API、存档或业务账本。

use serde::Deserialize;
use serde_json::{json, Map, Value};
use sxb_application::{
    resolve_commodity_contract_settings, resolve_company_settings, resolve_market_runtime_settings,
    resolve_order_settings, resolve_product_index_settings, resolve_terminal_trading_settings,
    CommodityContractSettingsInputV1, CompanySettingsInputV1, MarketRuntimeSettingsInputV1,
    OrderSettingsInputV1, ProductIndexSettingsInputV1, TerminalTradingSettingsInputV1,
};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_CAPACITY: &str = "SXB-PLAYER-SETTINGS-CAPACITY";
const DIAGNOSTIC_REQUEST: &str = "SXB-PLAYER-SETTINGS-REQUEST";
const DIAGNOSTIC_OPERATION: &str = "SXB-PLAYER-SETTINGS-OPERATION";
const OPERATION_MARKET_RUNTIME: &str = "MARKET_RUNTIME";
const OPERATION_COMPANY: &str = "COMPANY";
const OPERATION_ORDER: &str = "ORDER";
const OPERATION_PRODUCT_INDEX: &str = "PRODUCT_INDEX";
const OPERATION_TERMINAL_TRADING: &str = "TERMINAL_TRADING";
const OPERATION_COMMODITY_CONTRACT: &str = "COMMODITY_CONTRACT";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SettingsRequest {
    operation: String,
    settings: Value,
}

/// 归一玩家运行时设置并返回严格 JSON。
pub(crate) fn resolve_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return invalid_response(DIAGNOSTIC_CAPACITY);
    }
    let request: SettingsRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return invalid_response(DIAGNOSTIC_REQUEST),
    };
    let Some(root) = request.settings.as_object() else {
        return invalid_response(DIAGNOSTIC_REQUEST);
    };
    let resolved = match request.operation.as_str() {
        OPERATION_MARKET_RUNTIME => resolve_market_runtime(root),
        OPERATION_COMPANY => resolve_company(root),
        OPERATION_ORDER => resolve_order(root),
        OPERATION_PRODUCT_INDEX => resolve_product_index(root),
        OPERATION_TERMINAL_TRADING => resolve_terminal_trading(root),
        OPERATION_COMMODITY_CONTRACT => resolve_commodity_contract(root),
        _ => return invalid_response(DIAGNOSTIC_OPERATION),
    };
    match resolved {
        Ok((result, warnings)) => resolved_response(&request.operation, result, warnings),
        Err(diagnostic) => invalid_response(diagnostic),
    }
}

fn resolve_market_runtime(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "market");
    let input = MarketRuntimeSettingsInputV1 {
        multi_instrument_enabled: boolean(source, "multiInstrumentEnabled"),
        maximum_instrument_count: integer(source, "maximumInstrumentCount"),
        ticks_per_day: integer(source, "ticksPerDay"),
        maximum_catch_up_ticks_per_frame: integer(source, "maximumCatchUpTicksPerFrame"),
        board_lot_size: integer(source, "boardLotSize"),
    };
    let resolution = resolve_market_runtime_settings(&input);
    let policy = resolution.policy;
    Ok((
        json!({
            "multiInstrumentEnabled": policy.multi_instrument_enabled,
            "maximumInstrumentCount": policy.maximum_instrument_count,
            "synchronizedClockRequired": policy.synchronized_clock_required,
            "dynamicInstrumentRegistrationEnabled": policy.dynamic_instrument_registration_enabled,
            "ticksPerDay": policy.ticks_per_day,
            "maximumCatchUpTicksPerFrame": policy.maximum_catch_up_ticks_per_frame,
            "boardLotSize": policy.board_lot_size,
        }),
        resolution.warnings,
    ))
}

fn resolve_company(root: &Map<String, Value>) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "company");
    let input = CompanySettingsInputV1 {
        include_player_owned: boolean(source, "includePlayerOwned"),
        include_non_functional: boolean(source, "includeNonFunctional"),
        include_building: boolean(source, "includeBuilding"),
        include_upgrading: boolean(source, "includeUpgrading"),
        bootstrap_shares_outstanding_billions_present: source
            .contains_key("bootstrapSharesOutstandingBillions"),
        bootstrap_shares_outstanding_billions: double(source, "bootstrapSharesOutstandingBillions"),
        bootstrap_shares_outstanding_units: integer(source, "bootstrapSharesOutstanding"),
        bootstrap_minimum_market_cap_billions: double(source, "bootstrapMinimumMarketCapBillions"),
        bootstrap_maximum_market_cap_billions: double(source, "bootstrapMaximumMarketCapBillions"),
        bootstrap_fallback_price_credits: double(source, "bootstrapFallbackPriceCredits"),
    };
    let policy = resolve_company_settings(&input)?;
    let projection = &policy.projection_policy;
    let valuation = policy.valuation_policy;
    let roles: Vec<&'static str> = projection
        .eligible_roles()
        .iter()
        .map(|role| role.as_str())
        .collect();
    let kinds: Vec<&'static str> = projection
        .eligible_kinds()
        .iter()
        .map(|kind| kind.persisted_name())
        .collect();
    Ok((
        json!({
            "projectionPolicy": {
                "policyVersion": projection.policy_version(),
                "eligibleRoles": roles,
                "eligibleKinds": kinds,
                "allowPlayerOwned": projection.allow_player_owned(),
                "allowNonFunctional": projection.allow_non_functional(),
                "allowBuilding": projection.allow_building(),
                "allowUpgrading": projection.allow_upgrading(),
                "policyHash": projection.policy_hash(),
            },
            "bootstrapSharesOutstandingUnits": policy.bootstrap_shares_outstanding_units,
            "valuationPolicy": {
                "policyVersion": valuation.policy_version(),
                "minimumMarketCapCredits": valuation.minimum_market_cap_credits(),
                "maximumMarketCapCredits": valuation.maximum_market_cap_credits(),
                "policyHash": valuation.policy_hash(),
            },
            "bootstrapFallbackPriceRaw": policy.bootstrap_fallback_price.raw(),
        }),
        policy.warnings,
    ))
}

fn resolve_order(root: &Map<String, Value>) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "orders");
    let input = OrderSettingsInputV1 {
        maximum_active_orders_per_account: integer(source, "maximumActiveOrdersPerAccount"),
    };
    let policy = resolve_order_settings(&input)?;
    let reservation = &policy.reservation_policy;
    Ok((
        json!({
            "reservationPolicy": {
                "policyId": reservation.policy_id(),
                "priceBufferBpsMinorUnits": reservation.price_buffer_bps().minor_units(),
                "impactBufferBpsMinorUnits": reservation.impact_buffer_bps().minor_units(),
                "feeRateBpsMinorUnits": reservation.fee_rate_bps().minor_units(),
                "minimumFeeMinorUnits": reservation.minimum_fee().minor_units(),
                "policyHash": reservation.policy_hash(),
            },
            "capacityPolicy": {
                "policyId": policy.capacity_policy_id,
                "maximumActiveOrdersPerAccount": policy.maximum_active_orders_per_account,
            },
        }),
        policy.warnings,
    ))
}

fn resolve_product_index(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "index");
    let input = ProductIndexSettingsInputV1 {
        composite_enabled: boolean(source, "compositeEnabled"),
        industry_enabled: boolean(source, "industryEnabled"),
        faction_read_only_enabled: boolean(source, "factionReadOnlyEnabled"),
        minimum_group_components: integer(source, "minimumGroupComponents"),
        maximum_industry_indices: integer(source, "maximumIndustryIndices"),
        maximum_faction_indices: integer(source, "maximumFactionIndices"),
    };
    let policy = resolve_product_index_settings(&input);
    Ok((
        json!({
            "compositeEnabled": policy.composite_enabled,
            "industryEnabled": policy.industry_enabled,
            "factionReadOnlyEnabled": policy.faction_read_only_enabled,
            "minimumGroupComponents": policy.minimum_group_components,
            "maximumIndustryIndices": policy.maximum_industry_indices,
            "maximumFactionIndices": policy.maximum_faction_indices,
        }),
        policy.warnings,
    ))
}

fn resolve_terminal_trading(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "trading");
    let input = TerminalTradingSettingsInputV1 {
        wallet_deposit_credits: integer(source, "walletDepositCredits"),
        wallet_withdrawal_credits: integer(source, "walletWithdrawalCredits"),
        primary_order_quantity: integer(source, "primaryOrderQuantity"),
        secondary_order_quantity: integer(source, "secondaryOrderQuantity"),
        margin_long_enabled: boolean(source, "marginLongEnabled"),
        short_selling_enabled: boolean(source, "shortSellingEnabled"),
        maximum_margin_leverage: double(source, "maximumLeverage"),
        default_time_in_force: text(source, "defaultTimeInForce"),
        stop_loss_percent: double(source, "stopLossPercent"),
        stop_protection_percent: double(source, "stopProtectionPercent"),
    };
    let policy = resolve_terminal_trading_settings(&input);
    Ok((
        json!({
            "walletDepositCredits": policy.wallet_deposit_credits,
            "walletWithdrawalCredits": policy.wallet_withdrawal_credits,
            "primaryOrderQuantity": policy.primary_order_quantity,
            "secondaryOrderQuantity": policy.secondary_order_quantity,
            "marginLongEnabled": policy.margin_long_enabled,
            "shortSellingEnabled": policy.short_selling_enabled,
            "maximumMarginLeverageHalfUnits": policy.maximum_margin_leverage_half_units,
            "defaultTimeInForce": policy.default_time_in_force.as_str(),
            "stopTriggerDiscountMinorUnits": policy.stop_trigger_discount_minor_units,
            "stopProtectionMinorUnits": policy.stop_protection_minor_units,
        }),
        policy.warnings,
    ))
}

fn resolve_commodity_contract(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "contracts");
    let input = CommodityContractSettingsInputV1 {
        enabled: boolean(source, "commodityContractsEnabled"),
        cycle_game_days: integer(source, "commodityContractCycleGameDays"),
        settlement_window_game_days: integer(source, "commodityContractSettlementWindowGameDays"),
        multiplier_units: integer(source, "commodityContractMultiplierUnits"),
    };
    let policy = resolve_commodity_contract_settings(&input);
    let policy_json = format!(
        "{{\"policyId\":\"{}\",\"cycleGameDays\":{},\"settlementWindowGameDays\":{},\"multiplierUnits\":{},\"marginPolicyId\":\"{}\"}}",
        policy.policy_id,
        policy.cycle_game_days,
        policy.settlement_window_game_days,
        policy.multiplier_units,
        policy.margin_policy_id
    );
    Ok((
        json!({
            "enabled": policy.enabled,
            "policyJson": policy_json,
        }),
        policy.warnings,
    ))
}

fn section<'a>(root: &'a Map<String, Value>, name: &str) -> &'a Map<String, Value> {
    root.get(name).and_then(Value::as_object).unwrap_or(root)
}

fn boolean(source: &Map<String, Value>, key: &str) -> Option<bool> {
    match source.get(key) {
        Some(Value::Bool(value)) => Some(*value),
        Some(Value::String(value)) if value.eq_ignore_ascii_case("true") => Some(true),
        Some(Value::String(value)) if value.eq_ignore_ascii_case("false") => Some(false),
        _ => None,
    }
}

fn integer(source: &Map<String, Value>, key: &str) -> Option<i64> {
    let number = source.get(key)?.as_number()?;
    if let Some(value) = number.as_i64() {
        return Some(value);
    }
    if let Some(value) = number.as_u64() {
        return i64::try_from(value).ok();
    }
    number
        .as_f64()
        .filter(|value| value.is_finite())
        .map(|value| value.trunc() as i64)
}

fn double(source: &Map<String, Value>, key: &str) -> Option<f64> {
    source
        .get(key)
        .and_then(Value::as_number)
        .and_then(|number| number.as_f64())
}

fn text(source: &Map<String, Value>, key: &str) -> Option<String> {
    match source.get(key) {
        Some(Value::String(value)) => Some(value.clone()),
        Some(Value::Number(value)) => Some(value.to_string()),
        Some(Value::Bool(value)) => Some(value.to_string()),
        _ => None,
    }
}

fn resolved_response(operation: &str, result: Value, warnings: Vec<&'static str>) -> String {
    serialize(json!({
        "schemaVersion": SCHEMA_VERSION,
        "status": "RESOLVED",
        "operation": operation,
        "result": result,
        "warnings": warnings,
        "diagnosticCode": Value::Null,
    }))
}

fn invalid_response(diagnostic_code: &'static str) -> String {
    serialize(json!({
        "schemaVersion": SCHEMA_VERSION,
        "status": "INVALID_INPUT",
        "operation": Value::Null,
        "result": Value::Null,
        "warnings": Vec::<&str>::new(),
        "diagnosticCode": diagnostic_code,
    }))
}

fn serialize(value: Value) -> String {
    serde_json::to_string(&value).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,\"result\":null,\"warnings\":[],\"diagnosticCode\":\"SXB-PLAYER-SETTINGS-REQUEST\"}".to_owned()
    })
}

#[cfg(test)]
mod tests {
    use super::resolve_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn resolve(operation: &str, settings: Value) -> Value {
        parse(&resolve_json(
            &serde_json::json!({"operation": operation, "settings": settings}).to_string(),
        ))
    }

    #[test]
    fn resolves_market_defaults_and_rejects_unknown_operation() {
        let defaults = resolve("MARKET_RUNTIME", serde_json::json!({}));
        assert_eq!(defaults["status"], "RESOLVED");
        assert_eq!(defaults["operation"], "MARKET_RUNTIME");
        assert_eq!(defaults["result"]["maximumInstrumentCount"], 100);
        assert_eq!(defaults["result"]["ticksPerDay"], 1);
        assert_eq!(defaults["result"]["maximumCatchUpTicksPerFrame"], 4);
        assert_eq!(defaults["result"]["boardLotSize"], 100);
        assert_eq!(defaults["result"]["synchronizedClockRequired"], true);
        assert_eq!(
            defaults["result"]["dynamicInstrumentRegistrationEnabled"],
            false
        );
        assert_eq!(defaults["warnings"].as_array().expect("warnings").len(), 0);

        let nested = resolve(
            "MARKET_RUNTIME",
            serde_json::json!({"market": {
                "multiInstrumentEnabled": false,
                "maximumInstrumentCount": 64,
                "ticksPerDay": 4,
                "maximumCatchUpTicksPerFrame": 8,
                "boardLotSize": 25
            }}),
        );
        assert_eq!(nested["result"]["multiInstrumentEnabled"], false);
        assert_eq!(nested["result"]["maximumInstrumentCount"], 64);
        assert_eq!(nested["result"]["ticksPerDay"], 4);
        assert_eq!(nested["result"]["maximumCatchUpTicksPerFrame"], 8);
        assert_eq!(nested["result"]["boardLotSize"], 25);

        let unknown = parse(&resolve_json(r#"{"operation":"MISSING","settings":{}}"#));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-PLAYER-SETTINGS-OPERATION");
        assert!(unknown["result"].is_null());
    }

    #[test]
    fn resolves_company_policy_defaults_and_custom_values() {
        let defaults = resolve(
            "COMPANY",
            serde_json::json!({"company": {
                "includePlayerOwned": true,
                "includeNonFunctional": false,
                "includeBuilding": false,
                "includeUpgrading": false,
                "bootstrapSharesOutstandingBillions": 0.01,
                "bootstrapMinimumMarketCapBillions": 6.3,
                "bootstrapMaximumMarketCapBillions": 20.0,
                "bootstrapFallbackPriceCredits": 1000.0
            }}),
        );
        assert_eq!(defaults["status"], "RESOLVED");
        assert_eq!(
            defaults["result"]["projectionPolicy"]["policyVersion"],
            "npc-equity-operating-company-starsector-v2"
        );
        assert_eq!(
            defaults["result"]["projectionPolicy"]["allowPlayerOwned"],
            true
        );
        assert_eq!(
            defaults["result"]["projectionPolicy"]["allowNonFunctional"],
            false
        );
        assert_eq!(
            defaults["result"]["projectionPolicy"]["eligibleKinds"][0],
            "INDUSTRY"
        );
        assert_eq!(
            defaults["result"]["bootstrapSharesOutstandingUnits"],
            10_000_000
        );
        assert_eq!(
            defaults["result"]["valuationPolicy"]["minimumMarketCapCredits"],
            6_300_000_000_i64
        );
        assert_eq!(
            defaults["result"]["valuationPolicy"]["maximumMarketCapCredits"],
            20_000_000_000_i64
        );
        assert_eq!(defaults["result"]["bootstrapFallbackPriceRaw"], 10_000_000);
        assert_eq!(
            defaults["result"]["projectionPolicy"]["policyHash"]
                .as_str()
                .expect("hash")
                .len(),
            64
        );

        let custom = resolve(
            "COMPANY",
            serde_json::json!({
                "includePlayerOwned": false,
                "includeNonFunctional": true,
                "includeBuilding": true,
                "includeUpgrading": true,
                "bootstrapSharesOutstandingBillions": 0.25,
                "bootstrapMinimumMarketCapBillions": 10.0,
                "bootstrapMaximumMarketCapBillions": 30.0,
                "bootstrapFallbackPriceCredits": 12.3456
            }),
        );
        assert_eq!(
            custom["result"]["bootstrapSharesOutstandingUnits"],
            250_000_000
        );
        assert_eq!(custom["result"]["bootstrapFallbackPriceRaw"], 123_456);
        assert_eq!(custom["result"]["projectionPolicy"]["allowBuilding"], true);
        assert_eq!(custom["result"]["projectionPolicy"]["allowUpgrading"], true);
    }

    #[test]
    fn resolves_order_product_terminal_and_contract_settings() {
        let order = resolve(
            "ORDER",
            serde_json::json!({"maximumActiveOrdersPerAccount": 80}),
        );
        assert_eq!(
            order["result"]["capacityPolicy"]["policyId"],
            "starsector-order-capacity-v1"
        );
        assert_eq!(
            order["result"]["capacityPolicy"]["maximumActiveOrdersPerAccount"],
            80
        );
        assert_eq!(
            order["result"]["reservationPolicy"]["feeRateBpsMinorUnits"],
            100_000
        );
        assert_eq!(
            order["result"]["reservationPolicy"]["minimumFeeMinorUnits"],
            10_000
        );

        let index = resolve("PRODUCT_INDEX", serde_json::json!({}));
        assert_eq!(index["result"]["minimumGroupComponents"], 2);
        assert_eq!(index["result"]["maximumIndustryIndices"], 12);
        assert_eq!(index["result"]["maximumFactionIndices"], 8);

        let trading = resolve(
            "TERMINAL_TRADING",
            serde_json::json!({"trading": {
                "walletDepositCredits": 2500,
                "walletWithdrawalCredits": 3000,
                "primaryOrderQuantity": 250,
                "secondaryOrderQuantity": 5000,
                "marginLongEnabled": false,
                "shortSellingEnabled": false,
                "maximumLeverage": 3.5,
                "defaultTimeInForce": "day",
                "stopLossPercent": 2.5,
                "stopProtectionPercent": 0.0
            }}),
        );
        assert_eq!(trading["status"], "RESOLVED");
        assert_eq!(trading["result"]["maximumMarginLeverageHalfUnits"], 7);
        assert_eq!(trading["result"]["defaultTimeInForce"], "DAY");
        assert_eq!(
            trading["result"]["stopTriggerDiscountMinorUnits"],
            2_500_000
        );
        assert_eq!(trading["result"]["stopProtectionMinorUnits"], 0);

        let contract = resolve(
            "COMMODITY_CONTRACT",
            serde_json::json!({"contracts": {
                "commodityContractsEnabled": true,
                "commodityContractCycleGameDays": 30,
                "commodityContractSettlementWindowGameDays": 2,
                "commodityContractMultiplierUnits": 100
            }}),
        );
        assert_eq!(contract["status"], "RESOLVED");
        assert_eq!(contract["result"]["enabled"], true);
        assert_eq!(
            contract["result"]["policyJson"],
            "{\"policyId\":\"commodity-contract-v1\",\"cycleGameDays\":30,\"settlementWindowGameDays\":2,\"multiplierUnits\":100,\"marginPolicyId\":\"commodity-margin-v1\"}"
        );
    }

    #[test]
    fn rejects_malformed_requests_and_non_object_settings() {
        let non_object = parse(&resolve_json(r#"{"operation":"COMPANY","settings":[]}"#));
        assert_eq!(non_object["diagnosticCode"], "SXB-PLAYER-SETTINGS-REQUEST");

        let extra = parse(&resolve_json(
            r#"{"operation":"COMPANY","settings":{},"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-PLAYER-SETTINGS-REQUEST");

        let malformed = parse(&resolve_json("{"));
        assert_eq!(malformed["diagnosticCode"], "SXB-PLAYER-SETTINGS-REQUEST");
    }
}
