//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_read_view.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   从已提交 live runtime 生成账户现金、聚合持仓、订单摘要、近期成交和已实现 PnL 只读视图。
//!
//! 边界与不变量：
//!   读取必须复核 generation/sequence，只读且不得推进 tick；数组排序稳定，响应受 ABI 上限约束。
//!   内部成交全局 tick 在回包中转换为当前日 local tick，稳定排序仍以序列化后的 ABI 字段执行。
//!
//! 已知风险：
//!   当前订单仍是摘要而非完整 reservation/event 历史；不包含市场和公司读模型。
//!
//! 最近修改：2026-12-11
//! SXB-RUST-FILE-HEADER:END
#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{checked_local_tick, checked_long, fence, run_handle, LiveFailure, Observation};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_application::LiveMarketViewV1;
use sxb_ledger::{AccountCode, LedgerPosting};
use sxb_orders::{OrderSide, OrderV2};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReadViewRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    instrument_id: Option<String>,
    order_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReadViewResult {
    account_id: String,
    instrument_id: Option<String>,
    order_id: Option<String>,
    cash: CashView,
    positions: Vec<PositionView>,
    orders: OrdersView,
    recent_fills: Vec<FillSummary>,
    realized_pnl: RealizedPnlView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CashView {
    free_minor_units: i64,
    reserved_minor_units: i64,
    total_minor_units: i64,
    ledger_version: u64,
    ledger_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PositionView {
    instrument_id: String,
    quantity_units: u64,
    cost_minor_units: i64,
    lot_count: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrdersView {
    active: Vec<OrderSummary>,
    terminal: Vec<OrderSummary>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrderSummary {
    order_id: String,
    instrument_id: String,
    side: &'static str,
    order_type: &'static str,
    status: &'static str,
    requested_quantity_units: i64,
    remaining_quantity_units: i64,
    limit_price_raw: Option<i64>,
    time_in_force: &'static str,
    version: i64,
    global_sequence_no: i64,
    reason_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FillSummary {
    fill_id: String,
    order_id: String,
    instrument_id: String,
    side: &'static str,
    game_day: i64,
    transaction_tick: i64,
    quantity_units: i64,
    fill_price_raw: i64,
    fee_minor_units: i64,
    realized_pnl_minor_units: i64,
    position_effect: &'static str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct RealizedPnlView {
    available: bool,
    value_minor_units: Option<i64>,
    source: &'static str,
    unavailable_reason: Option<&'static str>,
}

fn read_view_live_typed(
    handle_id: u64,
    request: ReadViewRequest,
) -> Result<(Observation, &'static str, ReadViewResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let result = build_result(entry, request, &observation)?;
        Ok((observation, "READ_VIEW", result))
    })
}

#[cfg(test)]
pub(super) fn read_view(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: ReadViewRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let result = build_result(entry, request, &observation)?;
            let value = serde_json::to_value(result).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-READ-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => {
                LiveHandleResponse::success("READ_VIEW", handle_id, observation, Some(result), None)
            }
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn build_result(
    entry: &super::HandleEntry,
    request: ReadViewRequest,
    observation: &Observation,
) -> Result<ReadViewResult, LiveFailure> {
    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    if !runtime.account_ids().contains(&request.account_id) {
        return Err(read_failure("SXB-LIVE-READ-ACCOUNT", observation));
    }
    if request
        .instrument_id
        .as_ref()
        .is_some_and(|instrument_id| !market.contains_instrument(instrument_id))
    {
        return Err(read_failure("SXB-LIVE-READ-INSTRUMENT", observation));
    }
    if request.order_id.as_ref().is_some_and(|order_id| {
        !runtime.orders().snapshot().orders().iter().any(|order| {
            order.account_id() == request.account_id
                && order.order_id() == order_id
                && request
                    .instrument_id
                    .as_ref()
                    .is_none_or(|instrument| order.instrument_id() == instrument)
        })
    }) {
        return Err(read_failure("SXB-LIVE-READ-ORDER", observation));
    }

    let cash = cash_view(runtime, &request.account_id, observation)?;
    let positions = positions_view(
        runtime,
        &request.account_id,
        request.instrument_id.as_deref(),
        observation,
    )?;
    let orders = orders_view(
        runtime,
        &request.account_id,
        request.instrument_id.as_deref(),
        request.order_id.as_deref(),
        observation,
    )?;
    let recent_fills = fills_view(
        runtime,
        market,
        &request.account_id,
        request.instrument_id.as_deref(),
        request.order_id.as_deref(),
        observation,
    )?;
    let realized_pnl = realized_pnl_view(runtime, &request.account_id, observation)?;
    Ok(ReadViewResult {
        account_id: request.account_id,
        instrument_id: request.instrument_id,
        order_id: request.order_id,
        cash,
        positions,
        orders,
        recent_fills,
        realized_pnl,
    })
}

fn cash_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    observation: &Observation,
) -> Result<CashView, LiveFailure> {
    let (free, reserved) = runtime
        .cash_free_and_reserved(account_id)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-READ-LEDGER", observation.clone())
                .diagnostic_with(error.to_string())
        })?;
    let total = free.checked_add(reserved).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
            .diagnostic_with(error.to_string())
    })?;
    let ledger_version = runtime
        .ledger_partition_version(account_id)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-READ-LEDGER", observation.clone())
                .diagnostic_with(error.to_string())
        })?;
    let ledger_hash = runtime.ledger_partition_hash(account_id).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-READ-LEDGER", observation.clone())
            .diagnostic_with(error.to_string())
    })?;
    Ok(CashView {
        free_minor_units: free.minor_units(),
        reserved_minor_units: reserved.minor_units(),
        total_minor_units: total.minor_units(),
        ledger_version,
        ledger_hash,
    })
}

fn positions_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    instrument_id: Option<&str>,
    observation: &Observation,
) -> Result<Vec<PositionView>, LiveFailure> {
    let mut grouped = BTreeMap::<(String, u64, i64), u64>::new();
    for lot in runtime.positions().lots(account_id) {
        if instrument_id.is_some_and(|filter| filter != lot.instrument_id()) {
            continue;
        }
        let key = (
            lot.instrument_id().to_owned(),
            lot.signed_quantity(),
            lot.cost_per_unit().minor_units(),
        );
        let count = grouped.entry(key).or_insert(0);
        *count = count.checked_add(1).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
    }
    let mut by_instrument = BTreeMap::<String, PositionView>::new();
    for ((instrument_id, quantity, cost_per_unit), lot_count) in grouped {
        let entry = by_instrument
            .entry(instrument_id.clone())
            .or_insert(PositionView {
                instrument_id,
                quantity_units: 0,
                cost_minor_units: 0,
                lot_count: 0,
            });
        entry.quantity_units = entry.quantity_units.checked_add(quantity).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
        let quantity_i64 = i64::try_from(quantity).map_err(|_| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
        let cost = cost_per_unit.checked_mul(quantity_i64).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
        entry.cost_minor_units = entry.cost_minor_units.checked_add(cost).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
        entry.lot_count = entry.lot_count.checked_add(lot_count).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-READ-OVERFLOW", observation.clone())
        })?;
    }
    Ok(by_instrument.into_values().collect())
}

fn orders_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    instrument_id: Option<&str>,
    order_id: Option<&str>,
    observation: &Observation,
) -> Result<OrdersView, LiveFailure> {
    let mut active = Vec::new();
    let mut terminal = Vec::new();
    for order in runtime.orders().snapshot().orders() {
        if order.account_id() != account_id
            || instrument_id.is_some_and(|filter| filter != order.instrument_id())
            || order_id.is_some_and(|filter| filter != order.order_id())
        {
            continue;
        }
        let summary = order_summary(order, observation)?;
        if order.status().is_terminal() {
            terminal.push(summary);
        } else {
            active.push(summary);
        }
    }
    active.sort_by(|left, right| {
        left.instrument_id
            .cmp(&right.instrument_id)
            .then_with(|| left.order_id.cmp(&right.order_id))
    });
    terminal.sort_by(|left, right| {
        left.instrument_id
            .cmp(&right.instrument_id)
            .then_with(|| left.order_id.cmp(&right.order_id))
    });
    Ok(OrdersView { active, terminal })
}

fn order_summary(order: &OrderV2, observation: &Observation) -> Result<OrderSummary, LiveFailure> {
    Ok(OrderSummary {
        order_id: order.order_id().to_owned(),
        instrument_id: order.instrument_id().to_owned(),
        side: order.side().persisted_name(),
        order_type: order.order_type().persisted_name(),
        status: order.status().persisted_name(),
        requested_quantity_units: order.requested_quantity().units(),
        remaining_quantity_units: order.remaining_quantity().units(),
        limit_price_raw: order.limit_price().map(|price| price.raw()),
        time_in_force: order.time_in_force().persisted_name(),
        version: checked_long(order.version(), "version", observation)?,
        global_sequence_no: checked_long(
            order.global_sequence_no(),
            "globalSequenceNo",
            observation,
        )?,
        reason_code: order.reason_code().map(|reason| reason.persisted_name()),
    })
}

pub(super) fn fills_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    instrument_id: Option<&str>,
    order_id: Option<&str>,
    observation: &Observation,
) -> Result<Vec<FillSummary>, LiveFailure> {
    let orders = runtime.orders().snapshot().orders();
    let mut fills = Vec::new();
    for evidence in runtime.orders().snapshot().fills() {
        let command = evidence.command();
        if command.account_id() != account_id
            || order_id.is_some_and(|filter| filter != command.order_id())
        {
            continue;
        }
        let order = orders
            .iter()
            .find(|order| order.order_id() == command.order_id())
            .ok_or_else(|| read_failure("SXB-LIVE-READ-ORDER", observation))?;
        if instrument_id.is_some_and(|filter| filter != order.instrument_id()) {
            continue;
        }
        let transaction_tick_global = command.transaction_tick();
        let game_day = event_game_day(
            observation.day_id,
            observation.ledger_tick,
            transaction_tick_global,
            market.ticks_per_day(),
            observation,
        )?;
        let (fee_minor_units, realized_pnl_minor_units, position_effect) =
            fill_accounting(evidence, order.side(), order.instrument_id(), observation)?;
        fills.push(FillSummary {
            fill_id: command.fill_id().to_owned(),
            order_id: command.order_id().to_owned(),
            instrument_id: order.instrument_id().to_owned(),
            side: order.side().persisted_name(),
            game_day: checked_long(game_day, "gameDay", observation)?,
            transaction_tick: checked_local_tick(
                transaction_tick_global,
                market.ticks_per_day(),
                "transactionTick",
                observation,
            )?,
            quantity_units: command.proposal().executable_quantity().units(),
            fill_price_raw: command.proposal().fill_price().raw(),
            fee_minor_units,
            realized_pnl_minor_units,
            position_effect,
        });
    }
    fills.sort_by(|left, right| {
        right
            .transaction_tick
            .cmp(&left.transaction_tick)
            .then_with(|| right.fill_id.cmp(&left.fill_id))
    });
    Ok(fills)
}

fn fill_accounting(
    evidence: &sxb_orders::RuntimeOrderFillEvidenceV1,
    side: OrderSide,
    instrument_id: &str,
    observation: &Observation,
) -> Result<(i64, i64, &'static str), LiveFailure> {
    let mut fee_minor_units = 0i64;
    let mut realized_pnl_minor_units = 0i64;
    for posting in evidence.transaction().postings() {
        let delta = posting
            .credit_amount()
            .minor_units()
            .checked_sub(posting.debit_amount().minor_units())
            .ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
            })?;
        match posting.account_code() {
            AccountCode::FeeExpense => {
                fee_minor_units = fee_minor_units.checked_sub(delta).ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                })?;
            }
            AccountCode::RealizedPnl => {
                realized_pnl_minor_units =
                    realized_pnl_minor_units.checked_add(delta).ok_or_else(|| {
                        LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                    })?;
            }
            _ => {}
        }
    }
    let position_effect =
        position_effect_from_postings(side, instrument_id, evidence.transaction().postings());
    Ok((fee_minor_units, realized_pnl_minor_units, position_effect))
}

fn position_effect_from_postings(
    side: OrderSide,
    instrument_id: &str,
    postings: &[LedgerPosting],
) -> &'static str {
    let mut selected: Option<&LedgerPosting> = None;
    for posting in postings {
        if !matches!(
            posting.account_code(),
            AccountCode::LongPosition | AccountCode::ShortPosition
        ) {
            continue;
        }
        if posting
            .instrument_id()
            .is_some_and(|value| value != instrument_id)
        {
            continue;
        }
        if selected.is_some() {
            // 一条成交出现多个持仓分录时无法仅凭摘要确定开平效果，保持 UNKNOWN。
            return "UNKNOWN";
        }
        selected = Some(posting);
    }
    let Some(posting) = selected else {
        return "UNKNOWN";
    };
    match posting.account_code() {
        AccountCode::LongPosition if side == OrderSide::Buy => {
            if posting.debit_amount().minor_units() > 0 {
                "OPEN_LONG"
            } else {
                "UNKNOWN"
            }
        }
        AccountCode::LongPosition if side == OrderSide::Sell => {
            if posting.credit_amount().minor_units() > 0 {
                "CLOSE_LONG"
            } else {
                "UNKNOWN"
            }
        }
        AccountCode::ShortPosition if side == OrderSide::Sell => {
            if posting.credit_amount().minor_units() > 0 {
                "OPEN_SHORT"
            } else {
                "UNKNOWN"
            }
        }
        AccountCode::ShortPosition if side == OrderSide::Buy => {
            if posting.debit_amount().minor_units() > 0 {
                "CLOSE_SHORT"
            } else {
                "UNKNOWN"
            }
        }
        _ => "UNKNOWN",
    }
}

fn event_game_day(
    current_day_id: u64,
    current_tick: u64,
    event_tick: u64,
    ticks_per_day: u32,
    observation: &Observation,
) -> Result<u64, LiveFailure> {
    let divisor = u64::from(ticks_per_day);
    if divisor == 0 || event_tick > current_tick {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
                .diagnostic_with("ledger tick cannot be mapped to a game day"),
        );
    }
    let current_day_offset = current_tick.checked_div(divisor).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
            .diagnostic_with("current ledger day division failed")
    })?;
    let event_day_offset = event_tick.checked_div(divisor).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
            .diagnostic_with("event ledger day division failed")
    })?;
    let base_day = current_day_id
        .checked_sub(current_day_offset)
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
                .diagnostic_with("ledger day baseline underflowed")
        })?;
    base_day
        .checked_add(event_day_offset)
        .ok_or_else(|| LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone()))
}

pub(super) fn realized_pnl_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    observation: &Observation,
) -> Result<RealizedPnlView, LiveFailure> {
    let total = runtime.realized_pnl(account_id).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-READ-LEDGER", observation.clone())
            .diagnostic_with(error.to_string())
    })?;
    Ok(RealizedPnlView {
        available: true,
        value_minor_units: Some(total.minor_units()),
        source: "LEDGER_REALIZED_PNL_POSTINGS",
        unavailable_reason: None,
    })
}

fn read_failure(code: &'static str, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone())
}

#[cfg(test)]
mod tests {
    use super::position_effect_from_postings;
    use sxb_ledger::{AccountCode, LedgerPosting};
    use sxb_orders::OrderSide;
    use sxb_types::Money;

    fn position_posting(account: AccountCode, debit: i64, credit: i64) -> LedgerPosting {
        LedgerPosting::new(
            account,
            Money::from_minor_units(debit),
            Money::from_minor_units(credit),
            Some("eq.company-a".to_owned()),
            Some(100),
            None,
            None,
            Some("test".to_owned()),
        )
        .expect("position posting")
    }

    #[test]
    fn fill_effect_classifies_long_and_short_open_and_close() {
        assert_eq!(
            position_effect_from_postings(
                OrderSide::Buy,
                "eq.company-a",
                &[position_posting(AccountCode::LongPosition, 100, 0)],
            ),
            "OPEN_LONG"
        );
        assert_eq!(
            position_effect_from_postings(
                OrderSide::Sell,
                "eq.company-a",
                &[position_posting(AccountCode::LongPosition, 0, 100)],
            ),
            "CLOSE_LONG"
        );
        assert_eq!(
            position_effect_from_postings(
                OrderSide::Sell,
                "eq.company-a",
                &[position_posting(AccountCode::ShortPosition, 0, 100)],
            ),
            "OPEN_SHORT"
        );
        assert_eq!(
            position_effect_from_postings(
                OrderSide::Buy,
                "eq.company-a",
                &[position_posting(AccountCode::ShortPosition, 100, 0)],
            ),
            "CLOSE_SHORT"
        );
        assert_eq!(
            position_effect_from_postings(
                OrderSide::Sell,
                "eq.company-a",
                &[LedgerPosting::credit_posting(
                    AccountCode::LongPosition,
                    Money::from_minor_units(100),
                )
                .expect("legacy credit posting")],
            ),
            "CLOSE_LONG"
        );
    }
}

// @sxb-wire-bindings-begin live_runtime_read_view.rs
#[path = "wire_generated/live_runtime_read_view.rs"]
mod _sxb_wire_generated_live_runtime_read_view;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_read_view::*;
// @sxb-wire-bindings-end live_runtime_read_view.rs
