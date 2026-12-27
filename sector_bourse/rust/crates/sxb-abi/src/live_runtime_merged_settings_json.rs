//! 合并设置 JSON 规范化的无状态 ABI157。
//!
//! 职责：严格解析宿主合并设置 JSON，把 typed 玩家设置树、campaign-start 字段校验结果与
//! 钱包扩展开关交给 Java 生成 DTO 映射。
//! 边界：不读取 live handle、文件、游戏 API 或持久化；所有解析、类型归一与字段映射由
//! `sxb-application` 持有。

use sxb_application::{
    parse_merged_settings_json, MergedCommodityContractSettingsV1, MergedCompanyNamesSettingsV1,
    MergedCompanySettingsV1, MergedMarketSettingsV1, MergedOrderSettingsV1,
    MergedPlayerSettingsSnapshotV1, MergedProductIndexSettingsV1, MergedProductsSettingsV1,
    MergedTerminalDisplaySettingsV1, MergedTerminalTradingSettingsV1,
};
use sxb_protocol::generated::sxb::protocol as wire;

/// 当前 ABI157 规范化结果版本。
const SCHEMA_VERSION: u32 = 1;
/// 请求缺少合并设置正文时的稳定诊断码。
const DIAGNOSTIC_REQUEST: &str = "SXB-MERGED-SETTINGS-REQUEST";

pub(crate) fn op_157_normalize_merged_settings_json_wire_typed(
    handle_id: u64,
    request: &wire::SxbOp157NormalizeMergedSettingsJsonRequestV1T,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    if handle_id != 0 {
        return Err(
            crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request(
                "operation 157 requires handleId 0",
            ),
        );
    }
    let Some(source) = request.merged_settings_json.as_deref() else {
        return Ok(invalid_response(DIAGNOSTIC_REQUEST));
    };
    let mut result = wire::SxbOp157NormalizeMergedSettingsJsonResultV1T::default();
    result.schema_version = SCHEMA_VERSION;
    match parse_merged_settings_json(source) {
        Ok(snapshot) => {
            result.status = Some("NORMALIZED".to_owned());
            result.diagnostic_code = None;
            result.settings = Some(Box::new(encode_settings(snapshot.settings)));
            result.campaign_start_valid = snapshot.campaign_start_valid;
            result.campaign_start_diagnostic_code =
                snapshot.campaign_start_diagnostic_code.map(str::to_owned);
            result.has_wallet_extend_credit_limit = snapshot.has_wallet_extend_credit_limit;
            result.wallet_extend_credit_limit = snapshot.wallet_extend_credit_limit;
        }
        Err(error) => {
            result.status = Some("INVALID_INPUT".to_owned());
            result.diagnostic_code = Some(error.diagnostic_code().to_owned());
        }
    }
    Ok(success_response(result))
}

fn invalid_response(
    diagnostic_code: &'static str,
) -> crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
    let mut result = wire::SxbOp157NormalizeMergedSettingsJsonResultV1T::default();
    result.schema_version = SCHEMA_VERSION;
    result.status = Some("INVALID_INPUT".to_owned());
    result.diagnostic_code = Some(diagnostic_code.to_owned());
    let mut response = success_response(result);
    response.status = wire::LiveStatus::INVALID_INPUT;
    response
}

fn success_response(
    result: wire::SxbOp157NormalizeMergedSettingsJsonResultV1T,
) -> crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
    let status = if result.status.as_deref() == Some("INVALID_INPUT") {
        wire::LiveStatus::INVALID_INPUT
    } else {
        wire::LiveStatus::NORMALIZED
    };
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
        status,
        diagnostic_code: result.diagnostic_code.clone(),
        diagnostic: None,
        handle_id: None,
        observation: None,
        result: sxb_protocol::OperationResultLowT::NONE,
        high_result:
            sxb_protocol::OperationResultHighT::SxbOp157NormalizeMergedSettingsJsonResultV1(
                Box::new(result),
            ),
    }
}

fn encode_settings(
    settings: MergedPlayerSettingsSnapshotV1,
) -> wire::SxbMergedPlayerSettingsInputV1T {
    let mut output = wire::SxbMergedPlayerSettingsInputV1T::default();
    output.display = Some(Box::new(encode_display(settings.display)));
    output.market = Some(Box::new(encode_market(settings.market)));
    output.company = Some(Box::new(encode_company(settings.company)));
    output.orders = Some(Box::new(encode_orders(settings.orders)));
    output.index = Some(Box::new(encode_index(settings.index)));
    output.trading = Some(Box::new(encode_trading(settings.trading)));
    output.contracts = Some(Box::new(encode_contracts(settings.contracts)));
    output.company_names = Some(Box::new(encode_company_names(settings.company_names)));
    output.products = Some(Box::new(encode_products(settings.products)));
    output
}

fn encode_display(
    value: MergedTerminalDisplaySettingsV1,
) -> wire::SxbTerminalDisplaySettingsInputV1T {
    let mut output = wire::SxbTerminalDisplaySettingsInputV1T::default();
    output.has_abbreviate_large_credit_amounts = value.abbreviate_large_credit_amounts.is_some();
    output.abbreviate_large_credit_amounts = value.abbreviate_large_credit_amounts.unwrap_or(false);
    output.direction_color_convention = value.direction_color_convention;
    output.has_visible_order_limit = value.visible_order_limit.is_some();
    output.visible_order_limit = value.visible_order_limit.unwrap_or(0);
    output.has_visible_fill_limit = value.visible_fill_limit.is_some();
    output.visible_fill_limit = value.visible_fill_limit.unwrap_or(0);
    output.has_visible_market_limit = value.visible_market_limit.is_some();
    output.visible_market_limit = value.visible_market_limit.unwrap_or(0);
    output.has_visible_industry_limit = value.visible_industry_limit.is_some();
    output.visible_industry_limit = value.visible_industry_limit.unwrap_or(0);
    output.has_industry_names_per_market_limit = value.industry_names_per_market_limit.is_some();
    output.industry_names_per_market_limit = value.industry_names_per_market_limit.unwrap_or(0);
    output.has_show_economy_preview = value.show_economy_preview.is_some();
    output.show_economy_preview = value.show_economy_preview.unwrap_or(false);
    output.has_show_participant_attribution = value.show_participant_attribution.is_some();
    output.show_participant_attribution = value.show_participant_attribution.unwrap_or(false);
    output.has_show_diagnostics_workspace = value.show_diagnostics_workspace.is_some();
    output.show_diagnostics_workspace = value.show_diagnostics_workspace.unwrap_or(false);
    output.initial_workspace = value.initial_workspace;
    output.has_ui_logging_enabled = value.ui_logging_enabled.is_some();
    output.ui_logging_enabled = value.ui_logging_enabled.unwrap_or(false);
    output.has_ui_logging_detailed = value.ui_logging_detailed.is_some();
    output.ui_logging_detailed = value.ui_logging_detailed.unwrap_or(false);
    output.has_developer_mode = value.developer_mode.is_some();
    output.developer_mode = value.developer_mode.unwrap_or(false);
    output.has_reduce_motion = value.reduce_motion.is_some();
    output.reduce_motion = value.reduce_motion.unwrap_or(false);
    output.player_faction_color_preset = value.player_faction_color_preset;
    output
}

fn encode_market(value: MergedMarketSettingsV1) -> wire::SxbMarketSettingsInputV1T {
    let mut output = wire::SxbMarketSettingsInputV1T::default();
    output.has_multi_instrument_enabled = value.multi_instrument_enabled.is_some();
    output.multi_instrument_enabled = value.multi_instrument_enabled.unwrap_or(false);
    output.has_maximum_instrument_count = value.maximum_instrument_count.is_some();
    output.maximum_instrument_count = value.maximum_instrument_count.unwrap_or(0);
    output.has_ticks_per_day = value.ticks_per_day.is_some();
    output.ticks_per_day = value.ticks_per_day.unwrap_or(0);
    output.has_maximum_catch_up_ticks_per_frame = value.maximum_catch_up_ticks_per_frame.is_some();
    output.maximum_catch_up_ticks_per_frame = value.maximum_catch_up_ticks_per_frame.unwrap_or(0);
    output.has_board_lot_size = value.board_lot_size.is_some();
    output.board_lot_size = value.board_lot_size.unwrap_or(0);
    output
}

fn encode_company(value: MergedCompanySettingsV1) -> wire::SxbCompanySettingsInputV1T {
    let mut output = wire::SxbCompanySettingsInputV1T::default();
    output.has_include_player_owned = value.include_player_owned.is_some();
    output.include_player_owned = value.include_player_owned.unwrap_or(false);
    output.has_include_non_functional = value.include_non_functional.is_some();
    output.include_non_functional = value.include_non_functional.unwrap_or(false);
    output.has_include_building = value.include_building.is_some();
    output.include_building = value.include_building.unwrap_or(false);
    output.has_include_upgrading = value.include_upgrading.is_some();
    output.include_upgrading = value.include_upgrading.unwrap_or(false);
    output.has_bootstrap_shares_outstanding_billions =
        value.bootstrap_shares_outstanding_billions.is_some();
    output.bootstrap_shares_outstanding_billions =
        value.bootstrap_shares_outstanding_billions.unwrap_or(0.0);
    output.has_bootstrap_shares_outstanding_units =
        value.bootstrap_shares_outstanding_units.is_some();
    output.bootstrap_shares_outstanding_units =
        value.bootstrap_shares_outstanding_units.unwrap_or(0);
    output.has_bootstrap_minimum_market_cap_billions =
        value.bootstrap_minimum_market_cap_billions.is_some();
    output.bootstrap_minimum_market_cap_billions =
        value.bootstrap_minimum_market_cap_billions.unwrap_or(0.0);
    output.has_bootstrap_maximum_market_cap_billions =
        value.bootstrap_maximum_market_cap_billions.is_some();
    output.bootstrap_maximum_market_cap_billions =
        value.bootstrap_maximum_market_cap_billions.unwrap_or(0.0);
    output.has_bootstrap_fallback_price_credits = value.bootstrap_fallback_price_credits.is_some();
    output.bootstrap_fallback_price_credits = value.bootstrap_fallback_price_credits.unwrap_or(0.0);
    output.has_display_name_overrides_zh = value.display_name_overrides_zh.is_some();
    output.display_name_overrides_zh = value.display_name_overrides_zh;
    output.has_display_name_overrides_en = value.display_name_overrides_en.is_some();
    output.display_name_overrides_en = value.display_name_overrides_en;
    output
}

fn encode_orders(value: MergedOrderSettingsV1) -> wire::SxbOrderSettingsInputV1T {
    let mut output = wire::SxbOrderSettingsInputV1T::default();
    output.has_maximum_active_orders_per_account =
        value.maximum_active_orders_per_account.is_some();
    output.maximum_active_orders_per_account = value.maximum_active_orders_per_account.unwrap_or(0);
    output
}

fn encode_index(value: MergedProductIndexSettingsV1) -> wire::SxbProductIndexSettingsInputV1T {
    let mut output = wire::SxbProductIndexSettingsInputV1T::default();
    output.has_composite_enabled = value.composite_enabled.is_some();
    output.composite_enabled = value.composite_enabled.unwrap_or(false);
    output.has_industry_enabled = value.industry_enabled.is_some();
    output.industry_enabled = value.industry_enabled.unwrap_or(false);
    output.has_faction_read_only_enabled = value.faction_read_only_enabled.is_some();
    output.faction_read_only_enabled = value.faction_read_only_enabled.unwrap_or(false);
    output.has_minimum_group_components = value.minimum_group_components.is_some();
    output.minimum_group_components = value.minimum_group_components.unwrap_or(0);
    output.has_maximum_industry_indices = value.maximum_industry_indices.is_some();
    output.maximum_industry_indices = value.maximum_industry_indices.unwrap_or(0);
    output.has_maximum_faction_indices = value.maximum_faction_indices.is_some();
    output.maximum_faction_indices = value.maximum_faction_indices.unwrap_or(0);
    output
}

fn encode_trading(
    value: MergedTerminalTradingSettingsV1,
) -> wire::SxbTerminalTradingSettingsInputV1T {
    let mut output = wire::SxbTerminalTradingSettingsInputV1T::default();
    output.has_wallet_deposit_credits = value.wallet_deposit_credits.is_some();
    output.wallet_deposit_credits = value.wallet_deposit_credits.unwrap_or(0);
    output.has_wallet_withdrawal_credits = value.wallet_withdrawal_credits.is_some();
    output.wallet_withdrawal_credits = value.wallet_withdrawal_credits.unwrap_or(0);
    output.has_primary_order_quantity = value.primary_order_quantity.is_some();
    output.primary_order_quantity = value.primary_order_quantity.unwrap_or(0);
    output.has_secondary_order_quantity = value.secondary_order_quantity.is_some();
    output.secondary_order_quantity = value.secondary_order_quantity.unwrap_or(0);
    output.has_margin_long_enabled = value.margin_long_enabled.is_some();
    output.margin_long_enabled = value.margin_long_enabled.unwrap_or(false);
    output.has_short_selling_enabled = value.short_selling_enabled.is_some();
    output.short_selling_enabled = value.short_selling_enabled.unwrap_or(false);
    output.has_maximum_leverage = value.maximum_leverage.is_some();
    output.maximum_leverage = value.maximum_leverage.unwrap_or(0.0);
    output.default_time_in_force = value.default_time_in_force;
    output.has_stop_loss_percent = value.stop_loss_percent.is_some();
    output.stop_loss_percent = value.stop_loss_percent.unwrap_or(0.0);
    output.has_stop_protection_percent = value.stop_protection_percent.is_some();
    output.stop_protection_percent = value.stop_protection_percent.unwrap_or(0.0);
    output
}

fn encode_contracts(
    value: MergedCommodityContractSettingsV1,
) -> wire::SxbCommodityContractSettingsInputV1T {
    let mut output = wire::SxbCommodityContractSettingsInputV1T::default();
    output.has_enabled = value.enabled.is_some();
    output.enabled = value.enabled.unwrap_or(false);
    output.has_cycle_game_days = value.cycle_game_days.is_some();
    output.cycle_game_days = value.cycle_game_days.unwrap_or(0);
    output.has_settlement_window_game_days = value.settlement_window_game_days.is_some();
    output.settlement_window_game_days = value.settlement_window_game_days.unwrap_or(0);
    output.has_multiplier_units = value.multiplier_units.is_some();
    output.multiplier_units = value.multiplier_units.unwrap_or(0);
    output
}

fn encode_company_names(
    value: MergedCompanyNamesSettingsV1,
) -> wire::SxbCompanyNamesSettingsInputV1T {
    let mut output = wire::SxbCompanyNamesSettingsInputV1T::default();
    output.has_player_civil = value.player_civil.is_some();
    output.player_civil = value.player_civil;
    output.has_player_resources = value.player_resources.is_some();
    output.player_resources = value.player_resources;
    output.has_player_industry = value.player_industry.is_some();
    output.player_industry = value.player_industry;
    output.has_player_medical_research = value.player_medical_research.is_some();
    output.player_medical_research = value.player_medical_research;
    output.has_player_frontier = value.player_frontier.is_some();
    output.player_frontier = value.player_frontier;
    output
}

fn encode_products(value: MergedProductsSettingsV1) -> wire::SxbProductsSettingsInputV1T {
    let mut output = wire::SxbProductsSettingsInputV1T::default();
    output.has_stock_only_mode = value.stock_only_mode.is_some();
    output.stock_only_mode = value.stock_only_mode.unwrap_or(false);
    output
}

#[cfg(test)]
mod tests {
    use super::op_157_normalize_merged_settings_json_wire_typed;
    use sxb_protocol::OperationResultHighT;

    #[test]
    fn maps_typed_settings_and_wallet_flag() {
        let mut request = sxb_protocol::generated::sxb::protocol::SxbOp157NormalizeMergedSettingsJsonRequestV1T::default();
        request.merged_settings_json = Some(
            r#"{"wallet":{"extendCreditLimitTo64Bit":true},"display":{"abbreviateLargeCreditAmounts":true,"playerFactionColorPreset":"green"},"market":{"ticksPerDay":4},"company":{"bootstrapSharesOutstandingBillions":0.25}}"#.to_owned(),
        );
        let Ok(success) = op_157_normalize_merged_settings_json_wire_typed(0, &request) else {
            panic!("wire response");
        };
        assert_eq!(
            success.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::NORMALIZED
        );
        let OperationResultHighT::SxbOp157NormalizeMergedSettingsJsonResultV1(result) =
            success.high_result
        else {
            panic!("unexpected result variant");
        };
        assert!(result.campaign_start_valid);
        assert!(result.has_wallet_extend_credit_limit);
        assert!(result.wallet_extend_credit_limit);
        let settings = result.settings.as_ref().expect("settings");
        let display = settings.display.as_ref().expect("display");
        assert!(display.has_abbreviate_large_credit_amounts);
        assert!(display.abbreviate_large_credit_amounts);
        assert_eq!(
            display.player_faction_color_preset.as_deref(),
            Some("green")
        );
        let market = settings.market.as_ref().expect("market");
        assert!(market.has_ticks_per_day);
        assert_eq!(market.ticks_per_day, 4);
        let company = settings.company.as_ref().expect("company");
        assert!(company.has_bootstrap_shares_outstanding_billions);
        assert_eq!(company.bootstrap_shares_outstanding_billions, 0.25);
    }

    #[test]
    fn rejects_malformed_json_and_nonzero_handle() {
        let mut request = sxb_protocol::generated::sxb::protocol::SxbOp157NormalizeMergedSettingsJsonRequestV1T::default();
        request.merged_settings_json = Some("{".to_owned());
        let Ok(response) = op_157_normalize_merged_settings_json_wire_typed(0, &request) else {
            panic!("response");
        };
        assert_eq!(
            response.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::INVALID_INPUT
        );
        assert_eq!(
            response.diagnostic_code.as_deref(),
            Some("SXB-MERGED-SETTINGS-JSON")
        );
        assert!(op_157_normalize_merged_settings_json_wire_typed(1, &request).is_err());
    }
}
