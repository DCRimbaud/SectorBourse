//! 玩家运行时配置策略的无状态 ABI。
//!
//! 职责：严格解析合并设置 JSON 中对应节的原始字段，调用 `sxb-application` 归一策略并返回闭合结果。
//! 边界：不读取活体句柄、文件、LunaLib、游戏 API、存档或业务账本。

#[cfg(test)]
use serde::Deserialize;
#[cfg(test)]
use serde_json::{json, Map, Value};
use sxb_application::{
    resolve_commodity_contract_settings, resolve_company_catalog_name_overrides,
    resolve_company_display_name_overrides, resolve_company_settings,
    resolve_market_runtime_settings, resolve_order_settings, resolve_product_index_settings,
    resolve_stock_only_product_scope, resolve_terminal_trading_settings,
    CommodityContractSettingsInputV1, CompanyCatalogNameSettingsInputV1,
    CompanyDisplayNameSettingsInputV1, CompanySettingsInputV1, MarketRuntimeSettingsInputV1,
    OrderSettingsInputV1, ProductIndexSettingsInputV1, TerminalTradingSettingsInputV1,
};
#[cfg(test)]
use sxb_application::{CompanySettingsPolicyV1, MarketRuntimeSettingsPolicyV1};
use sxb_protocol::generated::sxb::protocol as wire;

#[cfg(test)]
const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const DIAGNOSTIC_CAPACITY: &str = "SXB-PLAYER-SETTINGS-CAPACITY";
const DIAGNOSTIC_REQUEST: &str = "SXB-PLAYER-SETTINGS-REQUEST";
const DIAGNOSTIC_OPERATION: &str = "SXB-PLAYER-SETTINGS-OPERATION";
#[cfg(test)]
const OPERATION_MARKET_RUNTIME: &str = "MARKET_RUNTIME";
#[cfg(test)]
const OPERATION_COMPANY: &str = "COMPANY";
#[cfg(test)]
const OPERATION_ORDER: &str = "ORDER";
#[cfg(test)]
const OPERATION_PRODUCT_INDEX: &str = "PRODUCT_INDEX";
#[cfg(test)]
const OPERATION_TERMINAL_TRADING: &str = "TERMINAL_TRADING";
#[cfg(test)]
const OPERATION_COMMODITY_CONTRACT: &str = "COMMODITY_CONTRACT";
#[cfg(test)]
const OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES: &str = "COMPANY_DISPLAY_NAME_OVERRIDES";
#[cfg(test)]
const OPERATION_COMPANY_CATALOG_OVERRIDES: &str = "COMPANY_CATALOG_OVERRIDES";
#[cfg(test)]
const OPERATION_STOCK_ONLY_PRODUCT_SCOPE: &str = "STOCK_ONLY_PRODUCT_SCOPE";

macro_rules! wire_table {
    ($ty:path { $($field:ident: $value:expr),* $(,)? }) => {{
        let mut output = <$ty>::default();
        $(output.$field = $value;)*
        output
    }};
}

pub(crate) fn op_129_resolve_player_settings_policy_wire_typed(
    handle_id: u64,
    request: &wire::SxbOp129ResolvePlayerSettingsPolicyRequestV1T,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    if handle_id != 0 {
        return Err(
            crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request(
                "operation 129 requires handleId 0",
            ),
        );
    }
    let Some(settings) = request.settings.as_deref() else {
        return invalid_wire_response(DIAGNOSTIC_REQUEST);
    };
    let operation = request.operation.variant_name().unwrap_or_default();
    let (result, warnings) = match operation {
        "MarketRuntime" => {
            let input = market_input(settings.market.as_deref());
            let resolution = resolve_market_runtime_settings(&input);
            let policy = resolution.policy;
            let maximum_instrument_count = match u32::try_from(policy.maximum_instrument_count) {
                Ok(value) => value,
                Err(_) => return invalid_wire_response(DIAGNOSTIC_REQUEST),
            };
            (
                wire::SxbPlayerSettingsResultUnionT::SxbMarketRuntimePolicyResultV1(Box::new(
                    wire_table!(wire::SxbMarketRuntimePolicyResultV1T {
                        multi_instrument_enabled: policy.multi_instrument_enabled,
                        maximum_instrument_count: maximum_instrument_count,
                        synchronized_clock_required: policy.synchronized_clock_required,
                        dynamic_instrument_registration_enabled: policy
                            .dynamic_instrument_registration_enabled,
                        ticks_per_day: u32::try_from(policy.ticks_per_day).unwrap_or_default(),
                        maximum_catch_up_ticks_per_frame: u32::try_from(
                            policy.maximum_catch_up_ticks_per_frame,
                        )
                        .unwrap_or_default(),
                        board_lot_size: u64::try_from(policy.board_lot_size).unwrap_or_default(),
                    }),
                )),
                resolution.warnings,
            )
        }
        "Company" => {
            let input = company_input(settings.company.as_deref());
            let policy = match resolve_company_settings(&input) {
                Ok(value) => value,
                Err(code) => return invalid_wire_response(code),
            };
            let projection = &policy.projection_policy;
            let valuation = policy.valuation_policy;
            let projection_result = wire_table!(wire::SxbCompanyProjectionPolicyResultV1T {
                policy_version: Some(projection.policy_version().to_owned()),
                eligible_roles: Some(
                    projection
                        .eligible_roles()
                        .iter()
                        .map(|role| role.as_str().to_owned())
                        .collect(),
                ),
                eligible_kinds: Some(
                    projection
                        .eligible_kinds()
                        .iter()
                        .map(|kind| kind.persisted_name().to_owned())
                        .collect(),
                ),
                allow_player_owned: projection.allow_player_owned(),
                allow_non_functional: projection.allow_non_functional(),
                allow_building: projection.allow_building(),
                allow_upgrading: projection.allow_upgrading(),
                policy_hash: Some(projection.policy_hash().to_owned()),
            });
            let valuation_result = wire_table!(wire::SxbCompanyValuationPolicyResultV1T {
                policy_version: Some(valuation.policy_version().to_owned()),
                minimum_market_cap_credits: valuation.minimum_market_cap_credits(),
                maximum_market_cap_credits: valuation.maximum_market_cap_credits(),
                policy_hash: Some(valuation.policy_hash().to_owned()),
            });
            (
                wire::SxbPlayerSettingsResultUnionT::SxbCompanyPolicyResultV1(Box::new(
                    wire_table!(wire::SxbCompanyPolicyResultV1T {
                        projection_policy: Some(Box::new(projection_result)),
                        bootstrap_shares_outstanding_units: policy
                            .bootstrap_shares_outstanding_units,
                        valuation_policy: Some(Box::new(valuation_result)),
                        bootstrap_fallback_price_raw: policy.bootstrap_fallback_price.raw(),
                    }),
                )),
                policy.warnings,
            )
        }
        "Order" => {
            let input = order_input(settings.orders.as_deref());
            let policy = match resolve_order_settings(&input) {
                Ok(value) => value,
                Err(code) => return invalid_wire_response(code),
            };
            let maximum_active_orders_per_account =
                match u32::try_from(policy.maximum_active_orders_per_account) {
                    Ok(value) => value,
                    Err(_) => return invalid_wire_response(DIAGNOSTIC_REQUEST),
                };
            let reservation = &policy.reservation_policy;
            (
                wire::SxbPlayerSettingsResultUnionT::SxbOrderPolicyResultV1(Box::new(wire_table!(
                    wire::SxbOrderPolicyResultV1T {
                        reservation_policy: Some(Box::new(wire_table!(
                            wire::SxbOrderReservationPolicyResultV1T {
                                policy_id: Some(reservation.policy_id().to_owned()),
                                price_buffer_bps_minor_units: reservation
                                    .price_buffer_bps()
                                    .minor_units(),
                                impact_buffer_bps_minor_units: reservation
                                    .impact_buffer_bps()
                                    .minor_units(),
                                fee_rate_bps_minor_units: reservation.fee_rate_bps().minor_units(),
                                minimum_fee_minor_units: reservation.minimum_fee().minor_units(),
                                policy_hash: Some(reservation.policy_hash().to_owned()),
                            }
                        ),)),
                        capacity_policy: Some(Box::new(wire_table!(
                            wire::SxbOrderCapacityPolicyResultV1T {
                                policy_id: Some(policy.capacity_policy_id.to_owned()),
                                maximum_active_orders_per_account:
                                    maximum_active_orders_per_account,
                            }
                        ),)),
                    }
                ))),
                policy.warnings,
            )
        }
        "ProductIndex" => {
            let input = product_index_input(settings.index.as_deref());
            let policy = resolve_product_index_settings(&input);
            (
                wire::SxbPlayerSettingsResultUnionT::SxbProductIndexPolicyResultV1(Box::new(
                    wire_table!(wire::SxbProductIndexPolicyResultV1T {
                        composite_enabled: policy.composite_enabled,
                        industry_enabled: policy.industry_enabled,
                        faction_read_only_enabled: policy.faction_read_only_enabled,
                        minimum_group_components: u32::try_from(policy.minimum_group_components,)
                            .unwrap_or_default(),
                        maximum_industry_indices: u32::try_from(policy.maximum_industry_indices,)
                            .unwrap_or_default(),
                        maximum_faction_indices: u32::try_from(policy.maximum_faction_indices,)
                            .unwrap_or_default(),
                    }),
                )),
                policy.warnings,
            )
        }
        "TerminalTrading" => {
            let input = terminal_trading_input(settings.trading.as_deref());
            let policy = resolve_terminal_trading_settings(&input);
            (
                wire::SxbPlayerSettingsResultUnionT::SxbTerminalTradingPolicyResultV1(Box::new(
                    wire_table!(wire::SxbTerminalTradingPolicyResultV1T {
                        wallet_deposit_credits: policy.wallet_deposit_credits,
                        wallet_withdrawal_credits: policy.wallet_withdrawal_credits,
                        primary_order_quantity: policy.primary_order_quantity,
                        secondary_order_quantity: policy.secondary_order_quantity,
                        margin_long_enabled: policy.margin_long_enabled,
                        short_selling_enabled: policy.short_selling_enabled,
                        maximum_margin_leverage_half_units: u32::try_from(
                            policy.maximum_margin_leverage_half_units,
                        )
                        .unwrap_or_default(),
                        default_time_in_force: Some(
                            policy.default_time_in_force.as_str().to_owned(),
                        ),
                        stop_trigger_discount_minor_units: policy.stop_trigger_discount_minor_units,
                        stop_protection_minor_units: policy.stop_protection_minor_units,
                    }),
                )),
                policy.warnings,
            )
        }
        "CommodityContract" => {
            let input = commodity_contract_input(settings.contracts.as_deref());
            let policy = resolve_commodity_contract_settings(&input);
            (
                wire::SxbPlayerSettingsResultUnionT::SxbCommodityContractPolicyResultV1(Box::new(
                    wire_table!(wire::SxbCommodityContractPolicyResultV1T {
                        enabled: policy.enabled,
                        policy_id: Some(policy.policy_id.to_owned()),
                        cycle_game_days: u64::try_from(policy.cycle_game_days).unwrap_or_default(),
                        settlement_window_game_days: u64::try_from(
                            policy.settlement_window_game_days,
                        )
                        .unwrap_or_default(),
                        multiplier_units: u64::try_from(policy.multiplier_units)
                            .unwrap_or_default(),
                        margin_policy_id: Some(policy.margin_policy_id.to_owned()),
                    }),
                )),
                policy.warnings,
            )
        }
        "CompanyDisplayNameOverrides" => {
            let input = company_display_name_input(settings.company.as_deref());
            let policy = resolve_company_display_name_overrides(&input);
            (
                wire::SxbPlayerSettingsResultUnionT::SxbCompanyDisplayNamesPolicyResultV1(
                    Box::new(wire_table!(wire::SxbCompanyDisplayNamesPolicyResultV1T {
                        chinese: Some(map_entries(&policy.chinese)),
                        english: Some(map_entries(&policy.english)),
                    })),
                ),
                Vec::new(),
            )
        }
        "CompanyCatalogOverrides" => {
            let input = company_catalog_input(settings.company_names.as_deref());
            let policy = resolve_company_catalog_name_overrides(&input);
            (
                wire::SxbPlayerSettingsResultUnionT::SxbCompanyCatalogOverridesPolicyResultV1(
                    Box::new(wire_table!(
                        wire::SxbCompanyCatalogOverridesPolicyResultV1T {
                            overrides: Some(map_entries(&policy.overrides)),
                        }
                    )),
                ),
                policy.warnings,
            )
        }
        "StockOnlyProductScope" => (
            wire::SxbPlayerSettingsResultUnionT::SxbStockOnlyPolicyResultV1(Box::new(wire_table!(
                wire::SxbStockOnlyPolicyResultV1T {
                    stock_only_mode: resolve_stock_only_product_scope(
                        settings.products.as_deref().and_then(|value| {
                            value.has_stock_only_mode.then_some(value.stock_only_mode)
                        }),
                    ),
                }
            ))),
            Vec::new(),
        ),
        _ => return invalid_wire_response(DIAGNOSTIC_OPERATION),
    };
    let envelope = wire_table!(wire::SxbPlayerSettingsEnvelopeResultV1T {
        result: result,
        warnings: Some(warnings.into_iter().map(str::to_owned).collect()),
    });
    let body = wire_table!(wire::SxbOp129ResolvePlayerSettingsPolicyResultV1T {
        envelope: Some(Box::new(envelope)),
    });
    Ok(
        crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
            status: wire::LiveStatus::RESOLVED,
            diagnostic_code: None,
            diagnostic: None,
            handle_id: None,
            observation: None,
            result: sxb_protocol::OperationResultLowT::NONE,
            high_result:
                sxb_protocol::OperationResultHighT::SxbOp129ResolvePlayerSettingsPolicyResultV1(
                    Box::new(body),
                ),
        },
    )
}

fn invalid_wire_response(
    diagnostic_code: &'static str,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    Ok(
        crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
            status: wire::LiveStatus::INVALID_INPUT,
            diagnostic_code: Some(diagnostic_code.to_owned()),
            diagnostic: None,
            handle_id: None,
            observation: None,
            result: sxb_protocol::OperationResultLowT::NONE,
            high_result:
                sxb_protocol::OperationResultHighT::SxbOp129ResolvePlayerSettingsPolicyResultV1(
                    Box::new(wire_table!(
                        wire::SxbOp129ResolvePlayerSettingsPolicyResultV1T { envelope: None }
                    )),
                ),
        },
    )
}

fn map_entries(
    source: &std::collections::BTreeMap<String, String>,
) -> Vec<wire::SxbStringMapEntryV1T> {
    source
        .iter()
        .map(|(key, value)| {
            wire_table!(wire::SxbStringMapEntryV1T {
                key: Some(key.clone()),
                value: Some(value.clone()),
            })
        })
        .collect()
}

fn market_input(source: Option<&wire::SxbMarketSettingsInputV1T>) -> MarketRuntimeSettingsInputV1 {
    MarketRuntimeSettingsInputV1 {
        multi_instrument_enabled: source
            .filter(|value| value.has_multi_instrument_enabled)
            .map(|value| value.multi_instrument_enabled),
        maximum_instrument_count: source
            .filter(|value| value.has_maximum_instrument_count)
            .map(|value| value.maximum_instrument_count),
        ticks_per_day: source
            .filter(|value| value.has_ticks_per_day)
            .map(|value| value.ticks_per_day),
        maximum_catch_up_ticks_per_frame: source
            .filter(|value| value.has_maximum_catch_up_ticks_per_frame)
            .map(|value| value.maximum_catch_up_ticks_per_frame),
        board_lot_size: source
            .filter(|value| value.has_board_lot_size)
            .map(|value| value.board_lot_size),
    }
}

fn company_input(source: Option<&wire::SxbCompanySettingsInputV1T>) -> CompanySettingsInputV1 {
    CompanySettingsInputV1 {
        include_player_owned: source
            .filter(|value| value.has_include_player_owned)
            .map(|value| value.include_player_owned),
        include_non_functional: source
            .filter(|value| value.has_include_non_functional)
            .map(|value| value.include_non_functional),
        include_building: source
            .filter(|value| value.has_include_building)
            .map(|value| value.include_building),
        include_upgrading: source
            .filter(|value| value.has_include_upgrading)
            .map(|value| value.include_upgrading),
        bootstrap_shares_outstanding_billions_present: source
            .is_some_and(|value| value.has_bootstrap_shares_outstanding_billions),
        bootstrap_shares_outstanding_billions: source
            .filter(|value| value.has_bootstrap_shares_outstanding_billions)
            .map(|value| value.bootstrap_shares_outstanding_billions),
        bootstrap_shares_outstanding_units: source
            .filter(|value| value.has_bootstrap_shares_outstanding_units)
            .map(|value| value.bootstrap_shares_outstanding_units),
        bootstrap_minimum_market_cap_billions: source
            .filter(|value| value.has_bootstrap_minimum_market_cap_billions)
            .map(|value| value.bootstrap_minimum_market_cap_billions),
        bootstrap_maximum_market_cap_billions: source
            .filter(|value| value.has_bootstrap_maximum_market_cap_billions)
            .map(|value| value.bootstrap_maximum_market_cap_billions),
        bootstrap_fallback_price_credits: source
            .filter(|value| value.has_bootstrap_fallback_price_credits)
            .map(|value| value.bootstrap_fallback_price_credits),
    }
}

fn order_input(source: Option<&wire::SxbOrderSettingsInputV1T>) -> OrderSettingsInputV1 {
    OrderSettingsInputV1 {
        maximum_active_orders_per_account: source
            .filter(|value| value.has_maximum_active_orders_per_account)
            .map(|value| value.maximum_active_orders_per_account),
    }
}

fn product_index_input(
    source: Option<&wire::SxbProductIndexSettingsInputV1T>,
) -> ProductIndexSettingsInputV1 {
    ProductIndexSettingsInputV1 {
        composite_enabled: source
            .filter(|value| value.has_composite_enabled)
            .map(|value| value.composite_enabled),
        industry_enabled: source
            .filter(|value| value.has_industry_enabled)
            .map(|value| value.industry_enabled),
        faction_read_only_enabled: source
            .filter(|value| value.has_faction_read_only_enabled)
            .map(|value| value.faction_read_only_enabled),
        minimum_group_components: source
            .filter(|value| value.has_minimum_group_components)
            .map(|value| value.minimum_group_components),
        maximum_industry_indices: source
            .filter(|value| value.has_maximum_industry_indices)
            .map(|value| value.maximum_industry_indices),
        maximum_faction_indices: source
            .filter(|value| value.has_maximum_faction_indices)
            .map(|value| value.maximum_faction_indices),
    }
}

fn terminal_trading_input(
    source: Option<&wire::SxbTerminalTradingSettingsInputV1T>,
) -> TerminalTradingSettingsInputV1 {
    TerminalTradingSettingsInputV1 {
        wallet_deposit_credits: source
            .filter(|value| value.has_wallet_deposit_credits)
            .map(|value| value.wallet_deposit_credits),
        wallet_withdrawal_credits: source
            .filter(|value| value.has_wallet_withdrawal_credits)
            .map(|value| value.wallet_withdrawal_credits),
        primary_order_quantity: source
            .filter(|value| value.has_primary_order_quantity)
            .map(|value| value.primary_order_quantity),
        secondary_order_quantity: source
            .filter(|value| value.has_secondary_order_quantity)
            .map(|value| value.secondary_order_quantity),
        margin_long_enabled: source
            .filter(|value| value.has_margin_long_enabled)
            .map(|value| value.margin_long_enabled),
        short_selling_enabled: source
            .filter(|value| value.has_short_selling_enabled)
            .map(|value| value.short_selling_enabled),
        maximum_margin_leverage: source
            .filter(|value| value.has_maximum_leverage)
            .map(|value| value.maximum_leverage),
        default_time_in_force: source.and_then(|value| value.default_time_in_force.clone()),
        stop_loss_percent: source
            .filter(|value| value.has_stop_loss_percent)
            .map(|value| value.stop_loss_percent),
        stop_protection_percent: source
            .filter(|value| value.has_stop_protection_percent)
            .map(|value| value.stop_protection_percent),
    }
}

fn commodity_contract_input(
    source: Option<&wire::SxbCommodityContractSettingsInputV1T>,
) -> CommodityContractSettingsInputV1 {
    CommodityContractSettingsInputV1 {
        enabled: source
            .filter(|value| value.has_enabled)
            .map(|value| value.enabled),
        cycle_game_days: source
            .filter(|value| value.has_cycle_game_days)
            .map(|value| value.cycle_game_days),
        settlement_window_game_days: source
            .filter(|value| value.has_settlement_window_game_days)
            .map(|value| value.settlement_window_game_days),
        multiplier_units: source
            .filter(|value| value.has_multiplier_units)
            .map(|value| value.multiplier_units),
    }
}

fn company_display_name_input(
    source: Option<&wire::SxbCompanySettingsInputV1T>,
) -> CompanyDisplayNameSettingsInputV1 {
    CompanyDisplayNameSettingsInputV1 {
        chinese_overrides: source
            .filter(|value| value.has_display_name_overrides_zh)
            .and_then(|value| value.display_name_overrides_zh.clone()),
        english_overrides: source
            .filter(|value| value.has_display_name_overrides_en)
            .and_then(|value| value.display_name_overrides_en.clone()),
    }
}

fn company_catalog_input(
    source: Option<&wire::SxbCompanyNamesSettingsInputV1T>,
) -> CompanyCatalogNameSettingsInputV1 {
    CompanyCatalogNameSettingsInputV1 {
        player_civil: source
            .filter(|value| value.has_player_civil)
            .and_then(|value| value.player_civil.clone()),
        player_resources: source
            .filter(|value| value.has_player_resources)
            .and_then(|value| value.player_resources.clone()),
        player_industry: source
            .filter(|value| value.has_player_industry)
            .and_then(|value| value.player_industry.clone()),
        player_medical_research: source
            .filter(|value| value.has_player_medical_research)
            .and_then(|value| value.player_medical_research.clone()),
        player_frontier: source
            .filter(|value| value.has_player_frontier)
            .and_then(|value| value.player_frontier.clone()),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[cfg(test)]
struct SettingsRequest {
    operation: String,
    settings: Value,
}

/// 归一玩家运行时设置并返回严格 JSON。
#[cfg(test)]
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
        OPERATION_COMPANY_DISPLAY_NAME_OVERRIDES => resolve_company_display_names(root),
        OPERATION_COMPANY_CATALOG_OVERRIDES => resolve_company_catalog_overrides(root),
        OPERATION_STOCK_ONLY_PRODUCT_SCOPE => resolve_stock_only_scope(root),
        _ => return invalid_response(DIAGNOSTIC_OPERATION),
    };
    match resolved {
        Ok((result, warnings)) => resolved_response(&request.operation, result, warnings),
        Err(diagnostic) => invalid_response(diagnostic),
    }
}

#[cfg(test)]
fn resolve_market_runtime(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let (policy, warnings) = resolve_market_runtime_policy(root)?;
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
        warnings,
    ))
}

#[cfg(test)]
pub(crate) fn resolve_market_runtime_policy(
    root: &Map<String, Value>,
) -> Result<(MarketRuntimeSettingsPolicyV1, Vec<&'static str>), &'static str> {
    let source = section(root, "market");
    let input = MarketRuntimeSettingsInputV1 {
        multi_instrument_enabled: boolean(source, "multiInstrumentEnabled"),
        maximum_instrument_count: integer(source, "maximumInstrumentCount"),
        ticks_per_day: integer(source, "ticksPerDay"),
        maximum_catch_up_ticks_per_frame: integer(source, "maximumCatchUpTicksPerFrame"),
        board_lot_size: integer(source, "boardLotSize"),
    };
    let resolution = resolve_market_runtime_settings(&input);
    Ok((resolution.policy, resolution.warnings))
}

#[cfg(test)]
fn resolve_company(root: &Map<String, Value>) -> Result<(Value, Vec<&'static str>), &'static str> {
    let (policy, warnings) = resolve_company_policy(root)?;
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
        warnings,
    ))
}

#[cfg(test)]
pub(crate) fn resolve_company_policy(
    root: &Map<String, Value>,
) -> Result<(CompanySettingsPolicyV1, Vec<&'static str>), &'static str> {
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
    let warnings = policy.warnings.clone();
    Ok((policy, warnings))
}

#[cfg(test)]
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

#[cfg(test)]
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

#[cfg(test)]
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

#[cfg(test)]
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

#[cfg(test)]
fn resolve_company_display_names(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "company");
    let policy = resolve_company_display_name_overrides(&CompanyDisplayNameSettingsInputV1 {
        chinese_overrides: text(source, "displayNameOverridesZh"),
        english_overrides: text(source, "displayNameOverridesEn"),
    });
    Ok((
        json!({
            "chinese": policy.chinese,
            "english": policy.english,
        }),
        Vec::new(),
    ))
}

#[cfg(test)]
fn resolve_company_catalog_overrides(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let empty = Map::new();
    let source = root
        .get("companyNames")
        .and_then(Value::as_object)
        .unwrap_or(&empty);
    let policy = resolve_company_catalog_name_overrides(&CompanyCatalogNameSettingsInputV1 {
        player_civil: text(source, "playerCivil"),
        player_resources: text(source, "playerResources"),
        player_industry: text(source, "playerIndustry"),
        player_medical_research: text(source, "playerMedicalResearch"),
        player_frontier: text(source, "playerFrontier"),
    });
    Ok((
        json!({
            "overrides": policy.overrides,
        }),
        policy.warnings,
    ))
}

#[cfg(test)]
fn resolve_stock_only_scope(
    root: &Map<String, Value>,
) -> Result<(Value, Vec<&'static str>), &'static str> {
    let source = section(root, "products");
    let enabled = resolve_stock_only_product_scope(boolean(source, "stockOnlyMode"));
    Ok((json!({"stockOnlyMode": enabled}), Vec::new()))
}

#[cfg(test)]
fn section<'a>(root: &'a Map<String, Value>, name: &str) -> &'a Map<String, Value> {
    root.get(name).and_then(Value::as_object).unwrap_or(root)
}

#[cfg(test)]
fn boolean(source: &Map<String, Value>, key: &str) -> Option<bool> {
    match source.get(key) {
        Some(Value::Bool(value)) => Some(*value),
        Some(Value::String(value)) if value.eq_ignore_ascii_case("true") => Some(true),
        Some(Value::String(value)) if value.eq_ignore_ascii_case("false") => Some(false),
        _ => None,
    }
}

#[cfg(test)]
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

#[cfg(test)]
fn double(source: &Map<String, Value>, key: &str) -> Option<f64> {
    source
        .get(key)
        .and_then(Value::as_number)
        .and_then(|number| number.as_f64())
}

#[cfg(test)]
fn text(source: &Map<String, Value>, key: &str) -> Option<String> {
    match source.get(key) {
        Some(Value::String(value)) => Some(value.clone()),
        Some(Value::Number(value)) => Some(value.to_string()),
        Some(Value::Bool(value)) => Some(value.to_string()),
        _ => None,
    }
}

#[cfg(test)]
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

#[cfg(test)]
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

#[cfg(test)]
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
                "maximumInstrumentCount": 300,
                "ticksPerDay": 4,
                "maximumCatchUpTicksPerFrame": 8,
                "boardLotSize": 25
            }}),
        );
        assert_eq!(nested["result"]["multiInstrumentEnabled"], false);
        assert_eq!(nested["result"]["maximumInstrumentCount"], 300);
        assert_eq!(nested["result"]["ticksPerDay"], 4);
        assert_eq!(nested["result"]["maximumCatchUpTicksPerFrame"], 8);
        assert_eq!(nested["result"]["boardLotSize"], 25);
        assert_eq!(nested["warnings"].as_array().expect("warnings").len(), 0);

        let unlimited = resolve(
            "MARKET_RUNTIME",
            serde_json::json!({"market": {"maximumInstrumentCount": 0}}),
        );
        assert_eq!(unlimited["result"]["maximumInstrumentCount"], 0);
        assert_eq!(unlimited["warnings"].as_array().expect("warnings").len(), 0);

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
            serde_json::json!({"maximumActiveOrdersPerAccount": 257}),
        );
        assert_eq!(
            order["result"]["capacityPolicy"]["policyId"],
            "starsector-order-capacity-v1"
        );
        assert_eq!(
            order["result"]["capacityPolicy"]["maximumActiveOrdersPerAccount"],
            257
        );
        assert_eq!(
            order["result"]["reservationPolicy"]["feeRateBpsMinorUnits"],
            100_000
        );
        assert_eq!(
            order["result"]["reservationPolicy"]["minimumFeeMinorUnits"],
            10_000
        );
        let zero_order = resolve(
            "ORDER",
            serde_json::json!({"maximumActiveOrdersPerAccount": 0}),
        );
        assert_eq!(
            zero_order["result"]["capacityPolicy"]["maximumActiveOrdersPerAccount"],
            20
        );
        assert_eq!(
            zero_order["warnings"][0],
            "ORDER_MAXIMUM_ACTIVE_ORDERS_INVALID"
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
    fn resolves_display_names_catalog_overrides_and_stock_scope() {
        let names = resolve(
            "COMPANY_DISPLAY_NAME_OVERRIDES",
            serde_json::json!({"company": {
                "displayNameOverridesZh": "company.a=新名; broken; name:天工集团=新天工智造",
                "displayNameOverridesEn": "company.a=New Name"
            }}),
        );
        assert_eq!(names["status"], "RESOLVED");
        assert_eq!(names["result"]["chinese"]["company.a"], "新名");
        assert_eq!(names["result"]["chinese"]["name:天工集团"], "新天工智造");
        assert_eq!(names["result"]["english"]["company.a"], "New Name");
        assert!(names["result"]["chinese"].get("broken").is_none());

        let catalog = resolve(
            "COMPANY_CATALOG_OVERRIDES",
            serde_json::json!({"companyNames": {
                "playerCivil": "  天穹民生  ",
                "playerResources": "",
                "playerIndustry": "苍穹工业"
            }}),
        );
        assert_eq!(catalog["status"], "RESOLVED");
        assert_eq!(
            catalog["result"]["overrides"]
                ["company.v1.65605b7ce61c147f9bf38e7fac232211c46e6336a773d715fe0301b5df14c026"],
            "天穹民生"
        );
        assert_eq!(
            catalog["result"]["overrides"]
                ["company.v1.6e53a844a2552c899835e99e0f650e9cddf09fad529470e909db1df7c8c6196d"],
            "苍穹工业"
        );
        assert_eq!(
            catalog["result"]["overrides"]
                .as_object()
                .expect("overrides")
                .len(),
            2
        );

        let invalid_catalog = resolve(
            "COMPANY_CATALOG_OVERRIDES",
            serde_json::json!({"companyNames": {
                "playerCivil": "合法名称",
                "playerResources": "非法\n名称"
            }}),
        );
        assert_eq!(
            invalid_catalog["result"]["overrides"]
                .as_object()
                .expect("overrides")
                .len(),
            0
        );
        assert_eq!(
            invalid_catalog["warnings"][0],
            "COMPANY_CATALOG_NAME_OVERRIDE_INVALID"
        );

        let default_scope = resolve("STOCK_ONLY_PRODUCT_SCOPE", serde_json::json!({}));
        assert_eq!(default_scope["result"]["stockOnlyMode"], true);
        let disabled_scope = resolve(
            "STOCK_ONLY_PRODUCT_SCOPE",
            serde_json::json!({"products": {"stockOnlyMode": false}}),
        );
        assert_eq!(disabled_scope["result"]["stockOnlyMode"], false);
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
