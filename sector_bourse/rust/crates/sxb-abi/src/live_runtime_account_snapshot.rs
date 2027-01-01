//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_account_snapshot.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   返回单账户完整现金分桶、逐持仓批次、活动预占、近期成交、近期账本流水、已实现 PnL、
//!   公司生命周期终止就绪投影和 committed state hash 证据。
//!
//! 边界与不变量：
//!   所有集合必须按稳定身份排序，observation 不得变化，持仓和账本引用必须来自同一已提交运行时。
//!   reservation、持仓批次 openedTick 和成交 tick 在 ABI 回包中使用当前日 local tick。
//!
//! 已知风险：
//!   账户快照不再携带完整 canonical JSON；需要完整快照的调用方必须显式使用 SNAPSHOT 操作。
//!   仓位成本是账面成本而非市值；生命周期事实仍由宿主从已提交市场/公司视图复制。
//!
//! 最近修改：2026-12-30
//! SXB-RUST-FILE-HEADER:END
use super::read_view::{
    event_game_day, fills_view, ledger_day_base, realized_pnl_view, FillSummary, RealizedPnlView,
};
#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{
    checked_local_tick, checked_long, fence, reservation_view, run_handle, LiveFailure,
    Observation, ReservationView,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_application::{
    account_unrealized_pnl_summary, company_lifecycle_terminal_status, AccountPnlPositionV1,
    AccountPnlSummaryV1, CompanyLifecycleTerminalStatusErrorV1, CompanyLifecycleTerminalStatusV1,
    LiveMarketViewV1,
};
use sxb_ledger::{AccountCode, LedgerTransaction, LedgerTransactionKind};
use sxb_market::{InstrumentAvailability, InstrumentStatus};
use sxb_types::Money;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct AccountSnapshotRequest {
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) account_id: String,
    #[serde(default)]
    pub(super) lifecycle_markets: Vec<LifecycleMarketRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct LifecycleMarketRequest {
    pub(super) instrument_id: String,
    pub(super) market_status: String,
    pub(super) market_availability: String,
    pub(super) company_present: bool,
    pub(super) company_lifecycle: Option<String>,
    pub(super) company_listed: Option<bool>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AccountSnapshotResult {
    account_id: String,
    cash: CashBucketsView,
    positions: Vec<AccountPositionView>,
    open_reservations: Vec<ReservationView>,
    recent_fills: Vec<FillSummary>,
    recent_ledger_events: Vec<AccountLedgerEventView>,
    daily_history: Vec<AccountDailyHistoryEntryView>,
    realized_pnl: RealizedPnlView,
    unrealized_pnl_summary: UnrealizedPnlSummaryView,
    lifecycle_terminal_statuses: Vec<LifecycleTerminalStatusView>,
    evidence: LiveSnapshotEvidence,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CashBucketsView {
    free_minor_units: i64,
    reserved_order_minor_units: i64,
    restricted_short_minor_units: i64,
    settlement_holdback_minor_units: i64,
    payable_reserve_minor_units: i64,
    total_minor_units: i64,
    ledger_version: u64,
    ledger_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccountPositionView {
    instrument_id: String,
    quantity_units: i64,
    cost_minor_units: i64,
    lots: Vec<LotView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LotView {
    lot_id: String,
    instrument_id: String,
    signed_quantity_units: i64,
    opened_tick: i64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccountLedgerEventView {
    event_id: String,
    kind: &'static str,
    game_day: i64,
    transaction_tick: i64,
    instrument_id: Option<String>,
    quantity_units: Option<i64>,
    cash_minor_delta: i64,
    cash_free_minor_delta: i64,
    margin_loan_minor_delta: i64,
    debt_minor_delta: i64,
    realized_pnl_minor_delta: i64,
    dividend_income_minor_delta: i64,
    expense_minor_delta: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccountDailyHistoryEntryView {
    game_day: i64,
    realized_pnl_minor_delta: i64,
    dividend_income_minor_delta: i64,
    expense_minor_delta: i64,
    net_pnl_minor_delta: i64,
    event_count: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LiveSnapshotEvidence {
    source: &'static str,
    snapshot_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct UnrealizedPnlSummaryView {
    positions: Vec<UnrealizedPnlPositionView>,
    total_unrealized_pnl_minor_units: Option<i64>,
    total_cost_basis_minor_units: Option<i64>,
    direction: &'static str,
    complete: bool,
    return_percent_text: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct UnrealizedPnlPositionView {
    instrument_id: String,
    signed_units: Option<i64>,
    signed_cost_minor_units: Option<i64>,
    last_mark_raw: Option<i64>,
    market_value_minor_units: Option<i64>,
    unrealized_pnl_minor_units: Option<i64>,
    complete: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LifecycleTerminalStatusView {
    instrument_id: String,
    instrument_status: &'static str,
    availability: &'static str,
    position_units: Option<i64>,
    active_order_count: i64,
    normally_tradable: bool,
    termination_pending: bool,
    has_residual_position: Option<bool>,
    blocked_by_active_orders: Option<bool>,
    cash_settlement_ready: Option<bool>,
    no_residual_position: Option<bool>,
    settled: bool,
}

pub(crate) fn account_snapshot_live_typed(
    handle_id: u64,
    request: AccountSnapshotRequest,
) -> Result<(Observation, &'static str, AccountSnapshotResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        if !entry
            .committed
            .runtime
            .account_ids()
            .contains(&request.account_id)
        {
            return Err(read_failure("SXB-LIVE-ACCOUNT-UNKNOWN", &observation));
        }
        let result = build_result(
            &entry.committed.runtime,
            entry.committed.market.view(),
            &request,
            &observation,
        )?;
        Ok((observation, "ACCOUNT_SNAPSHOT", result))
    })
}

#[cfg(test)]
pub(super) fn account_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: AccountSnapshotRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            if !entry
                .committed
                .runtime
                .account_ids()
                .contains(&request.account_id)
            {
                return Err(read_failure("SXB-LIVE-ACCOUNT-UNKNOWN", &observation));
            }
            let result = build_result(
                &entry.committed.runtime,
                entry.committed.market.view(),
                &request,
                &observation,
            )?;
            let value = serde_json::to_value(result).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-ACCOUNT-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "ACCOUNT_SNAPSHOT",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn build_result(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    request: &AccountSnapshotRequest,
    observation: &Observation,
) -> Result<AccountSnapshotResult, LiveFailure> {
    let account_id = request.account_id.as_str();
    let cash = cash_buckets_view(runtime, account_id, observation)?;
    let positions = positions_view(runtime, market, account_id, observation)?;
    let mut open_reservations = runtime
        .orders()
        .snapshot()
        .reservations()
        .iter()
        .filter(|reservation| {
            reservation.account_id() == account_id
                && reservation.state() == sxb_orders::ReservationState::Held
        })
        .map(|reservation| reservation_view(reservation, observation, market.ticks_per_day()))
        .collect::<Result<Vec<_>, _>>()?;
    open_reservations.sort_by(|left, right| left.reservation_id.cmp(&right.reservation_id));
    let recent_fills = fills_view(runtime, market, account_id, None, None, observation)?;
    let recent_ledger_events = ledger_events_view(runtime, market, account_id, observation)?;
    let daily_events = daily_history_view(&recent_ledger_events, observation)?;
    let ledger_transactions = runtime
        .recent_ledger_transactions(account_id, usize::MAX)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-ACCOUNT-LEDGER", observation.clone())
                .diagnostic_with(error.to_string())
        })?;
    let daily_history =
        daily_asset_history_view(market, &ledger_transactions, daily_events, observation)?;
    let realized_pnl = realized_pnl_view(runtime, account_id, observation)?;
    let clean_marks = market
        .quotes()
        .map(|(instrument_id, quote)| (instrument_id.to_owned(), quote.clean_mark()))
        .collect::<BTreeMap<_, _>>();
    let unrealized_pnl_summary =
        account_unrealized_pnl_summary(runtime.positions().lots(account_id), &clean_marks);
    let lifecycle_terminal_statuses = lifecycle_terminal_statuses(
        runtime,
        market,
        account_id,
        &request.lifecycle_markets,
        observation,
    )?;
    Ok(AccountSnapshotResult {
        account_id: account_id.to_owned(),
        cash,
        positions,
        open_reservations,
        recent_fills,
        recent_ledger_events,
        daily_history,
        realized_pnl,
        unrealized_pnl_summary: unrealized_pnl_summary_view(unrealized_pnl_summary),
        lifecycle_terminal_statuses,
        evidence: LiveSnapshotEvidence {
            source: "COMMITTED_LIVE_RUNTIME_STATE_HASH",
            snapshot_state_hash: observation.state_hash.clone(),
        },
    })
}

pub(super) fn committed_account_result(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    lifecycle_markets: Vec<LifecycleMarketRequest>,
    observation: &Observation,
) -> Result<AccountSnapshotResult, LiveFailure> {
    let request = AccountSnapshotRequest {
        expected_generation: observation.generation.clone(),
        expected_sequence: observation.sequence,
        account_id: account_id.to_owned(),
        lifecycle_markets,
    };
    build_result(runtime, market, &request, observation)
}

fn lifecycle_terminal_statuses(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market_view: LiveMarketViewV1<'_>,
    account_id: &str,
    markets: &[LifecycleMarketRequest],
    observation: &Observation,
) -> Result<Vec<LifecycleTerminalStatusView>, LiveFailure> {
    let mut seen_instruments = BTreeSet::new();
    let mut result = Vec::with_capacity(markets.len());
    for market in markets {
        let instrument_id = market.instrument_id.trim();
        if instrument_id.is_empty()
            || !seen_instruments.insert(instrument_id.to_owned())
            || !market_view.contains_instrument(instrument_id)
        {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-LIFECYCLE-INVALID",
                observation.clone(),
            )
            .diagnostic_with("lifecycle markets must be unique non-empty known instruments"));
        }
        if market.company_present
            != (market.company_lifecycle.is_some() && market.company_listed.is_some())
        {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-LIFECYCLE-INVALID",
                observation.clone(),
            )
            .diagnostic_with("company presence must match lifecycle and listing fields"));
        }

        let (instrument_status, availability) = if market.company_present {
            let company_lifecycle = market.company_lifecycle.as_deref().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
            })?;
            let instrument_status = company_lifecycle_status(company_lifecycle, observation)?;
            let listed = market.company_listed.ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
            })?;
            let availability = if listed {
                parse_instrument_availability(&market.market_availability, observation)?
            } else {
                InstrumentAvailability::Halted
            };
            (instrument_status, availability)
        } else {
            (
                parse_instrument_status(&market.market_status, observation)?,
                parse_instrument_availability(&market.market_availability, observation)?,
            )
        };

        let status = company_lifecycle_terminal_status(
            instrument_id,
            instrument_status,
            availability,
            runtime
                .positions()
                .lots(account_id)
                .iter()
                .map(|lot| (lot.instrument_id(), lot.signed_quantity())),
            runtime
                .orders()
                .snapshot()
                .orders()
                .iter()
                .filter(|order| order.account_id() == account_id)
                .map(|order| (order.instrument_id(), !order.status().is_terminal())),
        )
        .map_err(|error| lifecycle_failure(error, observation))?;
        result.push(lifecycle_terminal_status_view(status));
    }
    Ok(result)
}

fn lifecycle_terminal_status_view(
    status: CompanyLifecycleTerminalStatusV1,
) -> LifecycleTerminalStatusView {
    LifecycleTerminalStatusView {
        instrument_id: status.instrument_id().to_owned(),
        instrument_status: status.instrument_status().persisted_name(),
        availability: status.availability().persisted_name(),
        position_units: status.position_units(),
        active_order_count: status.active_order_count(),
        normally_tradable: status.normally_tradable(),
        termination_pending: status.termination_pending(),
        has_residual_position: status.has_residual_position(),
        blocked_by_active_orders: status.blocked_by_active_orders(),
        cash_settlement_ready: status.cash_settlement_ready(),
        no_residual_position: status.no_residual_position(),
        settled: status.settled(),
    }
}

fn company_lifecycle_status(
    value: &str,
    observation: &Observation,
) -> Result<InstrumentStatus, LiveFailure> {
    match value {
        "ACTIVE" => Ok(InstrumentStatus::Active),
        "SUSPENDED" => Ok(InstrumentStatus::Suspended),
        "DELIST_PENDING" => Ok(InstrumentStatus::DelistPending),
        "SETTLED" => Ok(InstrumentStatus::Settled),
        _ => Err(
            LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
                .diagnostic_with("unknown company lifecycle value"),
        ),
    }
}

fn parse_instrument_status(
    value: &str,
    observation: &Observation,
) -> Result<InstrumentStatus, LiveFailure> {
    InstrumentStatus::from_persisted_name(value).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
            .diagnostic_with("unknown market status value")
    })
}

fn parse_instrument_availability(
    value: &str,
    observation: &Observation,
) -> Result<InstrumentAvailability, LiveFailure> {
    InstrumentAvailability::from_persisted_name(value).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
            .diagnostic_with("unknown market availability value")
    })
}

fn lifecycle_failure(
    error: CompanyLifecycleTerminalStatusErrorV1,
    observation: &Observation,
) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-LIFECYCLE-INVALID", observation.clone())
        .diagnostic_with(format!("{error:?}"))
}

fn unrealized_pnl_summary_view(summary: AccountPnlSummaryV1) -> UnrealizedPnlSummaryView {
    UnrealizedPnlSummaryView {
        positions: summary.positions().iter().map(position_view).collect(),
        total_unrealized_pnl_minor_units: summary.total_unrealized_pnl_minor_units(),
        total_cost_basis_minor_units: summary.total_cost_basis_minor_units(),
        direction: summary.direction().persisted_name(),
        complete: summary.is_complete(),
        return_percent_text: summary.return_percent_text().to_owned(),
    }
}

fn position_view(position: &AccountPnlPositionV1) -> UnrealizedPnlPositionView {
    UnrealizedPnlPositionView {
        instrument_id: position.instrument_id().to_owned(),
        signed_units: position.signed_units(),
        signed_cost_minor_units: position.signed_cost_minor_units(),
        last_mark_raw: position.last_mark_raw(),
        market_value_minor_units: position.market_value_minor_units(),
        unrealized_pnl_minor_units: position.unrealized_pnl_minor_units(),
        complete: position.is_complete(),
    }
}

fn ledger_events_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    observation: &Observation,
) -> Result<Vec<AccountLedgerEventView>, LiveFailure> {
    // 成交与账本必须使用同一套闭市基准日映射；把基准日提到循环外，既消除闭市哨兵下溢，
    // 也避免长账本为每笔交易重复计算会话起始日。
    let ledger_day_base = ledger_day_base(market, observation)?;
    let current_ledger_tick = market.ledger_tick();
    let ticks_per_day = market.ticks_per_day();
    let transactions = runtime
        .recent_ledger_transactions(account_id, usize::MAX)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-ACCOUNT-LEDGER", observation.clone())
                .diagnostic_with(error.to_string())
        })?;
    let mut events = transactions
        .into_iter()
        .map(|transaction| {
            ledger_event_view(
                transaction,
                ledger_day_base,
                current_ledger_tick,
                ticks_per_day,
                observation,
            )
        })
        .collect::<Result<Vec<_>, _>>()?;
    events.sort_by(|left, right| {
        right
            .game_day
            .cmp(&left.game_day)
            .then_with(|| right.transaction_tick.cmp(&left.transaction_tick))
            .then_with(|| right.event_id.cmp(&left.event_id))
    });
    Ok(events)
}

/// 按游戏日聚合账本事件，输出日历可消费的已实现盈亏、股息、费用与净额。
///
/// <p>只汇总已提交账本投影，不在 ABI 中推断未实现盈亏；所有金额累加使用 checked 运算，
/// 溢出时整份投影失败关闭。结果按 `game_day` 升序排列，重复调用保持稳定。
fn daily_history_view(
    events: &[AccountLedgerEventView],
    observation: &Observation,
) -> Result<Vec<AccountDailyHistoryEntryView>, LiveFailure> {
    let mut by_day = BTreeMap::<i64, AccountDailyHistoryEntryView>::new();
    for event in events {
        let entry = by_day
            .entry(event.game_day)
            .or_insert(AccountDailyHistoryEntryView {
                game_day: event.game_day,
                realized_pnl_minor_delta: 0,
                dividend_income_minor_delta: 0,
                expense_minor_delta: 0,
                net_pnl_minor_delta: 0,
                event_count: 0,
            });
        checked_accumulate(
            &mut entry.realized_pnl_minor_delta,
            event.realized_pnl_minor_delta,
            0,
            observation,
        )?;
        checked_accumulate(
            &mut entry.dividend_income_minor_delta,
            event.dividend_income_minor_delta,
            0,
            observation,
        )?;
        checked_accumulate(
            &mut entry.expense_minor_delta,
            event.expense_minor_delta,
            0,
            observation,
        )?;
        checked_accumulate(&mut entry.event_count, 1, 0, observation)?;
    }
    // BTreeMap 的 into_values 已按 game_day 升序，直接物化即可避免多余的键值解构。
    let mut result = by_day.into_values().collect::<Vec<_>>();
    for entry in &mut result {
        let mut net = 0_i64;
        checked_accumulate(&mut net, entry.realized_pnl_minor_delta, 0, observation)?;
        checked_accumulate(&mut net, entry.dividend_income_minor_delta, 0, observation)?;
        checked_accumulate(&mut net, 0, entry.expense_minor_delta, observation)?;
        entry.net_pnl_minor_delta = net;
    }
    Ok(result)
}

/// 在账本事件日汇总之上叠加日终总资产变化，供账户日历展示真实持仓盈亏。
///
/// <p>现金、负债与持仓数量都由完整已提交账本重放得到，持仓按当日官方收盘价估值；
/// 外部转入/转出与期初建账不计入投资盈亏，避免充值或提现被误报成日历收益。
fn daily_asset_history_view(
    market: LiveMarketViewV1<'_>,
    transactions: &[&LedgerTransaction],
    base_entries: Vec<AccountDailyHistoryEntryView>,
    observation: &Observation,
) -> Result<Vec<AccountDailyHistoryEntryView>, LiveFailure> {
    if transactions.is_empty() {
        return Ok(base_entries);
    }
    let ledger_day_base = ledger_day_base(market, observation)?;
    let current_tick = market.ledger_tick();
    let ticks_per_day = market.ticks_per_day();
    let end_day = checked_history_day(
        event_game_day(
            ledger_day_base,
            current_tick,
            current_tick,
            ticks_per_day,
            observation,
        )?,
        observation,
    )?;
    let mut ordered = Vec::with_capacity(transactions.len());
    for transaction in transactions.iter().rev() {
        let game_day = checked_history_day(
            event_game_day(
                ledger_day_base,
                current_tick,
                transaction.tick(),
                ticks_per_day,
                observation,
            )?,
            observation,
        )?;
        ordered.push((game_day, *transaction));
    }
    ordered
        .sort_by_key(|(day, transaction)| (*day, transaction.tick(), transaction.transaction_id()));
    let start_day = ordered
        .first()
        .map(|(day, _)| *day)
        .unwrap_or(end_day)
        .min(end_day);
    let day_count = usize::try_from(
        end_day
            .checked_sub(start_day)
            .and_then(|span| span.checked_add(1))
            .ok_or_else(|| history_failure("daily history range overflow", observation))?,
    )
    .map_err(|_| {
        history_failure(
            "daily history range exceeds addressable memory",
            observation,
        )
    })?;
    let mut by_day = BTreeMap::<i64, AccountDailyHistoryEntryView>::new();
    for entry in base_entries {
        by_day.insert(entry.game_day, entry);
    }
    for day in start_day..=end_day {
        by_day
            .entry(day)
            .or_insert_with(|| AccountDailyHistoryEntryView {
                game_day: day,
                realized_pnl_minor_delta: 0,
                dividend_income_minor_delta: 0,
                expense_minor_delta: 0,
                net_pnl_minor_delta: 0,
                event_count: 0,
            });
    }

    let mut instruments = BTreeSet::<String>::new();
    for (_, transaction) in &ordered {
        for posting in transaction.postings() {
            if matches!(
                posting.account_code(),
                AccountCode::LongPosition | AccountCode::ShortPosition
            ) {
                if let (Some(instrument), Some(_)) = (posting.instrument_id(), posting.quantity()) {
                    instruments.insert(instrument.to_owned());
                }
            }
        }
    }
    let mut closes = BTreeMap::<String, BTreeMap<i64, i64>>::new();
    for instrument in &instruments {
        let history = market
            .official_close_history()
            .history(instrument, u64::try_from(end_day).unwrap_or(0), day_count)
            .map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-MARKET", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
        let mut series = BTreeMap::<i64, i64>::new();
        for snapshot in history {
            series.insert(
                checked_history_day(snapshot.game_day(), observation)?,
                snapshot.official_close_raw(),
            );
        }
        if let Some(quote) = market.quote(instrument) {
            series.entry(end_day).or_insert(quote.clean_mark().raw());
        }
        closes.insert(instrument.clone(), series);
    }

    let mut cash = 0_i64;
    let mut liabilities = 0_i64;
    let mut positions = BTreeMap::<String, i64>::new();
    let mut previous_equity = None::<i64>;
    let mut transaction_index = 0_usize;
    let mut result = Vec::with_capacity(day_count);
    for day in start_day..=end_day {
        let mut external_flow = 0_i64;
        while transaction_index < ordered.len() && ordered[transaction_index].0 == day {
            let transaction = ordered[transaction_index].1;
            let mut transaction_cash_delta = 0_i64;
            for posting in transaction.postings() {
                let debit = posting.debit_amount().minor_units();
                let credit = posting.credit_amount().minor_units();
                match posting.account_code() {
                    account if account.is_cash_subaccount() => {
                        let delta = debit.checked_sub(credit).ok_or_else(|| {
                            history_failure("daily cash delta overflow", observation)
                        })?;
                        cash = cash
                            .checked_add(delta)
                            .ok_or_else(|| history_failure("daily cash overflow", observation))?;
                        transaction_cash_delta =
                            transaction_cash_delta.checked_add(delta).ok_or_else(|| {
                                history_failure("daily cash flow overflow", observation)
                            })?;
                    }
                    AccountCode::LongPosition | AccountCode::ShortPosition => {
                        if let (Some(instrument), Some(quantity)) =
                            (posting.instrument_id(), posting.quantity())
                        {
                            // 空头符号和仓位归并都使用显式 checked 运算，越界必须失败而不能静默饱和。
                            let signed_quantity = match posting.account_code() {
                                AccountCode::LongPosition if debit > 0 => quantity,
                                AccountCode::LongPosition => {
                                    quantity.checked_neg().ok_or_else(|| {
                                        history_failure("daily position overflow", observation)
                                    })?
                                }
                                AccountCode::ShortPosition if credit > 0 => {
                                    quantity.checked_neg().ok_or_else(|| {
                                        history_failure("daily position overflow", observation)
                                    })?
                                }
                                AccountCode::ShortPosition => quantity,
                                _ => 0,
                            };
                            let position = positions.entry(instrument.to_owned()).or_insert(0);
                            *position = position.checked_add(signed_quantity).ok_or_else(|| {
                                history_failure("daily position overflow", observation)
                            })?;
                        }
                    }
                    account if is_equity_liability_account(account) => {
                        let delta = credit.checked_sub(debit).ok_or_else(|| {
                            history_failure("daily liability delta overflow", observation)
                        })?;
                        liabilities = liabilities.checked_add(delta).ok_or_else(|| {
                            history_failure("daily liability overflow", observation)
                        })?;
                    }
                    _ => {}
                }
            }
            if matches!(
                transaction.kind(),
                LedgerTransactionKind::OpeningBalance
                    | LedgerTransactionKind::Deposit
                    | LedgerTransactionKind::Withdrawal
            ) {
                external_flow = external_flow
                    .checked_add(transaction_cash_delta)
                    .ok_or_else(|| history_failure("daily external flow overflow", observation))?;
            }
            // 游标仍做显式溢出检查，避免平台 usize 边界上的未定义行为。
            transaction_index = transaction_index
                .checked_add(1)
                .ok_or_else(|| history_failure("daily transaction index overflow", observation))?;
        }

        let mut position_value = 0_i64;
        for (instrument, quantity) in &positions {
            if *quantity == 0 {
                continue;
            }
            let price = closes
                .get(instrument)
                .and_then(|series| mark_price_for_day(series, day))
                .unwrap_or(0);
            let contribution = price
                .checked_mul(*quantity)
                .ok_or_else(|| history_failure("daily position valuation overflow", observation))?;
            position_value = position_value
                .checked_add(contribution)
                .ok_or_else(|| history_failure("daily position valuation overflow", observation))?;
        }
        let equity = cash
            .checked_add(position_value)
            .and_then(|value| value.checked_sub(liabilities))
            .ok_or_else(|| history_failure("daily total asset overflow", observation))?;
        let daily_change = match previous_equity {
            None => 0,
            Some(previous) => equity
                .checked_sub(previous)
                .and_then(|change| change.checked_sub(external_flow))
                .ok_or_else(|| history_failure("daily asset change overflow", observation))?,
        };
        previous_equity = Some(equity);
        if let Some(mut entry) = by_day.remove(&day) {
            entry.net_pnl_minor_delta = daily_change;
            result.push(entry);
        }
    }
    Ok(result)
}

fn checked_history_day(value: u64, observation: &Observation) -> Result<i64, LiveFailure> {
    i64::try_from(value)
        .map_err(|_| history_failure("daily history day exceeds signed long", observation))
}

fn mark_price_for_day(series: &BTreeMap<i64, i64>, day: i64) -> Option<i64> {
    series
        .get(&day)
        .copied()
        .or_else(|| series.range(..=day).next_back().map(|(_, value)| *value))
        .or_else(|| series.iter().next().map(|(_, value)| *value))
}

fn is_equity_liability_account(account: AccountCode) -> bool {
    matches!(
        account,
        AccountCode::MarginLoan
            | AccountCode::Debt
            | AccountCode::DividendPayable
            | AccountCode::AuditPayable
            | AccountCode::ForcedRefundPayable
            | AccountCode::ExternalLossPayable
            | AccountCode::InterestPayable
            | AccountCode::BorrowFeePayable
            | AccountCode::FinancingFeePayable
            | AccountCode::SettlementPayable
            | AccountCode::FeePayable
            | AccountCode::FundRedemptionPayable
    )
}

fn history_failure(message: &str, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone()).diagnostic_with(message)
}

fn ledger_event_view(
    transaction: &LedgerTransaction,
    ledger_day_base: u64,
    current_tick: u64,
    ticks_per_day: u32,
    observation: &Observation,
) -> Result<AccountLedgerEventView, LiveFailure> {
    let mut cash_minor_delta = 0_i64;
    let mut cash_free_minor_delta = 0_i64;
    let mut margin_loan_minor_delta = 0_i64;
    let mut debt_minor_delta = 0_i64;
    let mut realized_pnl_minor_delta = 0_i64;
    let mut dividend_income_minor_delta = 0_i64;
    let mut expense_minor_delta = 0_i64;
    let mut instruments = BTreeSet::<(String, Option<i64>)>::new();

    for posting in transaction.postings() {
        let debit = posting.debit_amount().minor_units();
        let credit = posting.credit_amount().minor_units();
        match posting.account_code() {
            account if account.is_cash_subaccount() => {
                checked_accumulate(&mut cash_minor_delta, debit, credit, observation)?;
                if account == AccountCode::CashFree {
                    checked_accumulate(&mut cash_free_minor_delta, debit, credit, observation)?;
                }
            }
            AccountCode::MarginLoan => {
                checked_accumulate(&mut margin_loan_minor_delta, credit, debit, observation)?;
            }
            AccountCode::Debt => {
                checked_accumulate(&mut debt_minor_delta, credit, debit, observation)?;
            }
            AccountCode::RealizedPnl => {
                checked_accumulate(&mut realized_pnl_minor_delta, credit, debit, observation)?;
            }
            AccountCode::DividendIncome => {
                checked_accumulate(&mut dividend_income_minor_delta, credit, debit, observation)?;
            }
            account if is_expense_account(account) => {
                checked_accumulate(&mut expense_minor_delta, debit, credit, observation)?;
            }
            _ => {}
        }
        if let Some(instrument_id) = posting.instrument_id() {
            instruments.insert((instrument_id.to_owned(), posting.quantity()));
        }
    }

    let (instrument_id, quantity_units) = if instruments.len() == 1 {
        instruments
            .into_iter()
            .next()
            .map(|(instrument_id, quantity)| (Some(instrument_id), quantity))
            .unwrap_or((None, None))
    } else {
        (None, None)
    };
    let game_day = event_game_day(
        ledger_day_base,
        current_tick,
        transaction.tick(),
        ticks_per_day,
        observation,
    )?;
    Ok(AccountLedgerEventView {
        event_id: transaction.transaction_id().to_owned(),
        kind: transaction.kind().persisted_name(),
        game_day: checked_long(game_day, "gameDay", observation)?,
        transaction_tick: checked_local_tick(
            transaction.tick(),
            ticks_per_day,
            "transactionTick",
            observation,
        )?,
        instrument_id,
        quantity_units,
        cash_minor_delta,
        cash_free_minor_delta,
        margin_loan_minor_delta,
        debt_minor_delta,
        realized_pnl_minor_delta,
        dividend_income_minor_delta,
        expense_minor_delta,
    })
}

fn checked_accumulate(
    total: &mut i64,
    positive: i64,
    negative: i64,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    let delta = positive
        .checked_sub(negative)
        .ok_or_else(|| LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone()))?;
    *total = total
        .checked_add(delta)
        .ok_or_else(|| LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone()))?;
    Ok(())
}

fn is_expense_account(account: AccountCode) -> bool {
    matches!(
        account,
        AccountCode::FeeExpense
            | AccountCode::InterestExpense
            | AccountCode::BorrowFeeExpense
            | AccountCode::FinancingFeeExpense
            | AccountCode::DividendExpense
    )
}

fn cash_buckets_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    account_id: &str,
    observation: &Observation,
) -> Result<CashBucketsView, LiveFailure> {
    let buckets = runtime.cash_buckets(account_id).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-ACCOUNT-LEDGER", observation.clone())
            .diagnostic_with(error.to_string())
    })?;
    let total = buckets.iter().try_fold(Money::zero(), |total, bucket| {
        total.checked_add(*bucket).map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                .diagnostic_with(error.to_string())
        })
    })?;
    let ledger_version = runtime
        .ledger_partition_version(account_id)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-ACCOUNT-LEDGER", observation.clone())
                .diagnostic_with(error.to_string())
        })?;
    let ledger_hash = runtime.ledger_partition_hash(account_id).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-ACCOUNT-LEDGER", observation.clone())
            .diagnostic_with(error.to_string())
    })?;
    Ok(CashBucketsView {
        free_minor_units: buckets[0].minor_units(),
        reserved_order_minor_units: buckets[1].minor_units(),
        restricted_short_minor_units: buckets[2].minor_units(),
        settlement_holdback_minor_units: buckets[3].minor_units(),
        payable_reserve_minor_units: buckets[4].minor_units(),
        total_minor_units: total.minor_units(),
        ledger_version,
        ledger_hash,
    })
}

fn positions_view(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    observation: &Observation,
) -> Result<Vec<AccountPositionView>, LiveFailure> {
    let mut by_instrument = BTreeMap::<String, Vec<LotView>>::new();
    for lot in runtime.positions().lots(account_id) {
        let opened_tick = lot.opened_tick();
        by_instrument
            .entry(lot.instrument_id().to_owned())
            .or_default()
            .push(LotView {
                lot_id: lot.lot_id().to_owned(),
                instrument_id: lot.instrument_id().to_owned(),
                signed_quantity_units: checked_long(
                    lot.signed_quantity(),
                    "signedQuantity",
                    observation,
                )?,
                opened_tick: checked_local_tick(
                    opened_tick,
                    market.ticks_per_day(),
                    "openedTick",
                    observation,
                )?,
                cost_per_unit_minor_units: lot.cost_per_unit().minor_units(),
                source_fill_id: lot.source_fill_id().to_owned(),
            });
    }
    let mut result = Vec::with_capacity(by_instrument.len());
    for (instrument_id, mut lots) in by_instrument {
        lots.sort_by(|left, right| {
            left.opened_tick
                .cmp(&right.opened_tick)
                .then_with(|| left.lot_id.cmp(&right.lot_id))
        });
        let mut quantity = 0_i64;
        let mut cost = 0_i64;
        for lot in &lots {
            quantity = quantity
                .checked_add(lot.signed_quantity_units)
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                })?;
            let lot_cost = lot
                .cost_per_unit_minor_units
                .checked_mul(lot.signed_quantity_units)
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                })?;
            cost = cost.checked_add(lot_cost).ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
            })?;
        }
        result.push(AccountPositionView {
            instrument_id,
            quantity_units: quantity,
            cost_minor_units: cost,
            lots,
        });
    }
    Ok(result)
}

fn read_failure(code: &'static str, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone())
}

// @sxb-wire-bindings-begin live_runtime_account_snapshot.rs
#[path = "wire_generated/live_runtime_account_snapshot.rs"]
mod _sxb_wire_generated_live_runtime_account_snapshot;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_account_snapshot::*;
// @sxb-wire-bindings-end live_runtime_account_snapshot.rs

#[cfg(test)]
mod daily_history_tests {
    use super::*;

    fn observation() -> Observation {
        Observation {
            sequence: 1,
            generation: "gen-test".to_owned(),
            day_id: 10,
            tick: 100,
            ledger_tick: 100,
            state_hash: "00".repeat(32),
        }
    }

    fn event(
        event_id: &str,
        game_day: i64,
        realized: i64,
        dividend: i64,
        expense: i64,
    ) -> AccountLedgerEventView {
        AccountLedgerEventView {
            event_id: event_id.to_owned(),
            kind: "TRADE",
            game_day,
            transaction_tick: 0,
            instrument_id: None,
            quantity_units: None,
            cash_minor_delta: 0,
            cash_free_minor_delta: 0,
            margin_loan_minor_delta: 0,
            debt_minor_delta: 0,
            realized_pnl_minor_delta: realized,
            dividend_income_minor_delta: dividend,
            expense_minor_delta: expense,
        }
    }

    #[test]
    fn aggregates_events_by_game_day_in_ascending_order() {
        let events = vec![
            event("e5", 5, 100, 20, 10),
            event("e4", 4, -30, 0, 5),
            event("e3", 5, 50, 40, 2),
        ];
        let history = match daily_history_view(&events, &observation()) {
            Ok(value) => value,
            Err(failure) => panic!("history failed: {}", failure.code),
        };
        assert_eq!(history.len(), 2);
        assert_eq!(history[0].game_day, 4);
        assert_eq!(history[0].realized_pnl_minor_delta, -30);
        assert_eq!(history[0].expense_minor_delta, 5);
        assert_eq!(history[0].net_pnl_minor_delta, -35);
        assert_eq!(history[0].event_count, 1);
        assert_eq!(history[1].game_day, 5);
        assert_eq!(history[1].realized_pnl_minor_delta, 150);
        assert_eq!(history[1].dividend_income_minor_delta, 60);
        assert_eq!(history[1].expense_minor_delta, 12);
        assert_eq!(history[1].net_pnl_minor_delta, 198);
        assert_eq!(history[1].event_count, 2);
    }

    #[test]
    fn overflow_fails_closed_instead_of_saturating() {
        let events = vec![event("a", 1, i64::MAX, 0, 0), event("b", 1, 1, 0, 0)];
        let failure = match daily_history_view(&events, &observation()) {
            Err(failure) => failure,
            Ok(_) => panic!("expected overflow failure"),
        };
        assert_eq!(failure.code, "SXB-LIVE-OVERFLOW");
    }
}
