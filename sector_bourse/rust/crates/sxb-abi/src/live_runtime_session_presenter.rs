//! ABI150 会话交易 Presenter 聚合投影。
//!
//! 职责：在同一 committed handle 内一次计算交易票据、退出计划、持仓成本、
//! 现金/保证金容量与强平相关只读事实；句柄 0 仅处理无状态平仓数量投影。
//! 边界：只读取 committed runtime、market 与 risk，不执行写入，不把业务算术留给 Java。

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};
use sxb_application::{
    cash_sellable_long_units, create_cash_order_ticket, estimate_cash_buy_reservation,
    holding_average_cost_price_text,
    maximum_affordable_cash_buy_quantity as project_maximum_affordable_cash_buy_quantity,
    project_market_return_presentation, CashOrderTicketFactoryInputV1, CashOrderTicketQuoteInputV1,
    LiveMarketViewV1,
};
use sxb_market::InstrumentStatus;
use sxb_orders::{
    bounded_maximum_buy_quantity, minimum_quantity, OrderFillPolicy, OrderSide, OrderType,
};
use sxb_risk::{
    estimate_stock_liquidation_price, StockRiskLiquidationPositionInputV1,
    StockRiskLiquidationSnapshotInputV1, StockRiskSnapshotV1,
};
use sxb_types::{Money, Price, Quantity, MAX_PRICE_RAW};

use super::{fence, run_handle, LiveFailure, Observation};

const SCHEMA_VERSION: u32 = 1;
const STATUS_PROJECTED: &str = "PROJECTED";
const SCALE_8: i128 = 100_000_000;
const SCALE_8_SQUARED: i128 = 10_000_000_000_000_000;

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct PresenterRequest {
    pub(super) schema_version: u32,
    pub(super) expected_generation: Option<String>,
    pub(super) expected_sequence: u64,
    pub(super) account_id: Option<String>,
    pub(super) selected_instrument_id: Option<String>,
    pub(super) ticket_side: Option<String>,
    pub(super) ticket_mode: Option<String>,
    pub(super) ticket_financing: Option<String>,
    pub(super) ticket_margin_leverage_half_units: i64,
    pub(super) maximum_margin_leverage_half_units: i64,
    pub(super) has_ticket_quantity: bool,
    pub(super) ticket_quantity_units: i64,
    pub(super) has_conditional_price: bool,
    pub(super) conditional_price_raw: i64,
    pub(super) order_time_in_force: Option<String>,
    pub(super) position_close_percentage: i32,
    pub(super) exit_plan_mode: Option<String>,
    pub(super) exit_plan_trigger_basis: Option<String>,
    pub(super) exit_plan_percent_bps: i32,
    pub(super) exit_plan_trailing_distance_bps: i32,
    pub(super) exit_plan_distance_bps: i32,
    pub(super) exit_plan_quantity_percentage: i32,
    pub(super) stop_trigger_discount_bps: i64,
    pub(super) close_total_units: i64,
    pub(super) close_percentage: i32,
    pub(super) close_step: i64,
    pub(super) selected_order_id: Option<String>,
    pub(super) has_display_price_change: bool,
    pub(super) display_price_reference_raw: i64,
    pub(super) display_price_current_raw: i64,
    pub(super) has_display_return: bool,
    pub(super) display_return_pnl_minor_units: i64,
    pub(super) display_return_cost_minor_units: i64,
    pub(super) has_display_order_quantity: bool,
    pub(super) display_order_requested_units: i64,
    pub(super) display_order_remaining_units: i64,
    pub(super) has_display_company_supply: bool,
    pub(super) display_company_sector_id: String,
    pub(super) display_company_faction_id: String,
    pub(super) display_company_covered_market_ids: Vec<String>,
    pub(super) display_company_maximum_commodities: i32,
    pub(super) display_company_markets: Vec<SupplyMarket>,
    pub(super) display_company_classifications: Vec<SupplyClassification>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SupplyCommodity {
    pub(super) commodity_id: String,
    pub(super) display_name: String,
    pub(super) available_units: i64,
    pub(super) max_supply_units: i64,
    pub(super) illegal: bool,
    pub(super) supply_legal: bool,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SupplyIndustry {
    pub(super) industry_id: String,
    pub(super) supply_commodity_ids: Vec<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SupplyMarket {
    pub(super) market_id: String,
    pub(super) industries: Vec<SupplyIndustry>,
    pub(super) commodities: Vec<SupplyCommodity>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct SupplyClassification {
    pub(super) classified: bool,
    pub(super) sector_id: String,
    pub(super) market_id: String,
    pub(super) normalized_faction_id: String,
    pub(super) industry_id: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PositionAggregate {
    pub(super) instrument_id: String,
    pub(super) overflow: bool,
    pub(super) signed_units: i64,
    pub(super) signed_cost_minor: i64,
    pub(super) has_average_cost_raw: bool,
    pub(super) average_cost_raw: i64,
    pub(super) has_average_entry_raw: bool,
    pub(super) average_entry_raw: i64,
    pub(super) average_cost_text: String,
    pub(super) short_units: i64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct OrderFact {
    pub(super) order_id: String,
    pub(super) requested_units: i64,
    pub(super) remaining_units: i64,
    pub(super) has_filled_units: bool,
    pub(super) filled_units: i64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ProjectionResult {
    pub(super) position_aggregates: Vec<PositionAggregate>,
    pub(super) has_selected_clean_mark: bool,
    pub(super) selected_clean_mark_raw: i64,
    pub(super) selected_effective_leverage_scaled_8: i64,
    pub(super) has_exit_plan_price_from_percent: bool,
    pub(super) exit_plan_price_from_percent_raw: i64,
    pub(super) has_exit_plan_price_from_distance: bool,
    pub(super) exit_plan_price_from_distance_raw: i64,
    pub(super) has_exit_plan_default_price: bool,
    pub(super) exit_plan_default_price_raw: i64,
    pub(super) has_position_close_quantity: bool,
    pub(super) position_close_quantity_units: i64,
    pub(super) has_exit_plan_close_quantity: bool,
    pub(super) exit_plan_close_quantity_units: i64,
    pub(super) close_quantity_units: i64,
    pub(super) has_sellable_long_units: bool,
    pub(super) sellable_long_units: i64,
    pub(super) ticket_spendable_cash_minor_units: i64,
    pub(super) has_ticket_available_margin: bool,
    pub(super) ticket_available_margin_minor_units: i64,
    pub(super) has_ticket_estimated_value: bool,
    pub(super) ticket_estimated_value_minor_units: i64,
    pub(super) has_ticket_cash_reservation: bool,
    pub(super) ticket_cash_reservation_principal_minor_units: i64,
    pub(super) ticket_cash_reservation_fee_minor_units: i64,
    pub(super) ticket_cash_reservation_impact_minor_units: i64,
    pub(super) ticket_cash_reservation_total_minor_units: i64,
    pub(super) ticket_cash_reservation_shortfall_minor_units: i64,
    pub(super) has_ticket_maximum_affordable_cash_quantity: bool,
    pub(super) ticket_maximum_affordable_cash_quantity_units: i64,
    pub(super) ticket_maximum_margin_buy_quantity_units: i64,
    pub(super) ticket_effective_margin_leverage_half_units: i64,
    pub(super) has_ticket_margin_preview: bool,
    pub(super) ticket_margin_preview_initial_margin_minor_units: i64,
    pub(super) ticket_margin_preview_maintenance_margin_minor_units: i64,
    pub(super) ticket_margin_preview_max_buy_units: i64,
    pub(super) ticket_margin_preview_bounded_max_buy_units: i64,
    pub(super) has_ticket_margin_preview_liquidation_price: bool,
    pub(super) ticket_margin_preview_liquidation_price_raw: i64,
    pub(super) has_selected_previous_clean_mark: bool,
    pub(super) selected_previous_clean_mark_raw: i64,
    pub(super) has_selected_clean_mark_delta: bool,
    pub(super) selected_clean_mark_delta_raw: i64,
    pub(super) has_selected_clean_mark_change_ppm: bool,
    pub(super) selected_clean_mark_change_ppm: i64,
    pub(super) has_selected_spread_raw: bool,
    pub(super) selected_spread_raw: i64,
    pub(super) selected_active_order_count: u32,
    pub(super) selected_active_order_ids: Vec<String>,
    pub(super) has_selected_order_filled_units: bool,
    pub(super) selected_order_filled_units: i64,
    pub(super) active_auto_batch_count: u32,
    pub(super) active_auto_batch_requested_units: i64,
    pub(super) active_auto_batch_remaining_units: i64,
    pub(super) active_auto_batch_filled_units: i64,
    pub(super) active_auto_batch_order_ids: Vec<String>,
    pub(super) order_facts: Vec<OrderFact>,
    pub(super) selected_position_has_position: bool,
    pub(super) selected_position_is_long: bool,
    pub(super) selected_position_units: i64,
    pub(super) selected_position_cost_minor: i64,
    pub(super) has_selected_position_pnl: bool,
    pub(super) selected_position_pnl_minor_units: i64,
    pub(super) has_selected_position_roi: bool,
    pub(super) selected_position_roi_ppm: i64,
    pub(super) has_selected_position_margin: bool,
    pub(super) selected_position_margin_minor_units: i64,
    pub(super) has_selected_position_leverage: bool,
    pub(super) selected_position_leverage_hundredths: i64,
    pub(super) has_selected_position_liquidation_price: bool,
    pub(super) selected_position_liquidation_price_raw: i64,
    pub(super) selected_position_requires_liquidation: bool,
    pub(super) selected_position_average_cost_text: String,
    pub(super) has_selected_position_average_entry_raw: bool,
    pub(super) selected_position_average_entry_raw: i64,
    pub(super) selected_margin_ratio_present: bool,
    pub(super) selected_margin_ratio_ppm: i64,
    pub(super) has_selected_take_profit: bool,
    pub(super) selected_take_profit_raw: i64,
    pub(super) selected_take_profit_margin_return_percent_hundredths: i64,
    pub(super) has_selected_stop_loss: bool,
    pub(super) selected_stop_loss_raw: i64,
    pub(super) selected_stop_loss_margin_return_percent_hundredths: i64,
    pub(super) has_selected_trailing_stop: bool,
    pub(super) selected_trailing_stop_raw: i64,
    pub(super) selected_trailing_stop_margin_return_percent_hundredths: i64,
    pub(super) diagnostic_active_market_count: u32,
    pub(super) diagnostic_suspended_market_count: u32,
    pub(super) diagnostic_delisting_market_count: u32,
    pub(super) diagnostic_settled_market_count: u32,
    pub(super) diagnostic_other_market_count: u32,
    pub(super) has_display_price_change_percent: bool,
    pub(super) display_price_change_percent_hundredths: i64,
    pub(super) has_display_return_percent: bool,
    pub(super) display_return_percent_hundredths: i64,
    pub(super) has_display_order_filled_units: bool,
    pub(super) display_order_filled_units: i64,
    pub(super) has_display_company_supply: bool,
    pub(super) display_company_supply_labels: Vec<String>,
    pub(super) display_company_supply_omitted_count: u32,
}

impl ProjectionResult {
    fn empty() -> Self {
        Self {
            position_aggregates: Vec::new(),
            has_selected_clean_mark: false,
            selected_clean_mark_raw: 0,
            selected_effective_leverage_scaled_8: SCALE_8 as i64,
            has_exit_plan_price_from_percent: false,
            exit_plan_price_from_percent_raw: 0,
            has_exit_plan_price_from_distance: false,
            exit_plan_price_from_distance_raw: 0,
            has_exit_plan_default_price: false,
            exit_plan_default_price_raw: 0,
            has_position_close_quantity: false,
            position_close_quantity_units: 0,
            has_exit_plan_close_quantity: false,
            exit_plan_close_quantity_units: 0,
            close_quantity_units: 0,
            has_sellable_long_units: false,
            sellable_long_units: 0,
            ticket_spendable_cash_minor_units: 0,
            has_ticket_available_margin: false,
            ticket_available_margin_minor_units: 0,
            has_ticket_estimated_value: false,
            ticket_estimated_value_minor_units: 0,
            has_ticket_cash_reservation: false,
            ticket_cash_reservation_principal_minor_units: 0,
            ticket_cash_reservation_fee_minor_units: 0,
            ticket_cash_reservation_impact_minor_units: 0,
            ticket_cash_reservation_total_minor_units: 0,
            ticket_cash_reservation_shortfall_minor_units: 0,
            has_ticket_maximum_affordable_cash_quantity: false,
            ticket_maximum_affordable_cash_quantity_units: 0,
            ticket_maximum_margin_buy_quantity_units: 0,
            ticket_effective_margin_leverage_half_units: 0,
            has_ticket_margin_preview: false,
            ticket_margin_preview_initial_margin_minor_units: 0,
            ticket_margin_preview_maintenance_margin_minor_units: 0,
            ticket_margin_preview_max_buy_units: 0,
            ticket_margin_preview_bounded_max_buy_units: 0,
            has_ticket_margin_preview_liquidation_price: false,
            ticket_margin_preview_liquidation_price_raw: 0,
            has_selected_previous_clean_mark: false,
            selected_previous_clean_mark_raw: 0,
            has_selected_clean_mark_delta: false,
            selected_clean_mark_delta_raw: 0,
            has_selected_clean_mark_change_ppm: false,
            selected_clean_mark_change_ppm: 0,
            has_selected_spread_raw: false,
            selected_spread_raw: 0,
            selected_active_order_count: 0,
            selected_active_order_ids: Vec::new(),
            has_selected_order_filled_units: false,
            selected_order_filled_units: 0,
            active_auto_batch_count: 0,
            active_auto_batch_requested_units: 0,
            active_auto_batch_remaining_units: 0,
            active_auto_batch_filled_units: 0,
            active_auto_batch_order_ids: Vec::new(),
            order_facts: Vec::new(),
            selected_position_has_position: false,
            selected_position_is_long: false,
            selected_position_units: 0,
            selected_position_cost_minor: 0,
            has_selected_position_pnl: false,
            selected_position_pnl_minor_units: 0,
            has_selected_position_roi: false,
            selected_position_roi_ppm: 0,
            has_selected_position_margin: false,
            selected_position_margin_minor_units: 0,
            has_selected_position_leverage: false,
            selected_position_leverage_hundredths: 0,
            has_selected_position_liquidation_price: false,
            selected_position_liquidation_price_raw: 0,
            selected_position_requires_liquidation: false,
            selected_position_average_cost_text: String::new(),
            has_selected_position_average_entry_raw: false,
            selected_position_average_entry_raw: 0,
            selected_margin_ratio_present: false,
            selected_margin_ratio_ppm: 0,
            has_selected_take_profit: false,
            selected_take_profit_raw: 0,
            selected_take_profit_margin_return_percent_hundredths: 0,
            has_selected_stop_loss: false,
            selected_stop_loss_raw: 0,
            selected_stop_loss_margin_return_percent_hundredths: 0,
            has_selected_trailing_stop: false,
            selected_trailing_stop_raw: 0,
            selected_trailing_stop_margin_return_percent_hundredths: 0,
            diagnostic_active_market_count: 0,
            diagnostic_suspended_market_count: 0,
            diagnostic_delisting_market_count: 0,
            diagnostic_settled_market_count: 0,
            diagnostic_other_market_count: 0,
            has_display_price_change_percent: false,
            display_price_change_percent_hundredths: 0,
            has_display_return_percent: false,
            display_return_percent_hundredths: 0,
            has_display_order_filled_units: false,
            display_order_filled_units: 0,
            has_display_company_supply: false,
            display_company_supply_labels: Vec::new(),
            display_company_supply_omitted_count: 0,
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct MarginPreviewFacts {
    initial_margin: i64,
    maintenance_margin: i64,
    max_buy_units: i64,
    bounded_max_buy_units: i64,
    liquidation_price_raw: Option<i64>,
}

#[derive(Clone, Debug, Default)]
struct OrderFacts {
    active_order_count: u32,
    active_order_ids: Vec<String>,
    filled_units: Option<i64>,
    auto_batch_count: u32,
    auto_batch_requested_units: i64,
    auto_batch_remaining_units: i64,
    auto_batch_filled_units: i64,
    auto_batch_order_ids: Vec<String>,
    order_facts: Vec<OrderFact>,
    take_profit_raw: Option<i64>,
    stop_loss_raw: Option<i64>,
    trailing_stop_raw: Option<i64>,
}

#[derive(Clone, Debug, Default)]
struct PositionFacts {
    has_position: bool,
    is_long: bool,
    units: i64,
    cost_minor: i64,
    pnl_minor: Option<i64>,
    margin_minor: Option<i64>,
    roi_ppm: Option<i64>,
    leverage_hundredths: Option<i64>,
    liquidation_price_raw: Option<i64>,
    requires_liquidation: bool,
    average_cost_text: String,
    average_entry_raw: Option<i64>,
    margin_ratio_ppm: Option<i64>,
}

#[derive(Clone, Copy, Debug, Default)]
struct DiagnosticCounts {
    active: u32,
    suspended: u32,
    delisting: u32,
    settled: u32,
    other: u32,
}

pub(crate) fn op_150_project_session_presenter_live_typed(
    handle_id: u64,
    request: PresenterRequest,
) -> Result<(Observation, &'static str, ProjectionResult), LiveFailure> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-REQUEST",
            "schemaVersion must be 1",
        ));
    }
    if handle_id == 0 {
        let ticket_effective_margin_leverage_half_units = effective_margin_leverage_half_units(
            request.ticket_margin_leverage_half_units,
            request.maximum_margin_leverage_half_units,
        );
        let (has_display_price_change_percent, display_price_change_percent_hundredths) =
            if request.has_display_price_change {
                display_price_change_percent_hundredths(
                    request.display_price_reference_raw,
                    request.display_price_current_raw,
                )
            } else {
                (false, 0)
            };
        let (has_display_return_percent, display_return_percent_hundredths) =
            if request.has_display_return {
                display_return_percent_hundredths(
                    request.display_return_pnl_minor_units,
                    request.display_return_cost_minor_units,
                )
            } else {
                (false, 0)
            };
        let (has_display_order_filled_units, display_order_filled_units) =
            if request.has_display_order_quantity {
                display_order_filled_units(
                    request.display_order_requested_units,
                    request.display_order_remaining_units,
                )
            } else {
                (false, 0)
            };
        let (
            has_display_company_supply,
            display_company_supply_labels,
            display_company_supply_omitted_count,
        ) = company_supply_summary(&request);
        let result = ProjectionResult {
            close_quantity_units: close_quantity(
                request.close_total_units,
                request.close_percentage,
                request.close_step,
            ),
            ticket_effective_margin_leverage_half_units,
            has_display_price_change_percent,
            display_price_change_percent_hundredths,
            has_display_return_percent,
            display_return_percent_hundredths,
            has_display_order_filled_units,
            display_order_filled_units,
            has_display_company_supply,
            display_company_supply_labels,
            display_company_supply_omitted_count,
            ..ProjectionResult::empty()
        };
        return Ok((stateless_observation(), STATUS_PROJECTED, result));
    }

    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        let expected_generation = request
            .expected_generation
            .as_deref()
            .filter(|value| !value.trim().is_empty())
            .ok_or_else(|| request_failure(&observation, "expectedGeneration is required"))?;
        let account_id = request
            .account_id
            .as_deref()
            .filter(|value| !value.trim().is_empty())
            .ok_or_else(|| request_failure(&observation, "accountId is required"))?;
        fence(
            entry,
            expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        if !entry.committed.runtime.account_ids().contains(account_id) {
            return Err(request_failure(
                &observation,
                "accountId is absent from the committed runtime",
            ));
        }
        let result = project(entry, account_id, &request, &observation)?;
        Ok((observation, STATUS_PROJECTED, result))
    })
}

fn project(
    entry: &super::HandleEntry,
    account_id: &str,
    request: &PresenterRequest,
    observation: &Observation,
) -> Result<ProjectionResult, LiveFailure> {
    let ticket_side = request
        .ticket_side
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "ticketSide is required"))?;
    let ticket_mode = request
        .ticket_mode
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "ticketMode is required"))?;
    let ticket_financing = request
        .ticket_financing
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "ticketFinancing is required"))?;
    let time_in_force = request
        .order_time_in_force
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "orderTimeInForce is required"))?;
    let exit_plan_mode = request
        .exit_plan_mode
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "exitPlanMode is required"))?;
    let exit_plan_basis = request
        .exit_plan_trigger_basis
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| request_failure(observation, "exitPlanTriggerBasis is required"))?;
    if !matches!(ticket_side, "BUY" | "SELL")
        || !matches!(ticket_mode, "MARKET" | "LIMIT" | "STOP")
        || !matches!(
            ticket_financing,
            "CASH" | "MARGIN_LONG" | "SHORT_OPEN" | "SHORT_CLOSE"
        )
        || !matches!(time_in_force, "DAY" | "GTC")
        || !matches!(
            exit_plan_mode,
            "TAKE_PROFIT" | "STOP_LOSS" | "TRAILING_STOP"
        )
        || !matches!(exit_plan_basis, "RETURN_PERCENT" | "ABSOLUTE_PRICE")
    {
        return Err(request_failure(
            observation,
            "ticket or exit plan enum value is unknown",
        ));
    }

    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    let risk_result = runtime
        .stock_risk_result(account_id, market)
        .map_err(|error| failure("SXB-LIVE-RISK", observation, error.to_string()))?;
    let risk_snapshot = risk_result.snapshot();
    let selected_instrument_id = request
        .selected_instrument_id
        .as_deref()
        .filter(|value| !value.trim().is_empty());
    let selected_quote =
        selected_instrument_id.and_then(|instrument_id| market.quote(instrument_id));

    let aggregates = build_position_aggregates(runtime, account_id, risk_snapshot);
    let position_aggregates = aggregates
        .iter()
        .map(|(instrument_id, aggregate)| aggregate.to_result(instrument_id))
        .collect::<Vec<_>>();
    let selected_aggregate = selected_instrument_id
        .and_then(|instrument_id| aggregates.get(instrument_id))
        .cloned();
    let selected_short_units = selected_aggregate
        .as_ref()
        .map(|aggregate| aggregate.short_units)
        .unwrap_or(0);
    let sellable_long_units = selected_instrument_id.and_then(|instrument_id| {
        cash_sellable_long_units(
            instrument_id,
            runtime
                .positions()
                .lots(account_id)
                .iter()
                .filter_map(|lot| {
                    i64::try_from(lot.signed_quantity())
                        .ok()
                        .map(|quantity| (lot.instrument_id(), quantity))
                }),
        )
        .ok()
        .flatten()
    });
    let selected_effective_leverage_scaled_8 =
        selected_effective_leverage_scaled_8(risk_snapshot, selected_instrument_id);

    let selected_clean_mark_raw = selected_quote.map(|quote| quote.clean_mark().raw());
    let selected_average_entry_raw = selected_aggregate
        .as_ref()
        .and_then(|aggregate| aggregate.average_entry_raw());
    let (previous_clean_mark_raw, clean_mark_delta_raw, clean_mark_change_ppm) =
        selected_previous_clean_mark_and_change(
            entry.committed.market.price_history(),
            selected_instrument_id,
            selected_clean_mark_raw,
        );
    let selected_spread_raw = selected_quote
        .and_then(|quote| quote.ask().raw().checked_sub(quote.bid().raw()))
        .map(|value| value.max(0));
    let order_facts = collect_order_facts(
        runtime,
        account_id,
        selected_instrument_id,
        request.selected_order_id.as_deref(),
    );
    let position_facts = collect_position_facts(
        selected_aggregate.as_ref(),
        selected_clean_mark_raw,
        risk_snapshot,
        selected_instrument_id,
    );
    let diagnostic_counts = diagnostic_counts(market);
    let (take_profit_margin_return, stop_loss_margin_return, trailing_margin_return) =
        exit_price_margin_returns(
            order_facts.take_profit_raw,
            order_facts.stop_loss_raw,
            order_facts.trailing_stop_raw,
            selected_average_entry_raw,
            selected_effective_leverage_scaled_8,
        );

    let (has_exit_plan_price_from_percent, exit_plan_price_from_percent_raw) =
        exit_plan_price_from_percent(
            selected_average_entry_raw,
            selected_effective_leverage_scaled_8,
            exit_plan_mode,
            request.exit_plan_percent_bps,
        );
    let distance_bps = if request.exit_plan_distance_bps > 0 {
        i64::from(request.exit_plan_distance_bps)
    } else {
        default_exit_plan_distance(
            exit_plan_mode,
            request.exit_plan_trailing_distance_bps,
            request.stop_trigger_discount_bps,
        )
    };
    let (has_exit_plan_price_from_distance, exit_plan_price_from_distance_raw) =
        exit_plan_price_from_distance(selected_clean_mark_raw, exit_plan_mode, distance_bps);
    let (has_exit_plan_default_price, exit_plan_default_price_raw) =
        if exit_plan_basis == "RETURN_PERCENT" {
            (
                has_exit_plan_price_from_percent,
                exit_plan_price_from_percent_raw,
            )
        } else {
            (
                has_exit_plan_price_from_distance,
                exit_plan_price_from_distance_raw,
            )
        };

    let lot_size = selected_quote
        .map(|quote| quote.lot_size_units().units().max(1))
        .unwrap_or(1);
    let (has_position_close_quantity, position_close_quantity_units) =
        if let Some(sellable) = sellable_long_units {
            (
                true,
                close_quantity(sellable, request.position_close_percentage, 1),
            )
        } else if selected_short_units > 0 {
            (
                true,
                close_quantity(
                    selected_short_units,
                    request.position_close_percentage,
                    lot_size,
                ),
            )
        } else {
            (false, 0)
        };
    let exit_plan_close_quantity_units = close_quantity(
        sellable_long_units.unwrap_or(0),
        request.exit_plan_quantity_percentage,
        1,
    );

    let cash_free = runtime
        .cash_buckets(account_id)
        .map_err(|error| failure("SXB-LIVE-ACCOUNT-LEDGER", observation, error.to_string()))?
        .first()
        .map(|bucket| bucket.minor_units())
        .unwrap_or(0);
    let available_margin = risk_snapshot.map(|snapshot| snapshot.available_margin().minor_units());
    // 票据里的可动用现金不是纯 CashFree：现金买单不能动用已质押给保证金仓位的资金，
    // 因此取“自由现金”和“可用保证金”的较小值；未实现盈亏可能通过后者影响该购买力。
    let ticket_spendable_cash_minor_units = match available_margin {
        Some(available) if available > 0 => cash_free.max(0).min(available),
        _ => 0,
    };
    let ticket_effective_margin_leverage_half_units = effective_margin_leverage_half_units(
        request.ticket_margin_leverage_half_units,
        request.maximum_margin_leverage_half_units,
    );

    let (has_ticket_estimated_value, ticket_estimated_value_minor_units) =
        estimated_ticket_value(request, market, selected_quote, ticket_side, ticket_mode);
    let (_, cash_reservation) = cash_reservation(
        runtime,
        market,
        selected_quote,
        ticket_side,
        ticket_mode,
        ticket_financing,
        request,
    );
    let has_ticket_maximum_affordable_cash_quantity =
        ticket_side == "BUY" && ticket_financing == "CASH";
    let ticket_maximum_affordable_cash_quantity_units =
        if has_ticket_maximum_affordable_cash_quantity {
            maximum_affordable_cash_buy_quantity(
                runtime,
                selected_quote,
                ticket_mode,
                request,
                ticket_spendable_cash_minor_units,
            )
        } else {
            0
        };

    let margin_preview = margin_preview(
        runtime,
        market,
        account_id,
        request,
        selected_quote,
        ticket_side,
        ticket_mode,
        ticket_financing,
        time_in_force,
        ticket_effective_margin_leverage_half_units,
    );
    let ticket_maximum_margin_buy_quantity_units = if margin_preview.is_some() {
        margin_preview
            .map(|preview| preview.bounded_max_buy_units)
            .unwrap_or(0)
    } else {
        margin_maximum_buy_quantity(
            runtime,
            market,
            account_id,
            request,
            selected_quote,
            ticket_side,
            ticket_mode,
            ticket_financing,
            time_in_force,
            ticket_effective_margin_leverage_half_units,
            lot_size,
        )
    };

    let (has_ticket_margin_preview, margin_preview_fields) = match margin_preview {
        Some(preview) => (
            true,
            (
                preview.initial_margin,
                preview.maintenance_margin,
                preview.max_buy_units,
                preview.bounded_max_buy_units,
                preview.liquidation_price_raw,
            ),
        ),
        None => (false, (0, 0, 0, 0, None)),
    };
    let (has_ticket_margin_preview_liquidation_price, ticket_margin_preview_liquidation_price_raw) =
        match margin_preview_fields.4 {
            Some(raw) => (true, raw),
            None => (false, 0),
        };

    let (has_cash_reservation, principal, fee, impact, total) = match cash_reservation {
        Some(value) => (true, value.0, value.1, value.2, value.3),
        None => (false, 0, 0, 0, 0),
    };
    let ticket_cash_reservation_shortfall_minor_units = cash_reservation
        .and_then(|value| {
            i128::from(value.3).checked_sub(i128::from(ticket_spendable_cash_minor_units))
        })
        .filter(|value| *value > 0)
        .map_or(0, |value| i64::try_from(value).unwrap_or(i64::MAX));
    let (has_display_price_change_percent, display_price_change_percent_hundredths) =
        if request.has_display_price_change {
            display_price_change_percent_hundredths(
                request.display_price_reference_raw,
                request.display_price_current_raw,
            )
        } else {
            (false, 0)
        };
    let (has_display_return_percent, display_return_percent_hundredths) =
        if request.has_display_return {
            display_return_percent_hundredths(
                request.display_return_pnl_minor_units,
                request.display_return_cost_minor_units,
            )
        } else {
            (false, 0)
        };
    let (has_display_order_filled_units, display_order_filled_units) =
        if request.has_display_order_quantity {
            display_order_filled_units(
                request.display_order_requested_units,
                request.display_order_remaining_units,
            )
        } else {
            (false, 0)
        };
    let (
        has_display_company_supply,
        display_company_supply_labels,
        display_company_supply_omitted_count,
    ) = company_supply_summary(request);

    Ok(ProjectionResult {
        position_aggregates,
        has_selected_clean_mark: selected_clean_mark_raw.is_some(),
        selected_clean_mark_raw: selected_clean_mark_raw.unwrap_or(0),
        selected_effective_leverage_scaled_8,
        has_exit_plan_price_from_percent,
        exit_plan_price_from_percent_raw,
        has_exit_plan_price_from_distance,
        exit_plan_price_from_distance_raw,
        has_exit_plan_default_price,
        exit_plan_default_price_raw,
        has_position_close_quantity,
        position_close_quantity_units,
        has_exit_plan_close_quantity: sellable_long_units.is_some(),
        exit_plan_close_quantity_units,
        close_quantity_units: position_close_quantity_units,
        has_sellable_long_units: sellable_long_units.is_some(),
        sellable_long_units: sellable_long_units.unwrap_or(0),
        ticket_spendable_cash_minor_units,
        has_ticket_available_margin: available_margin.is_some(),
        ticket_available_margin_minor_units: available_margin.unwrap_or(0),
        has_ticket_estimated_value,
        ticket_estimated_value_minor_units,
        has_ticket_cash_reservation: has_cash_reservation,
        ticket_cash_reservation_principal_minor_units: principal,
        ticket_cash_reservation_fee_minor_units: fee,
        ticket_cash_reservation_impact_minor_units: impact,
        ticket_cash_reservation_total_minor_units: total,
        ticket_cash_reservation_shortfall_minor_units,
        has_ticket_maximum_affordable_cash_quantity,
        ticket_maximum_affordable_cash_quantity_units,
        ticket_maximum_margin_buy_quantity_units,
        ticket_effective_margin_leverage_half_units,
        has_ticket_margin_preview,
        ticket_margin_preview_initial_margin_minor_units: margin_preview_fields.0,
        ticket_margin_preview_maintenance_margin_minor_units: margin_preview_fields.1,
        ticket_margin_preview_max_buy_units: margin_preview_fields.2,
        ticket_margin_preview_bounded_max_buy_units: margin_preview_fields.3,
        has_ticket_margin_preview_liquidation_price,
        ticket_margin_preview_liquidation_price_raw,
        has_selected_previous_clean_mark: previous_clean_mark_raw.is_some(),
        selected_previous_clean_mark_raw: previous_clean_mark_raw.unwrap_or(0),
        has_selected_clean_mark_delta: clean_mark_delta_raw.is_some(),
        selected_clean_mark_delta_raw: clean_mark_delta_raw.unwrap_or(0),
        has_selected_clean_mark_change_ppm: clean_mark_change_ppm.is_some(),
        selected_clean_mark_change_ppm: clean_mark_change_ppm.unwrap_or(0),
        has_selected_spread_raw: selected_spread_raw.is_some(),
        selected_spread_raw: selected_spread_raw.unwrap_or(0),
        selected_active_order_count: order_facts.active_order_count,
        selected_active_order_ids: order_facts.active_order_ids,
        has_selected_order_filled_units: order_facts.filled_units.is_some(),
        selected_order_filled_units: order_facts.filled_units.unwrap_or(0),
        active_auto_batch_count: order_facts.auto_batch_count,
        active_auto_batch_requested_units: order_facts.auto_batch_requested_units,
        active_auto_batch_remaining_units: order_facts.auto_batch_remaining_units,
        active_auto_batch_filled_units: order_facts.auto_batch_filled_units,
        active_auto_batch_order_ids: order_facts.auto_batch_order_ids,
        order_facts: order_facts.order_facts,
        selected_position_has_position: position_facts.has_position,
        selected_position_is_long: position_facts.is_long,
        selected_position_units: position_facts.units,
        selected_position_cost_minor: position_facts.cost_minor,
        has_selected_position_pnl: position_facts.pnl_minor.is_some(),
        selected_position_pnl_minor_units: position_facts.pnl_minor.unwrap_or(0),
        has_selected_position_roi: position_facts.roi_ppm.is_some(),
        selected_position_roi_ppm: position_facts.roi_ppm.unwrap_or(0),
        has_selected_position_margin: position_facts.margin_minor.is_some(),
        selected_position_margin_minor_units: position_facts.margin_minor.unwrap_or(0),
        has_selected_position_leverage: position_facts.leverage_hundredths.is_some(),
        selected_position_leverage_hundredths: position_facts.leverage_hundredths.unwrap_or(0),
        has_selected_position_liquidation_price: position_facts.liquidation_price_raw.is_some(),
        selected_position_liquidation_price_raw: position_facts.liquidation_price_raw.unwrap_or(0),
        selected_position_requires_liquidation: position_facts.requires_liquidation,
        selected_position_average_cost_text: position_facts.average_cost_text,
        has_selected_position_average_entry_raw: position_facts.average_entry_raw.is_some(),
        selected_position_average_entry_raw: position_facts.average_entry_raw.unwrap_or(0),
        selected_margin_ratio_present: position_facts.margin_ratio_ppm.is_some(),
        selected_margin_ratio_ppm: position_facts.margin_ratio_ppm.unwrap_or(0),
        has_selected_take_profit: order_facts.take_profit_raw.is_some(),
        selected_take_profit_raw: order_facts.take_profit_raw.unwrap_or(0),
        selected_take_profit_margin_return_percent_hundredths: take_profit_margin_return,
        has_selected_stop_loss: order_facts.stop_loss_raw.is_some(),
        selected_stop_loss_raw: order_facts.stop_loss_raw.unwrap_or(0),
        selected_stop_loss_margin_return_percent_hundredths: stop_loss_margin_return,
        has_selected_trailing_stop: order_facts.trailing_stop_raw.is_some(),
        selected_trailing_stop_raw: order_facts.trailing_stop_raw.unwrap_or(0),
        selected_trailing_stop_margin_return_percent_hundredths: trailing_margin_return,
        diagnostic_active_market_count: diagnostic_counts.active,
        diagnostic_suspended_market_count: diagnostic_counts.suspended,
        diagnostic_delisting_market_count: diagnostic_counts.delisting,
        diagnostic_settled_market_count: diagnostic_counts.settled,
        diagnostic_other_market_count: diagnostic_counts.other,
        has_display_price_change_percent,
        display_price_change_percent_hundredths,
        has_display_return_percent,
        display_return_percent_hundredths,
        has_display_order_filled_units,
        display_order_filled_units,
        has_display_company_supply,
        display_company_supply_labels,
        display_company_supply_omitted_count,
    })
}

fn selected_previous_clean_mark_and_change(
    history: &sxb_application::LiveMarketPriceHistoryV1,
    instrument_id: Option<&str>,
    clean_mark_raw: Option<i64>,
) -> (Option<i64>, Option<i64>, Option<i64>) {
    let Some(instrument_id) = instrument_id else {
        return (None, None, None);
    };
    let Ok(samples) = history.read_samples_before(instrument_id, None, 2) else {
        return (None, None, None);
    };
    let Some(index) = samples.len().checked_sub(2) else {
        return (None, None, None);
    };
    let previous = samples[index].price_raw();
    let Some(clean) = clean_mark_raw else {
        return (Some(previous), None, None);
    };
    let delta = clean.checked_sub(previous);
    let change_ppm = project_market_return_presentation(clean, Some(previous), "AVAILABLE")
        .ok()
        .and_then(|value| value.change_ppm());
    (Some(previous), delta, change_ppm)
}

fn collect_order_facts(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    selected_instrument_id: Option<&str>,
    selected_order_id: Option<&str>,
) -> OrderFacts {
    let mut facts = OrderFacts::default();
    for order in runtime.orders().snapshot().orders() {
        if order.account_id() != account_id {
            continue;
        }
        let filled_units = order
            .requested_quantity()
            .units()
            .checked_sub(order.remaining_quantity().units());
        facts.order_facts.push(OrderFact {
            order_id: order.order_id().to_owned(),
            requested_units: order.requested_quantity().units(),
            remaining_units: order.remaining_quantity().units(),
            has_filled_units: filled_units.is_some(),
            filled_units: filled_units.unwrap_or(0),
        });
        if selected_order_id.is_some_and(|order_id| order.order_id() == order_id) {
            facts.filled_units = filled_units;
        }
        let Some(instrument_id) = selected_instrument_id else {
            continue;
        };
        if order.instrument_id() != instrument_id || order.status().is_terminal() {
            continue;
        }
        facts.active_order_count = facts.active_order_count.saturating_add(1);
        facts.active_order_ids.push(order.order_id().to_owned());
        if order.fill_policy() == OrderFillPolicy::RemainingActive {
            facts.auto_batch_count = facts.auto_batch_count.saturating_add(1);
            facts.auto_batch_order_ids.push(order.order_id().to_owned());
            facts.auto_batch_requested_units = facts
                .auto_batch_requested_units
                .saturating_add(order.requested_quantity().units());
            facts.auto_batch_remaining_units = facts
                .auto_batch_remaining_units
                .saturating_add(order.remaining_quantity().units());
        }
        if order.order_type() != OrderType::BasicStop {
            continue;
        }
        let Some(trigger) = order.trigger_price() else {
            continue;
        };
        let key = order.idempotency_key().to_ascii_lowercase();
        if key.contains("take_profit") {
            facts.take_profit_raw = Some(trigger.raw());
        } else if key.contains("trailing_stop") {
            facts.trailing_stop_raw = Some(trigger.raw());
        } else if key.contains("stop_loss") || facts.stop_loss_raw.is_none() {
            facts.stop_loss_raw = Some(trigger.raw());
        }
    }
    facts.auto_batch_filled_units = facts
        .auto_batch_requested_units
        .saturating_sub(facts.auto_batch_remaining_units);
    facts
}

fn collect_position_facts(
    aggregate: Option<&Aggregate>,
    clean_mark_raw: Option<i64>,
    risk_snapshot: Option<&StockRiskSnapshotV1>,
    instrument_id: Option<&str>,
) -> PositionFacts {
    let mut facts = PositionFacts::default();
    let risk_position = instrument_id.and_then(|instrument_id| {
        risk_snapshot.and_then(|snapshot| {
            snapshot
                .positions()
                .iter()
                .find(|position| position.instrument_id() == instrument_id)
        })
    });
    facts.margin_ratio_ppm = risk_snapshot.and_then(StockRiskSnapshotV1::margin_ratio_ppm);
    facts.requires_liquidation =
        risk_snapshot.is_some_and(StockRiskSnapshotV1::requires_liquidation);
    if let Some(position) = risk_position {
        facts.margin_minor = Some(position.initial_margin().minor_units());
        if position.initial_margin().minor_units() > 0 {
            facts.leverage_hundredths = i128::from(position.risk_notional().minor_units())
                .checked_mul(100)
                .and_then(|numerator| {
                    round_half_up_div(
                        numerator,
                        i128::from(position.initial_margin().minor_units()),
                    )
                })
                .and_then(|value| i64::try_from(value).ok());
        }
    }
    facts.liquidation_price_raw = instrument_id.and_then(|instrument_id| {
        let snapshot = liquidation_snapshot(risk_snapshot)?;
        estimate_stock_liquidation_price(&snapshot, instrument_id)
            .ok()
            .flatten()
            .map(Price::raw)
    });
    let Some(aggregate) = aggregate else {
        facts.average_cost_text = "-".to_owned();
        return facts;
    };
    facts.average_cost_text = aggregate.average_cost_text();
    facts.average_entry_raw = aggregate.average_entry_raw();
    let signed_units = aggregate.signed_units();
    let cost_minor = aggregate.signed_cost_minor();
    facts.has_position = !aggregate.overflow
        && signed_units != 0
        && signed_units != i64::MIN
        && cost_minor != i64::MIN;
    if !facts.has_position {
        return facts;
    }
    facts.is_long = signed_units > 0;
    facts.units = signed_units.unsigned_abs().try_into().unwrap_or(0);
    facts.cost_minor = cost_minor;
    if let Some(mark) = clean_mark_raw {
        let value = i128::from(mark).checked_mul(i128::from(facts.units));
        let pnl = value.and_then(|value| {
            if facts.is_long {
                value.checked_sub(i128::from(cost_minor))
            } else {
                i128::from(cost_minor)
                    .checked_neg()
                    .and_then(|cost| cost.checked_sub(value))
            }
        });
        facts.pnl_minor = pnl.and_then(|value| i64::try_from(value).ok());
        if let (Some(pnl), Some(margin)) = (facts.pnl_minor, facts.margin_minor) {
            if margin > 0 {
                facts.roi_ppm = i128::from(pnl)
                    .checked_mul(1_000_000)
                    .and_then(|value| value.checked_div(i128::from(margin)))
                    .and_then(|value| i64::try_from(value).ok());
            }
        }
    }
    facts
}

fn liquidation_snapshot(
    risk_snapshot: Option<&StockRiskSnapshotV1>,
) -> Option<StockRiskLiquidationSnapshotInputV1> {
    let risk_snapshot = risk_snapshot?;
    let positions = risk_snapshot
        .positions()
        .iter()
        .map(|position| {
            let mark = position.mark().risk_exit_price()?;
            StockRiskLiquidationPositionInputV1::new(
                position.instrument_id().to_owned(),
                position.signed_units() > 0,
                mark.raw(),
                position.risk_notional().minor_units(),
                position.liquidation_margin().minor_units(),
            )
            .ok()
        })
        .collect::<Option<Vec<_>>>()?;
    StockRiskLiquidationSnapshotInputV1::new(
        risk_snapshot.margin_equity().minor_units(),
        risk_snapshot.liquidation_margin().minor_units(),
        risk_snapshot.requires_liquidation(),
        positions,
    )
    .ok()
}

fn exit_price_margin_returns(
    take_profit_raw: Option<i64>,
    stop_loss_raw: Option<i64>,
    trailing_stop_raw: Option<i64>,
    entry_raw: Option<i64>,
    leverage_scaled_8: i64,
) -> (i64, i64, i64) {
    let Some(entry_raw) = entry_raw else {
        return (0, 0, 0);
    };
    let value = |trigger: Option<i64>| {
        trigger
            .and_then(|trigger| {
                margin_return_percent_hundredths(trigger, entry_raw, leverage_scaled_8)
            })
            .unwrap_or(0)
    };
    (
        value(take_profit_raw),
        value(stop_loss_raw),
        value(trailing_stop_raw),
    )
}

fn margin_return_percent_hundredths(
    trigger_raw: i64,
    entry_raw: i64,
    leverage_scaled_8: i64,
) -> Option<i64> {
    if leverage_scaled_8 <= 0 {
        return None;
    }
    let ratio_scaled_8 = i128::from(trigger_raw)
        .checked_sub(i128::from(entry_raw))?
        .checked_mul(SCALE_8)
        .and_then(|value| round_half_up_div(value, i128::from(entry_raw.max(1))))?;
    let hundredths = ratio_scaled_8
        .checked_mul(i128::from(leverage_scaled_8))
        .and_then(|value| round_half_up_div(value, 1_000_000_000_000))?;
    i64::try_from(hundredths).ok()
}

fn diagnostic_counts(market: LiveMarketViewV1<'_>) -> DiagnosticCounts {
    let mut counts = DiagnosticCounts::default();
    for state in market.clock().lanes().markets().values() {
        match state.instrument_status() {
            InstrumentStatus::Active => counts.active = counts.active.saturating_add(1),
            InstrumentStatus::Suspended => counts.suspended = counts.suspended.saturating_add(1),
            InstrumentStatus::DelistPending | InstrumentStatus::TerminationPending => {
                counts.delisting = counts.delisting.saturating_add(1);
            }
            InstrumentStatus::Settled => counts.settled = counts.settled.saturating_add(1),
            InstrumentStatus::LegacyPriceContract => counts.other = counts.other.saturating_add(1),
        }
    }
    counts
}

#[derive(Clone, Debug, Default)]
struct Aggregate {
    units: Option<i64>,
    cost: Option<i64>,
    overflow: bool,
    short_units: i64,
}

impl Aggregate {
    fn add_lot(&mut self, lot: &sxb_orders::PositionLotV1) {
        if self.overflow {
            return;
        }
        let Some(units) = i64::try_from(lot.signed_quantity()).ok() else {
            self.mark_overflow();
            return;
        };
        let Some(cost) = lot.cost_per_unit().minor_units().checked_mul(units) else {
            self.mark_overflow();
            return;
        };
        self.units = match self.units {
            Some(total) => total.checked_add(units),
            None => Some(units),
        };
        self.cost = match self.cost {
            Some(total) => total.checked_add(cost),
            None => Some(cost),
        };
        if self.units.is_none() || self.cost.is_none() {
            self.mark_overflow();
        }
    }

    fn mark_overflow(&mut self) {
        self.overflow = true;
        self.units = None;
        self.cost = None;
        self.short_units = 0;
    }

    fn add_short_units(&mut self, value: i64) {
        if self.overflow || value <= 0 {
            return;
        }
        match self.short_units.checked_add(value) {
            Some(total) => self.short_units = total,
            None => {
                self.overflow = true;
                self.short_units = 0;
            }
        }
    }

    fn signed_units(&self) -> i64 {
        if self.overflow {
            i64::MIN
        } else {
            self.units.unwrap_or(0)
        }
    }

    fn signed_cost_minor(&self) -> i64 {
        if self.overflow {
            i64::MIN
        } else {
            self.cost.unwrap_or(0)
        }
    }

    fn average_cost_raw(&self) -> Option<i64> {
        if self.overflow {
            return None;
        }
        let units = self.units.filter(|value| *value > 0)?;
        let cost = self.cost?;
        let raw = round_half_up_div(i128::from(cost), i128::from(units))?;
        let raw = i64::try_from(raw).ok()?;
        (raw > 0 && raw <= MAX_PRICE_RAW).then_some(raw)
    }

    fn average_entry_raw(&self) -> Option<i64> {
        if self.overflow {
            return None;
        }
        let units = self
            .units
            .filter(|value| *value != 0 && *value != i64::MIN)?;
        let cost = self.cost?;
        let raw = i128::from(cost)
            .checked_abs()?
            .checked_div(i128::from(units).checked_abs()?)?;
        let raw = i64::try_from(raw).ok()?;
        (raw > 0).then_some(raw)
    }

    fn average_cost_text(&self) -> String {
        if self.overflow {
            return "-".to_owned();
        }
        let Some(units) = self.units else {
            return "-".to_owned();
        };
        let Some(cost) = self.cost else {
            return "-".to_owned();
        };
        holding_average_cost_price_text(cost, units)
    }

    fn to_result(&self, instrument_id: &str) -> PositionAggregate {
        let average_cost_raw = self.average_cost_raw();
        let average_entry_raw = self.average_entry_raw();
        PositionAggregate {
            instrument_id: instrument_id.to_owned(),
            overflow: self.overflow,
            signed_units: self.signed_units(),
            signed_cost_minor: self.signed_cost_minor(),
            has_average_cost_raw: average_cost_raw.is_some(),
            average_cost_raw: average_cost_raw.unwrap_or(0),
            has_average_entry_raw: average_entry_raw.is_some(),
            average_entry_raw: average_entry_raw.unwrap_or(0),
            average_cost_text: self.average_cost_text(),
            short_units: self.short_units,
        }
    }
}

fn build_position_aggregates(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    risk_snapshot: Option<&StockRiskSnapshotV1>,
) -> BTreeMap<String, Aggregate> {
    let mut aggregates = BTreeMap::<String, Aggregate>::new();
    for lot in runtime.positions().lots(account_id) {
        aggregates
            .entry(lot.instrument_id().to_owned())
            .or_default()
            .add_lot(lot);
    }
    if let Some(snapshot) = risk_snapshot {
        for position in snapshot.positions() {
            let aggregate = aggregates
                .entry(position.instrument_id().to_owned())
                .or_default();
            if position.signed_units() < 0 {
                let magnitude = position.signed_units().unsigned_abs();
                if let Ok(value) = i64::try_from(magnitude) {
                    aggregate.add_short_units(value);
                } else {
                    aggregate.overflow = true;
                    aggregate.short_units = 0;
                }
            }
        }
    }
    aggregates
}

fn selected_effective_leverage_scaled_8(
    risk_snapshot: Option<&StockRiskSnapshotV1>,
    instrument_id: Option<&str>,
) -> i64 {
    let Some(instrument_id) = instrument_id else {
        return SCALE_8 as i64;
    };
    let Some(snapshot) = risk_snapshot else {
        return SCALE_8 as i64;
    };
    for position in snapshot.positions() {
        if position.instrument_id() != instrument_id || position.initial_margin().minor_units() <= 0
        {
            continue;
        }
        let Some(value) = i128::from(position.risk_notional().minor_units())
            .checked_mul(SCALE_8)
            .and_then(|numerator| {
                round_half_up_div(
                    numerator,
                    i128::from(position.initial_margin().minor_units()),
                )
            })
            .and_then(|value| i64::try_from(value).ok())
        else {
            return SCALE_8 as i64;
        };
        return value.max(SCALE_8 as i64);
    }
    SCALE_8 as i64
}

fn effective_margin_leverage_half_units(selected: i64, configured_maximum: i64) -> i64 {
    let maximum = configured_maximum.clamp(2, 10);
    selected.clamp(2, maximum)
}

fn default_exit_plan_distance(mode: &str, trailing_bps: i32, stop_discount_bps: i64) -> i64 {
    match mode {
        "STOP_LOSS" => stop_discount_bps.clamp(1, 9_999),
        "TRAILING_STOP" => i64::from(trailing_bps.max(1)),
        _ => 500,
    }
}

fn exit_plan_price_from_percent(
    entry_raw: Option<i64>,
    leverage_scaled_8: i64,
    mode: &str,
    bps: i32,
) -> (bool, i64) {
    let Some(entry_raw) = entry_raw else {
        return (false, 0);
    };
    if bps <= 0 || leverage_scaled_8 <= 0 {
        return (false, 0);
    }
    let Some(price_move_scaled_8) = i128::from(bps)
        .checked_mul(SCALE_8_SQUARED)
        .and_then(|numerator| round_half_up_div(numerator, i128::from(leverage_scaled_8)))
    else {
        return (false, 0);
    };
    let basis_scaled_8 = 10_000_i128 * SCALE_8;
    let factor_scaled_8 = if mode == "STOP_LOSS" {
        if price_move_scaled_8 >= basis_scaled_8 {
            return (false, 0);
        }
        let Some(value) = basis_scaled_8.checked_sub(price_move_scaled_8) else {
            return (false, 0);
        };
        value
    } else {
        let Some(value) = basis_scaled_8.checked_add(price_move_scaled_8) else {
            return (false, 0);
        };
        value
    };
    let Some(raw) = i128::from(entry_raw)
        .checked_mul(factor_scaled_8)
        .and_then(|numerator| round_half_up_div(numerator, basis_scaled_8))
        .and_then(|value| i64::try_from(value).ok())
    else {
        return (false, 0);
    };
    (true, raw.clamp(1, MAX_PRICE_RAW))
}

fn exit_plan_price_from_distance(
    mark_raw: Option<i64>,
    mode: &str,
    distance_bps: i64,
) -> (bool, i64) {
    let Some(mark_raw) = mark_raw else {
        return (false, 0);
    };
    let factor = if mode == "STOP_LOSS" {
        let Some(value) = 10_000_i64.checked_sub(distance_bps.min(9_999)) else {
            return (false, 0);
        };
        value.max(1)
    } else {
        let Some(value) = 10_000_i64.checked_add(distance_bps.max(1)) else {
            return (false, 0);
        };
        value
    };
    let Some(raw) = i128::from(mark_raw)
        .checked_mul(i128::from(factor))
        .and_then(|numerator| round_half_up_div(numerator, 10_000))
        .and_then(|value| i64::try_from(value).ok())
    else {
        return (false, 0);
    };
    (true, raw.clamp(1, MAX_PRICE_RAW))
}

fn close_quantity(total_units: i64, percentage: i32, step: i64) -> i64 {
    if total_units <= 0 || percentage <= 0 || percentage > 100 || step <= 0 {
        return 0;
    }
    let requested = if percentage == 100 {
        total_units
    } else {
        i128::from(total_units)
            .checked_mul(i128::from(percentage))
            .and_then(|value| value.checked_div(100))
            .and_then(|value| i64::try_from(value).ok())
            .unwrap_or(0)
    };
    requested
        .checked_div(step)
        .and_then(|value| value.checked_mul(step))
        .unwrap_or(0)
}

fn display_price_change_percent_hundredths(reference_raw: i64, current_raw: i64) -> (bool, i64) {
    if reference_raw <= 0 {
        return (false, 0);
    }
    let Some(delta) = current_raw.checked_sub(reference_raw) else {
        return (false, 0);
    };
    let Some(value) = i128::from(delta)
        .checked_mul(10_000)
        .and_then(|numerator| round_half_up_div(numerator, i128::from(reference_raw)))
        .and_then(|value| i64::try_from(value).ok())
    else {
        return (false, 0);
    };
    (true, value)
}

fn display_return_percent_hundredths(pnl_minor_units: i64, cost_minor_units: i64) -> (bool, i64) {
    if cost_minor_units <= 0 {
        return (false, 0);
    }
    let Some(value) = i128::from(pnl_minor_units)
        .checked_mul(10_000)
        .and_then(|numerator| round_half_up_div(numerator, i128::from(cost_minor_units)))
        .and_then(|value| i64::try_from(value).ok())
    else {
        return (false, 0);
    };
    (true, value)
}

fn display_order_filled_units(requested_units: i64, remaining_units: i64) -> (bool, i64) {
    let Some(value) = i128::from(requested_units).checked_sub(i128::from(remaining_units)) else {
        return (false, 0);
    };
    (true, i64::try_from(value.max(0)).unwrap_or(i64::MAX))
}

#[derive(Clone, Debug)]
struct SupplyCandidate {
    label: String,
    quantity: i64,
}

fn compare_supply_label_ignore_case(left: &str, right: &str) -> Ordering {
    left.to_lowercase().cmp(&right.to_lowercase())
}

/// 按公司行业分类与覆盖市场汇总合法供给商品，返回排序后的有界标签与省略数量。
fn company_supply_summary(request: &PresenterRequest) -> (bool, Vec<String>, u32) {
    if !request.has_display_company_supply {
        return (false, Vec::new(), 0);
    }
    let maximum = usize::try_from(request.display_company_maximum_commodities).unwrap_or(0);
    if maximum == 0
        || request.display_company_sector_id.is_empty()
        || request.display_company_faction_id.is_empty()
    {
        return (true, Vec::new(), 0);
    }
    let covered_markets = request
        .display_company_covered_market_ids
        .iter()
        .map(String::as_str)
        .collect::<BTreeSet<_>>();
    let markets_by_id = request
        .display_company_markets
        .iter()
        .map(|market| (market.market_id.as_str(), market))
        .collect::<BTreeMap<_, _>>();
    let mut candidate_index_by_id = BTreeMap::<&str, usize>::new();
    let mut candidates = Vec::<SupplyCandidate>::new();
    for classification in &request.display_company_classifications {
        if !classification.classified
            || classification.sector_id.is_empty()
            || classification.sector_id != request.display_company_sector_id
            || !covered_markets.contains(classification.market_id.as_str())
            || !classification
                .normalized_faction_id
                .eq_ignore_ascii_case(&request.display_company_faction_id)
        {
            continue;
        }
        let Some(market) = markets_by_id.get(classification.market_id.as_str()) else {
            continue;
        };
        let commodities_by_id = market
            .commodities
            .iter()
            .map(|commodity| (commodity.commodity_id.as_str(), commodity))
            .collect::<BTreeMap<_, _>>();
        for industry in &market.industries {
            if industry.industry_id != classification.industry_id {
                continue;
            }
            for commodity_id in &industry.supply_commodity_ids {
                let Some(commodity) = commodities_by_id.get(commodity_id.as_str()) else {
                    continue;
                };
                if commodity.illegal || !commodity.supply_legal {
                    continue;
                }
                let label = commodity.display_name.trim();
                if label.is_empty() {
                    continue;
                }
                let quantity = commodity.max_supply_units.max(commodity.available_units);
                if let Some(index) = candidate_index_by_id.get(commodity_id.as_str()).copied() {
                    candidates[index].label = label.to_owned();
                    candidates[index].quantity =
                        candidates[index].quantity.saturating_add(quantity);
                } else {
                    let index = candidates.len();
                    candidate_index_by_id.insert(commodity_id.as_str(), index);
                    candidates.push(SupplyCandidate {
                        label: label.to_owned(),
                        quantity,
                    });
                }
            }
        }
    }
    candidates.sort_by(|left, right| {
        right
            .quantity
            .cmp(&left.quantity)
            .then_with(|| compare_supply_label_ignore_case(&left.label, &right.label))
    });
    let shown = maximum.min(candidates.len());
    let labels = candidates
        .iter()
        .take(shown)
        .map(|candidate| candidate.label.clone())
        .collect::<Vec<_>>();
    let omitted = u32::try_from(candidates.len().saturating_sub(shown)).unwrap_or(u32::MAX);
    (true, labels, omitted)
}

fn estimated_ticket_value(
    request: &PresenterRequest,
    market: LiveMarketViewV1<'_>,
    quote: Option<&sxb_market::LiquiditySnapshot>,
    ticket_side: &str,
    ticket_mode: &str,
) -> (bool, i64) {
    if !request.has_ticket_quantity || request.ticket_quantity_units <= 0 {
        return (false, 0);
    }
    let Some(quote) = quote else {
        return (false, 0);
    };
    let price = match ticket_mode {
        "MARKET" | "LIMIT" => {
            let side = match ticket_side {
                "BUY" => OrderSide::Buy,
                "SELL" => OrderSide::Sell,
                _ => return (false, 0),
            };
            let Ok(quantity) = Quantity::from_units(request.ticket_quantity_units) else {
                return (false, 0);
            };
            match market.preview_order_fill(quote.instrument_id(), side, quantity) {
                Ok(preview) => preview.expected_fill_price().raw(),
                Err(_) => {
                    if request.has_conditional_price {
                        request.conditional_price_raw
                    } else if side == OrderSide::Buy {
                        quote.ask().raw()
                    } else {
                        quote.bid().raw()
                    }
                }
            }
        }
        "STOP" if request.has_conditional_price => request.conditional_price_raw,
        _ => return (false, 0),
    };
    match i128::from(price).checked_mul(i128::from(request.ticket_quantity_units)) {
        Some(value) => match i64::try_from(value) {
            Ok(value) if value >= 0 => (true, value),
            _ => (false, 0),
        },
        None => (false, 0),
    }
}

fn cash_reservation(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    quote: Option<&sxb_market::LiquiditySnapshot>,
    ticket_side: &str,
    ticket_mode: &str,
    ticket_financing: &str,
    request: &PresenterRequest,
) -> (bool, Option<(i64, i64, i64, i64)>) {
    if ticket_side != "BUY" || ticket_financing != "CASH" || !request.has_ticket_quantity {
        return (false, None);
    }
    if request.ticket_quantity_units <= 0 {
        return (false, None);
    }
    let Some(quote) = quote else {
        return (false, None);
    };
    let Some(base_price) = reservation_base_price(quote, ticket_mode, request) else {
        return (false, None);
    };
    let Ok(quantity) = Quantity::from_units(request.ticket_quantity_units) else {
        return (false, None);
    };
    if market
        .price_path_instrument(quote.instrument_id())
        .is_some()
    {
        let Ok(fill_preview) =
            market.preview_order_fill(quote.instrument_id(), OrderSide::Buy, quantity)
        else {
            return (false, None);
        };
        let Some(estimate) = path_cash_buy_reservation(
            base_price,
            quantity,
            fill_preview.execution_impact_bps().minor_units(),
            runtime.reservation_policy(),
        ) else {
            return (false, None);
        };
        return (
            true,
            Some((
                estimate.0.minor_units(),
                estimate.1.minor_units(),
                estimate.2.minor_units(),
                estimate.3.minor_units(),
            )),
        );
    }
    let Ok(estimate) = estimate_cash_buy_reservation(
        base_price,
        quantity,
        quote.base_volume_at_open().units(),
        quote.inventory_pressure_bps(),
        runtime.reservation_policy(),
        quote.temporary_impact_cap_bps(),
    ) else {
        return (false, None);
    };
    (
        true,
        Some((
            estimate.principal().minor_units(),
            estimate.fee().minor_units(),
            estimate.impact().minor_units(),
            estimate.total().minor_units(),
        )),
    )
}

fn path_cash_buy_reservation(
    base_price: Price,
    quantity: Quantity,
    impact_bps_minor_units: i64,
    policy: &sxb_orders::OrderReservationPolicyV1,
) -> Option<(Money, Money, Money, Money)> {
    if impact_bps_minor_units < 0 {
        return None;
    }
    let principal_raw = i128::from(base_price.raw()).checked_mul(i128::from(quantity.units()))?;
    let principal_raw = i64::try_from(principal_raw).ok()?;
    let price_buffer = scale_bps_ceiling(principal_raw, policy.price_buffer_bps().minor_units())?;
    let principal = Money::from_minor_units(principal_raw.checked_add(price_buffer)?);
    let fee = policy.fee_for(principal).ok()?;
    let buffered_price_raw = base_price.raw().checked_add(scale_bps_ceiling(
        base_price.raw(),
        policy.price_buffer_bps().minor_units(),
    )?)?;
    let impact_delta_raw = scale_bps_ceiling(buffered_price_raw, impact_bps_minor_units)?;
    let impact_minor_units =
        i64::try_from(i128::from(impact_delta_raw).checked_mul(i128::from(quantity.units()))?)
            .ok()?;
    let impact = Money::from_minor_units(impact_minor_units);
    let total = principal.checked_add(fee).ok()?.checked_add(impact).ok()?;
    Some((principal, fee, impact, total))
}

fn scale_bps_ceiling(value: i64, rate_minor_units: i64) -> Option<i64> {
    let numerator = i128::from(value).checked_mul(i128::from(rate_minor_units))?;
    let denominator = i128::from(sxb_types::RATE_BPS_RATIO_DENOMINATOR);
    let rounded = numerator
        .checked_add(denominator.checked_sub(1)?)?
        .checked_div(denominator)?;
    i64::try_from(rounded).ok()
}

fn reservation_base_price(
    quote: &sxb_market::LiquiditySnapshot,
    ticket_mode: &str,
    request: &PresenterRequest,
) -> Option<Price> {
    if ticket_mode == "MARKET" {
        return Some(quote.ask());
    }
    if ticket_mode == "LIMIT" && request.has_conditional_price {
        let limit = Price::from_raw(request.conditional_price_raw).ok()?;
        return Some(if limit > quote.ask() {
            limit
        } else {
            quote.ask()
        });
    }
    None
}

fn maximum_affordable_cash_buy_quantity(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    quote: Option<&sxb_market::LiquiditySnapshot>,
    ticket_mode: &str,
    request: &PresenterRequest,
    spendable_cash_minor_units: i64,
) -> i64 {
    let Some(quote) = quote else {
        return 0;
    };
    let Some(base_price) = reservation_base_price(quote, ticket_mode, request) else {
        return 0;
    };
    let lot_size = quote.lot_size_units().units().max(1);
    project_maximum_affordable_cash_buy_quantity(
        base_price,
        lot_size,
        quote.base_volume_at_open().units(),
        quote.inventory_pressure_bps(),
        runtime.reservation_policy(),
        quote.temporary_impact_cap_bps(),
        Money::from_minor_units(spendable_cash_minor_units),
    )
    .unwrap_or(0)
}

#[allow(clippy::too_many_arguments)]
fn margin_preview(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    request: &PresenterRequest,
    quote: Option<&sxb_market::LiquiditySnapshot>,
    ticket_side: &str,
    ticket_mode: &str,
    ticket_financing: &str,
    time_in_force: &str,
    leverage_half_units: i64,
) -> Option<MarginPreviewFacts> {
    if ticket_side != "BUY"
        || ticket_financing != "MARGIN_LONG"
        || ticket_mode == "STOP"
        || !request.has_ticket_quantity
        || request.ticket_quantity_units <= 0
    {
        return None;
    }
    let quote = quote?;
    if ticket_mode == "LIMIT" && !request.has_conditional_price {
        return None;
    }
    margin_preview_for_quantity(
        runtime,
        market,
        account_id,
        request,
        quote,
        ticket_mode,
        time_in_force,
        leverage_half_units,
        request.ticket_quantity_units,
    )
}

#[allow(clippy::too_many_arguments)]
fn margin_maximum_buy_quantity(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    request: &PresenterRequest,
    quote: Option<&sxb_market::LiquiditySnapshot>,
    ticket_side: &str,
    ticket_mode: &str,
    ticket_financing: &str,
    time_in_force: &str,
    leverage_half_units: i64,
    lot_size: i64,
) -> i64 {
    if ticket_side != "BUY" || ticket_financing != "MARGIN_LONG" || ticket_mode == "STOP" {
        return 0;
    }
    let Some(quote) = quote else {
        return 0;
    };
    let probe_quantity = minimum_quantity(OrderSide::Buy, lot_size).unwrap_or(lot_size);
    let preview = margin_preview_for_quantity(
        runtime,
        market,
        account_id,
        request,
        quote,
        ticket_mode,
        time_in_force,
        leverage_half_units,
        probe_quantity,
    );
    preview
        .map(|value| value.bounded_max_buy_units)
        .unwrap_or(0)
}

#[allow(clippy::too_many_arguments)]
fn margin_preview_for_quantity(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    request: &PresenterRequest,
    quote: &sxb_market::LiquiditySnapshot,
    ticket_mode: &str,
    time_in_force: &str,
    leverage_half_units: i64,
    quantity_units: i64,
) -> Option<MarginPreviewFacts> {
    let (mode, ticket_type) = match ticket_mode {
        "MARKET" => ("QUOTED", "MARKET_BUY"),
        "LIMIT" => ("CUSTOM", "LIMIT_BUY"),
        _ => return None,
    };
    let conditional_price_raw = if ticket_mode == "LIMIT" {
        Some(if request.has_conditional_price {
            request.conditional_price_raw
        } else {
            quote.bid().raw()
        })
    } else {
        None
    };
    let generation_id = request.expected_generation.clone()?;
    let market_tick = i64::try_from(market.ledger_tick()).ok()?;
    let command = create_cash_order_ticket(CashOrderTicketFactoryInputV1 {
        mode: mode.to_owned(),
        account_id: account_id.to_owned(),
        instrument_id: quote.instrument_id().to_owned(),
        generation_id,
        market_tick,
        ticket_type: ticket_type.to_owned(),
        quantity_units,
        time_in_force: time_in_force.to_owned(),
        idempotency_key: "sxb-ui-margin-preview".to_owned(),
        margin_leverage_half_units: leverage_half_units,
        quote: (mode == "QUOTED").then_some(CashOrderTicketQuoteInputV1 {
            bid_raw: quote.bid().raw(),
            ask_raw: quote.ask().raw(),
            stop_trigger_discount_bps: request.stop_trigger_discount_bps,
            stop_protection_bps: 0,
        }),
        conditional_price_raw,
        protection_bps: None,
        advanced_spec: None,
    })
    .ok()?;
    let (preview, _) = runtime.preview_margin_long(&command, market).ok()?;
    let economics = preview.margin_long()?;
    let lot_size = quote.lot_size_units().units().max(1);
    let max_buy_units = economics.max_buy_quantity().units();
    let bounded_max_buy_units = bounded_maximum_buy_quantity(max_buy_units, lot_size).unwrap_or(0);
    Some(MarginPreviewFacts {
        initial_margin: economics.estimated_initial_margin().minor_units(),
        maintenance_margin: economics.estimated_maintenance_margin().minor_units(),
        max_buy_units,
        bounded_max_buy_units,
        liquidation_price_raw: economics.estimated_liquidation_price().map(Price::raw),
    })
}

fn round_half_up_div(numerator: i128, denominator: i128) -> Option<i128> {
    if denominator == 0 {
        return None;
    }
    let negative = (numerator < 0) ^ (denominator < 0);
    let numerator = numerator.abs();
    let denominator = denominator.abs();
    let mut quotient = numerator.checked_div(denominator)?;
    let remainder = numerator.checked_rem(denominator)?;
    if remainder
        .checked_mul(2)
        .is_some_and(|twice| twice >= denominator)
    {
        quotient = quotient.checked_add(1)?;
    }
    if negative {
        quotient.checked_neg()
    } else {
        Some(quotient)
    }
}

fn stateless_observation() -> Observation {
    Observation {
        sequence: 0,
        generation: "0000000000".to_owned(),
        day_id: 0,
        tick: 0,
        ledger_tick: 0,
        state_hash: "0".repeat(64),
    }
}

fn request_failure(observation: &Observation, message: impl Into<String>) -> LiveFailure {
    failure("SXB-LIVE-REQUEST", observation, message)
}

fn failure(
    code: &'static str,
    observation: &Observation,
    message: impl Into<String>,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_session_presenter.rs
#[path = "wire_generated/live_runtime_session_presenter.rs"]
mod _sxb_wire_generated_live_runtime_session_presenter;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_session_presenter::*;
// @sxb-wire-bindings-end live_runtime_session_presenter.rs

#[cfg(test)]
mod tests {
    use super::{
        close_quantity, company_supply_summary, effective_margin_leverage_half_units,
        exit_plan_price_from_distance, exit_plan_price_from_percent,
        margin_return_percent_hundredths, op_150_project_session_presenter_live_typed,
        round_half_up_div, PresenterRequest, SupplyClassification, SupplyCommodity, SupplyIndustry,
        SupplyMarket,
    };

    fn base_presenter_request() -> PresenterRequest {
        PresenterRequest {
            schema_version: 1,
            expected_generation: Some("0000000001".to_owned()),
            expected_sequence: 0,
            account_id: Some("acct-alpha".to_owned()),
            selected_instrument_id: Some("equity:aaa".to_owned()),
            ticket_side: Some("BUY".to_owned()),
            ticket_mode: Some("MARKET".to_owned()),
            ticket_financing: Some("CASH".to_owned()),
            ticket_margin_leverage_half_units: 4,
            maximum_margin_leverage_half_units: 4,
            has_ticket_quantity: true,
            ticket_quantity_units: 100,
            has_conditional_price: false,
            conditional_price_raw: 0,
            order_time_in_force: Some("GTC".to_owned()),
            position_close_percentage: 100,
            exit_plan_mode: Some("TAKE_PROFIT".to_owned()),
            exit_plan_trigger_basis: Some("RETURN_PERCENT".to_owned()),
            exit_plan_percent_bps: 1_000,
            exit_plan_trailing_distance_bps: 0,
            exit_plan_distance_bps: 0,
            exit_plan_quantity_percentage: 100,
            stop_trigger_discount_bps: 500,
            close_total_units: 0,
            close_percentage: 100,
            close_step: 1,
            selected_order_id: None,
            has_display_price_change: false,
            display_price_reference_raw: 0,
            display_price_current_raw: 0,
            has_display_return: false,
            display_return_pnl_minor_units: 0,
            display_return_cost_minor_units: 0,
            has_display_order_quantity: false,
            display_order_requested_units: 0,
            display_order_remaining_units: 0,
            has_display_company_supply: false,
            display_company_sector_id: String::new(),
            display_company_faction_id: String::new(),
            display_company_covered_market_ids: Vec::new(),
            display_company_maximum_commodities: 0,
            display_company_markets: Vec::new(),
            display_company_classifications: Vec::new(),
        }
    }

    #[test]
    fn close_quantity_truncates_and_aligns_steps() {
        assert_eq!(close_quantity(101, 50, 1), 50);
        assert_eq!(close_quantity(101, 50, 100), 0);
        assert_eq!(close_quantity(250, 100, 100), 200);
        assert_eq!(close_quantity(0, 50, 1), 0);
        assert_eq!(close_quantity(100, 101, 1), 0);
    }

    #[test]
    fn exit_plan_prices_use_fixed_point_half_up_rules() {
        let (has_percent, percent) =
            exit_plan_price_from_percent(Some(1_000_000), 200_000_000, "TAKE_PROFIT", 1_000);
        assert!(has_percent);
        assert_eq!(percent, 1_050_000);
        let (has_stop, stop) =
            exit_plan_price_from_percent(Some(1_000_000), 200_000_000, "STOP_LOSS", 1_000);
        assert!(has_stop);
        assert_eq!(stop, 950_000);
        let (_, distance) = exit_plan_price_from_distance(Some(1_000_000), "TAKE_PROFIT", 500);
        assert_eq!(distance, 1_050_000);
        let (_, stop_distance) = exit_plan_price_from_distance(Some(1_000_000), "STOP_LOSS", 500);
        assert_eq!(stop_distance, 950_000);
    }

    #[test]
    fn leverage_clamp_and_rounding_are_deterministic() {
        assert_eq!(effective_margin_leverage_half_units(8, 4), 4);
        assert_eq!(effective_margin_leverage_half_units(1, 4), 2);
        assert_eq!(round_half_up_div(5, 2), Some(3));
        assert_eq!(round_half_up_div(-5, 2), Some(-3));
        assert_eq!(
            margin_return_percent_hundredths(1_050_000, 1_000_000, 200_000_000),
            Some(1_000)
        );
        assert_eq!(
            margin_return_percent_hundredths(950_000, 1_000_000, 200_000_000),
            Some(-1_000)
        );
    }

    #[test]
    fn aggregate_average_cost_and_entry_support_long_and_short() {
        let long = super::Aggregate {
            units: Some(100),
            cost: Some(997_300_000),
            overflow: false,
            short_units: 0,
        };
        assert_eq!(long.average_cost_text(), "997.30");
        assert_eq!(long.average_entry_raw(), Some(9_973_000));
        let short = super::Aggregate {
            units: Some(-100),
            cost: Some(-997_300_000),
            overflow: false,
            short_units: 100,
        };
        assert_eq!(short.average_cost_text(), "997.30");
        assert_eq!(short.average_entry_raw(), Some(9_973_000));
    }

    #[test]
    fn short_unit_overflow_fails_closed_without_partial_total() {
        let mut aggregate = super::Aggregate::default();
        aggregate.add_short_units(i64::MAX);
        aggregate.add_short_units(1);
        assert!(aggregate.overflow);
        assert_eq!(aggregate.short_units, 0);
        assert_eq!(aggregate.to_result("equity:a").short_units, 0);
    }

    #[test]
    fn company_supply_summary_filters_aggregates_sorts_and_truncates() {
        let request = PresenterRequest {
            schema_version: 1,
            expected_generation: None,
            expected_sequence: 0,
            account_id: None,
            selected_instrument_id: None,
            ticket_side: None,
            ticket_mode: None,
            ticket_financing: None,
            ticket_margin_leverage_half_units: 0,
            maximum_margin_leverage_half_units: 0,
            has_ticket_quantity: false,
            ticket_quantity_units: 0,
            has_conditional_price: false,
            conditional_price_raw: 0,
            order_time_in_force: None,
            position_close_percentage: 0,
            exit_plan_mode: None,
            exit_plan_trigger_basis: None,
            exit_plan_percent_bps: 0,
            exit_plan_trailing_distance_bps: 0,
            exit_plan_distance_bps: 0,
            exit_plan_quantity_percentage: 0,
            stop_trigger_discount_bps: 0,
            close_total_units: 0,
            close_percentage: 0,
            close_step: 0,
            selected_order_id: None,
            has_display_price_change: false,
            display_price_reference_raw: 0,
            display_price_current_raw: 0,
            has_display_return: false,
            display_return_pnl_minor_units: 0,
            display_return_cost_minor_units: 0,
            has_display_order_quantity: false,
            display_order_requested_units: 0,
            display_order_remaining_units: 0,
            has_display_company_supply: true,
            display_company_sector_id: "resources".to_owned(),
            display_company_faction_id: "Hegemony".to_owned(),
            display_company_covered_market_ids: vec!["m1".to_owned(), "m2".to_owned()],
            display_company_maximum_commodities: 1,
            display_company_markets: vec![
                SupplyMarket {
                    market_id: "m1".to_owned(),
                    industries: vec![SupplyIndustry {
                        industry_id: "ind-1".to_owned(),
                        supply_commodity_ids: vec!["c1".to_owned(), "c2".to_owned()],
                    }],
                    commodities: vec![
                        SupplyCommodity {
                            commodity_id: "c1".to_owned(),
                            display_name: " Iron Ore ".to_owned(),
                            available_units: 120,
                            max_supply_units: 100,
                            illegal: false,
                            supply_legal: true,
                        },
                        SupplyCommodity {
                            commodity_id: "c2".to_owned(),
                            display_name: "Contraband".to_owned(),
                            available_units: 500,
                            max_supply_units: 500,
                            illegal: true,
                            supply_legal: true,
                        },
                        SupplyCommodity {
                            commodity_id: "c3".to_owned(),
                            display_name: "Unrelated".to_owned(),
                            available_units: 400,
                            max_supply_units: 400,
                            illegal: false,
                            supply_legal: true,
                        },
                    ],
                },
                SupplyMarket {
                    market_id: "m2".to_owned(),
                    industries: vec![SupplyIndustry {
                        industry_id: "ind-2".to_owned(),
                        supply_commodity_ids: vec!["c1".to_owned(), "c4".to_owned()],
                    }],
                    commodities: vec![
                        SupplyCommodity {
                            commodity_id: "c1".to_owned(),
                            display_name: "Iron Ore".to_owned(),
                            available_units: 20,
                            max_supply_units: 30,
                            illegal: false,
                            supply_legal: true,
                        },
                        SupplyCommodity {
                            commodity_id: "c4".to_owned(),
                            display_name: "Copper".to_owned(),
                            available_units: 90,
                            max_supply_units: 80,
                            illegal: false,
                            supply_legal: true,
                        },
                    ],
                },
            ],
            display_company_classifications: vec![
                SupplyClassification {
                    classified: true,
                    sector_id: "resources".to_owned(),
                    market_id: "m1".to_owned(),
                    normalized_faction_id: "hegemony".to_owned(),
                    industry_id: "ind-1".to_owned(),
                },
                SupplyClassification {
                    classified: true,
                    sector_id: "resources".to_owned(),
                    market_id: "m2".to_owned(),
                    normalized_faction_id: "hegemony".to_owned(),
                    industry_id: "ind-2".to_owned(),
                },
                SupplyClassification {
                    classified: false,
                    sector_id: "resources".to_owned(),
                    market_id: "m1".to_owned(),
                    normalized_faction_id: "hegemony".to_owned(),
                    industry_id: "ind-1".to_owned(),
                },
            ],
        };
        let (has_supply, labels, omitted) = company_supply_summary(&request);
        assert!(has_supply);
        assert_eq!(labels, vec!["Iron Ore".to_owned()]);
        assert_eq!(omitted, 1);
    }

    #[test]
    fn stateless_close_quantity_uses_abi150_without_handle() {
        let request = PresenterRequest {
            schema_version: 1,
            expected_generation: None,
            expected_sequence: 0,
            account_id: None,
            selected_instrument_id: None,
            ticket_side: None,
            ticket_mode: None,
            ticket_financing: None,
            ticket_margin_leverage_half_units: 0,
            maximum_margin_leverage_half_units: 0,
            has_ticket_quantity: false,
            ticket_quantity_units: 0,
            has_conditional_price: false,
            conditional_price_raw: 0,
            order_time_in_force: None,
            position_close_percentage: 0,
            exit_plan_mode: None,
            exit_plan_trigger_basis: None,
            exit_plan_percent_bps: 0,
            exit_plan_trailing_distance_bps: 0,
            exit_plan_distance_bps: 0,
            exit_plan_quantity_percentage: 0,
            stop_trigger_discount_bps: 0,
            close_total_units: 250,
            close_percentage: 50,
            close_step: 100,
            selected_order_id: None,
            has_display_price_change: true,
            display_price_reference_raw: 1_000_000,
            display_price_current_raw: 1_012_345,
            has_display_return: true,
            display_return_pnl_minor_units: 12_345,
            display_return_cost_minor_units: 100_000,
            has_display_order_quantity: true,
            display_order_requested_units: 100,
            display_order_remaining_units: 35,
            has_display_company_supply: false,
            display_company_sector_id: String::new(),
            display_company_faction_id: String::new(),
            display_company_covered_market_ids: Vec::new(),
            display_company_maximum_commodities: 0,
            display_company_markets: Vec::new(),
            display_company_classifications: Vec::new(),
        };
        let (_, status, result) = match op_150_project_session_presenter_live_typed(0, request) {
            Ok(value) => value,
            Err(_) => panic!("ABI150 stateless close quantity must succeed"),
        };
        assert_eq!(status, "PROJECTED");
        assert_eq!(result.close_quantity_units, 100);
        assert!(result.has_display_price_change_percent);
        assert_eq!(result.display_price_change_percent_hundredths, 123);
        assert!(result.has_display_return_percent);
        assert_eq!(result.display_return_percent_hundredths, 1_235);
        assert!(result.has_display_order_filled_units);
        assert_eq!(result.display_order_filled_units, 65);
    }

    #[test]
    fn abi_150_empty_account_projection_is_closed_and_fenced() {
        let initialized: serde_json::Value =
            serde_json::from_str(&super::super::initialize_test_fixture()).expect("fixture JSON");
        let handle_id = initialized["handleId"].as_u64().expect("fixture handle");
        let request = PresenterRequest {
            schema_version: 1,
            expected_generation: Some("0000000001".to_owned()),
            expected_sequence: 0,
            account_id: Some("acct-alpha".to_owned()),
            selected_instrument_id: None,
            ticket_side: Some("BUY".to_owned()),
            ticket_mode: Some("MARKET".to_owned()),
            ticket_financing: Some("CASH".to_owned()),
            ticket_margin_leverage_half_units: 8,
            maximum_margin_leverage_half_units: 4,
            has_ticket_quantity: true,
            ticket_quantity_units: 100,
            has_conditional_price: false,
            conditional_price_raw: 0,
            order_time_in_force: Some("GTC".to_owned()),
            position_close_percentage: 100,
            exit_plan_mode: Some("TAKE_PROFIT".to_owned()),
            exit_plan_trigger_basis: Some("RETURN_PERCENT".to_owned()),
            exit_plan_percent_bps: 1_000,
            exit_plan_trailing_distance_bps: 500,
            exit_plan_distance_bps: 0,
            exit_plan_quantity_percentage: 100,
            stop_trigger_discount_bps: 500,
            close_total_units: 0,
            close_percentage: 0,
            close_step: 0,
            selected_order_id: None,
            has_display_price_change: false,
            display_price_reference_raw: 0,
            display_price_current_raw: 0,
            has_display_return: false,
            display_return_pnl_minor_units: 0,
            display_return_cost_minor_units: 0,
            has_display_order_quantity: false,
            display_order_requested_units: 0,
            display_order_remaining_units: 0,
            has_display_company_supply: false,
            display_company_sector_id: String::new(),
            display_company_faction_id: String::new(),
            display_company_covered_market_ids: Vec::new(),
            display_company_maximum_commodities: 0,
            display_company_markets: Vec::new(),
            display_company_classifications: Vec::new(),
        };
        let (_, status, result) =
            match op_150_project_session_presenter_live_typed(handle_id, request.clone()) {
                Ok(value) => value,
                Err(_) => panic!("ABI150 empty account projection must succeed"),
            };
        assert_eq!(status, "PROJECTED");
        assert_eq!(result.selected_effective_leverage_scaled_8, 100_000_000);
        assert_eq!(result.ticket_effective_margin_leverage_half_units, 4);
        assert_eq!(result.position_close_quantity_units, 0);
        assert_eq!(result.ticket_cash_reservation_shortfall_minor_units, 0);
        assert_eq!(result.active_auto_batch_count, 0);
        assert!(result.active_auto_batch_order_ids.is_empty());
        assert!(result.selected_active_order_ids.is_empty());
        assert!(result.order_facts.is_empty());
        assert_eq!(result.diagnostic_active_market_count, 2);
        assert_eq!(result.diagnostic_suspended_market_count, 0);
        let aggregate = result
            .position_aggregates
            .iter()
            .find(|value| value.instrument_id == "equity:aaa")
            .expect("fixture position aggregate");
        assert_eq!(aggregate.signed_units, 7);
        assert_eq!(aggregate.signed_cost_minor, 645_000);
        assert_eq!(aggregate.average_cost_text, "9.2143");
        assert_eq!(aggregate.average_entry_raw, 92_142);

        let selected_request = PresenterRequest {
            selected_instrument_id: Some("equity:aaa".to_owned()),
            ..request.clone()
        };
        let (_, _, selected) =
            match op_150_project_session_presenter_live_typed(handle_id, selected_request) {
                Ok(value) => value,
                Err(_) => panic!("ABI150 selected position projection must succeed"),
            };
        assert!(selected.selected_position_has_position);
        assert!(selected.selected_position_is_long);
        assert_eq!(selected.selected_position_units, 7);
        assert_eq!(selected.selected_position_cost_minor, 645_000);
        assert_eq!(selected.selected_position_average_cost_text, "9.2143");
        assert_eq!(selected.selected_position_average_entry_raw, 92_142);
        assert!(selected.has_selected_position_pnl);
        assert_eq!(
            selected.selected_position_pnl_minor_units,
            selected.selected_clean_mark_raw * 7 - 645_000
        );

        let fenced = PresenterRequest {
            expected_sequence: 99,
            ..request
        };
        assert!(op_150_project_session_presenter_live_typed(handle_id, fenced).is_err());
        let _ = super::super::close(handle_id);
    }

    #[test]
    fn margin_preview_uses_ledger_tick_after_multiple_days() {
        let initialized: serde_json::Value =
            serde_json::from_str(&super::super::initialize_test_fixture()).expect("fixture JSON");
        let handle_id = initialized["handleId"].as_u64().expect("fixture handle");
        let first: serde_json::Value = serde_json::from_str(&super::super::advance_market_request(
            handle_id,
            0,
            "margin-preview-day-one",
            1,
            1,
            Vec::new(),
        ))
        .expect("first advance JSON");
        assert_eq!(first["status"], "APPLIED");
        let day_two_facts =
            super::super::market_day_open_facts_json(handle_id, 2).expect("day two facts");
        let second: serde_json::Value =
            serde_json::from_str(&super::super::advance_market_request(
                handle_id,
                1,
                "margin-preview-day-two",
                2,
                0,
                day_two_facts,
            ))
            .expect("second advance JSON");
        assert_eq!(second["status"], "APPLIED");

        let request = PresenterRequest {
            expected_sequence: 2,
            ticket_financing: Some("MARGIN_LONG".to_owned()),
            ..base_presenter_request()
        };
        let (_, status, result) =
            match op_150_project_session_presenter_live_typed(handle_id, request) {
                Ok(value) => value,
                Err(failure) => panic!(
                    "margin presenter projection failed: {}: {}",
                    failure.code,
                    failure.diagnostic.unwrap_or_default()
                ),
            };
        assert_eq!(status, "PROJECTED");
        assert!(result.has_ticket_margin_preview);
        assert!(result.ticket_maximum_margin_buy_quantity_units >= 100);
        assert!(result.ticket_margin_preview_bounded_max_buy_units >= 100);
        let _ = super::super::close(handle_id);
    }
}
