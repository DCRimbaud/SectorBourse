//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_handle.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   维护各 live runtime handle 的注册表、所属线程、sequence、快照和预览/提交/撤单/tick/
//!   外部钱包账本、终止结算、影子保证金容量、借券读取/召回/强制买券/日费计提、债务偿还、
//!   空头开仓和回补命令分派，以及产品目录安装/读取/观测/指数定义替换和当前商品合约派生读取。
//!   商品报价快照安装、读取和主线程观测也由该 handle 统一栅栏发布。ABI32 商品现金
//!   preview/open/close/mark/expiry/read-book 使用同一 handle 的 catalog/quotes 构造 evidence。
//!   ABI34 增加小型 day-consumed 投影读取，避免 Java 在每次报价同步前解析完整快照。
//!   ABI35 增加 Rust 绑定日消耗的外部报价、原子 tick+报价提交和账本交易存在性轻量读取。
//!   ABI36 增加逐单保证金杠杆、保证金多头经济预览和随订单快照持久化的融资费率。
//!   ABI37 在账户快照内增加有界账本流水投影，供玩家查看存取款、分红、利息和费用历史。
//!   ABI38 将账户快照证据改为 committed state hash，不再每次读取编码完整 canonical JSON。
//!   ABI39 增加无状态公司目录 HISTORY 重键值型入口。
//!   ABI40 增加公司参考价、估值缺口与单日收敛的严格只读投影。
//!   股票订单、撤单和账户读回在 ABI 边界转换日 local tick 与内部全局单调 tick。
//!   核心 runtime、产品目录、商品报价、基金与分红统一收进一个 committed 候选；任何写入都
//!   先克隆整组状态、重算跨域哈希，再由唯一 commit 函数发布 sequence 与 state hash；
//!   RESTORE 在创建 handle 前一次重建并交叉校验全部五域；市场 tick 的外部报价、基金服务
//!   时钟和分红服务日也进入同一个 committed 候选。
//!   终止回执的账本交易由 Rust 权威值投影为 camelCase `ledgerTransaction` 对象，金额保持
//!   minor units、数量保持 units，可选字段显式为 null；Java 不解析规范交易 JSON 或重算哈希。
//!
//! 边界与不变量：
//!   同一 handle 只能由创建线程使用；generation/sequence 栅栏、关闭墓碑、close 和 panic
//!   必须失败关闭，不能发布半响应。
//!
//! 已知风险：
//!   活动句柄数量只受进程内存约束，已分配但不再活动的句柄由单调高水位识别为关闭；跨线程
//!   调用只能返回稳定错误，不能替代 Java 平台对象生命周期。
//!
//! 最近修改：2027-01-02
//! SXB-RUST-FILE-HEADER:END
#[path = "live_runtime_account_snapshot.rs"]
mod account_snapshot;
#[path = "live_runtime_borrow.rs"]
mod borrow;
#[path = "live_runtime_cash_sellable_quantity.rs"]
mod cash_sellable_quantity;
#[path = "live_committed_snapshot.rs"]
mod committed_snapshot;
#[path = "live_runtime_committed_stock_risk.rs"]
mod committed_stock_risk;
#[path = "live_runtime_commodities.rs"]
mod commodities;
#[path = "live_runtime_company_catalog_candidate.rs"]
mod company_catalog_candidate;
#[path = "live_runtime_company_catalog_instrument_eligibility.rs"]
mod company_catalog_instrument_eligibility;
#[path = "live_runtime_company_catalog_lifecycle_migration.rs"]
mod company_catalog_lifecycle_migration;
#[path = "live_runtime_company_catalog_sync.rs"]
mod company_catalog_sync;
#[path = "live_runtime_company_day.rs"]
pub(crate) mod company_day;
#[path = "live_runtime_company_economy_equity_closure.rs"]
mod company_economy_equity_closure;
#[path = "live_runtime_company_lifecycle.rs"]
mod company_lifecycle;
#[path = "live_runtime_company_news_archive.rs"]
mod company_news_archive;
#[path = "live_runtime_company_news_projection.rs"]
mod company_news_projection;
#[path = "live_runtime_company_rekey.rs"]
mod company_rekey;
#[path = "live_runtime_company_valuation.rs"]
mod company_valuation;
#[path = "live_runtime_conflict_adaptation.rs"]
mod conflict_adaptation;
#[path = "live_runtime_contract_closure.rs"]
mod contract_closure;
#[path = "live_runtime_credit_amount_format.rs"]
mod credit_amount_format;
#[path = "live_runtime_day_end.rs"]
mod day_end;
#[path = "live_runtime_debt.rs"]
mod debt;
#[path = "live_runtime_dividend_ui_projection.rs"]
mod dividend_ui_projection;
#[path = "live_runtime_dividend_ui_view_projection.rs"]
mod dividend_ui_view_projection;
#[path = "live_runtime_dividends.rs"]
mod dividends;
#[path = "live_runtime_economy_company_projection.rs"]
pub(crate) mod economy_company_projection;
#[path = "live_runtime_economy_metric_allocation.rs"]
mod economy_metric_allocation;
#[path = "live_runtime_economy_sector_classifier.rs"]
mod economy_sector_classifier;
#[path = "live_runtime_error_contract.rs"]
mod error_contract;
#[path = "live_runtime_fundamental_price_anchor.rs"]
mod fundamental_price_anchor;
#[path = "live_runtime_funds.rs"]
mod funds;
#[path = "live_runtime_holding_price_display.rs"]
mod holding_price_display;
#[path = "live_runtime_host_snapshot.rs"]
mod host_snapshot;
#[path = "live_runtime_host_view.rs"]
mod host_view;
#[path = "live_protocol_dispatch.rs"]
pub(crate) mod live_protocol_dispatch;
#[path = "live_runtime_market_advance.rs"]
mod market_advance;
#[path = "live_runtime_market_dataset.rs"]
mod market_dataset;
#[path = "live_runtime_market_day_open_quote.rs"]
mod market_day_open_quote;
#[path = "live_runtime_market_liquidity_bootstrap.rs"]
mod market_liquidity_bootstrap;
#[path = "live_runtime_market_order_risk.rs"]
mod market_order_risk;
#[path = "live_runtime_market_performance_period.rs"]
mod market_performance_period;
#[path = "live_runtime_market_performance_period_profile.rs"]
mod market_performance_period_profile;
#[path = "live_runtime_market_period_return.rs"]
mod market_period_return;
#[path = "live_runtime_market_price_transition.rs"]
mod market_price_transition;
#[path = "live_runtime_market_return_presentation.rs"]
mod market_return_presentation;
#[path = "live_runtime_merged_settings_json.rs"]
mod merged_settings_json;
#[path = "live_runtime_monthly_dividend_income_projection.rs"]
mod monthly_dividend_income_projection;
#[path = "live_runtime_official_close.rs"]
mod official_close;
#[path = "live_runtime_opening_balance_bootstrap.rs"]
mod opening_balance_bootstrap;
#[path = "live_runtime_order_snapshot.rs"]
mod order_snapshot;
#[path = "live_runtime_order_ticket_quantity.rs"]
mod order_ticket_quantity;
#[path = "live_runtime_participant_attribution.rs"]
mod participant_attribution;
#[path = "live_runtime_participant_day_accumulator.rs"]
mod participant_day_accumulator;
#[path = "live_runtime_participant_deterministic_signal.rs"]
mod participant_deterministic_signal;
#[path = "live_runtime_participant_flow_engine.rs"]
mod participant_flow_engine;
#[path = "live_runtime_participant_flow_policy.rs"]
mod participant_flow_policy;
#[path = "live_runtime_participant_market_day_plan.rs"]
mod participant_market_day_plan;
#[path = "live_runtime_participant_signal_selection.rs"]
mod participant_signal_selection;
#[path = "live_runtime_player_market_impact.rs"]
mod player_market_impact;
#[path = "live_runtime_player_numeric_input.rs"]
mod player_numeric_input;
#[path = "live_runtime_price_chart_trade_summary_projection.rs"]
mod price_chart_trade_summary_projection;
#[path = "live_runtime_price_direction_color.rs"]
mod price_direction_color;
#[path = "live_runtime_product_index_definition_planner.rs"]
mod product_index_definition_planner;
#[path = "live_runtime_product_quotes.rs"]
mod product_quotes;
#[path = "live_runtime_public_events.rs"]
mod public_events;
#[path = "live_runtime_public_market_signal_interpreter.rs"]
mod public_market_signal_interpreter;
#[path = "live_runtime_public_market_signal_sources.rs"]
pub(crate) mod public_market_signal_sources;
#[path = "live_runtime_read_view.rs"]
mod read_view;
#[path = "live_runtime_risk.rs"]
mod risk;
#[path = "live_runtime_risk_event_timeline_projection.rs"]
mod risk_event_timeline_projection;
#[path = "live_runtime_session_market.rs"]
mod session_market;
#[path = "live_runtime_session_presenter.rs"]
mod session_presenter;
#[path = "live_runtime_session_workstation.rs"]
mod session_workstation;
#[path = "live_runtime_short.rs"]
mod short;
#[path = "live_runtime_stock_liquidation_price.rs"]
mod stock_liquidation_price;
#[path = "live_runtime_terminal_acceptance_report.rs"]
mod terminal_acceptance_report;
#[path = "live_runtime_terminal_display_settings_policy.rs"]
mod terminal_display_settings_policy;
#[path = "live_runtime_termination.rs"]
mod termination;
#[path = "live_runtime_wallet_observation.rs"]
mod wallet_observation;
#[path = "live_runtime_wallet_short_transaction.rs"]
mod wallet_short_transaction;

use crate::live_protocol_result_models::{
    CurrentCommodityContractsResultModel, DayConsumedEntryModel, DayConsumedResultModel,
    MarginCapacityEntryModel, MarginCapacityMutationResultModel, MarginLongPreviewModel,
    OrderCommandResultModel, OrderPreviewResultModel, ProductCatalogMutationResultModel,
    TerminationSettlementResultModel, TransactionStatusResultModel,
};
use crate::live_runtime_ledger_wire::LedgerTransactionWireV1;
#[cfg(test)]
use crate::live_runtime_operation_context::{
    current_response_view, enter, extract_request, OperationContextView,
};
#[cfg(test)]
pub(super) use borrow::{accrue_borrow_fee, execute_buy_in, read_borrow_pools, recall_borrow};
#[cfg(test)]
pub(crate) use cash_sellable_quantity::sellable_json as cash_sellable_long_units_json;
#[cfg(test)]
pub(crate) use committed_snapshot::{export_committed_snapshot, restore_committed_snapshot};
#[cfg(test)]
pub(crate) use committed_stock_risk::evaluate_committed_stock_risk_json;
#[cfg(test)]
pub(super) use commodities::{
    close_commodity_position, mark_commodity_contracts, open_commodity_position,
    preview_commodity_order, read_commodity_book, settle_commodity_expiry,
};
#[cfg(test)]
pub(crate) use company_catalog_candidate::project_json as project_company_candidates_json;
#[cfg(test)]
pub(crate) use company_catalog_instrument_eligibility::project_json as project_company_catalog_eligibility_json;
#[cfg(test)]
pub(crate) use company_catalog_lifecycle_migration::evaluate_json as migrate_company_catalog_lifecycle_json;
#[cfg(test)]
pub(crate) use company_day::observe_company_day;
#[cfg(test)]
pub(crate) use company_lifecycle::{company_lifecycle_command, read_company_lifecycle_snapshot};
#[cfg(test)]
pub(crate) use company_news_projection::{
    project_condition_rows_json as project_company_condition_news_rows_json,
    project_feed_json as project_company_news_feed_json,
};
#[cfg(test)]
pub(crate) use company_rekey::rekey_company_catalog_history;
#[cfg(test)]
pub(crate) use conflict_adaptation::project_json as project_conflict_adaptation_json;
#[cfg(test)]
pub(crate) use credit_amount_format::format_json;
#[cfg(test)]
pub(super) use debt::repay_debt;
#[cfg(test)]
pub(crate) use dividend_ui_projection::project_json as project_dividend_ui_json;
#[cfg(test)]
pub(crate) use dividend_ui_view_projection::project_json as project_dividend_ui_view_json;
#[cfg(test)]
pub(super) use dividends::{dividend_command, read_dividend_snapshot, read_dividend_view};
#[cfg(test)]
pub(crate) use economy_company_projection::evaluate_json as project_economy_company_json;
#[cfg(test)]
pub(crate) use economy_metric_allocation::allocate_json as allocate_economy_metric_json;
#[cfg(test)]
pub(crate) use economy_sector_classifier::classify_json as classify_economy_sectors_json;
use error_contract::attach_error_contract;
#[cfg(test)]
pub(crate) use fundamental_price_anchor::converge_fundamental_price_json;
#[cfg(test)]
pub(super) use funds::{fund_command, read_fund_snapshot, read_fund_view};
#[cfg(test)]
pub(crate) use holding_price_display::format_json as format_holding_price_json;
#[cfg(test)]
pub(crate) use market_advance::advance_market_session;
#[cfg(test)]
pub(crate) use market_day_open_quote::evaluate_json as calculate_market_day_open_quote_json;
#[cfg(test)]
pub(crate) use market_liquidity_bootstrap::calculate_json as calculate_market_liquidity_bootstrap_json;
#[cfg(test)]
pub(crate) use market_performance_period::project_json as project_market_performance_period_json;
#[cfg(test)]
pub(crate) use market_performance_period_profile::project_profile_json as project_market_performance_period_profile_json;
#[cfg(test)]
pub(crate) use market_period_return::reference_price_json;
#[cfg(test)]
pub(crate) use market_price_transition::evaluate_json as transition_market_price_json;
#[cfg(test)]
pub(crate) use market_return_presentation::project_json as project_market_return_presentation_json;
#[cfg(test)]
pub(crate) use monthly_dividend_income_projection::project_json as project_monthly_dividend_income_json;
#[cfg(test)]
pub(crate) use order_ticket_quantity::project_json as project_order_ticket_quantity_json;
#[cfg(test)]
pub(crate) use participant_attribution::project_json as project_participant_attribution_json;
#[cfg(test)]
pub(crate) use participant_day_accumulator::accumulate_json as accumulate_participant_day_json;
#[cfg(test)]
pub(crate) use participant_deterministic_signal::project_json as project_participant_signal_json;
#[cfg(test)]
pub(crate) use participant_flow_engine::project_json as project_participant_flow_json;
#[cfg(test)]
pub(crate) use participant_flow_policy::default_json as default_participant_flow_policy_json;
#[cfg(test)]
pub(crate) use participant_market_day_plan::prepare_json as prepare_participant_market_day_plan_json;
#[cfg(test)]
pub(crate) use participant_signal_selection::select_json as select_participant_market_signals_json;
#[cfg(test)]
pub(crate) use player_market_impact::project_json as project_player_market_impact_json;
#[cfg(test)]
pub(crate) use player_numeric_input::parse_json as parse_player_numeric_input_json;
#[cfg(test)]
pub(crate) use price_chart_trade_summary_projection::project_json as project_price_chart_trade_summary_json;
#[cfg(test)]
pub(crate) use price_direction_color::parse_convention_json;
#[cfg(test)]
pub(crate) use product_index_definition_planner::plan_json as plan_product_indices_json;
#[cfg(test)]
pub(super) use product_quotes::{
    install_product_quotes, observe_product_quotes, read_product_index_levels,
    read_product_quote_snapshot, read_product_quotes,
};
#[cfg(test)]
pub(super) use public_events::{read_pending_public_events, record_public_event};
#[cfg(test)]
pub(crate) use public_market_signal_interpreter::interpret_json as interpret_public_market_signal_json;
#[cfg(test)]
pub(crate) use public_market_signal_sources::adapt_json as adapt_public_market_signal_sources_json;
#[cfg(test)]
pub(crate) use risk_event_timeline_projection::project_json as project_risk_event_timeline_json;
#[cfg(test)]
pub(super) use short::preview_open_short;
use short::preview_open_short_live_typed;
#[cfg(test)]
pub(crate) use stock_liquidation_price::estimate_json as estimate_stock_liquidation_price_json;
#[cfg(test)]
pub(crate) use terminal_acceptance_report::{normalize_check_json, project_report_json};
#[cfg(test)]
pub(crate) use terminal_display_settings_policy::resolve_json as resolve_terminal_display_settings_json;
#[cfg(test)]
pub(crate) use termination::{
    execute_npc_termination, read_termination_state, termination_command,
};
#[cfg(test)]
pub(crate) use wallet_short_transaction::wallet_short_transaction;

use serde::{Deserialize, Deserializer, Serialize};
#[cfg(test)]
use serde_json::value::RawValue;
#[cfg(test)]
use serde_json::{json, Value};
#[cfg(test)]
use std::cell::RefCell;
use std::collections::BTreeMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use std::thread::{self, ThreadId};
#[cfg(test)]
use sxb_application::{
    decode_host_runtime_bootstrap_json, decode_live_cash_stock_snapshot, decode_live_market_state,
    encode_live_cash_stock_snapshot_binary, encode_live_market_state,
    encode_live_market_state_binary,
};
use sxb_application::{
    decode_host_runtime_bootstrap_protocol,
    decode_live_market_state_binary_with_state_hash_candidates, live_committed_state_hash_v3,
    live_committed_state_hash_v4, live_committed_state_hash_v5,
    pending_public_events::PublicEventStoreV1, validate_live_market_side_domain_clock_state,
    CampaignStartConfigurationV1, HostRuntimeBootstrapResultV1, LiveCashStockRuntimeV1,
    LiveMarketSideDomainStateV1, LiveMarketStateV1, LiveMarketViewV1, LiveOrderPreviewV1,
    LiveRuntimeError, LiveRuntimeErrorCode, LiveTerminationSettlementCommandV1,
    LiveTerminationSettlementReceiptV1, WalletShortTransactionOwnerV1,
};
#[cfg(test)]
use sxb_corporate::{
    decode_company_catalog, decode_company_day_snapshot, decode_company_lifecycle_snapshot,
    decode_dividend_runtime_snapshot, encode_company_catalog, encode_company_catalog_binary,
    encode_company_day_snapshot, encode_company_lifecycle_snapshot,
    encode_dividend_runtime_snapshot,
};
use sxb_corporate::{
    decode_company_catalog_binary, decode_company_day_snapshot_binary_with_state_hash_candidates,
    decode_dividend_runtime_snapshot_binary, encode_company_day_snapshot_binary,
    encode_company_lifecycle_snapshot_binary, encode_dividend_runtime_snapshot_binary,
    encode_industry_disruption_ledger_binary, CompanyDayDomainV1, CompanyDaySnapshotV1,
    CompanySettlementCandidateV1, DividendRuntimeOwnerV1,
};
#[cfg(test)]
use sxb_funds::{decode_fund_runtime_snapshot, encode_fund_runtime_snapshot};
use sxb_funds::{decode_fund_runtime_snapshot_binary, encode_fund_runtime_snapshot_binary};
#[cfg(test)]
use sxb_ledger::decode_transaction_json;
use sxb_ledger::{decode_transaction_binary, CommitResult};
use sxb_orders::{
    AdvancedOrderKindV1, AdvancedOrderSpecV1, OrderCancelCommandV1, OrderCommandStatus,
    OrderEventV1, OrderFillPolicy, OrderReasonCode, OrderSide, OrderStatus,
    OrderSubmissionCommandV1, OrderType, OrderV2, ReservationV1, TimeInForce,
    TrailingStopParametersV1,
};
#[cfg(test)]
use sxb_products::{
    decode_commodity_quotes, decode_product_catalog, encode_commodity_quotes,
    encode_product_catalog,
};
use sxb_products::{
    decode_commodity_quotes_binary, decode_product_catalog_binary, encode_commodity_quotes_binary,
    encode_product_catalog_binary, CommodityCatalogObservationV1, CommodityContractPolicyV1,
    CommodityKeyV1, CommodityListingPolicyV1, CommodityQuoteSnapshotV1, ExchangeVenuePolicyV1,
    IndexComponentV1, IndexDefinitionV1, IndexKindV1, ProductCatalogSnapshotV1, ProductCatalogV1,
};
use sxb_risk::{
    MarginCapacityEntryV1, MarginCapacityReserveStatusV1, MarginCapacitySettleStatusV1,
    ReserveRequestV1, SettleCommandV1,
};
#[cfg(test)]
use sxb_settlement::{
    decode_termination_event_snapshot, decode_termination_store_snapshot,
    encode_termination_event_snapshot, encode_termination_store_snapshot,
};
use sxb_settlement::{
    decode_termination_event_snapshot_binary, decode_termination_store_snapshot_binary,
    encode_termination_event_snapshot_binary, encode_termination_store_snapshot_binary,
    NpcTerminationWorkflowV1, TerminationEventSnapshotV1, TerminationSettlementCommandV1,
    TerminationStoreSnapshotV1,
};
use sxb_types::{
    GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps, RatePpm,
    DEFAULT_LEVERAGE_HALF_UNITS,
};

#[cfg(test)]
pub(crate) const MAX_LIVE_RUNTIME_REQUEST_BYTES: usize = 96 * 1024 * 1024;
const MAX_ACTIVE_PRODUCT_CATALOG_BYTES: usize = 64 * 1024 * 1024;
const MAX_ACTIVE_PRODUCT_QUOTE_BYTES: usize = 128 * 1024 * 1024;
const MAX_ACTIVE_FUND_RUNTIME_BYTES: usize = 64 * 1024 * 1024;
const MAX_ACTIVE_DIVIDEND_RUNTIME_BYTES: usize = 64 * 1024 * 1024;

static NEXT_HANDLE_ID: AtomicU64 = AtomicU64::new(1);
static NEXT_HANDLE_LEASE_TOKEN: AtomicU64 = AtomicU64::new(1);
static REGISTRY: OnceLock<Mutex<BTreeMap<u64, HandleSlot>>> = OnceLock::new();
static PRODUCT_CATALOGS: OnceLock<Mutex<BTreeMap<String, Weak<SharedProductCatalog>>>> =
    OnceLock::new();
#[cfg(test)]
pub(super) static LIVE_RUNTIME_TEST_LOCK: Mutex<()> = Mutex::new(());

#[derive(Clone)]
struct LiveCommittedStateV1 {
    runtime: LiveCashStockRuntimeV1,
    market: Arc<LiveMarketStateV1>,
    primary_instrument_id: Option<String>,
    bootstrap_hash: Option<String>,
    product_catalog: Option<Arc<SharedProductCatalog>>,
    product_quotes: Option<Arc<SharedProductQuoteSnapshot>>,
    fund_runtime: Option<Arc<SharedFundRuntime>>,
    dividend_runtime: Option<Arc<SharedDividendRuntime>>,
    company_day: Option<Arc<SharedCompanyDayDomain>>,
    campaign_start_configuration: Option<CampaignStartConfigurationV1>,
    termination_events: Option<Arc<SharedTerminationEvents>>,
    termination_store: Option<Arc<SharedTerminationWorkflow>>,
    public_events: Option<Arc<PublicEventStoreV1>>,
}

impl LiveCommittedStateV1 {
    fn state_hash(&self) -> Result<String, LiveFailure> {
        let runtime_state_hash = self
            .runtime
            .state_hash()
            .map_err(|error| runtime_failure(error, None))?;
        self.state_hash_for_runtime_hash(&runtime_state_hash)
    }

    fn state_hash_for_runtime_hash(&self, runtime_state_hash: &str) -> Result<String, LiveFailure> {
        let company_lifecycle = self
            .company_day
            .as_deref()
            .map(SharedCompanyDayDomain::committed_state_hash);
        self.state_hash_with_components(
            runtime_state_hash,
            self.market.state_hash(),
            company_lifecycle,
        )
    }

    fn state_hash_candidates_for_runtime_hash(
        &self,
        runtime_state_hash: &str,
        market_state_hash_candidates: &[String],
        company_state_hash_candidates: Option<&[String]>,
    ) -> Result<Vec<String>, LiveFailure> {
        let fallback_company = self
            .company_day
            .as_deref()
            .map(|value| vec![value.committed_state_hash().to_owned()]);
        let company_candidates = match (company_state_hash_candidates, fallback_company.as_deref())
        {
            (Some(candidates), _) => Some(candidates),
            (None, Some(candidates)) => Some(candidates),
            (None, None) => None,
        };
        let mut candidates = Vec::new();
        for market_hash in market_state_hash_candidates {
            match company_candidates {
                Some(company_hashes) => {
                    for company_hash in company_hashes {
                        candidates.push(self.state_hash_with_components(
                            runtime_state_hash,
                            market_hash,
                            Some(company_hash.as_str()),
                        )?);
                    }
                }
                None => candidates.push(self.state_hash_with_components(
                    runtime_state_hash,
                    market_hash,
                    None,
                )?),
            }
        }
        Ok(candidates)
    }

    fn state_hash_with_components(
        &self,
        runtime_state_hash: &str,
        market_state_hash: &str,
        company_lifecycle: Option<&str>,
    ) -> Result<String, LiveFailure> {
        let product_catalog = self
            .product_catalog
            .as_deref()
            .map(|value| value.snapshot.state_hash());
        let product_quotes = self
            .product_quotes
            .as_deref()
            .map(|value| value.snapshot.registry().state_hash());
        let fund_runtime = self
            .fund_runtime
            .as_deref()
            .map(|value| value.owner.state_hash());
        let dividend_runtime = self
            .dividend_runtime
            .as_deref()
            .map(|value| value.owner.state_hash());
        let termination_events = self
            .termination_events
            .as_deref()
            .map(|value| value.snapshot.state_hash());
        let termination_store = self
            .termination_store
            .as_deref()
            .map(|value| value.workflow.store_snapshot().state_hash());
        let public_events = self
            .public_events
            .as_deref()
            .map(PublicEventStoreV1::state_hash);
        let result = if let Some(public_events) = public_events {
            live_committed_state_hash_v5(
                runtime_state_hash,
                market_state_hash,
                self.primary_instrument_id.as_deref(),
                self.bootstrap_hash.as_deref(),
                product_catalog,
                product_quotes,
                fund_runtime,
                dividend_runtime,
                company_lifecycle,
                termination_events,
                termination_store,
                self.campaign_start_configuration
                    .as_ref()
                    .map(CampaignStartConfigurationV1::state_hash),
                Some(public_events),
            )
        } else if let Some(configuration) = self.campaign_start_configuration.as_ref() {
            live_committed_state_hash_v4(
                runtime_state_hash,
                market_state_hash,
                self.primary_instrument_id.as_deref(),
                self.bootstrap_hash.as_deref(),
                product_catalog,
                product_quotes,
                fund_runtime,
                dividend_runtime,
                company_lifecycle,
                termination_events,
                termination_store,
                Some(configuration.state_hash()),
            )
        } else {
            live_committed_state_hash_v3(
                runtime_state_hash,
                market_state_hash,
                self.primary_instrument_id.as_deref(),
                self.bootstrap_hash.as_deref(),
                product_catalog,
                product_quotes,
                fund_runtime,
                dividend_runtime,
                company_lifecycle,
                termination_events,
                termination_store,
            )
        };
        result.map_err(|error| {
            LiveFailure::diagnostic("SXB-LIVE-CANONICAL", format!("committed state: {error}"))
        })
    }

    #[cfg(test)]
    fn snapshot_metadata(
        &self,
        runtime_state_hash: &str,
        committed_state_hash: &str,
    ) -> Result<Value, LiveFailure> {
        let product_catalog_json = self
            .product_catalog
            .as_deref()
            .map(|value| encode_product_catalog(value.snapshot.catalog()))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-CATALOG",
                    format!("committed snapshot catalog: {error}"),
                )
            })?;
        let product_quote_json = self
            .product_quotes
            .as_deref()
            .map(|value| encode_commodity_quotes(&value.snapshot))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    format!("committed snapshot quotes: {error}"),
                )
            })?;
        let fund_runtime_json = self
            .fund_runtime
            .as_deref()
            .map(|value| encode_fund_runtime_snapshot(&value.owner))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-FUND",
                    format!("committed snapshot fund runtime: {error}"),
                )
            })?;
        let dividend_runtime_json = self
            .dividend_runtime
            .as_deref()
            .map(|value| encode_dividend_runtime_snapshot(&value.owner))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-DIVIDEND",
                    format!("committed snapshot dividend runtime: {error}"),
                )
            })?;
        let company_day_snapshot = match self.company_day.as_deref() {
            Some(shared) => Some(shared.snapshot().map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("committed snapshot company day: {error}"),
                )
            })?),
            None => None,
        };
        let company_day_json = company_day_snapshot
            .map(encode_company_day_snapshot)
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("committed snapshot company day: {error}"),
                )
            })?;
        let company_lifecycle_json = company_day_snapshot
            .map(|snapshot| encode_company_lifecycle_snapshot(snapshot.lifecycle()))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-LIFECYCLE",
                    format!("committed snapshot company lifecycle: {error}"),
                )
            })?;
        let company_catalog_json = self
            .company_day
            .as_deref()
            .map(|value| encode_company_catalog(value.domain.lifecycle().catalog()))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-LIFECYCLE",
                    format!("committed snapshot company catalog: {error}"),
                )
            })?;
        let termination_events_json = self
            .termination_events
            .as_deref()
            .map(|value| encode_termination_event_snapshot(&value.snapshot))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed snapshot termination events: {error}"),
                )
            })?;
        let termination_store_json = self
            .termination_store
            .as_deref()
            .map(|value| encode_termination_store_snapshot(value.workflow.store_snapshot()))
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed snapshot termination store: {error}"),
                )
            })?;
        let market_state_json = encode_live_market_state(&self.market).map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-MARKET",
                format!("committed snapshot market state: {error}"),
            )
        })?;
        let mut metadata = json!({
            "runtimeStateHash": runtime_state_hash,
            "marketStateHash": self.market.state_hash(),
            "marketStateJson": market_state_json,
            "committedStateHash": committed_state_hash,
            "primaryInstrumentId": self.primary_instrument_id,
            "bootstrapHash": self.bootstrap_hash,
            "productCatalogJson": product_catalog_json,
            "productQuoteJson": product_quote_json,
            "fundRuntimeJson": fund_runtime_json,
            "dividendRuntimeJson": dividend_runtime_json,
            "companyDayJson": company_day_json,
            "companyLifecycleJson": company_lifecycle_json,
            "companyCatalogJson": company_catalog_json,
            "terminationEventsJson": termination_events_json,
            "terminationStoreJson": termination_store_json,
        });
        if let Some(configuration) = self.campaign_start_configuration.as_ref() {
            metadata["campaignStartConfigurationSnapshot"] =
                json!(configuration.encode_binary().map_err(|error| {
                    LiveFailure::diagnostic("SXB-LIVE-CANONICAL", error.to_string())
                })?);
        }
        Ok(metadata)
    }
}

struct HandleEntry {
    owner: ThreadId,
    /// 仅在一次受控市场日切期间存在；原 owner 主动签发，worker 认领后临时接管线程身份。
    /// 任何普通协议入口仍走 `acquire_handle` 的 owner 校验，因此租约外跨线程依旧失败关闭。
    worker_lease: Option<WorkerLease>,
    sequence: u64,
    state_hash: String,
    committed: LiveCommittedStateV1,
    company_settlements: BTreeMap<u64, CompanySettlementCandidateV1>,
    next_company_settlement_id: u64,
    wallet_short_transactions: WalletShortTransactionOwnerV1,
}

/// 一次性 worker 租约。令牌只证明“原 owner 已授权这次移交”，不绕过 Registry 串行化。
#[derive(Clone, Copy)]
struct WorkerLease {
    token: u64,
    original_owner: ThreadId,
    claimed_by: Option<ThreadId>,
}

struct SharedProductCatalog {
    snapshot: ProductCatalogSnapshotV1,
    canonical_bytes: usize,
}

struct SharedProductQuoteSnapshot {
    snapshot: CommodityQuoteSnapshotV1,
    canonical_bytes: usize,
}

struct SharedFundRuntime {
    owner: sxb_funds::FundRuntimeOwnerV1,
    canonical_bytes: usize,
}

struct SharedDividendRuntime {
    owner: DividendRuntimeOwnerV1,
    canonical_bytes: usize,
}

/// 公司日 committed side domain。
///
/// 停产基线为空时继续沿用旧生命周期摘要；基线一旦存在则绑定完整公司日组合摘要。
struct SharedCompanyDayDomain {
    domain: CompanyDayDomainV1,
    snapshot: OnceLock<Result<CompanyDaySnapshotV1, String>>,
    encoded_lifecycle: OnceLock<Result<Vec<u8>, String>>,
    encoded_day: OnceLock<Result<Vec<u8>, String>>,
    encoded_industry_disruption: OnceLock<Result<Vec<u8>, String>>,
    state_hash: String,
    lifecycle_state_hash: String,
    legacy_hash_compatible: bool,
}

struct SharedTerminationEvents {
    snapshot: TerminationEventSnapshotV1,
}

struct SharedTerminationWorkflow {
    workflow: NpcTerminationWorkflowV1,
}

impl SharedCompanyDayDomain {
    /// 按需捕获与当前不可变 company day owner 同步的快照，避免每日推进提前复制整份历史。
    fn snapshot(&self) -> Result<&CompanyDaySnapshotV1, &str> {
        match self.snapshot.get_or_init(|| {
            self.domain
                .capture_snapshot()
                .map_err(|error| error.to_string())
        }) {
            Ok(value) => Ok(value),
            Err(error) => Err(error),
        }
    }

    fn committed_state_hash(&self) -> &str {
        if self.legacy_hash_compatible {
            &self.lifecycle_state_hash
        } else {
            &self.state_hash
        }
    }

    fn encoded_lifecycle_bytes(&self) -> Result<&[u8], &str> {
        match self.encoded_lifecycle.get_or_init(|| {
            self.snapshot().map_err(str::to_owned).and_then(|snapshot| {
                encode_company_lifecycle_snapshot_binary(snapshot.lifecycle())
                    .map_err(|error| error.to_string())
            })
        }) {
            Ok(value) => Ok(value),
            Err(error) => Err(error),
        }
    }

    fn encoded_day_bytes(&self) -> Result<&[u8], &str> {
        match self.encoded_day.get_or_init(|| {
            self.snapshot().map_err(str::to_owned).and_then(|snapshot| {
                encode_company_day_snapshot_binary(snapshot).map_err(|error| error.to_string())
            })
        }) {
            Ok(value) => Ok(value),
            Err(error) => Err(error),
        }
    }

    fn encoded_industry_disruption_bytes(&self) -> Result<&[u8], &str> {
        match self.encoded_industry_disruption.get_or_init(|| {
            self.snapshot().map_err(str::to_owned).and_then(|snapshot| {
                encode_industry_disruption_ledger_binary(snapshot.shutdown_baseline())
                    .map_err(|error| error.to_string())
            })
        }) {
            Ok(value) => Ok(value),
            Err(error) => Err(error),
        }
    }
}

fn share_company_day_domain(
    domain: CompanyDayDomainV1,
) -> Result<Arc<SharedCompanyDayDomain>, LiveFailure> {
    let (state_hash, lifecycle_state_hash) =
        domain.committed_snapshot_hashes().map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-DAY",
                format!("company day state hashes: {error}"),
            )
        })?;
    let legacy_hash_compatible = domain.shutdown_baseline().is_empty();
    Ok(Arc::new(SharedCompanyDayDomain {
        domain,
        snapshot: OnceLock::new(),
        encoded_lifecycle: OnceLock::new(),
        encoded_day: OnceLock::new(),
        encoded_industry_disruption: OnceLock::new(),
        state_hash,
        lifecycle_state_hash,
        legacy_hash_compatible,
    }))
}

fn share_termination_workflow(
    snapshot: TerminationStoreSnapshotV1,
) -> Result<Arc<SharedTerminationWorkflow>, LiveFailure> {
    let expected_hash = snapshot.state_hash().to_owned();
    encode_termination_store_snapshot_binary(&snapshot).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-LIVE-TERMINATION",
            format!("termination store encoding: {error}"),
        )
    })?;
    let workflow = NpcTerminationWorkflowV1::restore(snapshot).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-LIVE-TERMINATION",
            format!("termination workflow restore: {error}"),
        )
    })?;
    if workflow.store_snapshot().state_hash() != expected_hash {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-TERMINATION",
            "termination workflow store hash changed during restore",
        ));
    }
    Ok(Arc::new(SharedTerminationWorkflow { workflow }))
}

enum HandleSlot {
    Open(Box<HandleEntry>),
    Busy(ThreadId),
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Observation {
    pub(crate) sequence: u64,
    pub(crate) generation: String,
    pub(crate) day_id: u64,
    pub(crate) tick: u64,
    pub(crate) ledger_tick: u64,
    pub(crate) state_hash: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
#[cfg(test)]
pub(crate) struct CapturedLiveResponse {
    pub(crate) status: &'static str,
    pub(crate) diagnostic_code: Option<&'static str>,
    pub(crate) observation: Option<Observation>,
}

/// 一次 live 原生缓冲分派的完整元数据。
#[cfg(test)]
pub(crate) struct LiveDispatchOutcome {
    pub(crate) output: Result<String, i32>,
    pub(crate) diagnostics_handle_id: Option<u64>,
    pub(crate) started_tick: u64,
    pub(crate) operation_context:
        Option<crate::live_runtime_operation_context::OperationContextView>,
    pub(crate) response: Option<CapturedLiveResponse>,
}

#[cfg(test)]
thread_local! {
    static CAPTURED_RESPONSE: RefCell<Option<CapturedLiveResponse>> = const { RefCell::new(None) };
}

#[cfg(test)]
fn clear_captured_response() {
    CAPTURED_RESPONSE.with(|capture| {
        capture.borrow_mut().take();
    });
}

#[cfg(test)]
fn take_captured_response() -> Option<CapturedLiveResponse> {
    CAPTURED_RESPONSE.with(|capture| capture.borrow_mut().take())
}

#[cfg(test)]
fn capture_response(response: &LiveHandleResponse) {
    let observation = match (
        response.sequence,
        response.generation.clone(),
        response.day_id,
        response.tick,
        response.ledger_tick,
        response.state_hash.clone(),
    ) {
        (
            Some(sequence),
            Some(generation),
            Some(day_id),
            Some(tick),
            Some(ledger_tick),
            Some(state_hash),
        ) => Some(Observation {
            sequence,
            generation,
            day_id,
            tick,
            ledger_tick,
            state_hash,
        }),
        _ => None,
    };
    CAPTURED_RESPONSE.with(|capture| {
        *capture.borrow_mut() = Some(CapturedLiveResponse {
            status: response.status,
            diagnostic_code: response.diagnostic_code,
            observation,
        });
    });
}

#[cfg(test)]
pub(crate) fn diagnostic_error_contract(
    code: &str,
) -> (&'static str, &'static str, bool, &'static str) {
    let contract = error_contract::live_error_contract(code);
    (
        contract.severity().as_str(),
        contract.recoverability().as_str(),
        contract.retryable(),
        contract.player_message_key(),
    )
}

pub(crate) fn typed_error_contract(
    code: &'static str,
) -> (
    &'static str,
    &'static str,
    bool,
    &'static str,
    Option<&'static str>,
    String,
) {
    let contract = error_contract::live_error_contract(code);
    let (_, operation_id) = attach_error_contract(code);
    (
        contract.severity().as_str(),
        contract.recoverability().as_str(),
        contract.retryable(),
        contract.player_message_key(),
        contract.domain_reason_code(),
        operation_id,
    )
}

impl HandleEntry {
    fn observation(&self) -> Result<Observation, LiveFailure> {
        Ok(Observation {
            sequence: self.sequence,
            generation: self.committed.runtime.generation_id().to_string(),
            day_id: self.committed.market.clock().day_id(),
            tick: u64::from(self.committed.market.clock().local_tick()),
            ledger_tick: self.committed.market.ledger_tick(),
            state_hash: self.state_hash.clone(),
        })
    }
}

pub(crate) struct LiveFailure {
    pub(crate) code: &'static str,
    pub(crate) diagnostic: Option<String>,
    pub(crate) observation: Option<Observation>,
}

impl LiveFailure {
    pub(crate) fn new(code: &'static str) -> Self {
        Self {
            code,
            diagnostic: None,
            observation: None,
        }
    }

    fn with_observation(code: &'static str, observation: Observation) -> Self {
        Self {
            code,
            diagnostic: None,
            observation: Some(observation),
        }
    }

    pub(crate) fn diagnostic(code: &'static str, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: Some(diagnostic.into()),
            observation: None,
        }
    }

    fn diagnostic_with(mut self, diagnostic: impl Into<String>) -> Self {
        self.diagnostic = Some(diagnostic.into());
        self
    }

    pub(crate) fn into_parts(self) -> (&'static str, Option<String>, Option<Observation>) {
        (self.code, self.diagnostic, self.observation)
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
#[cfg(test)]
struct LiveHandleResponse {
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    diagnostic: Option<String>,
    handle_id: Option<u64>,
    sequence: Option<u64>,
    generation: Option<String>,
    day_id: Option<u64>,
    tick: Option<u64>,
    ledger_tick: Option<u64>,
    state_hash: Option<String>,
    result: Option<Value>,
    snapshot_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    severity: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    recoverability: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    retryable: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    player_message_key: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    operation_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    domain_reason_code: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    operation_context: Option<OperationContextView>,
}

#[cfg(test)]
impl LiveHandleResponse {
    fn success(
        status: &'static str,
        handle_id: u64,
        observation: Observation,
        result: Option<Value>,
        snapshot_json: Option<String>,
    ) -> Self {
        Self {
            status,
            diagnostic_code: None,
            diagnostic: None,
            handle_id: Some(handle_id),
            sequence: Some(observation.sequence),
            generation: Some(observation.generation),
            day_id: Some(observation.day_id),
            tick: Some(observation.tick),
            ledger_tick: Some(observation.ledger_tick),
            state_hash: Some(observation.state_hash),
            result,
            snapshot_json,
            severity: None,
            recoverability: None,
            retryable: None,
            player_message_key: None,
            operation_id: None,
            domain_reason_code: None,
            operation_context: current_response_view("SXB-LIVE-SUCCESS"),
        }
    }

    fn rejected(handle_id: u64, observation: Observation, result: Value) -> Self {
        Self {
            status: "REJECTED",
            diagnostic_code: Some("SXB-LIVE-COMMAND-REJECTED"),
            diagnostic: None,
            handle_id: Some(handle_id),
            sequence: Some(observation.sequence),
            generation: Some(observation.generation),
            day_id: Some(observation.day_id),
            tick: Some(observation.tick),
            ledger_tick: Some(observation.ledger_tick),
            state_hash: Some(observation.state_hash),
            result: Some(result),
            snapshot_json: None,
            severity: None,
            recoverability: None,
            retryable: None,
            player_message_key: None,
            operation_id: None,
            domain_reason_code: None,
            operation_context: current_response_view("SXB-LIVE-COMMAND-REJECTED"),
        }
    }

    fn failure(handle_id: Option<u64>, failure: LiveFailure) -> Self {
        let operation_context = current_response_view(failure.code);
        let (contract, operation_id) = attach_error_contract(failure.code);
        let observation = failure.observation;
        Self {
            status: "ERROR",
            diagnostic_code: Some(failure.code),
            diagnostic: failure.diagnostic,
            handle_id,
            sequence: observation.as_ref().map(|value| value.sequence),
            generation: observation.as_ref().map(|value| value.generation.clone()),
            day_id: observation.as_ref().map(|value| value.day_id),
            tick: observation.as_ref().map(|value| value.tick),
            ledger_tick: observation.as_ref().map(|value| value.ledger_tick),
            state_hash: observation.map(|value| value.state_hash),
            result: None,
            snapshot_json: None,
            severity: Some(contract.severity().as_str()),
            recoverability: Some(contract.recoverability().as_str()),
            retryable: Some(contract.retryable()),
            player_message_key: Some(contract.player_message_key()),
            operation_id: Some(operation_id),
            domain_reason_code: contract.domain_reason_code(),
            operation_context,
        }
    }
}

fn registry() -> &'static Mutex<BTreeMap<u64, HandleSlot>> {
    REGISTRY.get_or_init(|| Mutex::new(BTreeMap::new()))
}

fn lock_registry() -> MutexGuard<'static, BTreeMap<u64, HandleSlot>> {
    match registry().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

/// 返回当前仍活动的 live handle 数量，供生命周期与泄漏探针核验。
pub(crate) fn active_handle_count() -> usize {
    lock_registry().len()
}

fn product_catalogs() -> &'static Mutex<BTreeMap<String, Weak<SharedProductCatalog>>> {
    PRODUCT_CATALOGS.get_or_init(|| Mutex::new(BTreeMap::new()))
}

fn lock_product_catalogs() -> MutexGuard<'static, BTreeMap<String, Weak<SharedProductCatalog>>> {
    match product_catalogs().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn share_product_catalog(
    snapshot: ProductCatalogSnapshotV1,
    canonical_bytes: usize,
    replaced: Option<&Arc<SharedProductCatalog>>,
) -> Result<Arc<SharedProductCatalog>, LiveFailure> {
    let state_hash = snapshot.state_hash().to_owned();
    let mut catalogs = lock_product_catalogs();
    catalogs.retain(|_, catalog| catalog.strong_count() > 0);
    if let Some(existing) = catalogs.get(&state_hash).and_then(Weak::upgrade) {
        if existing.snapshot == snapshot {
            return Ok(existing);
        }
        return Err(LiveFailure::new("SXB-LIVE-PRODUCT-CATALOG-HASH"));
    }
    let mut active_bytes = 0usize;
    for catalog in catalogs.values().filter_map(Weak::upgrade) {
        active_bytes = active_bytes
            .checked_add(catalog.canonical_bytes)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-PRODUCT-CATALOG-CAPACITY"))?;
    }
    let replaced_bytes = replaced
        .filter(|old| Arc::strong_count(old) == 1)
        .map_or(0, |old| old.canonical_bytes);
    let next_bytes =
        catalog_budget_after_replacement(active_bytes, replaced_bytes, canonical_bytes)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-PRODUCT-CATALOG-CAPACITY"))?;
    if next_bytes > MAX_ACTIVE_PRODUCT_CATALOG_BYTES {
        return Err(LiveFailure::new("SXB-LIVE-PRODUCT-CATALOG-CAPACITY"));
    }
    let shared = Arc::new(SharedProductCatalog {
        snapshot,
        canonical_bytes,
    });
    catalogs.insert(state_hash, Arc::downgrade(&shared));
    Ok(shared)
}

fn catalog_budget_after_replacement(
    active_bytes: usize,
    replaced_bytes: usize,
    new_bytes: usize,
) -> Option<usize> {
    active_bytes
        .checked_sub(replaced_bytes)?
        .checked_add(new_bytes)
}

fn handle_id_successor(current: u64) -> Option<u64> {
    if current == 0 || current > i64::MAX as u64 {
        return None;
    }
    current.checked_add(1)
}

fn next_handle_lease_token() -> Result<u64, HandleLeaseError> {
    let mut current = NEXT_HANDLE_LEASE_TOKEN.load(Ordering::Relaxed);
    loop {
        if current == 0 || current > i64::MAX as u64 {
            return Err(HandleLeaseError::Exhausted);
        }
        let next = current.checked_add(1).ok_or(HandleLeaseError::Exhausted)?;
        match NEXT_HANDLE_LEASE_TOKEN.compare_exchange_weak(
            current,
            next,
            Ordering::Relaxed,
            Ordering::Relaxed,
        ) {
            Ok(_) => return Ok(current),
            Err(actual) => current = actual,
        }
    }
}

/// 受控后台租约失败分类；数值直接映射到 Java 侧稳定状态码，不携带堆栈或业务载荷。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum HandleLeaseError {
    NotFound,
    NotOwner,
    Busy,
    InvalidToken,
    Exhausted,
}

impl HandleLeaseError {
    pub(crate) const fn status_code(self) -> i32 {
        match self {
            Self::NotFound => -1,
            Self::NotOwner => -2,
            Self::Busy => -3,
            Self::InvalidToken => -4,
            Self::Exhausted => -5,
        }
    }
}

/// 由当前 handle owner 签发一次性 worker 租约。
///
/// 签发本身不改变 owner；worker 必须显式 `claim` 才临时接管。租约期间主线程若误入 handle，
/// Registry 仍以 `SXB-LIVE-HANDLE-THREAD` 拒绝，避免 Java 栅栏漏网时产生并发写。
pub(crate) fn begin_handle_worker_lease(handle_id: u64) -> Result<u64, HandleLeaseError> {
    let caller = thread::current().id();
    let mut handles = lock_registry();
    let entry = match handles.get_mut(&handle_id) {
        Some(HandleSlot::Open(entry)) => entry,
        Some(HandleSlot::Busy(_)) => return Err(HandleLeaseError::Busy),
        None => return Err(HandleLeaseError::NotFound),
    };
    if entry.owner != caller {
        return Err(HandleLeaseError::NotOwner);
    }
    if entry.worker_lease.is_some() {
        return Err(HandleLeaseError::Busy);
    }
    let token = next_handle_lease_token()?;
    entry.worker_lease = Some(WorkerLease {
        token,
        original_owner: caller,
        claimed_by: None,
    });
    Ok(token)
}

/// 由指定 worker 认领一次性租约，把 handle 的临时 owner 切到当前线程。
pub(crate) fn claim_handle_worker_lease(
    handle_id: u64,
    token: u64,
) -> Result<(), HandleLeaseError> {
    let worker = thread::current().id();
    let mut handles = lock_registry();
    let entry = match handles.get_mut(&handle_id) {
        Some(HandleSlot::Open(entry)) => entry,
        Some(HandleSlot::Busy(_)) => return Err(HandleLeaseError::Busy),
        None => return Err(HandleLeaseError::NotFound),
    };
    let lease = entry.worker_lease.ok_or(HandleLeaseError::InvalidToken)?;
    if lease.token != token || lease.claimed_by.is_some() {
        return Err(HandleLeaseError::InvalidToken);
    }
    if entry.owner != lease.original_owner {
        return Err(HandleLeaseError::Busy);
    }
    entry.owner = worker;
    entry.worker_lease = Some(WorkerLease {
        claimed_by: Some(worker),
        ..lease
    });
    Ok(())
}

/// 归还原 owner：worker 归还已认领租约，原 owner 也可撤销尚未被认领的租约。
/// 调用完成前不得跳过，否则后续主线程入口会继续被拒绝或持有错误 owner。
pub(crate) fn release_handle_worker_lease(
    handle_id: u64,
    token: u64,
) -> Result<(), HandleLeaseError> {
    let worker = thread::current().id();
    let mut handles = lock_registry();
    let entry = match handles.get_mut(&handle_id) {
        Some(HandleSlot::Open(entry)) => entry,
        Some(HandleSlot::Busy(_)) => return Err(HandleLeaseError::Busy),
        None => return Err(HandleLeaseError::NotFound),
    };
    let lease = entry.worker_lease.ok_or(HandleLeaseError::InvalidToken)?;
    if lease.token != token {
        return Err(HandleLeaseError::InvalidToken);
    }
    if lease.claimed_by.is_none() {
        if worker != lease.original_owner || entry.owner != lease.original_owner {
            return Err(HandleLeaseError::NotOwner);
        }
        entry.worker_lease = None;
        return Ok(());
    }
    if lease.claimed_by != Some(worker) {
        return Err(HandleLeaseError::InvalidToken);
    }
    if entry.owner != worker {
        return Err(HandleLeaseError::NotOwner);
    }
    entry.owner = lease.original_owner;
    entry.worker_lease = None;
    Ok(())
}

fn next_handle_id() -> Result<u64, LiveFailure> {
    let mut current = NEXT_HANDLE_ID.load(Ordering::Relaxed);
    loop {
        let next = handle_id_successor(current)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-HANDLE-EXHAUSTED"))?;
        match NEXT_HANDLE_ID.compare_exchange_weak(
            current,
            next,
            Ordering::Relaxed,
            Ordering::Relaxed,
        ) {
            Ok(previous) => return Ok(previous),
            Err(actual) => current = actual,
        }
    }
}

fn is_allocated_handle_id(handle_id: u64) -> bool {
    handle_id != 0 && handle_id < NEXT_HANDLE_ID.load(Ordering::Relaxed)
}

fn acquire_handle(handle_id: u64) -> Result<HandleEntry, LiveFailure> {
    let owner = thread::current().id();
    let mut handles = lock_registry();
    match handles.get(&handle_id) {
        None if is_allocated_handle_id(handle_id) => {
            return Err(LiveFailure::new("SXB-LIVE-HANDLE-CLOSED"));
        }
        None => return Err(LiveFailure::new("SXB-LIVE-HANDLE-NOT-FOUND")),
        Some(HandleSlot::Busy(busy_owner)) if *busy_owner == owner => {
            return Err(LiveFailure::new("SXB-LIVE-HANDLE-REENTRANT"));
        }
        Some(HandleSlot::Busy(_)) => return Err(LiveFailure::new("SXB-LIVE-HANDLE-THREAD")),
        Some(HandleSlot::Open(entry)) if entry.owner != owner => {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-THREAD",
                entry.observation()?,
            ));
        }
        Some(HandleSlot::Open(_)) => {}
    }
    let entry = match handles.remove(&handle_id) {
        Some(HandleSlot::Open(entry)) => *entry,
        Some(slot) => {
            handles.insert(handle_id, slot);
            return Err(LiveFailure::new("SXB-LIVE-HANDLE-NOT-FOUND"));
        }
        None => return Err(LiveFailure::new("SXB-LIVE-HANDLE-NOT-FOUND")),
    };
    handles.insert(handle_id, HandleSlot::Busy(owner));
    Ok(entry)
}

fn restore_open_handle(handle_id: u64, entry: HandleEntry) {
    lock_registry().insert(handle_id, HandleSlot::Open(Box::new(entry)));
}

fn mark_handle_closed(handle_id: u64) {
    lock_registry().remove(&handle_id);
}

fn run_handle<T>(
    handle_id: u64,
    operation: impl FnOnce(&mut HandleEntry) -> Result<T, LiveFailure>,
) -> Result<T, LiveFailure> {
    let mut entry = acquire_handle(handle_id)?;
    let result = catch_unwind(AssertUnwindSafe(|| operation(&mut entry)));
    match result {
        Ok(Ok(value)) => {
            restore_open_handle(handle_id, entry);
            Ok(value)
        }
        Ok(Err(failure)) => {
            restore_open_handle(handle_id, entry);
            Err(failure)
        }
        Err(_) => {
            mark_handle_closed(handle_id);
            Err(LiveFailure::new("SXB-LIVE-ABI-PANIC"))
        }
    }
}

#[cfg(test)]
fn serialize_response(response: &LiveHandleResponse) -> String {
    capture_response(response);
    match serde_json::to_string(response) {
        Ok(json) => json,
        Err(_) => serialization_failure_response(),
    }
}

#[cfg(test)]
fn serialization_failure_response() -> String {
    let failure = LiveHandleResponse::failure(None, LiveFailure::new("SXB-LIVE-SERIALIZE"));
    match serde_json::to_string(&failure) {
        Ok(json) => json,
        Err(_) => {
            let contract = error_contract::live_error_contract("SXB-LIVE-SERIALIZE");
            let (_, operation_id) = attach_error_contract("SXB-LIVE-SERIALIZE");
            format!(
                "{{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-SERIALIZE\",\"diagnostic\":null,\"handleId\":null,\"sequence\":null,\"generation\":null,\"dayId\":null,\"tick\":null,\"ledgerTick\":null,\"stateHash\":null,\"result\":null,\"snapshotJson\":null,\"severity\":\"{}\",\"recoverability\":\"{}\",\"retryable\":{},\"playerMessageKey\":\"{}\",\"operationId\":\"{}\"}}",
                contract.severity().as_str(),
                contract.recoverability().as_str(),
                contract.retryable(),
                contract.player_message_key(),
                operation_id,
            )
        }
    }
}

#[cfg(test)]
fn guarded(handle_id: Option<u64>, operation: impl FnOnce() -> LiveHandleResponse) -> String {
    let response = match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(response) => response,
        Err(_) => LiveHandleResponse::failure(handle_id, LiveFailure::new("SXB-LIVE-ABI-PANIC")),
    };
    serialize_response(&response)
}

#[cfg(test)]
pub(crate) fn dispatch_with_operation_context(
    handle_id: u64,
    operation: i32,
    source: &str,
    dispatch: impl FnOnce(&str) -> Result<String, i32>,
) -> LiveDispatchOutcome {
    clear_captured_response();
    let extracted = match extract_request(source) {
        Ok(value) => value,
        Err(error) => {
            let failure = LiveFailure::diagnostic(error.diagnostic_code, error.detail);
            let output = guarded((handle_id != 0).then_some(handle_id), || {
                LiveHandleResponse::failure((handle_id != 0).then_some(handle_id), failure)
            });
            return LiveDispatchOutcome {
                output: Ok(output),
                diagnostics_handle_id: None,
                started_tick: 0,
                operation_context: None,
                response: take_captured_response(),
            };
        }
    };
    let diagnostics_handle_id = extracted.diagnostics_handle_id;
    let started_tick = diagnostics_handle_id
        .and_then(crate::live_runtime_diagnostics::monotonic_tick)
        .unwrap_or(0);
    let has_context = extracted.context.is_some();
    let identity = extracted.context.clone();
    let _active_context = extracted.context.map(enter);
    let output = (|| {
        let normalized;
        let payload = if has_context
            && matches!(
                operation,
                crate::LIVE_BUFFER_OPERATION_SNAPSHOT
                    | crate::LIVE_BUFFER_OPERATION_CLOSE
                    | crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT
            ) {
            if extracted.payload.trim() == "{}" {
                ""
            } else {
                return Ok(guarded((handle_id != 0).then_some(handle_id), || {
                    LiveHandleResponse::failure(
                        (handle_id != 0).then_some(handle_id),
                        LiveFailure::new("SXB-LIVE-REQUEST"),
                    )
                }));
            }
        } else if has_context
            && operation == crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT
        {
            #[derive(Deserialize)]
            #[serde(rename_all = "camelCase", deny_unknown_fields)]
            struct SnapshotPayload {
                single_key_snapshot: String,
            }
            let parsed: SnapshotPayload = match serde_json::from_str(extracted.payload.as_ref()) {
                Ok(value) => value,
                Err(_) => {
                    return Ok(guarded(None, || {
                        LiveHandleResponse::failure(None, LiveFailure::new("SXB-LIVE-REQUEST"))
                    }));
                }
            };
            normalized = parsed.single_key_snapshot;
            normalized.as_str()
        } else {
            extracted.payload.as_ref()
        };
        dispatch(payload)
    })();
    let response = take_captured_response();
    let result_code = match response.as_ref() {
        Some(value) if value.status == "ERROR" => {
            value.diagnostic_code.unwrap_or("SXB-LIVE-INTERNAL")
        }
        Some(value) if value.status == "REJECTED" => "SXB-LIVE-COMMAND-REJECTED",
        Some(_) => "SXB-LIVE-SUCCESS",
        None if output.is_err() => "SXB-LIVE-REQUEST",
        None => "SXB-LIVE-SUCCESS",
    };
    let operation_context = identity.map(|value| value.response_view(result_code));
    LiveDispatchOutcome {
        output,
        diagnostics_handle_id,
        started_tick,
        operation_context,
        response,
    }
}

#[cfg(test)]
fn removed_market_operation(handle_id: u64, source: &str, reason: &'static str) -> String {
    let _ = source;
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| entry.observation()) {
            Ok(before) => LiveHandleResponse::rejected(
                handle_id,
                before,
                json!({
                    "reasonCode": "OPERATION_REMOVED",
                    "diagnosticCode": reason,
                }),
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
fn parse_request<T: for<'de> Deserialize<'de>>(source: &str) -> Result<T, LiveFailure> {
    if source.len() > MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return Err(LiveFailure::new("SXB-LIVE-CAPACITY"));
    }
    serde_json::from_str(source).map_err(|error| {
        LiveFailure::diagnostic("SXB-LIVE-REQUEST", format!("request JSON: {error}"))
    })
}

fn attach_observation(mut failure: LiveFailure, observation: &Observation) -> LiveFailure {
    if failure.observation.is_none() {
        failure.observation = Some(observation.clone());
    }
    failure
}

fn create_committed_handle(
    committed: LiveCommittedStateV1,
) -> Result<(u64, Observation), LiveFailure> {
    let observation = committed_observation(&committed, 0)?;
    insert_open_committed_handle(committed, observation)
}

fn committed_observation(
    committed: &LiveCommittedStateV1,
    sequence: u64,
) -> Result<Observation, LiveFailure> {
    let runtime_generation = committed.runtime.generation_id().to_string();
    let market_generation = committed.market.clock().generation_id().to_string();
    if runtime_generation != market_generation {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "runtime and market generation ids differ",
        ));
    }
    let runtime_state_hash = committed
        .runtime
        .state_hash()
        .map_err(|error| runtime_failure(error, None))?;
    let state_hash = committed.state_hash_for_runtime_hash(&runtime_state_hash)?;
    Ok(Observation {
        sequence,
        generation: runtime_generation,
        day_id: committed.market.clock().day_id(),
        tick: u64::from(committed.market.clock().local_tick()),
        ledger_tick: committed.market.ledger_tick(),
        state_hash,
    })
}

fn insert_open_committed_handle(
    committed: LiveCommittedStateV1,
    observation: Observation,
) -> Result<(u64, Observation), LiveFailure> {
    let mut handles = lock_registry();
    let handle_id = next_handle_id()?;
    let entry = HandleEntry {
        owner: thread::current().id(),
        worker_lease: None,
        sequence: observation.sequence,
        state_hash: observation.state_hash.clone(),
        committed,
        company_settlements: BTreeMap::new(),
        next_company_settlement_id: 1,
        wallet_short_transactions: WalletShortTransactionOwnerV1::default(),
    };
    handles.insert(handle_id, HandleSlot::Open(Box::new(entry)));
    Ok((handle_id, observation))
}

fn create_restored_committed_handle(
    committed: LiveCommittedStateV1,
    expected: Observation,
) -> Result<(u64, Observation), LiveFailure> {
    let actual = committed_observation(&committed, expected.sequence)?;
    if actual != expected {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "restored observation does not match the reconstructed committed state",
        ));
    }
    insert_open_committed_handle(committed, actual)
}

#[cfg(test)]
pub(crate) fn initialize(source: &str) -> String {
    guarded(None, || {
        let _ = source;
        LiveHandleResponse::failure(
            None,
            LiveFailure::diagnostic(
                "SXB-LIVE-MIGRATION-REQUIRED",
                "legacy initialize lacks a reconstructible market session clock; use host bootstrap",
            ),
        )
    })
}

#[cfg(test)]
pub(crate) fn initialize_test_fixture() -> String {
    initialize_test_fixture_with_reference_price(100_000, 20_000_000)
}

#[cfg(test)]
fn initialize_test_fixture_with_reference_price(
    reference_price_raw: i64,
    primary_account_cash_minor_units: i64,
) -> String {
    let request = json!({
        "schemaVersion": 1,
        "runtimeId": "runtime-live-test",
        "generation": "0000000001",
        "dayId": 1,
        "tick": 0,
        "ticksPerDay": 2,
        "maxActiveOrders": 16,
        "primaryInstrumentId": "equity:aaa",
        "reservationPolicy": {
            "policyId": "cash-standard",
            "priceBufferBps": 0,
            "impactBufferBps": 0,
            "feeRateBps": 0,
            "minimumFeeMinorUnits": 0
        },
        "impactPolicy": {
            "pressureRetentionPpm": 1000000,
            "pressurePerTurnoverBps": 20,
            "playerPressureCapBps": 100,
            "regimePressureTargetBps": 0,
            "mathAlgorithmVersion": "market-math-liquidity-v2"
        },
        "marketConfiguration": {
            "multiInstrumentEnabled": true,
            "maximumInstrumentCount": 4,
            "synchronizedClockRequired": true,
            "dynamicInstrumentRegistrationEnabled": false
        },
        "markets": [{
            "instrumentId": "equity:aaa",
            "instrumentKind": "STOCK",
            "code": "AAA",
            "lotSizeUnits": 1,
            "tickSizeRaw": 1,
            "marginPolicyId": "margin-default-v1",
            "liquidityPolicyId": "liquidity-default-v1",
            "displayNameKey": "sxb.company.equity.aaa",
            "status": "ACTIVE",
            "terminationPolicyId": null,
            "referencePriceRaw": reference_price_raw,
            "volatilityState": "NORMAL",
            "eventTags": [],
            "instrumentAvailability": "TRADABLE",
            "sharesOutstandingUnits": 100000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10000,
                "totalSpreadRatePpm": 20000,
                "maximumDailyVolumeUnits": 1000
            },
            "playerParticipationPpm": 1000000,
            "tickAllocation": {
                "policyVersion": 1,
                "seed": 42,
                "tickShareFactorPpm": 1000000
            }
        }, {
            "instrumentId": "equity:bbb",
            "instrumentKind": "STOCK",
            "code": "BBB",
            "lotSizeUnits": 1,
            "tickSizeRaw": 1,
            "marginPolicyId": "margin-default-v1",
            "liquidityPolicyId": "liquidity-default-v1",
            "displayNameKey": "sxb.company.equity.bbb",
            "status": "ACTIVE",
            "terminationPolicyId": null,
            "referencePriceRaw": 200000,
            "volatilityState": "NORMAL",
            "eventTags": [],
            "instrumentAvailability": "TRADABLE",
            "sharesOutstandingUnits": 100000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10000,
                "totalSpreadRatePpm": 10000,
                "maximumDailyVolumeUnits": 1000
            },
            "playerParticipationPpm": 1000000,
            "tickAllocation": {
                "policyVersion": 1,
                "seed": 43,
                "tickShareFactorPpm": 1000000
            }
        }],
        "accounts": [{
            "accountId": "acct-alpha",
            "cashMinorUnits": primary_account_cash_minor_units,
            "positions": [{
                "lotId": "lot-a",
                "instrumentId": "equity:aaa",
                "signedQuantityUnits": 4,
                "openedTick": 0,
                "costPerUnitMinorUnits": 90000,
                "sourceFillId": "seed-lot-a"
            }, {
                "lotId": "lot-b",
                "instrumentId": "equity:aaa",
                "signedQuantityUnits": 3,
                "openedTick": 0,
                "costPerUnitMinorUnits": 95000,
                "sourceFillId": "seed-lot-b"
            }, {
                "lotId": "lot-c",
                "instrumentId": "equity:bbb",
                "signedQuantityUnits": 2,
                "openedTick": 0,
                "costPerUnitMinorUnits": 200000,
                "sourceFillId": "seed-lot-c"
            }]
        }, {
            "accountId": "acct-beta",
            "cashMinorUnits": 5000000,
            "positions": []
        }]
    });
    let encoded = bootstrap_host_runtime(&request.to_string());
    let mut response: Value = serde_json::from_str(&encoded).unwrap_or_else(|_| {
        json!({
            "status": "ERROR",
            "diagnosticCode": "SXB-LIVE-TEST-BOOTSTRAP",
            "diagnostic": encoded
        })
    });
    if response["status"] == "BOOTSTRAPPED" {
        response["status"] = Value::String("INITIALIZED".to_owned());
    }
    serde_json::to_string(&response).unwrap_or(encoded)
}

#[cfg(test)]
pub(crate) fn committed_restore_request_from_snapshot(
    snapshot_response: &Value,
) -> Result<String, String> {
    let runtime_snapshot = snapshot_response["snapshotJson"]
        .as_str()
        .ok_or("runtime snapshotJson is missing".to_owned())?;
    let metadata = snapshot_response
        .get("result")
        .and_then(Value::as_object)
        .ok_or_else(|| "snapshot metadata is missing".to_owned())?;
    let raw_json_or_null = |key: &str| -> Result<String, String> {
        match metadata.get(key).and_then(Value::as_str) {
            Some(source) => {
                serde_json::from_str::<Value>(source)
                    .map_err(|error| format!("snapshot metadata {key}: {error}"))?;
                Ok(source.to_owned())
            }
            None => Ok("null".to_owned()),
        }
    };
    let string_or_null = |key: &str| -> Result<String, String> {
        match metadata.get(key).and_then(Value::as_str) {
            Some(value) => serde_json::to_string(value)
                .map_err(|error| format!("snapshot metadata {key}: {error}")),
            None => Ok("null".to_owned()),
        }
    };
    let snapshot_or_null = |key: &str| -> Result<String, String> {
        match metadata.get(key) {
            Some(value) => serde_json::to_string(value)
                .map_err(|error| format!("snapshot metadata {key}: {error}")),
            None => Ok("null".to_owned()),
        }
    };
    Ok(format!(
        concat!(
            "{{\"committedSnapshotVersion\":2,",
            "\"runtimeSnapshotJson\":{},",
            "\"marketStateJson\":{},",
            "\"primaryInstrumentId\":{},",
            "\"bootstrapHash\":{},",
            "\"committedStateHash\":{},",
            "\"productCatalogJson\":{},",
            "\"productQuoteJson\":{},",
            "\"fundRuntimeJson\":{},",
            "\"dividendRuntimeJson\":{},",
            "\"campaignStartConfigurationSnapshot\":{},",
            "\"companyDayJson\":{},",
            "\"companyLifecycleJson\":{},",
            "\"companyCatalogJson\":{},",
            "\"terminationEventsJson\":{},",
            "\"terminationStoreJson\":{}",
            "}}"
        ),
        runtime_snapshot,
        string_or_null("marketStateJson")?,
        string_or_null("primaryInstrumentId")?,
        string_or_null("bootstrapHash")?,
        string_or_null("committedStateHash")?,
        raw_json_or_null("productCatalogJson")?,
        raw_json_or_null("productQuoteJson")?,
        raw_json_or_null("fundRuntimeJson")?,
        raw_json_or_null("dividendRuntimeJson")?,
        snapshot_or_null("campaignStartConfigurationSnapshot")?,
        string_or_null("companyDayJson")?,
        string_or_null("companyLifecycleJson")?,
        string_or_null("companyCatalogJson")?,
        string_or_null("terminationEventsJson")?,
        string_or_null("terminationStoreJson")?,
    ))
}

#[cfg(test)]
pub(crate) fn market_day_open_facts_json(
    handle_id: u64,
    day_id: u64,
) -> Result<Vec<Value>, String> {
    run_handle(handle_id, |entry| {
        let clock = entry.committed.market.clock();
        let mut lanes = Vec::new();
        for (instrument_id, lane) in clock.lanes().markets() {
            let snapshot = lane.snapshot();
            let day_state = lane.day_state();
            lanes.push(json!({
                "instrumentId": instrument_id,
                "referencePriceRaw": snapshot.clean_mark().raw(),
                "spreadBps": snapshot.spread_bps().minor_units(),
                "effectiveSpreadBps": snapshot.effective_spread_bps().minor_units(),
                "baseVolumeAtOpenUnits": snapshot.base_volume_at_open().units(),
                "tickBudgetUnits": day_state
                    .tick_budget()
                    .iter()
                    .map(|value| value.units())
                    .collect::<Vec<_>>(),
                "liquidityPolicyVersion": snapshot.liquidity_policy_version(),
                "liquidityPolicyHash": snapshot.liquidity_policy_hash(),
                "tickAllocationPolicyVersion": day_state.tick_allocation_policy_version(),
                "tickAllocationPolicyHash": day_state.tick_allocation_policy_hash(),
                "tickAllocationCurveHash": day_state.tick_allocation_curve_hash(),
                "participantOpenInputId": snapshot.participant_open_input_id(),
                "participantOpenInputHash": snapshot.participant_open_input_hash(),
                "participantLiquidityInputId": snapshot.participant_liquidity_input_id(),
                "participantLiquidityInputHash": snapshot.participant_liquidity_input_hash(),
                "marketBaseSnapshotHash": snapshot.market_base_snapshot_hash(),
                "instrumentStatus": lane.instrument_status().persisted_name(),
                "instrumentAvailability": lane.availability().persisted_name()
            }));
        }
        Ok(vec![json!({"dayId": day_id, "lanes": lanes})])
    })
    .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic))
}

#[cfg(test)]
pub(crate) fn advance_market_request(
    handle_id: u64,
    sequence: u64,
    request_id: &str,
    day_id: u64,
    local_tick: u32,
    day_open_facts: Vec<Value>,
) -> String {
    let request = json!({
        "schemaVersion": 1,
        "requestId": request_id,
        "expectedGeneration": "0000000001",
        "expectedSequence": sequence,
        "target": {"dayId": day_id, "localTick": local_tick},
        "dayOpenFacts": day_open_facts,
        "companyDayObservations": []
    });
    crate::dispatch_live_runtime_buffer_operation(
        handle_id,
        crate::LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION,
        &request.to_string(),
    )
    .unwrap_or_else(|status| {
        json!({
            "status": "ERROR",
            "diagnosticCode": "SXB-LIVE-TEST-DISPATCH",
            "diagnostic": status.to_string()
        })
        .to_string()
    })
}

#[cfg(test)]
pub(crate) fn seed_long_price_history_for_test(handle_id: u64) -> Result<(), String> {
    run_handle(handle_id, |entry| {
        let base = entry.committed.market.as_ref();
        let view = base.view();
        let instrument_id = view
            .clock()
            .lanes()
            .markets()
            .keys()
            .next()
            .cloned()
            .ok_or_else(|| LiveFailure::diagnostic("SXB-LIVE-MARKET", "market lane is missing"))?;
        let snapshot = view
            .quote(&instrument_id)
            .ok_or_else(|| LiveFailure::diagnostic("SXB-LIVE-MARKET", "market quote is missing"))?;
        let activity =
            sxb_application::project_market_activity_tick_units_v1(snapshot, view.ticks_per_day())
                .ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-LIVE-MARKET", "market activity projection failed")
                })?;
        let day_count = usize::try_from(snapshot.day_id())
            .map_err(|_| LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "day count exceeds usize"))?;
        let capacity = day_count
            .checked_mul(5)
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "history size overflow"))?;
        let mut samples = Vec::with_capacity(capacity);
        for day in 0..snapshot.day_id() {
            for tick in 0..5_u64 {
                let index = day
                    .checked_mul(5)
                    .and_then(|value| value.checked_add(tick))
                    .ok_or_else(|| {
                        LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "sample index overflow")
                    })?;
                let index_i64 = i64::try_from(index).map_err(|_| {
                    LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "sample index exceeds i64")
                })?;
                let price_raw = 100_000_i64.checked_add(index_i64).ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "sample price overflow")
                })?;
                let activity = index.checked_add(1).ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "sample activity overflow")
                })?;
                samples.push(
                    sxb_application::LiveMarketPriceSampleV1::new(
                        day,
                        tick,
                        sxb_types::Price::from_raw(price_raw).map_err(|error| {
                            LiveFailure::diagnostic("SXB-LIVE-MARKET", error.to_string())
                        })?,
                        activity,
                    )
                    .map_err(|error| {
                        LiveFailure::diagnostic("SXB-LIVE-MARKET", error.to_string())
                    })?,
                );
            }
        }
        samples.push(
            sxb_application::LiveMarketPriceSampleV1::new(
                snapshot.day_id(),
                snapshot.tick(),
                snapshot.clean_mark(),
                activity,
            )
            .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-MARKET", error.to_string()))?,
        );
        let history = sxb_application::LiveMarketPriceHistoryV1::from_ordered_samples(
            &instrument_id,
            &samples,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-MARKET", error.to_string()))?;
        let market = LiveMarketStateV1::new_with_price_history(
            base.clock().clone(),
            base.impact_policy().clone(),
            base.ledger_tick(),
            base.receipts()
                .values()
                .cloned()
                .map(|receipt| (receipt.request_id().to_owned(), receipt))
                .collect(),
            base.official_close_history().clone(),
            history,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-MARKET", error.to_string()))?;
        let mut committed = entry.committed.clone();
        committed.market = Arc::new(market);
        let next_sequence = entry
            .sequence
            .checked_add(1)
            .ok_or_else(|| LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "sequence overflow"))?;
        let runtime_state_hash = committed
            .runtime
            .state_hash()
            .map_err(|error| runtime_failure(error, None))?;
        let state_hash = committed.state_hash_for_runtime_hash(&runtime_state_hash)?;
        entry.sequence = next_sequence;
        entry.state_hash = state_hash;
        entry.committed = committed;
        Ok(())
    })
    .map_err(|failure| {
        format!(
            "{}: {}",
            failure.code,
            failure.diagnostic.unwrap_or_default()
        )
    })
}

#[cfg(test)]
pub(crate) fn bootstrap_host_runtime(source: &str) -> String {
    guarded(None, || {
        let HostRuntimeBootstrapResultV1 {
            runtime,
            market_state,
            primary_instrument_id,
            product_catalog,
            product_quotes,
            fund_runtime,
            dividend_runtime,
            company_day,
            campaign_start_configuration,
            termination_events,
            termination_store,
            configuration_hash,
            composition_hash,
            bootstrap_hash,
            market_count,
            account_count,
        } = match decode_host_runtime_bootstrap_json(source) {
            Ok(result) => result,
            Err(failure) => {
                return LiveHandleResponse::failure(
                    None,
                    LiveFailure::diagnostic(
                        failure.diagnostic_code(),
                        failure.diagnostic().to_owned(),
                    ),
                );
            }
        };
        let product_catalog = match product_catalog {
            Some(snapshot) => {
                let encoded = match encode_product_catalog(snapshot.catalog()) {
                    Ok(value) => value,
                    Err(error) => {
                        return LiveHandleResponse::failure(
                            None,
                            LiveFailure::diagnostic(
                                "SXB-LIVE-PRODUCT-CATALOG",
                                format!("host bootstrap catalog encoding: {error}"),
                            ),
                        );
                    }
                };
                match share_product_catalog(snapshot, encoded.len(), None) {
                    Ok(shared) => Some(shared),
                    Err(failure) => return LiveHandleResponse::failure(None, failure),
                }
            }
            None => None,
        };
        let product_quotes = match product_quotes {
            Some(snapshot) => {
                let encoded = match encode_commodity_quotes(&snapshot) {
                    Ok(value) => value,
                    Err(error) => {
                        return LiveHandleResponse::failure(
                            None,
                            LiveFailure::diagnostic(
                                "SXB-LIVE-PRODUCT-QUOTE",
                                format!("host bootstrap product quote encoding: {error}"),
                            ),
                        );
                    }
                };
                match product_quotes::share_product_quotes(snapshot, encoded.len(), None) {
                    Ok(shared) => Some(shared),
                    Err(failure) => return LiveHandleResponse::failure(None, failure),
                }
            }
            None => None,
        };
        let fund_runtime = match fund_runtime {
            Some(owner) => {
                let encoded = match encode_fund_runtime_snapshot(&owner) {
                    Ok(value) => value,
                    Err(error) => {
                        return LiveHandleResponse::failure(
                            None,
                            LiveFailure::diagnostic(
                                "SXB-LIVE-FUND",
                                format!("host bootstrap fund encoding: {error}"),
                            ),
                        );
                    }
                };
                match funds::share_fund_runtime(owner, encoded.len(), None) {
                    Ok(shared) => Some(shared),
                    Err(failure) => return LiveHandleResponse::failure(None, failure),
                }
            }
            None => None,
        };
        let dividend_runtime = match dividend_runtime {
            Some(owner) => {
                let encoded = match encode_dividend_runtime_snapshot(&owner) {
                    Ok(value) => value,
                    Err(error) => {
                        return LiveHandleResponse::failure(
                            None,
                            LiveFailure::diagnostic(
                                "SXB-LIVE-DIVIDEND",
                                format!("host bootstrap dividend encoding: {error}"),
                            ),
                        );
                    }
                };
                match dividends::share_dividend_runtime(owner, encoded.len(), None) {
                    Ok(shared) => Some(shared),
                    Err(failure) => return LiveHandleResponse::failure(None, failure),
                }
            }
            None => None,
        };
        let company_day = match company_day {
            Some(domain) => match share_company_day_domain(domain) {
                Ok(shared) => Some(shared),
                Err(failure) => return LiveHandleResponse::failure(None, failure),
            },
            None => None,
        };
        let termination_events = match termination_events {
            Some(snapshot) => {
                match encode_termination_event_snapshot(&snapshot) {
                    Ok(_) => {}
                    Err(error) => {
                        return LiveHandleResponse::failure(
                            None,
                            LiveFailure::diagnostic(
                                "SXB-LIVE-TERMINATION",
                                format!("host bootstrap termination event encoding: {error}"),
                            ),
                        );
                    }
                };
                Some(Arc::new(SharedTerminationEvents { snapshot }))
            }
            None => None,
        };
        let termination_store = match termination_store {
            Some(snapshot) => match share_termination_workflow(snapshot) {
                Ok(shared) => Some(shared),
                Err(failure) => return LiveHandleResponse::failure(None, failure),
            },
            None => None,
        };
        if let Some(store) = termination_store.as_deref() {
            if let Err(failure) =
                termination::validate_runtime_workflow_closure(&runtime, &store.workflow)
            {
                return LiveHandleResponse::failure(None, failure);
            }
        }
        let committed = LiveCommittedStateV1 {
            runtime,
            market: Arc::new(market_state),
            primary_instrument_id: Some(primary_instrument_id.clone()),
            bootstrap_hash: Some(bootstrap_hash.clone()),
            product_catalog,
            product_quotes,
            fund_runtime,
            dividend_runtime,
            company_day,
            campaign_start_configuration,
            termination_events,
            termination_store,
            public_events: None,
        };
        let (handle_id, observation) = match create_committed_handle(committed) {
            Ok(value) => value,
            Err(failure) => return LiveHandleResponse::failure(None, failure),
        };
        LiveHandleResponse::success(
            "BOOTSTRAPPED",
            handle_id,
            observation,
            Some(json!({
                "bootstrapVersion": 1,
                "primaryInstrumentId": primary_instrument_id,
                "marketCount": market_count,
                "accountCount": account_count,
                "configurationHash": configuration_hash,
                "compositionHash": composition_hash,
                "bootstrapHash": bootstrap_hash,
            })),
            None,
        )
    })
}

fn install_host_runtime_bootstrap(
    input: HostRuntimeBootstrapResultV1,
) -> Result<(u64, Observation, BootstrapHostRuntimeResult), LiveFailure> {
    let HostRuntimeBootstrapResultV1 {
        runtime,
        market_state,
        primary_instrument_id,
        product_catalog,
        product_quotes,
        fund_runtime,
        dividend_runtime,
        company_day,
        campaign_start_configuration,
        termination_events,
        termination_store,
        configuration_hash,
        composition_hash,
        bootstrap_hash,
        market_count,
        account_count,
    } = input;
    let product_catalog = product_catalog
        .map(|snapshot| {
            let encoded = encode_product_catalog_binary(snapshot.catalog()).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-CATALOG",
                    format!("host bootstrap catalog encoding: {error}"),
                )
            })?;
            share_product_catalog(snapshot, encoded.len(), None)
        })
        .transpose()?;
    let product_quotes = product_quotes
        .map(|snapshot| {
            let encoded = encode_commodity_quotes_binary(&snapshot).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    format!("host bootstrap product quote encoding: {error}"),
                )
            })?;
            product_quotes::share_product_quotes(snapshot, encoded.len(), None)
        })
        .transpose()?;
    let fund_runtime = fund_runtime
        .map(|owner| {
            let encoded = encode_fund_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-FUND",
                    format!("host bootstrap fund encoding: {error}"),
                )
            })?;
            funds::share_fund_runtime(owner, encoded.len(), None)
        })
        .transpose()?;
    let dividend_runtime = dividend_runtime
        .map(|owner| {
            let encoded = encode_dividend_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-DIVIDEND",
                    format!("host bootstrap dividend encoding: {error}"),
                )
            })?;
            dividends::share_dividend_runtime(owner, encoded.len(), None)
        })
        .transpose()?;
    let company_day = company_day.map(share_company_day_domain).transpose()?;
    let termination_events = termination_events
        .map(|snapshot| {
            encode_termination_event_snapshot_binary(&snapshot).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("host bootstrap termination event encoding: {error}"),
                )
            })?;
            Ok(Arc::new(SharedTerminationEvents { snapshot }))
        })
        .transpose()?;
    let termination_store = termination_store
        .map(share_termination_workflow)
        .transpose()?;
    if let Some(store) = termination_store.as_deref() {
        termination::validate_runtime_workflow_closure(&runtime, &store.workflow)?;
    }
    let committed = LiveCommittedStateV1 {
        runtime,
        market: Arc::new(market_state),
        primary_instrument_id: Some(primary_instrument_id.clone()),
        bootstrap_hash: Some(bootstrap_hash.clone()),
        product_catalog,
        product_quotes,
        fund_runtime,
        dividend_runtime,
        company_day,
        campaign_start_configuration,
        termination_events,
        termination_store,
        public_events: None,
    };
    let (handle_id, observation) = create_committed_handle(committed)?;
    let result = BootstrapHostRuntimeResult {
        bootstrap_version: 1,
        primary_instrument_id,
        market_count: u64::try_from(market_count).map_err(|_| {
            LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "market count exceeds u64")
        })?,
        account_count: u64::try_from(account_count).map_err(|_| {
            LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "account count exceeds u64")
        })?,
        configuration_hash,
        composition_hash,
        bootstrap_hash,
    };
    Ok((handle_id, observation, result))
}

pub(crate) fn op_114_bootstrap_host_runtime_wire_typed(
    handle_id: u64,
    request: &sxb_protocol::generated::sxb::protocol::SxbOp114BootstrapHostRuntimeRequestV1T,
) -> Result<
    crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess,
    crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure,
> {
    if handle_id != 0 {
        return Err(
            crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request(
                "operation 114 requires handleId 0",
            ),
        );
    }
    let input = decode_host_runtime_bootstrap_protocol(request).map_err(|failure| {
        crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure {
            code: failure.diagnostic_code(),
            detail: Some(failure.diagnostic().to_owned()),
            handle_id: None,
            observation: None,
        }
    })?;
    let (handle_id, observation, result) =
        install_host_runtime_bootstrap(input).map_err(|failure| {
            crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(0, failure)
        })?;
    let result = encode_op_114_result(result).map_err(
        crate::live_runtime_handle::live_protocol_dispatch::LiveDispatchFailure::request,
    )?;
    Ok(
        crate::live_runtime_handle::live_protocol_dispatch::TypedSuccess {
            status: sxb_protocol::generated::sxb::protocol::LiveStatus::BOOTSTRAPPED,
            diagnostic_code: None,
            diagnostic: None,
            handle_id: Some(handle_id),
            observation: Some(
                crate::live_runtime_handle::live_protocol_dispatch::wire_observation(&observation),
            ),
            result: sxb_protocol::OperationResultLowT::NONE,
            high_result: sxb_protocol::OperationResultHighT::SxbOp114BootstrapHostRuntimeResultV1(
                Box::new(result),
            ),
        },
    )
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[cfg(test)]
struct CommittedRestoreRequest {
    committed_snapshot_version: u32,
    runtime_snapshot_json: Box<RawValue>,
    #[serde(default)]
    market_state_json: Option<String>,
    #[serde(default)]
    primary_instrument_id: Option<String>,
    #[serde(default)]
    bootstrap_hash: Option<String>,
    #[serde(default)]
    committed_state_hash: Option<String>,
    product_catalog_json: Option<Box<RawValue>>,
    product_quote_json: Option<Box<RawValue>>,
    fund_runtime_json: Option<Box<RawValue>>,
    dividend_runtime_json: Option<Box<RawValue>>,
    #[serde(default)]
    company_day_json: Option<String>,
    #[serde(default)]
    company_lifecycle_json: Option<String>,
    #[serde(default)]
    company_catalog_json: Option<String>,
    #[serde(default)]
    termination_events_json: Option<String>,
    #[serde(default)]
    termination_store_json: Option<String>,
    #[serde(default)]
    campaign_start_configuration_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    public_events_json: Option<Box<RawValue>>,
}

struct CommittedStateBinaryRestoreParts<'a> {
    runtime_snapshot: &'a [u8],
    market_state_snapshot: &'a [u8],
    primary_instrument_id: Option<&'a str>,
    bootstrap_hash: Option<&'a str>,
    committed_state_hash: Option<&'a str>,
    product_catalog_snapshot: Option<&'a [u8]>,
    product_quote_snapshot: Option<&'a [u8]>,
    fund_runtime_snapshot: Option<&'a [u8]>,
    dividend_runtime_snapshot: Option<&'a [u8]>,
    company_day_snapshot: Option<&'a [u8]>,
    company_catalog_snapshot: Option<&'a [u8]>,
    termination_events_snapshot: Option<&'a [u8]>,
    termination_store_snapshot: Option<&'a [u8]>,
    campaign_start_configuration_snapshot: Option<&'a [u8]>,
    public_events_snapshot: Option<&'a [u8]>,
}

struct RestoredCommittedStateV1 {
    committed: LiveCommittedStateV1,
    legacy_committed_state_hash: Option<String>,
    requires_canonical_rewrite: bool,
}

#[cfg(test)]
fn restore_committed_state(source: &str) -> Result<LiveCommittedStateV1, LiveFailure> {
    let request: CommittedRestoreRequest = parse_request(source)?;
    if request.committed_snapshot_version == 1 {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-MIGRATION-REQUIRED",
            "committed snapshot v1 lacks reconstructible market session clock fields",
        ));
    }
    if request.committed_snapshot_version != 2 {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "committed snapshot version is unsupported",
        ));
    }
    if request.committed_state_hash.is_none() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "committed snapshot v2 requires committedStateHash",
        ));
    }
    let runtime_snapshot = decode_live_cash_stock_snapshot(request.runtime_snapshot_json.get())
        .and_then(|snapshot| encode_live_cash_stock_snapshot_binary(&snapshot))
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-CANONICAL",
                format!("legacy restore runtime snapshot: {error}"),
            )
        })?;
    let market_source = request.market_state_json.as_deref().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "committed snapshot v2 requires marketStateJson",
        )
    })?;
    let market_state_snapshot = decode_live_market_state(market_source)
        .and_then(|market| encode_live_market_state_binary(&market))
        .map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-MARKET",
                format!("legacy restore market state: {error}"),
            )
        })?;
    let product_catalog_snapshot = request
        .product_catalog_json
        .as_deref()
        .map(|source| {
            decode_product_catalog(source.get())
                .and_then(|snapshot| encode_product_catalog_binary(snapshot.catalog()))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-PRODUCT-CATALOG",
                        format!("legacy restore catalog: {error}"),
                    )
                })
        })
        .transpose()?;
    let product_quote_snapshot = request
        .product_quote_json
        .as_deref()
        .map(|source| {
            decode_commodity_quotes(source.get())
                .and_then(|snapshot| encode_commodity_quotes_binary(&snapshot))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-PRODUCT-QUOTE",
                        format!("legacy restore quotes: {error}"),
                    )
                })
        })
        .transpose()?;
    let fund_runtime_snapshot = request
        .fund_runtime_json
        .as_deref()
        .map(|source| {
            decode_fund_runtime_snapshot(source.get())
                .and_then(|runtime| encode_fund_runtime_snapshot_binary(&runtime))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-FUND",
                        format!("legacy restore fund runtime: {error}"),
                    )
                })
        })
        .transpose()?;
    let dividend_runtime_snapshot = request
        .dividend_runtime_json
        .as_deref()
        .map(|source| {
            decode_dividend_runtime_snapshot(source.get())
                .and_then(|runtime| encode_dividend_runtime_snapshot_binary(&runtime))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-DIVIDEND",
                        format!("legacy restore dividend runtime: {error}"),
                    )
                })
        })
        .transpose()?;
    let company_day_snapshot = match (
        request.company_day_json.as_deref(),
        request.company_lifecycle_json.as_deref(),
    ) {
        (Some(day), legacy) => {
            let day = decode_company_day_snapshot(day).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("legacy restore company day: {error}"),
                )
            })?;
            if let Some(legacy) = legacy {
                let legacy = decode_company_lifecycle_snapshot(legacy).map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-LIFECYCLE",
                        format!("legacy restore company lifecycle: {error}"),
                    )
                })?;
                if &legacy != day.lifecycle() {
                    return Err(LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-DAY",
                        "legacy company day and lifecycle snapshot disagree",
                    ));
                }
            }
            Some(encode_company_day_snapshot_binary(&day).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("legacy restore company day encoding: {error}"),
                )
            })?)
        }
        (None, Some(legacy)) => {
            let legacy = decode_company_lifecycle_snapshot(legacy).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-LIFECYCLE",
                    format!("legacy restore company lifecycle: {error}"),
                )
            })?;
            let day =
                CompanyDaySnapshotV1::from_legacy_lifecycle_snapshot(legacy).map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-DAY",
                        format!("legacy restore company day wrap: {error}"),
                    )
                })?;
            Some(encode_company_day_snapshot_binary(&day).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("legacy restore company day encoding: {error}"),
                )
            })?)
        }
        (None, None) => None,
    };
    let company_catalog_snapshot = request
        .company_catalog_json
        .as_deref()
        .map(|source| {
            decode_company_catalog(source)
                .and_then(|catalog| encode_company_catalog_binary(&catalog))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-LIFECYCLE",
                        format!("legacy restore company catalog: {error}"),
                    )
                })
        })
        .transpose()?;
    let termination_events_snapshot = request
        .termination_events_json
        .as_deref()
        .map(|source| {
            decode_termination_event_snapshot(source)
                .and_then(|snapshot| encode_termination_event_snapshot_binary(&snapshot))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-TERMINATION",
                        format!("legacy restore termination events: {error}"),
                    )
                })
        })
        .transpose()?;
    let termination_store_snapshot = request
        .termination_store_json
        .as_deref()
        .map(|source| {
            decode_termination_store_snapshot(source)
                .and_then(|snapshot| encode_termination_store_snapshot_binary(&snapshot))
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-TERMINATION",
                        format!("legacy restore termination store: {error}"),
                    )
                })
        })
        .transpose()?;
    let public_events_snapshot = request
        .public_events_json
        .as_deref()
        .map(|source| {
            PublicEventStoreV1::decode_snapshot(source.get())
                .and_then(|store| store.encode_binary())
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-PUBLIC-EVENT",
                        format!("legacy restore public events: {error}"),
                    )
                })
        })
        .transpose()?;
    let parts = CommittedStateBinaryRestoreParts {
        runtime_snapshot: &runtime_snapshot,
        market_state_snapshot: &market_state_snapshot,
        primary_instrument_id: request.primary_instrument_id.as_deref(),
        bootstrap_hash: request.bootstrap_hash.as_deref(),
        committed_state_hash: request.committed_state_hash.as_deref(),
        product_catalog_snapshot: product_catalog_snapshot.as_deref(),
        product_quote_snapshot: product_quote_snapshot.as_deref(),
        fund_runtime_snapshot: fund_runtime_snapshot.as_deref(),
        dividend_runtime_snapshot: dividend_runtime_snapshot.as_deref(),
        company_day_snapshot: company_day_snapshot.as_deref(),
        company_catalog_snapshot: company_catalog_snapshot.as_deref(),
        termination_events_snapshot: termination_events_snapshot.as_deref(),
        termination_store_snapshot: termination_store_snapshot.as_deref(),
        campaign_start_configuration_snapshot: request
            .campaign_start_configuration_snapshot
            .as_deref(),
        public_events_snapshot: public_events_snapshot.as_deref(),
    };
    restore_committed_state_binary_parts(&parts).map(|restored| restored.committed)
}

fn restore_committed_state_binary_parts(
    parts: &CommittedStateBinaryRestoreParts<'_>,
) -> Result<RestoredCommittedStateV1, LiveFailure> {
    let (market_state, market_state_hash_candidates) =
        decode_live_market_state_binary_with_state_hash_candidates(parts.market_state_snapshot)
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-MARKET",
                    format!("committed restore market state: {error}"),
                )
            })?;
    let mut requires_canonical_rewrite = market_state_hash_candidates.len() > 1;
    let market = Arc::new(market_state);
    if (parts.product_quote_snapshot.is_some() || parts.fund_runtime_snapshot.is_some())
        && parts.product_catalog_snapshot.is_none()
    {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "committed snapshot product quotes or fund runtime require a product catalog",
        ));
    }
    if parts.fund_runtime_snapshot.is_some() && parts.product_quote_snapshot.is_none() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "committed fund runtime requires product quotes",
        ));
    }
    let runtime =
        LiveCashStockRuntimeV1::restore_binary_snapshot(parts.runtime_snapshot, market.view())
            .map_err(|error| runtime_failure(error, None))?;
    if parts.primary_instrument_id.is_some() != parts.bootstrap_hash.is_some() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "primaryInstrumentId and bootstrapHash must be paired",
        ));
    }
    if parts.bootstrap_hash.is_some() && parts.committed_state_hash.is_none() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "host bootstrap restore requires committedStateHash",
        ));
    }
    if parts
        .primary_instrument_id
        .is_some_and(|instrument_id| market.view().quote(instrument_id).is_none())
    {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            "primaryInstrumentId is absent from the restored runtime",
        ));
    }
    let catalog = parts
        .product_catalog_snapshot
        .map(|source| {
            decode_product_catalog_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-CATALOG",
                    format!("committed restore catalog: {error}"),
                )
            })
        })
        .transpose()?;
    let quotes = parts
        .product_quote_snapshot
        .map(|source| {
            decode_commodity_quotes_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    format!("committed restore quotes: {error}"),
                )
            })
        })
        .transpose()?;
    let fund = parts
        .fund_runtime_snapshot
        .map(|source| {
            decode_fund_runtime_snapshot_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-FUND",
                    format!("committed restore fund runtime: {error}"),
                )
            })
        })
        .transpose()?;
    let dividend = parts
        .dividend_runtime_snapshot
        .map(|source| {
            decode_dividend_runtime_snapshot_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-DIVIDEND",
                    format!("committed restore dividend runtime: {error}"),
                )
            })
        })
        .transpose()?;
    if let (Some(catalog), Some(quotes)) = (catalog.as_ref(), quotes.as_ref()) {
        for key in quotes.registry().series().keys() {
            if catalog.catalog().registry().record(key).is_none() {
                return Err(LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    "committed restore quotes reference commodities outside the catalog",
                ));
            }
        }
    }
    if fund
        .as_ref()
        .is_some_and(|value| value.service_tick().is_none() || value.service_day().is_none())
    {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-FUND-RUNTIME-REQUIRED",
            "committed restore fund runtime must contain its service clock",
        ));
    }
    if dividend
        .as_ref()
        .is_some_and(|value| value.service_day().is_none())
    {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED",
            "committed restore dividend runtime must contain its service day",
        ));
    }
    validate_live_market_side_domain_clock_state(
        market.clock(),
        &LiveMarketSideDomainStateV1 {
            fund_runtime: fund.clone(),
            dividend_runtime: dividend.clone(),
            company_day: None,
        },
    )
    .map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-LIVE-CANONICAL",
            format!("committed side-domain clock closure: {error}"),
        )
    })?;
    let has_company_input = parts.company_day_snapshot.is_some();
    if has_company_input != parts.company_catalog_snapshot.is_some() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-COMPANY-DAY",
            "committed company day snapshot and company catalog must be paired",
        ));
    }
    if parts.termination_events_snapshot.is_some() != parts.termination_store_snapshot.is_some() {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-TERMINATION",
            "committed termination events and store snapshots must be paired",
        ));
    }
    if parts.termination_events_snapshot.is_some() && !has_company_input {
        return Err(LiveFailure::diagnostic(
            "SXB-LIVE-TERMINATION",
            "committed termination domains require company day and catalog",
        ));
    }
    let mut company_lifecycle_hash_candidates = Vec::new();
    let mut company_day_hash_candidates = Vec::new();
    let company_day = match parts.company_catalog_snapshot {
        Some(catalog_snapshot) => {
            let catalog = decode_company_catalog_binary(catalog_snapshot).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-LIFECYCLE",
                    format!("committed restore company catalog: {error}"),
                )
            })?;
            let (
                snapshot,
                lifecycle_candidates,
                day_candidates,
                company_requires_canonical_rewrite,
            ) = decode_company_day_snapshot_binary_with_state_hash_candidates(
                parts.company_day_snapshot.ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-DAY",
                        "committed company catalog requires company day snapshot",
                    )
                })?,
            )
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("committed restore company day: {error}"),
                )
            })?;
            company_lifecycle_hash_candidates = lifecycle_candidates;
            company_day_hash_candidates = day_candidates;
            requires_canonical_rewrite |= company_requires_canonical_rewrite;
            let domain = CompanyDayDomainV1::restore(snapshot, catalog).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("committed restore company day: {error}"),
                )
            })?;
            Some(share_company_day_domain(domain)?)
        }
        None => None,
    };
    let company_committed_hash_candidates = company_day.as_deref().map(|value| {
        if value.legacy_hash_compatible {
            company_lifecycle_hash_candidates.clone()
        } else {
            company_day_hash_candidates.clone()
        }
    });
    let termination_events_decoded = parts
        .termination_events_snapshot
        .map(|source| {
            decode_termination_event_snapshot_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed restore termination events: {error}"),
                )
            })
        })
        .transpose()?;
    let termination_store_decoded = parts
        .termination_store_snapshot
        .map(|source| {
            decode_termination_store_snapshot_binary(source).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed restore termination store: {error}"),
                )
            })
        })
        .transpose()?;
    let restored_workflow = match termination_store_decoded.as_ref() {
        Some(store) => NpcTerminationWorkflowV1::restore(store.clone()).map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-SNAPSHOT",
                format!("committed restore termination workflow: {error}"),
            )
        })?,
        None => NpcTerminationWorkflowV1::new().map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-SNAPSHOT",
                format!("empty termination workflow restore: {error}"),
            )
        })?,
    };
    termination::validate_runtime_workflow_closure(&runtime, &restored_workflow)?;
    if let (Some(events), Some(store)) = (
        termination_events_decoded.as_ref(),
        termination_store_decoded.as_ref(),
    ) {
        let snapshot = company_day
            .as_deref()
            .ok_or_else(|| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    "committed termination domains require company day",
                )
            })?
            .domain
            .lifecycle()
            .capture_snapshot()
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed termination company snapshot: {error}"),
                )
            })?;
        let all_empty = snapshot.states().is_empty()
            && events.events().is_empty()
            && store.price_records().is_empty()
            && store.plans().is_empty()
            && store.settlement_entries().is_empty()
            && store.queues().is_empty()
            && store.batches().is_empty()
            && store.cashflows().is_empty()
            && store.quotes().is_empty();
        if !all_empty {
            sxb_corporate::CorporateStatePartV1::new(
                runtime.generation_id(),
                events,
                store,
                &snapshot,
            )
            .map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed termination closure: {error}"),
                )
            })?;
        }
    }

    let product_catalog = catalog
        .map(|snapshot| {
            let encoded = encode_product_catalog_binary(snapshot.catalog()).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-CATALOG",
                    format!("committed restore catalog encoding: {error}"),
                )
            })?;
            share_product_catalog(snapshot, encoded.len(), None)
        })
        .transpose()?;
    let product_quotes = quotes
        .map(|snapshot| {
            let encoded = encode_commodity_quotes_binary(&snapshot).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    format!("committed restore quote encoding: {error}"),
                )
            })?;
            product_quotes::share_product_quotes(snapshot, encoded.len(), None)
        })
        .transpose()?;
    let fund_runtime = fund
        .map(|owner| {
            let encoded = encode_fund_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-FUND",
                    format!("committed restore fund encoding: {error}"),
                )
            })?;
            funds::share_fund_runtime(owner, encoded.len(), None)
        })
        .transpose()?;
    let dividend_runtime = dividend
        .map(|owner| {
            let encoded = encode_dividend_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-DIVIDEND",
                    format!("committed restore dividend encoding: {error}"),
                )
            })?;
            dividends::share_dividend_runtime(owner, encoded.len(), None)
        })
        .transpose()?;
    let termination_events = termination_events_decoded
        .map(|snapshot| {
            encode_termination_event_snapshot_binary(&snapshot).map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-TERMINATION",
                    format!("committed restore termination event encoding: {error}"),
                )
            })?;
            Ok::<_, LiveFailure>(Arc::new(SharedTerminationEvents { snapshot }))
        })
        .transpose()?;
    let termination_store = termination_store_decoded
        .map(share_termination_workflow)
        .transpose()?;
    let campaign_start_configuration = parts
        .campaign_start_configuration_snapshot
        .map(|source| {
            CampaignStartConfigurationV1::decode_binary(source).map_err(|failure| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-CANONICAL",
                    format!("committed restore campaign start configuration: {failure}"),
                )
            })
        })
        .transpose()?;
    let public_events = parts
        .public_events_snapshot
        .map(|source| {
            PublicEventStoreV1::decode_binary(source)
                .map(Arc::new)
                .map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-PUBLIC-EVENT",
                        format!("committed restore public events: {error}"),
                    )
                })
        })
        .transpose()?;
    let committed = LiveCommittedStateV1 {
        runtime,
        market,
        primary_instrument_id: parts.primary_instrument_id.map(str::to_owned),
        bootstrap_hash: parts.bootstrap_hash.map(str::to_owned),
        product_catalog,
        product_quotes,
        fund_runtime,
        dividend_runtime,
        company_day,
        campaign_start_configuration,
        termination_events,
        termination_store,
        public_events,
    };
    let mut legacy_committed_state_hash = None;
    if let Some(expected) = parts.committed_state_hash {
        let snapshot = committed
            .runtime
            .capture_snapshot()
            .map_err(|error| runtime_failure(error, None))?;
        let actual = committed
            .state_hash_for_runtime_hash(snapshot.state_hash())
            .map_err(|failure| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-CANONICAL",
                    failure
                        .diagnostic
                        .unwrap_or_else(|| "restored committed state hash failed".to_owned()),
                )
            })?;
        if actual != expected {
            let legacy_candidates = committed
                .state_hash_candidates_for_runtime_hash(
                    snapshot.state_hash(),
                    &market_state_hash_candidates,
                    company_committed_hash_candidates.as_deref(),
                )
                .map_err(|failure| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-CANONICAL",
                        failure.diagnostic.unwrap_or_else(|| {
                            "restored legacy committed state hash failed".to_owned()
                        }),
                    )
                })?;
            if legacy_candidates
                .iter()
                .any(|candidate| candidate != &actual && candidate == expected)
            {
                legacy_committed_state_hash = Some(expected.to_owned());
            } else {
                return Err(LiveFailure::diagnostic(
                    "SXB-LIVE-CANONICAL",
                    "committedStateHash does not match the restored committed state",
                ));
            }
        }
    }
    let requires_canonical_rewrite =
        requires_canonical_rewrite || legacy_committed_state_hash.is_some();
    Ok(RestoredCommittedStateV1 {
        committed,
        legacy_committed_state_hash,
        requires_canonical_rewrite,
    })
}

#[cfg(test)]
pub(crate) fn restore(source: &str) -> String {
    guarded(None, || {
        let has_committed_envelope =
            serde_json::from_str::<Value>(source)
                .ok()
                .is_some_and(|value| {
                    value
                        .as_object()
                        .is_some_and(|object| object.contains_key("committedSnapshotVersion"))
                });
        let committed = if has_committed_envelope {
            match restore_committed_state(source) {
                Ok(committed) => committed,
                Err(failure) => return LiveHandleResponse::failure(None, failure),
            }
        } else {
            return LiveHandleResponse::failure(
                None,
                LiveFailure::diagnostic(
                    "SXB-LIVE-MIGRATION-REQUIRED",
                    "legacy execution-only snapshot has no reconstructible market owner",
                ),
            );
        };
        let (handle_id, observation) = match create_committed_handle(committed) {
            Ok(value) => value,
            Err(failure) => return LiveHandleResponse::failure(None, failure),
        };
        LiveHandleResponse::success("RESTORED", handle_id, observation, None, None)
    })
}

#[cfg(test)]
pub(crate) fn preview(handle_id: u64, source: &str) -> String {
    preview_with_intent(handle_id, source, SubmissionIntent::Cash)
}

#[cfg(test)]
pub(crate) fn preview_margin_long(handle_id: u64, source: &str) -> String {
    preview_with_intent(handle_id, source, SubmissionIntent::MarginLong)
}

#[cfg(test)]
pub(crate) fn preview_close_short(handle_id: u64, source: &str) -> String {
    preview_with_intent(handle_id, source, SubmissionIntent::CloseShort)
}

#[cfg(test)]
fn preview_with_intent(handle_id: u64, source: &str, intent: SubmissionIntent) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: FencedSubmissionRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let command = request
                .command
                .into_command(entry.committed.market.view())?;
            ensure_account_can_trade(
                &entry.committed.runtime,
                &observation,
                command.account_id(),
                intent.opens_new_risk(command.side()),
            )?;
            let market_view = entry.committed.market.view();
            let (preview, reservation) = match intent {
                SubmissionIntent::Cash => entry
                    .committed
                    .runtime
                    .preview_with_reservation(&command, market_view),
                SubmissionIntent::MarginLong => entry
                    .committed
                    .runtime
                    .preview_margin_long(&command, market_view),
                SubmissionIntent::CloseShort => entry
                    .committed
                    .runtime
                    .preview_close_short(&command, market_view),
            }
            .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
            let mut result = preview_json(&preview);
            result["reservation"] = serde_json::to_value(reservation_view(
                &reservation,
                &observation,
                entry.committed.market.clock().ticks_per_day(),
            )?)
            .map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, result))
        }) {
            Ok((observation, preview)) => LiveHandleResponse::success(
                "PREVIEWED",
                handle_id,
                observation,
                Some(preview),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn submit(handle_id: u64, source: &str) -> String {
    submit_with_intent(handle_id, source, SubmissionIntent::Cash)
}

#[cfg(test)]
pub(crate) fn submit_margin_long(handle_id: u64, source: &str) -> String {
    submit_with_intent(handle_id, source, SubmissionIntent::MarginLong)
}

#[cfg(test)]
pub(crate) fn submit_close_short(handle_id: u64, source: &str) -> String {
    submit_with_intent(handle_id, source, SubmissionIntent::CloseShort)
}

#[cfg(test)]
pub(crate) fn submit_open_short(handle_id: u64, source: &str) -> String {
    short::submit_open_short(handle_id, source)
}

#[cfg(test)]
fn submit_with_intent(handle_id: u64, source: &str, intent: SubmissionIntent) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedSubmissionRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let command = request
                .command
                .into_command(entry.committed.market.view())?;
            ensure_account_can_trade(
                &entry.committed.runtime,
                &before,
                command.account_id(),
                intent.opens_new_risk(command.side()),
            )?;
            let mut candidate = entry.committed.runtime.clone();
            let market_view = entry.committed.market.view();
            let result = match intent {
                SubmissionIntent::Cash => candidate.submit(&command, market_view),
                SubmissionIntent::MarginLong => candidate.submit_margin_long(&command, market_view),
                SubmissionIntent::CloseShort => candidate.submit_close_short(&command, market_view),
            }
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            match result.status() {
                OrderCommandStatus::Accepted => {
                    let result_json = full_order_result_json(
                        &candidate,
                        &result,
                        &before,
                        entry.committed.market.clock().ticks_per_day(),
                    )?;
                    commit_candidate(
                        handle_id,
                        entry,
                        candidate,
                        before,
                        "APPLIED",
                        result_json,
                        None,
                    )
                }
                OrderCommandStatus::Replayed | OrderCommandStatus::Rejected => {
                    if result.status() == OrderCommandStatus::Rejected {
                        Ok(LiveHandleResponse::rejected(
                            handle_id,
                            before,
                            rejected_order_result_json(&result),
                        ))
                    } else {
                        let result_json = full_order_result_json(
                            &entry.committed.runtime,
                            &result,
                            &before,
                            entry.committed.market.clock().ticks_per_day(),
                        )?;
                        Ok(LiveHandleResponse::success(
                            "REPLAYED",
                            handle_id,
                            before,
                            Some(result_json),
                            None,
                        ))
                    }
                }
                _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum SubmissionIntent {
    Cash,
    MarginLong,
    CloseShort,
}

impl SubmissionIntent {
    /// 只有新增风险的意图需要受未清偿欠款门禁；卖出平多和回补空头必须始终可执行。
    const fn opens_new_risk(self, side: OrderSide) -> bool {
        match self {
            Self::Cash => matches!(side, OrderSide::Buy),
            Self::MarginLong => true,
            Self::CloseShort => false,
        }
    }
}

/// 账户级交易门禁：未清偿欠款只拦截新增风险，不能连带锁死减仓、平仓与撤单。
///
/// 该拒绝必须走可恢复错误契约 `SXB-LIVE-ACCOUNT-INDEBTED`（映射为 `ACCOUNT_INDEBTED`），
/// 不能返回未登记的异常码，否则宿主会把整条 Rust trading authority 当成 Fatal 关闭，
/// 玩家界面会表现为右侧交易面板全部不可用。
pub(super) fn ensure_account_can_trade(
    runtime: &LiveCashStockRuntimeV1,
    observation: &Observation,
    account_id: &str,
    opens_new_risk: bool,
) -> Result<(), LiveFailure> {
    if opens_new_risk
        && runtime
            .has_outstanding_debt(account_id)
            .map_err(|error| runtime_failure(error, Some(observation.clone())))?
    {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-ACCOUNT-INDEBTED",
            observation.clone(),
        )
        .diagnostic_with(
            "outstanding debt blocks new risk; cancel, reduce positions, or repay before opening new positions",
        ));
    }
    Ok(())
}

#[cfg(test)]
pub(crate) fn cancel(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedCancelRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let command = request
                .command
                .into_command(entry.committed.market.view())?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .cancel(&command, entry.committed.market.view())
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            match result.status() {
                OrderCommandStatus::Cancelled | OrderCommandStatus::Expired => {
                    let result_json = full_order_result_json(
                        &candidate,
                        &result,
                        &before,
                        entry.committed.market.clock().ticks_per_day(),
                    )?;
                    commit_candidate(
                        handle_id,
                        entry,
                        candidate,
                        before,
                        "APPLIED",
                        result_json,
                        None,
                    )
                }
                OrderCommandStatus::Replayed | OrderCommandStatus::Rejected => {
                    if result.status() == OrderCommandStatus::Rejected {
                        Ok(LiveHandleResponse::rejected(
                            handle_id,
                            before,
                            rejected_order_result_json(&result),
                        ))
                    } else {
                        let result_json = full_order_result_json(
                            &entry.committed.runtime,
                            &result,
                            &before,
                            entry.committed.market.clock().ticks_per_day(),
                        )?;
                        Ok(LiveHandleResponse::success(
                            "REPLAYED",
                            handle_id,
                            before,
                            Some(result_json),
                            None,
                        ))
                    }
                }
                _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn preview_with_intent_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
    intent: SubmissionIntent,
) -> Result<(Observation, &'static str, OrderPreviewResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let command = request
            .command
            .into_command(entry.committed.market.view())?;
        ensure_account_can_trade(
            &entry.committed.runtime,
            &observation,
            command.account_id(),
            intent.opens_new_risk(command.side()),
        )?;
        let market_view = entry.committed.market.view();
        let (preview, reservation) = match intent {
            SubmissionIntent::Cash => entry
                .committed
                .runtime
                .preview_with_reservation(&command, market_view),
            SubmissionIntent::MarginLong => entry
                .committed
                .runtime
                .preview_margin_long(&command, market_view),
            SubmissionIntent::CloseShort => entry
                .committed
                .runtime
                .preview_close_short(&command, market_view),
        }
        .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
        let reservation = reservation_view(
            &reservation,
            &observation,
            entry.committed.market.clock().ticks_per_day(),
        )?;
        Ok((
            observation,
            "PREVIEWED",
            preview_result_model(&preview, reservation),
        ))
    })
}

fn submit_with_intent_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
    intent: SubmissionIntent,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let command = request
            .command
            .into_command(entry.committed.market.view())?;
        ensure_account_can_trade(
            &entry.committed.runtime,
            &before,
            command.account_id(),
            intent.opens_new_risk(command.side()),
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let market_view = entry.committed.market.view();
        let result = match intent {
            SubmissionIntent::Cash => candidate.submit(&command, market_view),
            SubmissionIntent::MarginLong => candidate.submit_margin_long(&command, market_view),
            SubmissionIntent::CloseShort => candidate.submit_close_short(&command, market_view),
        }
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let ticks_per_day = entry.committed.market.clock().ticks_per_day();
        match result.status() {
            OrderCommandStatus::Accepted => {
                let model = full_order_result_model(&candidate, &result, &before, ticks_per_day)?;
                commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", model)
            }
            OrderCommandStatus::Replayed => Ok((
                before.clone(),
                "REPLAYED",
                full_order_result_model(&entry.committed.runtime, &result, &before, ticks_per_day)?,
            )),
            OrderCommandStatus::Rejected => {
                Ok((before, "REJECTED", rejected_order_result_model(&result)))
            }
            _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
        }
    })
}

fn cancel_live_typed(
    handle_id: u64,
    request: FencedCancelRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let command = request
            .command
            .into_command(entry.committed.market.view())?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .cancel(&command, entry.committed.market.view())
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let ticks_per_day = entry.committed.market.clock().ticks_per_day();
        match result.status() {
            OrderCommandStatus::Cancelled | OrderCommandStatus::Expired => {
                let model = full_order_result_model(&candidate, &result, &before, ticks_per_day)?;
                commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", model)
            }
            OrderCommandStatus::Replayed => Ok((
                before.clone(),
                "REPLAYED",
                full_order_result_model(&entry.committed.runtime, &result, &before, ticks_per_day)?,
            )),
            OrderCommandStatus::Rejected => {
                Ok((before, "REJECTED", rejected_order_result_model(&result)))
            }
            _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
        }
    })
}

fn op_002_preview_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderPreviewResultModel), LiveFailure> {
    preview_with_intent_live_typed(handle_id, request, SubmissionIntent::Cash)
}

fn op_003_submit_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    submit_with_intent_live_typed(handle_id, request, SubmissionIntent::Cash)
}

fn op_004_cancel_live_typed(
    handle_id: u64,
    request: FencedCancelRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    cancel_live_typed(handle_id, request)
}

fn op_018_preview_margin_long_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderPreviewResultModel), LiveFailure> {
    preview_with_intent_live_typed(handle_id, request, SubmissionIntent::MarginLong)
}

fn op_019_submit_margin_long_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    submit_with_intent_live_typed(handle_id, request, SubmissionIntent::MarginLong)
}

fn op_022_submit_open_short_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    short::submit_open_short_live_typed(handle_id, request)
}

fn op_023_preview_close_short_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderPreviewResultModel), LiveFailure> {
    preview_with_intent_live_typed(handle_id, request, SubmissionIntent::CloseShort)
}

fn op_024_submit_close_short_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    submit_with_intent_live_typed(handle_id, request, SubmissionIntent::CloseShort)
}

#[cfg(test)]
pub(crate) fn set_quotes(handle_id: u64, source: &str) -> String {
    removed_market_operation(handle_id, source, "SXB-LIVE-OP-REMOVED-SET-QUOTES")
}

#[cfg(test)]
pub(crate) fn set_external_quotes(handle_id: u64, source: &str) -> String {
    removed_market_operation(handle_id, source, "SXB-LIVE-OP-REMOVED-SET-EXTERNAL-QUOTES")
}

#[cfg(test)]
pub(crate) fn commit_ledger(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedLedgerCommitRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let transaction =
                decode_transaction_json(request.transaction.get()).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-LEDGER", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            let account_id = transaction.account_id().to_owned();
            let transaction_id = transaction.transaction_id().to_owned();
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .commit_ledger_transaction(transaction, entry.committed.market.view())
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let cash = candidate
                .cash_buckets(&account_id)
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let result_json = json!({
                "transactionId": transaction_id,
                "replayed": result == CommitResult::Replayed,
                "cashMinorUnits": cash[0].minor_units(),
            });
            if result == CommitResult::Replayed {
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
                    handle_id,
                    before,
                    Some(result_json),
                    None,
                ))
            } else {
                commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                )
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn install_product_catalog(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductCatalogInstallRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let catalog =
                decode_product_catalog_binary(&request.catalog_snapshot).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            publish_product_catalog(
                handle_id,
                entry,
                before,
                catalog,
                request.expected_sequence,
                "PRODUCT_CATALOG_INSTALLED",
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
fn publish_product_catalog(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    catalog: ProductCatalogSnapshotV1,
    expected_sequence: u64,
    applied_status: &'static str,
) -> Result<LiveHandleResponse, LiveFailure> {
    let catalog_snapshot = encode_product_catalog_binary(catalog.catalog()).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    let same_catalog = entry
        .committed
        .product_catalog
        .as_ref()
        .is_some_and(|existing| existing.snapshot == catalog);
    if same_catalog {
        let retry_after_lost_response = expected_sequence != entry.sequence
            && expected_sequence.checked_add(1) == Some(entry.sequence);
        if expected_sequence != entry.sequence && !retry_after_lost_response {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        return Ok(LiveHandleResponse::success(
            "UNCHANGED",
            handle_id,
            before,
            Some(json!({
                "catalogSnapshot": catalog_snapshot,
                "catalogStateHash": catalog.state_hash(),
                "changed": false,
            })),
            None,
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let catalog_state_hash = catalog.state_hash().to_owned();
    let shared_catalog = share_product_catalog(
        catalog,
        catalog_snapshot.len(),
        entry.committed.product_catalog.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.product_catalog = Some(shared_catalog);
    commit_committed_candidate(
        handle_id,
        entry,
        candidate,
        before,
        applied_status,
        json!({
            "catalogSnapshot": catalog_snapshot,
            "catalogStateHash": catalog_state_hash,
            "changed": true,
        }),
        None,
    )
}

fn publish_product_catalog_typed(
    entry: &mut HandleEntry,
    before: Observation,
    catalog: ProductCatalogSnapshotV1,
    expected_sequence: u64,
    applied_status: &'static str,
) -> Result<(Observation, &'static str, ProductCatalogMutationResultModel), LiveFailure> {
    let catalog_snapshot = encode_product_catalog_binary(catalog.catalog()).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    let same_catalog = entry
        .committed
        .product_catalog
        .as_ref()
        .is_some_and(|existing| existing.snapshot == catalog);
    if same_catalog {
        let retry_after_lost_response = expected_sequence != entry.sequence
            && expected_sequence.checked_add(1) == Some(entry.sequence);
        if expected_sequence != entry.sequence && !retry_after_lost_response {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        return Ok((
            before,
            "UNCHANGED",
            ProductCatalogMutationResultModel {
                changed: false,
                catalog_state_hash: catalog.state_hash().to_owned(),
            },
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let result = ProductCatalogMutationResultModel {
        changed: true,
        catalog_state_hash: catalog.state_hash().to_owned(),
    };
    let shared_catalog = share_product_catalog(
        catalog,
        catalog_snapshot.len(),
        entry.committed.product_catalog.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.product_catalog = Some(shared_catalog);
    commit_committed_candidate_typed(entry, candidate, before, applied_status, result)
}

fn op_029_install_product_catalog_live_typed(
    handle_id: u64,
    request: FencedProductCatalogInstallRequest,
) -> Result<(Observation, &'static str, ProductCatalogMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let catalog =
            decode_product_catalog_binary(&request.catalog_snapshot).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        publish_product_catalog_typed(
            entry,
            before,
            catalog,
            request.expected_sequence,
            "PRODUCT_CATALOG_INSTALLED",
        )
    })
}

fn op_031_observe_product_catalog_live_typed(
    handle_id: u64,
    request: FencedProductCatalogObservationRequest,
) -> Result<(Observation, &'static str, ProductCatalogMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let policy = request
            .policy
            .into_policy()
            .map_err(|failure| attach_observation(failure, &before))?;
        let venue = request
            .venue
            .into_policy()
            .map_err(|failure| attach_observation(failure, &before))?;
        let observations = request
            .observations
            .iter()
            .map(ProductCatalogObservationDto::to_domain)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|failure| attach_observation(failure, &before))?;
        let explicit_missing_keys = request
            .source_missing_commodity_keys
            .iter()
            .map(CommodityKeyDto::to_domain)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|failure| attach_observation(failure, &before))?;
        let existing_catalog = entry.committed.product_catalog.as_ref();
        let missing_keys = if explicit_missing_keys.is_empty() {
            existing_catalog
                .map(|existing| {
                    let observed = observations
                        .iter()
                        .map(|observation| observation.key().clone())
                        .collect::<std::collections::BTreeSet<_>>();
                    existing
                        .snapshot
                        .catalog()
                        .registry()
                        .records()
                        .keys()
                        .filter(|key| !observed.contains(*key))
                        .cloned()
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default()
        } else {
            explicit_missing_keys
        };
        let catalog = if let Some(existing) = existing_catalog {
            if existing.snapshot.catalog().registry().policy() != &policy
                || existing.snapshot.catalog().registry().venue() != &venue
            {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-PRODUCT-CATALOG-POLICY",
                    before,
                ));
            }
            existing
                .snapshot
                .catalog()
                .with_catalog_observations(&observations)
        } else {
            ProductCatalogV1::from_catalog_observations(policy, venue, &observations)
        }
        .map_err(|error| product_catalog_failure(error.to_string(), &before))?;
        let catalog = if missing_keys.is_empty() {
            catalog
        } else {
            let missing_day = request.source_missing_as_of_game_day.ok_or_else(|| {
                LiveFailure::with_observation(
                    "SXB-LIVE-PRODUCT-CATALOG-OBSERVATION",
                    before.clone(),
                )
                .diagnostic_with("source-missing day is required")
            })?;
            catalog
                .with_source_missing(&missing_keys, missing_day)
                .map_err(|error| product_catalog_failure(error.to_string(), &before))?
        };
        let snapshot = ProductCatalogSnapshotV1::new(catalog)
            .map_err(|error| product_catalog_failure(error.to_string(), &before))?;
        publish_product_catalog_typed(
            entry,
            before,
            snapshot,
            request.expected_sequence,
            "PRODUCT_CATALOG_UPDATED",
        )
    })
}

fn op_032_replace_product_indices_live_typed(
    handle_id: u64,
    request: FencedProductIndexReplacementRequest,
) -> Result<(Observation, &'static str, ProductCatalogMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let Some(existing) = entry.committed.product_catalog.as_ref() else {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before)
                    .diagnostic_with("product catalog is unavailable"),
            );
        };
        let indices = request
            .indices
            .into_iter()
            .map(ProductIndexDefinitionInputDto::into_domain)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|failure| attach_observation(failure, &before))?;
        let catalog =
            ProductCatalogV1::new(existing.snapshot.catalog().registry().clone(), indices)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
        let snapshot = ProductCatalogSnapshotV1::new(catalog).map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                .diagnostic_with(error.to_string())
        })?;
        publish_product_catalog_typed(
            entry,
            before,
            snapshot,
            request.expected_sequence,
            "PRODUCT_INDICES_REPLACED",
        )
    })
}

#[cfg(test)]
pub(crate) fn read_product_catalog(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductCatalogReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(catalog) = entry.committed.product_catalog.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_PRODUCT_CATALOG",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let catalog_snapshot = encode_product_catalog_binary(catalog.snapshot.catalog())
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(LiveHandleResponse::success(
                "PRODUCT_CATALOG",
                handle_id,
                before,
                Some(json!({
                    "catalogSnapshot": catalog_snapshot,
                    "catalogStateHash": catalog.snapshot.state_hash(),
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn read_product_catalog_live_typed(
    handle_id: u64,
    request: FencedProductCatalogReadRequest,
) -> Result<(Observation, &'static str, ProductCatalogReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(catalog) = entry.committed.product_catalog.as_ref() else {
            return Ok((
                before,
                "NO_PRODUCT_CATALOG",
                ProductCatalogReadResult {
                    catalog_snapshot: Vec::new(),
                    catalog_state_hash: String::new(),
                },
            ));
        };
        let catalog_snapshot =
            encode_product_catalog_binary(catalog.snapshot.catalog()).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        Ok((
            before,
            "PRODUCT_CATALOG",
            ProductCatalogReadResult {
                catalog_snapshot,
                catalog_state_hash: catalog.snapshot.state_hash().to_owned(),
            },
        ))
    })
}

#[cfg(test)]
pub(crate) fn observe_product_catalog(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductCatalogObservationRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let policy = request
                .policy
                .into_policy()
                .map_err(|failure| attach_observation(failure, &before))?;
            let venue = request
                .venue
                .into_policy()
                .map_err(|failure| attach_observation(failure, &before))?;
            let observations = request
                .observations
                .iter()
                .map(ProductCatalogObservationDto::to_domain)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            let missing_keys = request
                .source_missing_commodity_keys
                .iter()
                .map(CommodityKeyDto::to_domain)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            let catalog = if let Some(existing) = entry.committed.product_catalog.as_ref() {
                if existing.snapshot.catalog().registry().policy() != &policy
                    || existing.snapshot.catalog().registry().venue() != &venue
                {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-PRODUCT-CATALOG-POLICY",
                        before,
                    ));
                }
                existing
                    .snapshot
                    .catalog()
                    .with_catalog_observations(&observations)
            } else {
                ProductCatalogV1::from_catalog_observations(policy, venue, &observations)
            }
            .map_err(|error| product_catalog_failure(error.to_string(), &before))?;
            let catalog = if missing_keys.is_empty() {
                catalog
            } else {
                let missing_day = request.source_missing_as_of_game_day.ok_or_else(|| {
                    LiveFailure::with_observation(
                        "SXB-LIVE-PRODUCT-CATALOG-OBSERVATION",
                        before.clone(),
                    )
                    .diagnostic_with("source-missing day is required")
                })?;
                catalog
                    .with_source_missing(&missing_keys, missing_day)
                    .map_err(|error| product_catalog_failure(error.to_string(), &before))?
            };
            let snapshot = ProductCatalogSnapshotV1::new(catalog)
                .map_err(|error| product_catalog_failure(error.to_string(), &before))?;
            publish_product_catalog(
                handle_id,
                entry,
                before,
                snapshot,
                request.expected_sequence,
                "PRODUCT_CATALOG_UPDATED",
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn replace_product_indices(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductIndexReplacementRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let Some(existing) = entry.committed.product_catalog.as_ref() else {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before)
                        .diagnostic_with("product catalog is unavailable"),
                );
            };
            let indices = request
                .indices
                .into_iter()
                .map(ProductIndexDefinitionInputDto::into_domain)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            let catalog =
                ProductCatalogV1::new(existing.snapshot.catalog().registry().clone(), indices)
                    .map_err(|error| {
                        LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                            .diagnostic_with(error.to_string())
                    })?;
            let snapshot = ProductCatalogSnapshotV1::new(catalog).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            publish_product_catalog(
                handle_id,
                entry,
                before,
                snapshot,
                request.expected_sequence,
                "PRODUCT_INDICES_REPLACED",
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn read_current_commodity_contracts(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedCommodityContractReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            if request.game_day != before.day_id {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-CONTRACT", before)
                        .diagnostic_with("commodity contract game day differs from runtime day"),
                );
            }
            let Some(catalog) = entry.committed.product_catalog.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_PRODUCT_CATALOG",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let policy = request
                .policy
                .into_policy()
                .map_err(|failure| attach_observation(failure, &before))?;
            let contracts = catalog
                .snapshot
                .catalog()
                .current_commodity_contracts(&policy, request.game_day)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-CONTRACT", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            let encoded = contracts
                .values()
                .map(commodity_contract_json)
                .collect::<Vec<_>>();
            Ok(LiveHandleResponse::success(
                "PRODUCT_CONTRACTS",
                handle_id,
                before,
                Some(json!({
                    "catalogStateHash": catalog.snapshot.state_hash(),
                    "contracts": encoded,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_033_read_current_commodity_contracts_live_typed(
    handle_id: u64,
    request: FencedCommodityContractReadRequest,
) -> Result<
    (
        Observation,
        &'static str,
        CurrentCommodityContractsResultModel,
    ),
    LiveFailure,
> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        if request.game_day != before.day_id {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-CONTRACT", before)
                    .diagnostic_with("commodity contract game day differs from runtime day"),
            );
        }
        let Some(catalog) = entry.committed.product_catalog.as_ref() else {
            return Ok((
                before,
                "NO_PRODUCT_CATALOG",
                CurrentCommodityContractsResultModel {
                    catalog_state_hash: String::new(),
                    contracts: Vec::new(),
                },
            ));
        };
        let policy = request
            .policy
            .into_policy()
            .map_err(|failure| attach_observation(failure, &before))?;
        let contracts = catalog
            .snapshot
            .catalog()
            .current_commodity_contracts(&policy, request.game_day)
            .map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-CONTRACT", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        Ok((
            before,
            "PRODUCT_CONTRACTS",
            CurrentCommodityContractsResultModel {
                catalog_state_hash: catalog.snapshot.state_hash().to_owned(),
                contracts: contracts.values().map(commodity_contract_model).collect(),
            },
        ))
    })
}

#[cfg(test)]
fn commodity_contract_json(contract: &sxb_products::CommodityContractV1) -> Value {
    serde_json::to_value(commodity_contract_model(contract)).unwrap_or(Value::Null)
}

fn commodity_key_model(
    key: &sxb_products::CommodityKeyV1,
) -> crate::live_protocol_result_models::CommodityKeyViewModel {
    crate::live_protocol_result_models::CommodityKeyViewModel {
        source_mod_id: key.source_mod_id().to_owned(),
        commodity_id: key.commodity_id().to_owned(),
    }
}

fn commodity_contract_model(
    contract: &sxb_products::CommodityContractV1,
) -> crate::live_protocol_result_models::CommodityContractViewModel {
    crate::live_protocol_result_models::CommodityContractViewModel {
        commodity_key: commodity_key_model(contract.commodity()),
        series_id: contract.series_id().to_owned(),
        contract_instrument_id: contract.contract_instrument_id().to_owned(),
        last_trade_game_day: i64::try_from(contract.last_trade_game_day()).unwrap_or(i64::MAX),
        expiry_game_day: i64::try_from(contract.expiry_game_day()).unwrap_or(i64::MAX),
        multiplier_units: contract.multiplier_units().units(),
        margin_policy_id: contract.margin_policy_id().to_owned(),
    }
}

fn product_catalog_failure(diagnostic: String, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", observation.clone())
        .diagnostic_with(diagnostic)
}

#[cfg(test)]
pub(crate) fn settle_termination(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedTerminationSettlementRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            if termination::has_committed_state(entry) {
                return Err(LiveFailure::with_observation("SXB-LIVE-COMMAND", before)
                    .diagnostic_with(
                        "legacy termination settlement cannot modify a handle with committed termination workflow state",
                    ));
            }
            let command = request.command.into_command()?;
            let mut candidate = entry.committed.runtime.clone();
            let receipt = candidate
                .settle_termination(&command, entry.committed.market.view())
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let audit_batch_identity_hash = receipt
                .audit_batch_identity_hash()
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let result =
                termination_settlement_json(&receipt, &audit_batch_identity_hash, &before)?;
            if receipt.replayed() {
                if request.expected_sequence > before.sequence {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-HANDLE-SEQUENCE",
                        before,
                    ));
                }
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
                    handle_id,
                    before,
                    Some(result),
                    None,
                ))
            } else {
                fence(
                    entry,
                    &request.expected_generation,
                    request.expected_sequence,
                    &before,
                )?;
                commit_candidate(handle_id, entry, candidate, before, "APPLIED", result, None)
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn reserve_margin_capacity(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedMarginCapacityReserveRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let account_id = request.account_id;
            let command = request.command.into_command()?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .reserve_margin_capacity(&account_id, &command, entry.committed.market.view())
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let replayed = result.status() == MarginCapacityReserveStatusV1::Replayed;
            let total_held = candidate.margin_capacity().total_held(&account_id);
            let result_json = margin_capacity_reserve_result_json(&result, &account_id, total_held);
            if replayed {
                ensure_replay_did_not_change_runtime(
                    &entry.committed.runtime,
                    &candidate,
                    &before,
                )?;
                if request.expected_sequence > before.sequence {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-HANDLE-SEQUENCE",
                        before,
                    ));
                }
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
                    handle_id,
                    before,
                    Some(result_json),
                    None,
                ))
            } else {
                fence(
                    entry,
                    &request.expected_generation,
                    request.expected_sequence,
                    &before,
                )?;
                commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                )
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn settle_margin_capacity(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedMarginCapacitySettleRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let account_id = request.account_id;
            let command = request.command.into_command()?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .settle_margin_capacity(&account_id, &command)
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let replayed = result.status() == MarginCapacitySettleStatusV1::Replayed;
            let total_held = candidate.margin_capacity().total_held(&account_id);
            let result_json = margin_capacity_settle_result_json(&result, &account_id, total_held);
            if replayed {
                ensure_replay_did_not_change_runtime(
                    &entry.committed.runtime,
                    &candidate,
                    &before,
                )?;
                if request.expected_sequence > before.sequence {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-HANDLE-SEQUENCE",
                        before,
                    ));
                }
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
                    handle_id,
                    before,
                    Some(result_json),
                    None,
                ))
            } else {
                fence(
                    entry,
                    &request.expected_generation,
                    request.expected_sequence,
                    &before,
                )?;
                commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                )
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn read_termination_receipt(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedTerminationReceiptLookupRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            if request.expected_sequence > entry.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            let receipt = match (
                request.idempotency_key.as_deref(),
                request.transaction_id.as_deref(),
            ) {
                (Some(idempotency_key), None) => entry
                    .committed
                    .runtime
                    .termination_receipt_by_idempotency_key(&request.account_id, idempotency_key)
                    .map_err(|error| runtime_failure(error, Some(before.clone())))?,
                (None, Some(transaction_id)) => entry
                    .committed
                    .runtime
                    .termination_receipt_by_transaction_id(&request.account_id, transaction_id)
                    .map_err(|error| runtime_failure(error, Some(before.clone())))?,
                _ => {
                    return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
                        .diagnostic_with(
                            "termination receipt lookup requires exactly one identity",
                        ));
                }
            };
            let Some(receipt) = receipt else {
                return Ok(LiveHandleResponse::success(
                    "NOT_FOUND",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let audit_batch_identity_hash = receipt
                .audit_batch_identity_hash()
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let result =
                termination_settlement_json(&receipt, &audit_batch_identity_hash, &before)?;
            Ok(LiveHandleResponse::success(
                "TERMINATION_RECEIPT",
                handle_id,
                before,
                Some(result),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_014_settle_termination_live_typed(
    handle_id: u64,
    request: FencedTerminationSettlementRequest,
) -> Result<(Observation, &'static str, TerminationSettlementResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        if termination::has_committed_state(entry) {
            return Err(LiveFailure::with_observation("SXB-LIVE-COMMAND", before).diagnostic_with(
                "legacy termination settlement cannot modify a handle with committed termination workflow state",
            ));
        }
        let command = request.command.into_command()?;
        let mut candidate = entry.committed.runtime.clone();
        let receipt = candidate
            .settle_termination(&command, entry.committed.market.view())
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let audit_batch_identity_hash = receipt
            .audit_batch_identity_hash()
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let result = termination_settlement_model(&receipt, &audit_batch_identity_hash, &before)?;
        if receipt.replayed() {
            if request.expected_sequence > before.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            Ok((before, "REPLAYED", result))
        } else {
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", result)
        }
    })
}

fn op_015_read_termination_receipt_live_typed(
    handle_id: u64,
    request: FencedTerminationReceiptLookupRequest,
) -> Result<
    (
        Observation,
        &'static str,
        Option<TerminationSettlementResultModel>,
    ),
    LiveFailure,
> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        if request.expected_sequence > entry.sequence {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        let receipt = match (
            request.idempotency_key.as_deref(),
            request.transaction_id.as_deref(),
        ) {
            (Some(idempotency_key), None) => entry
                .committed
                .runtime
                .termination_receipt_by_idempotency_key(&request.account_id, idempotency_key)
                .map_err(|error| runtime_failure(error, Some(before.clone())))?,
            (None, Some(transaction_id)) => entry
                .committed
                .runtime
                .termination_receipt_by_transaction_id(&request.account_id, transaction_id)
                .map_err(|error| runtime_failure(error, Some(before.clone())))?,
            _ => {
                return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
                    .diagnostic_with("termination receipt lookup requires exactly one identity"));
            }
        };
        let Some(receipt) = receipt else {
            return Ok((before, "NOT_FOUND", None));
        };
        let audit_batch_identity_hash = receipt
            .audit_batch_identity_hash()
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let result = termination_settlement_model(&receipt, &audit_batch_identity_hash, &before)?;
        Ok((before, "TERMINATION_RECEIPT", Some(result)))
    })
}

fn op_016_reserve_margin_capacity_live_typed(
    handle_id: u64,
    request: FencedMarginCapacityReserveRequest,
) -> Result<(Observation, &'static str, MarginCapacityMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let account_id = request.account_id;
        let command = request.command.into_command()?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .reserve_margin_capacity(&account_id, &command, entry.committed.market.view())
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let replayed = result.status() == MarginCapacityReserveStatusV1::Replayed;
        let total_held = candidate.margin_capacity().total_held(&account_id);
        let model = margin_capacity_reserve_result_model(&result, &account_id, total_held);
        if replayed {
            ensure_replay_did_not_change_runtime(&entry.committed.runtime, &candidate, &before)?;
            if request.expected_sequence > before.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            Ok((before, "REPLAYED", model))
        } else {
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", model)
        }
    })
}

fn op_017_settle_margin_capacity_live_typed(
    handle_id: u64,
    request: FencedMarginCapacitySettleRequest,
) -> Result<(Observation, &'static str, MarginCapacityMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let account_id = request.account_id;
        let command = request.command.into_command()?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .settle_margin_capacity(&account_id, &command)
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let replayed = result.status() == MarginCapacitySettleStatusV1::Replayed;
        let total_held = candidate.margin_capacity().total_held(&account_id);
        let model = margin_capacity_settle_result_model(&result, &account_id, total_held);
        if replayed {
            ensure_replay_did_not_change_runtime(&entry.committed.runtime, &candidate, &before)?;
            if request.expected_sequence > before.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            Ok((before, "REPLAYED", model))
        } else {
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", model)
        }
    })
}

#[cfg(test)]
pub(crate) fn advance_tick(handle_id: u64, source: &str) -> String {
    removed_market_operation(handle_id, source, "SXB-LIVE-OP-REMOVED-ADVANCE-TICK")
}

#[cfg(test)]
pub(crate) fn advance_and_set_external_quotes(handle_id: u64, source: &str) -> String {
    removed_market_operation(
        handle_id,
        source,
        "SXB-LIVE-OP-REMOVED-ADVANCE-EXTERNAL-QUOTES",
    )
}

#[cfg(test)]
pub(crate) fn snapshot(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let runtime_snapshot = entry
                .committed
                .runtime
                .capture_snapshot()
                .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
            let encoded = entry
                .committed
                .runtime
                .encode_canonical_snapshot()
                .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
            let metadata = entry
                .committed
                .snapshot_metadata(runtime_snapshot.state_hash(), &observation.state_hash)
                .map_err(|failure| attach_observation(failure, &observation))?;
            Ok((observation, encoded, metadata))
        }) {
            Ok((observation, encoded, metadata)) => LiveHandleResponse::success(
                "SNAPSHOT",
                handle_id,
                observation,
                Some(metadata),
                Some(encoded),
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn close(handle_id: u64) -> String {
    guarded(Some(handle_id), || {
        let entry = match acquire_handle(handle_id) {
            Ok(entry) => entry,
            Err(failure) => return LiveHandleResponse::failure(Some(handle_id), failure),
        };
        let observation = match entry.observation() {
            Ok(observation) => observation,
            Err(failure) => {
                mark_handle_closed(handle_id);
                return LiveHandleResponse::failure(Some(handle_id), failure);
            }
        };
        mark_handle_closed(handle_id);
        drop(entry);
        LiveHandleResponse::success("CLOSED", handle_id, observation, None, None)
    })
}

#[cfg(test)]
pub(crate) fn read_view(handle_id: u64, source: &str) -> String {
    read_view::read_view(handle_id, source)
}

#[cfg(test)]
pub(crate) fn committed_host_view(handle_id: u64, source: &str) -> String {
    host_view::committed_host_view(handle_id, source)
}

#[cfg(test)]
pub(crate) fn read_host_runtime_snapshot(handle_id: u64, source: &str) -> String {
    host_snapshot::read_host_runtime_snapshot(handle_id, source)
}

#[cfg(test)]
pub(crate) fn read_host_runtime_price_history(handle_id: u64, source: &str) -> String {
    host_snapshot::read_host_runtime_price_history(handle_id, source)
}

#[cfg(test)]
pub(crate) fn account_snapshot(handle_id: u64, source: &str) -> String {
    account_snapshot::account_snapshot(handle_id, source)
}

#[cfg(test)]
pub(crate) fn order_snapshot(handle_id: u64, source: &str) -> String {
    order_snapshot::order_snapshot(handle_id, source)
}

#[cfg(test)]
pub(crate) fn read_risk(handle_id: u64, source: &str) -> String {
    risk::read_risk(handle_id, source)
}

#[cfg(test)]
pub(crate) fn read_official_close_history(handle_id: u64, source: &str) -> String {
    official_close::read_official_close_history(handle_id, source)
}

#[cfg(test)]
pub(crate) fn prepare_opening_balance_bootstrap_json(source: &str) -> String {
    opening_balance_bootstrap::prepare_json(source)
}

#[cfg(test)]
pub(crate) fn read_day_consumed(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: FencedDayConsumedReadRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let market = entry.committed.market.view();
            let values = market
                .clock()
                .lanes()
                .markets()
                .keys()
                .map(|instrument_id| {
                    market.day_consumed(instrument_id).map(|consumed| {
                        json!({
                            "instrumentId": instrument_id,
                            "consumedUnits": consumed,
                        })
                    })
                })
                .collect::<Result<Vec<_>, _>>()
                .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
            Ok((observation, json!({"dayConsumed": values})))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "DAY_CONSUMED",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_052_read_day_consumed_live_typed(
    handle_id: u64,
    request: FencedDayConsumedReadRequest,
) -> Result<(Observation, &'static str, DayConsumedResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let market = entry.committed.market.view();
        let consumed = market
            .clock()
            .lanes()
            .markets()
            .keys()
            .map(|instrument_id| {
                market
                    .day_consumed(instrument_id)
                    .map(|value| (instrument_id.clone(), value))
            })
            .collect::<Result<Vec<_>, _>>()
            .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
        let day_consumed = consumed
            .into_iter()
            .map(|(instrument_id, consumed_units)| {
                i64::try_from(consumed_units)
                    .map(|consumed_units| DayConsumedEntryModel {
                        instrument_id,
                        consumed_units,
                    })
                    .map_err(|_| {
                        LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
                            .diagnostic_with("dayConsumed exceeds signed Java long")
                    })
            })
            .collect::<Result<Vec<_>, _>>()?;
        Ok((
            observation,
            "DAY_CONSUMED",
            DayConsumedResultModel { day_consumed },
        ))
    })
}

#[cfg(test)]
pub(crate) fn read_company_valuation(handle_id: u64, source: &str) -> String {
    company_valuation::read_company_valuation(handle_id, source)
}

#[cfg(test)]
pub(crate) fn has_committed_transaction(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: FencedTransactionLookupRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let committed = entry
                .committed
                .runtime
                .has_committed_transaction(&request.account_id, &request.transaction_id)
                .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
            Ok((
                observation,
                json!({
                    "accountId": request.account_id,
                    "transactionId": request.transaction_id,
                    "committed": committed,
                }),
            ))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "TRANSACTION_STATUS",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_054_has_committed_transaction_live_typed(
    handle_id: u64,
    request: FencedTransactionLookupRequest,
) -> Result<(Observation, &'static str, TransactionStatusResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let committed = entry
            .committed
            .runtime
            .has_committed_transaction(&request.account_id, &request.transaction_id)
            .map_err(|error| runtime_failure(error, Some(observation.clone())))?;
        Ok((
            observation,
            "TRANSACTION_STATUS",
            TransactionStatusResultModel {
                account_id: request.account_id,
                transaction_id: request.transaction_id,
                committed,
            },
        ))
    })
}

fn fence(
    entry: &HandleEntry,
    expected_generation: &str,
    expected_sequence: u64,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    fence_generation(entry, expected_generation, observation)?;
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            observation.clone(),
        ));
    }
    Ok(())
}

fn fence_generation(
    entry: &HandleEntry,
    expected_generation: &str,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    let expected_generation = GenerationId::parse(expected_generation).map_err(|_| {
        LiveFailure::with_observation("SXB-LIVE-HANDLE-GENERATION", observation.clone())
    })?;
    if expected_generation != entry.committed.runtime.generation_id() {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-GENERATION",
            observation.clone(),
        ));
    }
    Ok(())
}

fn ensure_replay_did_not_change_runtime(
    original: &LiveCashStockRuntimeV1,
    candidate: &LiveCashStockRuntimeV1,
    before: &Observation,
) -> Result<(), LiveFailure> {
    let original = original
        .capture_snapshot()
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    let candidate = candidate
        .capture_snapshot()
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    if candidate.state_hash() != original.state_hash() {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-INTERNAL", before.clone())
                .diagnostic_with("margin capacity replay changed live runtime state"),
        );
    }
    Ok(())
}

#[cfg(test)]
fn commit_candidate(
    handle_id: u64,
    entry: &mut HandleEntry,
    candidate: LiveCashStockRuntimeV1,
    before: Observation,
    status: &'static str,
    result: Value,
    snapshot_json: Option<String>,
) -> Result<LiveHandleResponse, LiveFailure> {
    let mut committed = entry.committed.clone();
    committed.runtime = candidate;
    commit_committed_candidate(
        handle_id,
        entry,
        committed,
        before,
        status,
        result,
        snapshot_json,
    )
}

#[cfg(test)]
fn commit_committed_candidate(
    handle_id: u64,
    entry: &mut HandleEntry,
    candidate: LiveCommittedStateV1,
    before: Observation,
    status: &'static str,
    result: Value,
    snapshot_json: Option<String>,
) -> Result<LiveHandleResponse, LiveFailure> {
    let (observation, result) =
        commit_committed_candidate_payload(entry, candidate, before, result)?;
    Ok(LiveHandleResponse::success(
        status,
        handle_id,
        observation,
        Some(result),
        snapshot_json,
    ))
}

fn commit_committed_candidate_payload<T>(
    entry: &mut HandleEntry,
    candidate: LiveCommittedStateV1,
    before: Observation,
    result: T,
) -> Result<(Observation, T), LiveFailure> {
    let next_sequence = entry
        .sequence
        .checked_add(1)
        .ok_or_else(|| LiveFailure::with_observation("SXB-LIVE-SEQUENCE", before.clone()))?;
    if i64::try_from(next_sequence).is_err() {
        return Err(LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before)
            .diagnostic_with("sequence exceeds signed Java long range"));
    }
    candidate
        .runtime
        .validate_against_market(candidate.market.view())
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    let runtime_state_hash = candidate
        .runtime
        .state_hash()
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
    let state_hash = candidate
        .state_hash_for_runtime_hash(&runtime_state_hash)
        .map_err(|failure| attach_observation(failure, &before))?;
    let observation = Observation {
        sequence: next_sequence,
        generation: candidate.runtime.generation_id().to_string(),
        day_id: candidate.market.clock().day_id(),
        tick: u64::from(candidate.market.clock().local_tick()),
        ledger_tick: candidate.market.ledger_tick(),
        state_hash,
    };
    entry.sequence = next_sequence;
    entry.state_hash = observation.state_hash.clone();
    entry.committed = candidate;
    Ok((observation, result))
}

fn commit_candidate_typed<T>(
    _handle_id: u64,
    entry: &mut HandleEntry,
    candidate: LiveCashStockRuntimeV1,
    before: Observation,
    status: &'static str,
    result: T,
) -> Result<(Observation, &'static str, T), LiveFailure> {
    let mut committed = entry.committed.clone();
    committed.runtime = candidate;
    let (observation, result) =
        commit_committed_candidate_payload(entry, committed, before, result)?;
    Ok((observation, status, result))
}

fn commit_committed_candidate_typed<T>(
    entry: &mut HandleEntry,
    candidate: LiveCommittedStateV1,
    before: Observation,
    status: &'static str,
    result: T,
) -> Result<(Observation, &'static str, T), LiveFailure> {
    let (observation, result) =
        commit_committed_candidate_payload(entry, candidate, before, result)?;
    Ok((observation, status, result))
}

fn command_removed_live_typed(
    handle_id: u64,
    _reason: &'static str,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        Ok((entry.observation()?, "REJECTED", EmptyTypedResult {}))
    })
}

pub(crate) fn op_000_initialize_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    Err(LiveFailure::diagnostic(
        "SXB-LIVE-MIGRATION-REQUIRED",
        "legacy initialize lacks a reconstructible market session clock; use host bootstrap",
    ))
}

pub(crate) fn op_001_restore_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    Err(LiveFailure::diagnostic(
        "SXB-LIVE-MIGRATION-REQUIRED",
        "legacy restore lacks a typed committed snapshot; use restore committed snapshot",
    ))
}

pub(crate) fn op_005_set_quotes_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    command_removed_live_typed(handle_id, "SXB-LIVE-OP-REMOVED-SET-QUOTES")
}

pub(crate) fn op_006_advance_tick_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    command_removed_live_typed(handle_id, "SXB-LIVE-OP-REMOVED-ADVANCE-TICK")
}

pub(crate) fn op_007_snapshot_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        Err(
            LiveFailure::with_observation("SXB-LIVE-MIGRATION-REQUIRED", before).diagnostic_with(
                "legacy JSON snapshot is retired; use typed committed snapshot export",
            ),
        )
    })
}

pub(crate) fn op_008_close_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    let entry = acquire_handle(handle_id)?;
    market_dataset::discard_pending_dataset_writes(handle_id);
    let observation = match entry.observation() {
        Ok(observation) => observation,
        Err(failure) => {
            mark_handle_closed(handle_id);
            drop(entry);
            return Err(failure);
        }
    };
    mark_handle_closed(handle_id);
    drop(entry);
    Ok((observation, "CLOSED", EmptyTypedResult {}))
}

pub(crate) fn op_013_commit_ledger_live_typed(
    handle_id: u64,
    request: FencedLedgerCommitTypedRequest,
) -> Result<(Observation, &'static str, LedgerCommitTypedResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let transaction =
            decode_transaction_binary(&request.ledger_transaction_binary).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-LEDGER", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        let account_id = transaction.account_id().to_owned();
        let transaction_id = transaction.transaction_id().to_owned();
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .commit_ledger_transaction(transaction, entry.committed.market.view())
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let cash = candidate
            .cash_buckets(&account_id)
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let cash_minor_units =
            cash.first()
                .map(|bucket| bucket.minor_units())
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-INTERNAL", before.clone())
                        .diagnostic_with("cash bucket projection is empty")
                })?;
        let result = LedgerCommitTypedResult {
            transaction_id,
            replayed: result == CommitResult::Replayed,
            cash_minor_units,
        };
        if result.replayed {
            Ok((before, "REPLAYED", result))
        } else {
            commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", result)
        }
    })
}

pub(crate) fn op_053_set_external_quotes_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    command_removed_live_typed(handle_id, "SXB-LIVE-OP-REMOVED-SET-EXTERNAL-QUOTES")
}

pub(crate) fn op_055_advance_and_set_external_quotes_live_typed(
    handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    command_removed_live_typed(handle_id, "SXB-LIVE-OP-REMOVED-ADVANCE-EXTERNAL-QUOTES")
}

fn retired_live_typed<T>(operation: u16) -> Result<(Observation, &'static str, T), LiveFailure> {
    Err(LiveFailure::diagnostic(
        "SXB-LIVE-OPERATION-RETIRED",
        format!("operation {operation} is retired and has no production handler"),
    ))
}

pub(crate) fn op_059_retired_equity_bootstrap_valuation_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(59)
}

pub(crate) fn op_060_retired_equity_bootstrap_projection_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(60)
}

pub(crate) fn op_089_retired_equity_bootstrap_action_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(89)
}

pub(crate) fn op_091_reserved_091_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(91)
}

pub(crate) fn op_105_retired_liquidity_catalyst_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(105)
}

pub(crate) fn op_112_retired_ledger_snapshot_live_typed(
    _handle_id: u64,
    _request: EmptyTypedRequest,
) -> Result<(Observation, &'static str, EmptyTypedResult), LiveFailure> {
    retired_live_typed(112)
}

fn op_120_export_committed_snapshot_live_typed(
    handle_id: u64,
    request: EmptyTypedRequest,
) -> Result<
    (
        Observation,
        &'static str,
        committed_snapshot::CommittedSnapshotExportResult,
    ),
    LiveFailure,
> {
    committed_snapshot::op_120_export_committed_snapshot_live_typed(handle_id, request)
}

fn runtime_failure(error: LiveRuntimeError, observation: Option<Observation>) -> LiveFailure {
    LiveFailure {
        code: runtime_code(error.code()),
        diagnostic: error.diagnostic().map(str::to_owned),
        observation,
    }
}

fn runtime_code(code: LiveRuntimeErrorCode) -> &'static str {
    match code {
        LiveRuntimeErrorCode::InvalidConfig => "SXB-LIVE-CONFIG",
        LiveRuntimeErrorCode::DuplicateAccount => "SXB-LIVE-DUPLICATE-ACCOUNT",
        LiveRuntimeErrorCode::DuplicateInstrument => "SXB-LIVE-DUPLICATE-INSTRUMENT",
        LiveRuntimeErrorCode::GenerationMismatch => "SXB-LIVE-GENERATION",
        LiveRuntimeErrorCode::InvalidMarketState => "SXB-LIVE-MARKET",
        LiveRuntimeErrorCode::QuoteNotAdvanced => "SXB-LIVE-QUOTE-STALE",
        LiveRuntimeErrorCode::UnknownInstrument => "SXB-LIVE-INSTRUMENT",
        LiveRuntimeErrorCode::UnsupportedOrderType => "SXB-LIVE-ORDER-TYPE",
        LiveRuntimeErrorCode::InsufficientCash => "SXB-LIVE-INSUFFICIENT-CASH",
        LiveRuntimeErrorCode::InsufficientBorrow => "SXB-LIVE-INSUFFICIENT-BORROW",
        LiveRuntimeErrorCode::InsufficientPosition => "SXB-LIVE-INSUFFICIENT-POSITION",
        LiveRuntimeErrorCode::OrderRejected => "SXB-LIVE-ORDER",
        LiveRuntimeErrorCode::LedgerRejected => "SXB-LIVE-LEDGER",
        LiveRuntimeErrorCode::PositionRejected => "SXB-LIVE-POSITION",
        LiveRuntimeErrorCode::AtomicPublication => "SXB-LIVE-ATOMIC",
        LiveRuntimeErrorCode::RecoveryRequired => "SXB-LIVE-RECOVERY",
        LiveRuntimeErrorCode::SnapshotMismatch => "SXB-LIVE-SNAPSHOT",
        LiveRuntimeErrorCode::Overflow => "SXB-LIVE-OVERFLOW",
        LiveRuntimeErrorCode::IdempotencyConflict => "SXB-LIVE-IDEMPOTENCY",
        LiveRuntimeErrorCode::InvalidCommand => "SXB-LIVE-COMMAND",
        LiveRuntimeErrorCode::RiskUnavailable => "SXB-LIVE-RISK",
        LiveRuntimeErrorCode::CircuitBreakerBlocked => "SXB-LIVE-CIRCUIT-BREAKER",
        LiveRuntimeErrorCode::InsufficientMargin => "SXB-LIVE-INSUFFICIENT-MARGIN",
        LiveRuntimeErrorCode::InvalidCanonicalJson => "SXB-LIVE-CANONICAL",
    }
}

#[cfg(test)]
fn preview_json(preview: &LiveOrderPreviewV1) -> Value {
    let margin_long = preview.margin_long().map(|value| {
        json!({
            "leverageHalfUnits": value.leverage().half_units(),
            "estimatedInitialMarginMinorUnits": value.estimated_initial_margin().minor_units(),
            "estimatedMaintenanceMarginMinorUnits":
                value.estimated_maintenance_margin().minor_units(),
            "maxBuyQuantityUnits": value.max_buy_quantity().units(),
            "estimatedLiquidationPriceRaw":
                value.estimated_liquidation_price().map(Price::raw),
        })
    });
    json!({
        "orderId": preview.order_id(),
        "accountId": preview.account_id(),
        "instrumentId": preview.instrument_id(),
        "side": preview.side().persisted_name(),
        "orderType": preview.order_type().persisted_name(),
        "requestedQuantityUnits": preview.requested_quantity().units(),
        "limitPriceRaw": preview.limit_price().map(Price::raw),
        "referencePriceRaw": preview.reference_price().raw(),
        "expectedFillPriceRaw": preview.expected_fill_price().raw(),
        "bidPriceRaw": preview.bid_price().raw(),
        "askPriceRaw": preview.ask_price().raw(),
        "estimatedImpactBpsMinorUnits": preview.estimated_impact_bps().minor_units(),
        "worstFillPriceRaw": preview.worst_fill_price().raw(),
        "estimatedNotionalMinorUnits": preview.estimated_notional().minor_units(),
        "estimatedFeeMinorUnits": preview.estimated_fee().minor_units(),
        "reservedCashMinorUnits": preview.reserved_cash().minor_units(),
        "limitSatisfied": preview.limit_satisfied(),
        "marginLong": margin_long,
    })
}

fn preview_result_model(
    preview: &LiveOrderPreviewV1,
    reservation: ReservationView,
) -> OrderPreviewResultModel {
    OrderPreviewResultModel {
        order_id: preview.order_id().to_owned(),
        account_id: preview.account_id().to_owned(),
        instrument_id: preview.instrument_id().to_owned(),
        side: preview.side().persisted_name().to_owned(),
        order_type: preview.order_type().persisted_name().to_owned(),
        requested_quantity_units: preview.requested_quantity().units(),
        limit_price_raw: preview.limit_price().map(Price::raw),
        reference_price_raw: preview.reference_price().raw(),
        expected_fill_price_raw: preview.expected_fill_price().raw(),
        bid_price_raw: preview.bid_price().raw(),
        ask_price_raw: preview.ask_price().raw(),
        estimated_impact_bps_minor_units: preview.estimated_impact_bps().minor_units(),
        worst_fill_price_raw: preview.worst_fill_price().raw(),
        estimated_notional_minor_units: preview.estimated_notional().minor_units(),
        estimated_fee_minor_units: preview.estimated_fee().minor_units(),
        reserved_cash_minor_units: preview.reserved_cash().minor_units(),
        limit_satisfied: preview.limit_satisfied(),
        margin_long: preview.margin_long().map(|value| MarginLongPreviewModel {
            leverage_half_units: value.leverage().half_units(),
            estimated_initial_margin_minor_units: value.estimated_initial_margin().minor_units(),
            estimated_maintenance_margin_minor_units: value
                .estimated_maintenance_margin()
                .minor_units(),
            max_buy_quantity_units: value.max_buy_quantity().units(),
            estimated_liquidation_price_raw: value.estimated_liquidation_price().map(Price::raw),
        }),
        reservation: Some(reservation),
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ReservationView {
    reservation_id: String,
    account_id: String,
    generation_id: String,
    order_id: String,
    instrument_id: String,
    kind: &'static str,
    reserved_quantity_units: i64,
    reference_price_raw: i64,
    margin_amount_minor_units: i64,
    margin_capacity_amount_minor_units: i64,
    fee_buffer_minor_units: i64,
    impact_buffer_minor_units: i64,
    cash_buffer_minor_units: i64,
    total_cash_reservation_minor_units: i64,
    margin_leverage_half_units: i64,
    risk_policy_id: String,
    risk_policy_hash: String,
    reservation_version: i64,
    created_moment: i64,
    state: &'static str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OrderView {
    account_id: String,
    generation_id: String,
    order_id: String,
    instrument_id: String,
    order_type: &'static str,
    side: &'static str,
    requested_quantity_units: i64,
    remaining_quantity_units: i64,
    limit_price_raw: Option<i64>,
    trigger_price_raw: Option<i64>,
    protection_bps: Option<i64>,
    time_in_force: &'static str,
    status: &'static str,
    reservation_id: Option<String>,
    fill_policy: &'static str,
    version: i64,
    idempotency_key: String,
    created_moment: i64,
    sequence_no: i64,
    global_sequence_no: i64,
    reason_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OrderEventView {
    event_id: String,
    order_sequence: i64,
    from_status: Option<&'static str>,
    to_status: &'static str,
    tick: i64,
    attempt_id: Option<String>,
    reservation_delta_minor_units: i64,
    trade_id: Option<String>,
    reason_code: Option<&'static str>,
    correlation_id: String,
    snapshot_hash: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrderCommandPayload {
    order_status: &'static str,
    reason_code: Option<&'static str>,
    order: OrderView,
    reservation: Option<ReservationView>,
    events: Vec<OrderEventView>,
}

fn reservation_view(
    reservation: &ReservationV1,
    observation: &Observation,
    ticks_per_day: u32,
) -> Result<ReservationView, LiveFailure> {
    Ok(ReservationView {
        reservation_id: reservation.reservation_id().to_owned(),
        account_id: reservation.account_id().to_owned(),
        generation_id: reservation.generation_id().to_string(),
        order_id: reservation.order_id().to_owned(),
        instrument_id: reservation.instrument_id().to_owned(),
        kind: reservation.kind().persisted_name(),
        reserved_quantity_units: reservation.reserved_quantity().units(),
        reference_price_raw: reservation.reference_price().raw(),
        margin_amount_minor_units: reservation.margin_amount().minor_units(),
        margin_capacity_amount_minor_units: reservation.margin_capacity_amount().minor_units(),
        fee_buffer_minor_units: reservation.fee_buffer().minor_units(),
        impact_buffer_minor_units: reservation.impact_buffer().minor_units(),
        cash_buffer_minor_units: reservation.cash_buffer().minor_units(),
        total_cash_reservation_minor_units: reservation
            .total_cash_reservation()
            .map_err(|_| {
                LiveFailure::with_observation("SXB-LIVE-RESERVATION", observation.clone())
            })?
            .minor_units(),
        margin_leverage_half_units: reservation.margin_leverage().half_units(),
        risk_policy_id: reservation.risk_policy_id().to_owned(),
        risk_policy_hash: reservation.risk_policy_hash().to_owned(),
        reservation_version: checked_long(
            reservation.reservation_version(),
            "reservationVersion",
            observation,
        )?,
        created_moment: checked_local_tick(
            reservation.created_moment(),
            ticks_per_day,
            "createdMoment",
            observation,
        )?,
        state: reservation.state().persisted_name(),
    })
}

fn order_view(
    order: &OrderV2,
    observation: &Observation,
    ticks_per_day: u32,
) -> Result<OrderView, LiveFailure> {
    Ok(OrderView {
        account_id: order.account_id().to_owned(),
        generation_id: order.generation_id().to_string(),
        order_id: order.order_id().to_owned(),
        instrument_id: order.instrument_id().to_owned(),
        order_type: order.order_type().persisted_name(),
        side: order.side().persisted_name(),
        requested_quantity_units: order.requested_quantity().units(),
        remaining_quantity_units: order.remaining_quantity().units(),
        limit_price_raw: order.limit_price().map(Price::raw),
        trigger_price_raw: order.trigger_price().map(Price::raw),
        protection_bps: order.protection_bps().map(RateBps::minor_units),
        time_in_force: order.time_in_force().persisted_name(),
        status: order.status().persisted_name(),
        reservation_id: order.reservation_id().map(str::to_owned),
        fill_policy: order.fill_policy().persisted_name(),
        version: checked_long(order.version(), "version", observation)?,
        idempotency_key: order.idempotency_key().to_owned(),
        created_moment: checked_local_tick(
            order.created_moment(),
            ticks_per_day,
            "createdMoment",
            observation,
        )?,
        sequence_no: checked_long(order.sequence_no(), "sequenceNo", observation)?,
        global_sequence_no: checked_long(
            order.global_sequence_no(),
            "globalSequenceNo",
            observation,
        )?,
        reason_code: order.reason_code().map(OrderReasonCode::persisted_name),
    })
}

fn event_view(
    event: &OrderEventV1,
    observation: &Observation,
    ticks_per_day: u32,
) -> Result<OrderEventView, LiveFailure> {
    Ok(OrderEventView {
        event_id: event.event_id().to_owned(),
        order_sequence: checked_long(event.event_sequence(), "eventSequence", observation)?,
        from_status: event.from_status().map(OrderStatus::persisted_name),
        to_status: event.to_status().persisted_name(),
        tick: checked_local_tick(event.tick(), ticks_per_day, "tick", observation)?,
        attempt_id: event.attempt_id().map(str::to_owned),
        reservation_delta_minor_units: event.reservation_delta().minor_units(),
        trade_id: event.trade_id().map(str::to_owned),
        reason_code: event.reason_code().map(OrderReasonCode::persisted_name),
        correlation_id: event.correlation_id().to_owned(),
        snapshot_hash: event.snapshot_hash().map(str::to_owned),
    })
}

#[cfg(test)]
fn full_order_result_json(
    runtime: &LiveCashStockRuntimeV1,
    result: &sxb_orders::OrderResultV1,
    observation: &Observation,
    ticks_per_day: u32,
) -> Result<Value, LiveFailure> {
    serde_json::to_value(full_order_result_model(
        runtime,
        result,
        observation,
        ticks_per_day,
    )?)
    .map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
            .diagnostic_with(error.to_string())
    })
}

fn full_order_result_model(
    runtime: &LiveCashStockRuntimeV1,
    result: &sxb_orders::OrderResultV1,
    observation: &Observation,
    ticks_per_day: u32,
) -> Result<OrderCommandResultModel, LiveFailure> {
    let result_order = result.order().ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-ORDER", observation.clone())
            .diagnostic_with("successful order result has no order")
    })?;
    let order = runtime
        .orders()
        .order(result_order.account_id(), result_order.order_id())
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-ORDER", observation.clone())
                .diagnostic_with("order owner has no result order")
        })?;
    let reservation = order
        .reservation_id()
        .map(|reservation_id| {
            runtime.orders().reservation(reservation_id).ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-ORDER", observation.clone())
                    .diagnostic_with("order owner has no referenced reservation")
            })
        })
        .transpose()?
        .map(|reservation| reservation_view(reservation, observation, ticks_per_day))
        .transpose()?;
    let mut events = runtime
        .orders()
        .events(order.account_id(), order.order_id())
        .iter()
        .map(|event| event_view(event, observation, ticks_per_day))
        .collect::<Result<Vec<_>, _>>()?;
    events.sort_by_key(|event| event.order_sequence);
    Ok(OrderCommandResultModel {
        order_status: result.status().persisted_name().to_owned(),
        reason_code: result
            .reason_code()
            .map(OrderReasonCode::persisted_name)
            .map(str::to_owned),
        order: Some(order_view(order, observation, ticks_per_day)?),
        reservation,
        events,
    })
}

#[cfg(test)]
fn rejected_order_result_json(result: &sxb_orders::OrderResultV1) -> Value {
    serde_json::to_value(rejected_order_result_model(result)).unwrap_or(Value::Null)
}

fn rejected_order_result_model(result: &sxb_orders::OrderResultV1) -> OrderCommandResultModel {
    OrderCommandResultModel {
        order_status: result.status().persisted_name().to_owned(),
        reason_code: result
            .reason_code()
            .map(OrderReasonCode::persisted_name)
            .map(str::to_owned),
        order: None,
        reservation: None,
        events: Vec::new(),
    }
}

fn checked_long(value: u64, field: &str, observation: &Observation) -> Result<i64, LiveFailure> {
    i64::try_from(value).map_err(|_| {
        LiveFailure::with_observation("SXB-LIVE-OVERFLOW", observation.clone())
            .diagnostic_with(format!("{field} exceeds signed Java long range"))
    })
}

fn checked_local_tick(
    value: u64,
    ticks_per_day: u32,
    field: &str,
    observation: &Observation,
) -> Result<i64, LiveFailure> {
    let divisor = u64::from(ticks_per_day);
    if divisor == 0 {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
                .diagnostic_with("ticksPerDay is zero while localizing an ABI tick"),
        );
    }
    let local = value.checked_rem(divisor).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-INTERNAL", observation.clone())
            .diagnostic_with("tick localization overflowed")
    })?;
    checked_long(local, field, observation)
}

#[cfg(test)]
fn margin_capacity_reserve_result_json(
    result: &sxb_risk::MarginCapacityReserveResultV1,
    account_id: &str,
    total_held: Money,
) -> Value {
    serde_json::to_value(margin_capacity_reserve_result_model(
        result, account_id, total_held,
    ))
    .unwrap_or(Value::Null)
}

fn margin_capacity_reserve_result_model(
    result: &sxb_risk::MarginCapacityReserveResultV1,
    account_id: &str,
    total_held: Money,
) -> MarginCapacityMutationResultModel {
    let status = match result.status() {
        MarginCapacityReserveStatusV1::Reserved => "RESERVED",
        MarginCapacityReserveStatusV1::Replayed => "REPLAYED",
    };
    MarginCapacityMutationResultModel {
        account_id: account_id.to_owned(),
        status: status.to_owned(),
        entry: Some(margin_capacity_entry_model(result.entry())),
        total_held_minor_units: total_held.minor_units(),
        journal_state_hash: result.state_hash().to_owned(),
    }
}

#[cfg(test)]
fn margin_capacity_settle_result_json(
    result: &sxb_risk::MarginCapacitySettleResultV1,
    account_id: &str,
    total_held: Money,
) -> Value {
    serde_json::to_value(margin_capacity_settle_result_model(
        result, account_id, total_held,
    ))
    .unwrap_or(Value::Null)
}

fn margin_capacity_settle_result_model(
    result: &sxb_risk::MarginCapacitySettleResultV1,
    account_id: &str,
    total_held: Money,
) -> MarginCapacityMutationResultModel {
    let status = match result.status() {
        MarginCapacitySettleStatusV1::Released => "RELEASED",
        MarginCapacitySettleStatusV1::Consumed => "CONSUMED",
        MarginCapacitySettleStatusV1::Replayed => "REPLAYED",
    };
    MarginCapacityMutationResultModel {
        account_id: account_id.to_owned(),
        status: status.to_owned(),
        entry: Some(margin_capacity_entry_model(result.entry())),
        total_held_minor_units: total_held.minor_units(),
        journal_state_hash: result.state_hash().to_owned(),
    }
}

fn margin_capacity_entry_model(entry: &MarginCapacityEntryV1) -> MarginCapacityEntryModel {
    MarginCapacityEntryModel {
        reservation_id: entry.reservation_id().to_owned(),
        order_id: entry.order_id().to_owned(),
        instrument_id: entry.instrument_id().to_owned(),
        amount_minor_units: entry.amount().minor_units(),
        account_ledger_version: entry.account_ledger_version(),
        created_tick: entry.created_tick(),
        status: entry.status().persisted_name().to_owned(),
        consumed_amount_minor_units: entry.consumed_amount().minor_units(),
        released_amount_minor_units: entry.released_amount().minor_units(),
        settlement_tick: entry.settlement_tick(),
        version: entry.version(),
        reserve_command_id: entry.reserve_command_id().to_owned(),
        settle_command_id: entry.settle_command_id().map(str::to_owned),
    }
}

/// 组装终止结算回执。
///
/// `ledgerTransaction` 是 Rust 权威交易的 typed camelCase 投影，金额为 minor units、数量为 units，
/// 可选字段为 null。回执内部值或 JSON 转换失败时必须返回带 observation 的失败，不能发布半响应。
#[cfg(test)]
fn termination_settlement_json(
    receipt: &LiveTerminationSettlementReceiptV1,
    audit_batch_identity_hash: &str,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    serde_json::to_value(termination_settlement_model(
        receipt,
        audit_batch_identity_hash,
        before,
    )?)
    .map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-SERIALIZE", before.clone())
            .diagnostic_with(error.to_string())
    })
}

fn termination_settlement_model(
    receipt: &LiveTerminationSettlementReceiptV1,
    audit_batch_identity_hash: &str,
    before: &Observation,
) -> Result<TerminationSettlementResultModel, LiveFailure> {
    Ok(TerminationSettlementResultModel {
        audit_batch_identity_hash: audit_batch_identity_hash.to_owned(),
        transaction_id: receipt.transaction_id().to_owned(),
        ledger_transaction: Some(LedgerTransactionWireV1::from(receipt.ledger_transaction())),
        replayed: receipt.replayed(),
        settled_quantity_units: receipt.settled_quantity().units(),
        reference_price_raw: receipt.reference_price().raw(),
        gross_notional_minor_units: receipt.gross_notional().minor_units(),
        explicit_haircut_minor_units: receipt.explicit_haircut().minor_units(),
        gross_cashflow_minor_units: receipt.gross_cashflow().minor_units(),
        carrying_amount_minor_units: receipt.carrying_amount().minor_units(),
        termination_fee_minor_units: receipt.termination_fee().minor_units(),
        net_cashflow_minor_units: receipt.net_cashflow().minor_units(),
        cash_increase_minor_units: receipt.cash_increase().minor_units(),
        cash_decrease_minor_units: receipt.cash_decrease().minor_units(),
        debt_increase_minor_units: receipt.debt_increase().minor_units(),
        realized_pnl_minor_units: receipt.realized_pnl().minor_units(),
        before_position_version: receipt
            .before_position_version()
            .map(|value| {
                i64::try_from(value).map_err(|_| {
                    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
                        .diagnostic_with("beforePositionVersion exceeds signed long")
                })
            })
            .transpose()?,
        before_position_hash: receipt.before_position_hash().map(str::to_owned),
        after_position_version: receipt
            .after_position_version()
            .map(|value| {
                i64::try_from(value).map_err(|_| {
                    LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
                        .diagnostic_with("afterPositionVersion exceeds signed long")
                })
            })
            .transpose()?,
        after_position_hash: receipt.after_position_hash().map(str::to_owned),
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedSubmissionRequest {
    expected_generation: String,
    expected_sequence: u64,
    command: SubmissionCommandDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SubmissionCommandDto {
    account_id: String,
    instrument_id: String,
    order_type: String,
    side: String,
    requested_quantity_units: i64,
    limit_price_raw: RequiredNullable<i64>,
    trigger_price_raw: RequiredNullable<i64>,
    protection_bps: RequiredNullable<i64>,
    time_in_force: String,
    idempotency_key: String,
    created_moment: u64,
    global_sequence_no: u64,
    #[serde(default = "default_margin_leverage_half_units")]
    margin_leverage_half_units: i64,
    #[serde(default)]
    advanced_spec: Option<AdvancedOrderSpecDto>,
    #[serde(default)]
    fill_policy: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AdvancedOrderSpecDto {
    kind: Option<String>,
    expires_at_moment: Option<u64>,
    oco_group_id: Option<String>,
    trailing: Option<TrailingStopParametersDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TrailingStopParametersDto {
    activation_price_raw: i64,
    trailing_distance_bps: i64,
    minimum_step_bps: i64,
}

impl AdvancedOrderSpecDto {
    fn into_spec(self, moment_offset: u64) -> Result<AdvancedOrderSpecV1, LiveFailure> {
        let kind = self
            .kind
            .as_deref()
            .map(|value| match value {
                "TAKE_PROFIT" => Ok(AdvancedOrderKindV1::TakeProfit),
                "TRAILING_STOP" => Ok(AdvancedOrderKindV1::TrailingStop),
                _ => Err(LiveFailure::diagnostic(
                    "SXB-LIVE-REQUEST",
                    "unknown advanced order kind",
                )),
            })
            .transpose()?;
        let trailing = self
            .trailing
            .map(|value| {
                TrailingStopParametersV1::new(
                    Price::from_raw(value.activation_price_raw).map_err(|error| {
                        LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string())
                    })?,
                    RateBps::from_minor_units(value.trailing_distance_bps).map_err(|error| {
                        LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string())
                    })?,
                    RateBps::from_minor_units(value.minimum_step_bps).map_err(|error| {
                        LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string())
                    })?,
                )
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
            })
            .transpose()?;
        let expires_at_moment = self
            .expires_at_moment
            .map(|value| {
                value.checked_add(moment_offset).ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMMAND",
                        "advanced expiry overflows the internal global tick",
                    )
                })
            })
            .transpose()?;
        AdvancedOrderSpecV1::new(kind, expires_at_moment, self.oco_group_id, trailing)
            .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

impl SubmissionCommandDto {
    fn into_command(
        self,
        market: sxb_application::LiveMarketViewV1<'_>,
    ) -> Result<OrderSubmissionCommandV1, LiveFailure> {
        if self.created_moment != market.local_tick() {
            return Err(LiveFailure::diagnostic(
                "SXB-LIVE-COMMAND",
                format!(
                    "createdMoment {} is not the current local tick {}",
                    self.created_moment,
                    market.local_tick()
                ),
            ));
        }
        let global_created_moment = market.ledger_tick();
        let moment_offset = global_created_moment
            .checked_sub(self.created_moment)
            .ok_or_else(|| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMMAND",
                    "global runtime tick precedes its local tick",
                )
            })?;
        let margin_leverage = MarginLeverageV1::from_half_units(self.margin_leverage_half_units)
            .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?;
        let fill_policy = self
            .fill_policy
            .as_deref()
            .map(fill_policy)
            .transpose()?
            .unwrap_or(OrderFillPolicy::PartialCancel);
        OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            self.account_id,
            self.instrument_id,
            order_type(&self.order_type)?,
            side(&self.side)?,
            Quantity::from_units(self.requested_quantity_units)
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            self.limit_price_raw
                .0
                .map(Price::from_raw)
                .transpose()
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            self.trigger_price_raw
                .0
                .map(Price::from_raw)
                .transpose()
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            self.protection_bps
                .0
                .map(RateBps::from_minor_units)
                .transpose()
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            time_in_force(&self.time_in_force)?,
            market.generation_id(),
            self.idempotency_key,
            global_created_moment,
            self.global_sequence_no,
            self.advanced_spec
                .map(|spec| spec.into_spec(moment_offset))
                .transpose()?,
            margin_leverage,
            fill_policy,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

fn fill_policy(value: &str) -> Result<OrderFillPolicy, LiveFailure> {
    match value {
        "PARTIAL_CANCEL" => Ok(OrderFillPolicy::PartialCancel),
        "REMAINING_ACTIVE" => Ok(OrderFillPolicy::RemainingActive),
        "DAY" => Ok(OrderFillPolicy::Day),
        _ => Err(LiveFailure::diagnostic(
            "SXB-LIVE-REQUEST",
            "unknown order fill policy",
        )),
    }
}

const fn default_margin_leverage_half_units() -> i64 {
    DEFAULT_LEVERAGE_HALF_UNITS
}

struct RequiredNullable<T>(Option<T>);

impl<'de, T: Deserialize<'de>> Deserialize<'de> for RequiredNullable<T> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedCancelRequest {
    expected_generation: String,
    expected_sequence: u64,
    command: CancelCommandDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CancelCommandDto {
    account_id: String,
    order_id: String,
    expected_version: u64,
    target_status: String,
    reason_code: String,
    tick: u64,
    idempotency_key: String,
    global_sequence_no: u64,
}

impl CancelCommandDto {
    fn into_command(
        self,
        market: LiveMarketViewV1<'_>,
    ) -> Result<OrderCancelCommandV1, LiveFailure> {
        if self.tick != market.local_tick() {
            return Err(LiveFailure::diagnostic(
                "SXB-LIVE-COMMAND",
                format!(
                    "cancel tick {} is not the current local tick {}",
                    self.tick,
                    market.local_tick()
                ),
            ));
        }
        OrderCancelCommandV1::new(
            self.account_id,
            self.order_id,
            self.expected_version,
            target_status(&self.target_status)?,
            cancel_reason(&self.reason_code)?,
            market.ledger_tick(),
            market.generation_id(),
            self.idempotency_key,
            self.global_sequence_no,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[cfg(test)]
struct FencedLedgerCommitRequest {
    expected_generation: String,
    expected_sequence: u64,
    transaction: Box<RawValue>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct FencedLedgerCommitTypedRequest {
    expected_generation: String,
    expected_sequence: u64,
    ledger_transaction_binary: Vec<u8>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LedgerCommitTypedResult {
    transaction_id: String,
    replayed: bool,
    cash_minor_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductCatalogInstallRequest {
    expected_generation: String,
    expected_sequence: u64,
    catalog_snapshot: Vec<u8>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductCatalogReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ProductCatalogReadResult {
    pub(super) catalog_snapshot: Vec<u8>,
    pub(super) catalog_state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct EmptyTypedRequest {}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct EmptyTypedResult {}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct BootstrapHostRuntimeResult {
    pub(super) bootstrap_version: u32,
    pub(super) primary_instrument_id: String,
    pub(super) market_count: u64,
    pub(super) account_count: u64,
    pub(super) configuration_hash: String,
    pub(super) composition_hash: String,
    pub(super) bootstrap_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedDayConsumedReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedTransactionLookupRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    transaction_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductCatalogObservationRequest {
    expected_generation: String,
    expected_sequence: u64,
    policy: ProductListingPolicyDto,
    venue: ProductVenuePolicyDto,
    observations: Vec<ProductCatalogObservationDto>,
    #[serde(default)]
    source_missing_commodity_keys: Vec<CommodityKeyDto>,
    source_missing_as_of_game_day: Option<u64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductIndexReplacementRequest {
    expected_generation: String,
    expected_sequence: u64,
    indices: Vec<ProductIndexDefinitionInputDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedCommodityContractReadRequest {
    expected_generation: String,
    expected_sequence: u64,
    game_day: u64,
    policy: CommodityContractPolicyDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityContractPolicyDto {
    policy_id: String,
    cycle_game_days: u64,
    settlement_window_game_days: u64,
    multiplier_units: u64,
    margin_policy_id: String,
}

impl CommodityContractPolicyDto {
    fn into_policy(self) -> Result<CommodityContractPolicyV1, LiveFailure> {
        let multiplier_units = i64::try_from(self.multiplier_units).map_err(|_| {
            LiveFailure::diagnostic(
                "SXB-LIVE-PRODUCT-CONTRACT",
                "commodity multiplier exceeds Java long",
            )
        })?;
        CommodityContractPolicyV1::new(
            self.policy_id,
            self.cycle_game_days,
            self.settlement_window_game_days,
            Quantity::from_units(multiplier_units).map_err(|error| {
                LiveFailure::diagnostic("SXB-LIVE-PRODUCT-CONTRACT", error.to_string())
            })?,
            self.margin_policy_id,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-PRODUCT-CONTRACT", error.to_string()))
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductIndexDefinitionInputDto {
    index_id: String,
    display_name_key: String,
    kind: String,
    components: Vec<ProductIndexComponentInputDto>,
}

impl ProductIndexDefinitionInputDto {
    fn into_domain(self) -> Result<IndexDefinitionV1, LiveFailure> {
        let kind =
            IndexKindV1::from_persisted_name(&self.kind).map_err(product_index_input_failure)?;
        let components = self
            .components
            .into_iter()
            .map(ProductIndexComponentInputDto::into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        IndexDefinitionV1::new(self.index_id, self.display_name_key, kind, components)
            .map_err(product_index_input_failure)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductIndexComponentInputDto {
    instrument_id: String,
    weight_ppm: u32,
}

impl ProductIndexComponentInputDto {
    fn into_domain(self) -> Result<IndexComponentV1, LiveFailure> {
        IndexComponentV1::new(self.instrument_id, self.weight_ppm)
            .map_err(product_index_input_failure)
    }
}

fn product_index_input_failure(error: sxb_products::ProductError) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-PRODUCT-INDEX", error.to_string())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductListingPolicyDto {
    policy_id: String,
    minimum_history_game_days: u32,
    minimum_active_trade_days: u32,
    minimum_production_markets: u32,
    minimum_demand_markets: u32,
    minimum_economic_scale: u64,
}

impl ProductListingPolicyDto {
    fn into_policy(self) -> Result<CommodityListingPolicyV1, LiveFailure> {
        CommodityListingPolicyV1::new(
            self.policy_id,
            self.minimum_history_game_days,
            self.minimum_active_trade_days,
            self.minimum_production_markets,
            self.minimum_demand_markets,
            self.minimum_economic_scale,
        )
        .map_err(product_catalog_observation_failure)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductVenuePolicyDto {
    venue_id: String,
    jurisdiction_id: String,
    prohibited_commodities: Vec<CommodityKeyDto>,
}

impl ProductVenuePolicyDto {
    fn into_policy(self) -> Result<ExchangeVenuePolicyV1, LiveFailure> {
        let prohibited = self
            .prohibited_commodities
            .into_iter()
            .map(|key| key.to_domain())
            .collect::<Result<Vec<_>, _>>()?;
        ExchangeVenuePolicyV1::new(self.venue_id, self.jurisdiction_id, prohibited)
            .map_err(product_catalog_observation_failure)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyDto {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyDto {
    fn to_domain(&self) -> Result<CommodityKeyV1, LiveFailure> {
        CommodityKeyV1::new(self.source_mod_id.clone(), self.commodity_id.clone())
            .map_err(product_catalog_observation_failure)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductCatalogObservationDto {
    key: CommodityKeyDto,
    as_of_game_day: u64,
    production_market_count: u32,
    demand_market_count: u32,
    economic_scale: u64,
    has_economic_sample: bool,
    positive_reference_price: bool,
    stable_identity: bool,
    non_economic: bool,
    meta: bool,
    personnel: bool,
    story_only_market: bool,
}

impl ProductCatalogObservationDto {
    fn to_domain(&self) -> Result<CommodityCatalogObservationV1, LiveFailure> {
        CommodityCatalogObservationV1::new(
            self.key.to_domain()?,
            self.as_of_game_day,
            self.production_market_count,
            self.demand_market_count,
            self.economic_scale,
            self.has_economic_sample,
            self.positive_reference_price,
            self.stable_identity,
            self.non_economic,
            self.meta,
            self.personnel,
            self.story_only_market,
        )
        .map_err(product_catalog_observation_failure)
    }
}

fn product_catalog_observation_failure(error: sxb_products::ProductError) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-PRODUCT-CATALOG-OBSERVATION", error.to_string())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedTerminationSettlementRequest {
    expected_generation: String,
    expected_sequence: u64,
    command: TerminationSettlementCommandDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedTerminationReceiptLookupRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    idempotency_key: Option<String>,
    transaction_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedMarginCapacityReserveRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    command: MarginCapacityReserveCommandDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarginCapacityReserveCommandDto {
    reservation_id: String,
    order_id: String,
    instrument_id: String,
    amount_minor_units: i64,
    account_ledger_version: i64,
    created_tick: i64,
    command_id: String,
}

impl MarginCapacityReserveCommandDto {
    fn into_command(self) -> Result<ReserveRequestV1, LiveFailure> {
        ReserveRequestV1::new(
            self.reservation_id,
            self.order_id,
            self.instrument_id,
            Money::from_minor_units(self.amount_minor_units),
            self.account_ledger_version,
            self.created_tick,
            self.command_id,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedMarginCapacitySettleRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    command: MarginCapacitySettleCommandDto,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarginCapacitySettleCommandDto {
    reservation_id: String,
    consumed_amount_minor_units: i64,
    settlement_tick: i64,
    command_id: String,
}

impl MarginCapacitySettleCommandDto {
    fn into_command(self) -> Result<SettleCommandV1, LiveFailure> {
        SettleCommandV1::new(
            self.reservation_id,
            Money::from_minor_units(self.consumed_amount_minor_units),
            self.settlement_tick,
            self.command_id,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TerminationSettlementCommandDto {
    idempotency_key: String,
    account_id: String,
    company_id: String,
    instrument_id: String,
    plan_id: String,
    quote_id: String,
    quote_hash: String,
    expected_company_state_hash: String,
    expected_market_evidence_hash: String,
    expected_generation_id: String,
    settlement_game_day: u64,
    state_generation: u64,
    reference_price_raw: i64,
    fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_minor_units: i64,
    audit_batch_identity_hash: String,
}

impl TerminationSettlementCommandDto {
    fn into_command(self) -> Result<LiveTerminationSettlementCommandV1, LiveFailure> {
        let expected_generation = GenerationId::parse(&self.expected_generation_id)
            .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?;
        let settlement = TerminationSettlementCommandV1::new(
            self.idempotency_key,
            self.account_id,
            self.company_id,
            self.instrument_id,
            self.plan_id,
            self.quote_id,
            self.quote_hash,
            self.expected_company_state_hash,
            self.expected_market_evidence_hash,
            expected_generation,
            self.settlement_game_day,
            self.state_generation,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?;
        LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
            settlement,
            Price::from_raw(self.reference_price_raw)
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            RatePpm::from_ppm(self.fee_rate_ppm)
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            sxb_types::Money::from_minor_units(self.fixed_fee_minor_units),
            RateBps::from_minor_units(self.explicit_haircut_minor_units)
                .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))?,
            self.audit_batch_identity_hash,
        )
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-REQUEST", error.to_string()))
    }
}

fn order_type(value: &str) -> Result<OrderType, LiveFailure> {
    match value {
        "MARKET" => Ok(OrderType::Market),
        "LIMIT" => Ok(OrderType::Limit),
        "BASIC_STOP" => Ok(OrderType::BasicStop),
        _ => Err(LiveFailure::new("SXB-LIVE-REQUEST")),
    }
}

fn side(value: &str) -> Result<OrderSide, LiveFailure> {
    OrderSide::from_persisted_name(value).ok_or_else(|| LiveFailure::new("SXB-LIVE-REQUEST"))
}

fn time_in_force(value: &str) -> Result<TimeInForce, LiveFailure> {
    match value {
        "DAY" => Ok(TimeInForce::Day),
        "GTC" => Ok(TimeInForce::Gtc),
        _ => Err(LiveFailure::new("SXB-LIVE-REQUEST")),
    }
}

fn target_status(value: &str) -> Result<OrderStatus, LiveFailure> {
    match value {
        "CANCELLED" => Ok(OrderStatus::Cancelled),
        "EXPIRED" => Ok(OrderStatus::Expired),
        _ => Err(LiveFailure::new("SXB-LIVE-REQUEST")),
    }
}

fn cancel_reason(value: &str) -> Result<OrderReasonCode, LiveFailure> {
    match value {
        "USER_CANCELLED" => Ok(OrderReasonCode::UserCancelled),
        "DAY_EXPIRED" => Ok(OrderReasonCode::DayExpired),
        _ => Err(LiveFailure::new("SXB-LIVE-REQUEST")),
    }
}

// @sxb-wire-bindings-begin live_runtime_handle.rs
#[path = "wire_generated/live_runtime_handle.rs"]
mod _sxb_wire_generated_live_runtime_handle;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_handle::*;
// @sxb-wire-bindings-end live_runtime_handle.rs

#[cfg(test)]
mod tests {
    use super::{
        account_snapshot, advance_and_set_external_quotes, advance_market_request,
        catalog_budget_after_replacement, close, commit_ledger,
        committed_restore_request_from_snapshot, has_committed_transaction, initialize,
        initialize_test_fixture, initialize_test_fixture_with_reference_price,
        install_product_catalog, lock_product_catalogs, market_day_open_facts_json,
        observe_product_catalog, order_snapshot, preview, preview_margin_long,
        read_company_valuation, read_current_commodity_contracts, read_day_consumed,
        read_product_catalog, read_view, replace_product_indices, reserve_margin_capacity, restore,
        set_external_quotes, set_quotes, settle_margin_capacity, snapshot, submit,
        submit_margin_long, OrderSide, SharedProductCatalog, SubmissionIntent,
        MAX_ACTIVE_PRODUCT_CATALOG_BYTES,
    };
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};
    use std::sync::{Arc, MutexGuard};
    use sxb_ledger::{
        encode_transaction_json, AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction,
        LedgerTransactionKind,
    };
    use sxb_products::{
        decode_product_catalog, decode_product_catalog_binary, encode_commodity_quotes_binary,
        encode_product_catalog, encode_product_catalog_binary, CommodityKeyV1,
        CommodityListingPolicyV1, CommodityListingStateV1, CommodityObservationV1,
        CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityRegistryV1,
        ExchangeVenuePolicyV1, ProductCatalogSnapshotV1, ProductCatalogV1,
    };
    use sxb_types::Money;

    const CONFIG: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json");
    const SNAPSHOT: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");
    const ORDER_SUBMIT_RESULT: &str =
        include_str!("../../../fixtures/live-runtime/live-order-submit-result-v1.json");
    fn test_guard() -> MutexGuard<'static, ()> {
        super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn initialized_five_domain_handle() -> Result<u64, Box<dyn std::error::Error>> {
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        let catalog_json = product_catalog_json()?;
        let installed = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &catalog_json)?,
        ))?;
        let catalog_hash = installed["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalogStateHash is missing")?;
        let empty_quotes = CommodityQuoteSnapshotV1::new(
            CommodityQuoteRegistryV1::empty().map_err(|error| error.to_string())?,
        );
        let quote_snapshot =
            encode_commodity_quotes_binary(&empty_quotes).map_err(|error| error.to_string())?;
        let quotes = response(&super::product_quotes::install_product_quotes(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 1,
                "catalogStateHash": catalog_hash,
                "quoteSnapshot": quote_snapshot,
            })
            .to_string(),
        ))?;
        if quotes["status"] != "PRODUCT_QUOTES_INSTALLED" {
            return Err("product quotes did not install".into());
        }
        let fund = response(&super::funds::fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2,
                "kind": "INITIALIZE_STAGE5_RUNTIME",
                "runtimeId": "fund-restore-five-domain",
                "serviceTick": 1,
                "serviceDay": 0,
                "indexId": "sxb-composite",
                "moneyMarketPolicyId": "money-market-v1"
            })
            .to_string(),
        ))?;
        if fund["status"] != "FUND_RUNTIME_INITIALIZED" {
            return Err("fund runtime did not initialize".into());
        }
        let dividend = response(&super::dividends::dividend_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 3,
                "kind": "INITIALIZE_RUNTIME",
                "runtimeId": "dividend-restore-five-domain",
                "serviceDay": 0
            })
            .to_string(),
        ))?;
        if dividend["status"] != "DIVIDEND_RUNTIME_INITIALIZED" {
            return Err("dividend runtime did not initialize".into());
        }
        Ok(handle_id)
    }

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn fenced_submission(sequence: u64, idempotency_key: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": idempotency_key,
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string()
    }

    fn fenced_auto_batch_submission(sequence: u64, idempotency_key: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": 4,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "fillPolicy": "REMAINING_ACTIVE",
                "idempotencyKey": idempotency_key,
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string()
    }

    fn fenced_leveraged_submission(sequence: u64, idempotency_key: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": idempotency_key,
                "createdMoment": 0,
                "globalSequenceNo": 0,
                "marginLeverageHalfUnits": 10
            }
        })
        .to_string()
    }

    fn fenced_advanced_submission(sequence: u64, idempotency_key: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": idempotency_key,
                "createdMoment": 0,
                "globalSequenceNo": 0,
                "advancedSpec": {
                    "expiresAtMoment": 10
                }
            }
        })
        .to_string()
    }

    fn valuation_request(
        expected_sequence: u64,
        instrument_id: &str,
        current_price_raw: i64,
        income_present_sources: u32,
    ) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": expected_sequence,
            "instrumentId": instrument_id,
            "role": "UNCLASSIFIED",
            "income": {
                "knownSumMinorUnits": 50_000_000_000_i64,
                "sourceCount": 1,
                "presentSourceCount": income_present_sources
            },
            "upkeep": {
                "knownSumMinorUnits": 0,
                "sourceCount": 1,
                "presentSourceCount": 1
            },
            "sharesOutstandingUnits": 10_000_000_i64,
            "minimumMarketCapCredits": 6_300_000_000_i64,
            "maximumMarketCapCredits": 20_000_000_000_i64,
            "tickSizeRaw": 100,
            "currentPriceRaw": current_price_raw,
            "gameDay": 1,
            "signals": [{
                "sourceId": "event.test",
                "sourceDay": 1,
                "expiresAfterDays": 2,
                "pressureDeltaBpsRaw": 25_000_i64,
                "sourceWeightPpm": 800_000_i64
            }],
            "disruption": {
                "fullyComplete": false,
                "knownTotalExposureMinorUnits": null,
                "knownCurrentRemainingLossMinorUnits": null,
                "knownOneDayIncomeLossMinorUnits": null,
                "knownSixtyDayIncomeLossMinorUnits": null,
                "knownOneHundredTwentyDayIncomeLossMinorUnits": null,
                "knownPermanentDamageMinorUnits": null,
                "knownRestartCostMinorUnits": null
            }
        })
        .to_string()
    }

    #[test]
    fn company_valuation_reads_from_rust_without_advancing_handle(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let request = valuation_request(0, "equity:aaa", 19_000_000, 1);
        let available_response = response(&read_company_valuation(handle_id, &request))?;
        assert_eq!(available_response["status"], "COMPANY_VALUATION");
        assert_eq!(available_response["sequence"], 0);
        assert_eq!(available_response["result"]["instrumentId"], "equity:aaa");
        assert_eq!(
            available_response["result"]["valuationGap"]["available"],
            true
        );
        assert_eq!(
            available_response["result"]["valuationGap"]["fundamentalReferencePriceRaw"],
            20_000_000
        );
        assert_eq!(
            available_response["result"]["valuationGap"]["valuationGapPpm"],
            52_632
        );
        assert_eq!(
            available_response["result"]["valuationGap"]["oneDayConvergenceMovePpm"],
            116
        );
        assert!(available_response["result"]["valuationGap"]["unavailableReason"].is_null());
        assert_eq!(
            available_response["result"]["financial"]["marketCapMinorUnits"],
            190_000_000_000_000_i64
        );
        assert_eq!(
            available_response["result"]["financial"]["assetBaseMinorUnits"],
            114_000_000_000_000_i64
        );
        assert_eq!(
            available_response["result"]["financial"]["marketCapScaled"],
            true
        );
        assert_eq!(
            available_response["result"]["financial"]["income"]["completeSumMinorUnits"],
            7_125_000_000_000_i64
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["bullishWeightRaw"],
            31_600
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["bearishWeightRaw"],
            0
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["bullishSignalCount"],
            1
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["activeSignalCount"],
            1
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["valuationAvailable"],
            true
        );
        assert_eq!(
            available_response["result"]["signalBalance"]["valuationContributionRaw"],
            11_600
        );

        let unavailable_request = valuation_request(0, "equity:aaa", 19_000_000, 0);
        let unavailable = response(&read_company_valuation(handle_id, &unavailable_request))?;
        assert_eq!(unavailable["status"], "COMPANY_VALUATION");
        assert_eq!(unavailable["sequence"], 0);
        assert_eq!(unavailable["result"]["valuationGap"]["available"], false);
        assert_eq!(
            unavailable["result"]["valuationGap"]["unavailableReason"],
            "INSUFFICIENT_OPERATING_EVIDENCE"
        );
        assert!(unavailable["result"]["valuationGap"]["fundamentalReferencePriceRaw"].is_null());
        assert_eq!(unavailable["result"]["financial"]["marketCapScaled"], false);
        assert_eq!(
            unavailable["result"]["signalBalance"]["bullishWeightRaw"],
            20_000
        );
        assert_eq!(
            unavailable["result"]["signalBalance"]["valuationAvailable"],
            false
        );
        assert_eq!(
            unavailable["result"]["signalBalance"]["valuationContributionRaw"],
            0
        );

        let wrong_day = valuation_request(0, "equity:aaa", 19_000_000, 1)
            .replace("\"gameDay\":1", "\"gameDay\":0");
        let wrong_day_response = response(&read_company_valuation(handle_id, &wrong_day))?;
        assert_eq!(wrong_day_response["status"], "ERROR");
        assert_eq!(
            wrong_day_response["diagnosticCode"],
            "SXB-SIGNAL-BALANCE-INVALID-INPUT"
        );
        assert_eq!(wrong_day_response["sequence"], 0);

        let stale = valuation_request(1, "equity:aaa", 19_000_000, 1);
        let stale_response = response(&read_company_valuation(handle_id, &stale))?;
        assert_eq!(stale_response["status"], "ERROR");
        assert_eq!(stale_response["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        assert_eq!(stale_response["sequence"], 0);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    fn margin_reserve_request(sequence: u64) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": "acct-alpha",
            "command": {
                "reservationId": "reservation-abi-margin",
                "orderId": "order-abi-margin",
                "instrumentId": "equity:aaa",
                "amountMinorUnits": 1_000,
                "accountLedgerVersion": 0,
                "createdTick": 0,
                "commandId": "command-abi-reserve"
            }
        })
        .to_string()
    }

    fn margin_settle_request(sequence: u64) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": "acct-alpha",
            "command": {
                "reservationId": "reservation-abi-margin",
                "consumedAmountMinorUnits": 0,
                "settlementTick": 0,
                "commandId": "command-abi-settle"
            }
        })
        .to_string()
    }

    fn read_request(
        sequence: u64,
        account_id: &str,
        instrument_id: Option<&str>,
        order_id: Option<&str>,
    ) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": account_id,
            "instrumentId": instrument_id,
            "orderId": order_id
        })
        .to_string()
    }

    fn account_snapshot_request(sequence: u64, account_id: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": account_id
        })
        .to_string()
    }

    fn order_snapshot_request(
        sequence: u64,
        account_id: &str,
        instrument_id: Option<&str>,
        order_id: Option<&str>,
        scope: Option<&str>,
    ) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": account_id,
            "instrumentId": instrument_id,
            "orderId": order_id,
            "scope": scope
        })
        .to_string()
    }

    fn product_catalog_json() -> Result<String, Box<dyn std::error::Error>> {
        product_catalog_json_for("ore")
    }

    fn product_catalog_json_for(commodity_id: &str) -> Result<String, Box<dyn std::error::Error>> {
        let policy = CommodityListingPolicyV1::current_default()?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        registry.observe(CommodityObservationV1::new(
            CommodityKeyV1::new("vanilla".to_owned(), commodity_id.to_owned())?,
            0,
            30,
            30,
            20,
            1,
            1,
            100,
            true,
            true,
            false,
            false,
            false,
            false,
        )?)?;
        Ok(encode_product_catalog(&ProductCatalogV1::new(
            registry,
            Vec::new(),
        )?)?)
    }

    fn product_catalog_install_request(
        sequence: u64,
        catalog_json: &str,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let catalog = decode_product_catalog(catalog_json)?;
        let catalog_snapshot = encode_product_catalog_binary(catalog.catalog())?;
        Ok(json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "catalogSnapshot": catalog_snapshot
        })
        .to_string())
    }

    fn product_catalog_read_request(generation: &str, sequence: u64) -> String {
        json!({
            "expectedGeneration": generation,
            "expectedSequence": sequence
        })
        .to_string()
    }

    fn read_product_catalog_snapshot(
        handle_id: u64,
        sequence: u64,
    ) -> Result<ProductCatalogSnapshotV1, Box<dyn std::error::Error>> {
        let read = response(&read_product_catalog(
            handle_id,
            &product_catalog_read_request("0000000001", sequence),
        ))?;
        let snapshot: Vec<u8> = serde_json::from_value(read["result"]["catalogSnapshot"].clone())?;
        Ok(decode_product_catalog_binary(&snapshot)?)
    }

    fn product_index_replacement_request(sequence: u64) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "indices": [
                {
                    "indexId": "sxb-composite",
                    "displayNameKey": "sxb.index.composite",
                    "kind": "COMPOSITE",
                    "components": [
                        {
                            "instrumentId": "eq.alpha",
                            "weightPpm": 600000
                        },
                        {
                            "instrumentId": "eq.beta",
                            "weightPpm": 400000
                        }
                    ]
                },
                {
                    "indexId": "sxb-faction-starsector",
                    "displayNameKey": "sxb.index.faction.starsector",
                    "kind": "FACTION_READ_ONLY",
                    "components": [
                        {
                            "instrumentId": "eq.alpha",
                            "weightPpm": 1000000
                        }
                    ]
                }
            ]
        })
        .to_string()
    }

    fn commodity_contract_read_request(sequence: u64, game_day: u64) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "gameDay": game_day,
            "policy": {
                "policyId": "commodity-contract-v1",
                "cycleGameDays": 30,
                "settlementWindowGameDays": 2,
                "multiplierUnits": 100,
                "marginPolicyId": "commodity-margin-v1"
            }
        })
        .to_string()
    }

    fn product_catalog_observation_request(
        sequence: u64,
        game_day: u64,
        has_sample: bool,
        missing: bool,
    ) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "policy": {
                "policyId": "commodity-listing-v1",
                "minimumHistoryGameDays": 30,
                "minimumActiveTradeDays": 20,
                "minimumProductionMarkets": 1,
                "minimumDemandMarkets": 1,
                "minimumEconomicScale": 1
            },
            "venue": {
                "venueId": "sector-bourse",
                "jurisdictionId": "core",
                "prohibitedCommodities": []
            },
            "observations": if missing {
                Vec::<Value>::new()
            } else {
                vec![json!({
                    "key": {
                        "sourceModId": "vanilla",
                        "commodityId": "ore"
                    },
                    "asOfGameDay": game_day,
                    "productionMarketCount": if has_sample { 1 } else { 0 },
                    "demandMarketCount": if has_sample { 1 } else { 0 },
                    "economicScale": if has_sample { 100 } else { 0 },
                    "hasEconomicSample": has_sample,
                    "positiveReferencePrice": has_sample,
                    "stableIdentity": true,
                    "nonEconomic": false,
                    "meta": false,
                    "personnel": false,
                    "storyOnlyMarket": false
                })]
            },
            "sourceMissingCommodityKeys": if missing {
                vec![json!({
                    "sourceModId": "vanilla",
                    "commodityId": "ore"
                })]
            } else {
                Vec::<Value>::new()
            },
            "sourceMissingAsOfGameDay": if missing {
                Some(game_day)
            } else {
                None
            }
        })
        .to_string()
    }

    #[test]
    fn initialize_restore_snapshot_and_tamper_fail_closed() -> Result<(), Box<dyn std::error::Error>>
    {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        assert_eq!(initialized["status"], "INITIALIZED");
        assert_eq!(initialized["sequence"], 0);
        assert_eq!(initialized["generation"], "0000000001");
        assert_eq!(initialized["dayId"], 1);
        assert_eq!(initialized["tick"], 0);
        assert!(initialized["snapshotJson"].is_null());
        let initial_hash = initialized["stateHash"]
            .as_str()
            .ok_or("initial stateHash is missing")?;
        let init_handle = handle(&initialized)?;
        let first_snapshot = response(&snapshot(init_handle))?;
        assert_eq!(first_snapshot["status"], "SNAPSHOT");
        assert_eq!(first_snapshot["sequence"], 0);
        assert_eq!(first_snapshot["stateHash"], initial_hash);
        assert!(first_snapshot["snapshotJson"]
            .as_str()
            .is_some_and(|value| value.starts_with('{')));
        assert_eq!(response(&close(init_handle))?["status"], "CLOSED");

        let restore_request = committed_restore_request_from_snapshot(&first_snapshot)?;
        let restored = response(&restore(&restore_request))?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 0);
        assert_eq!(restored["dayId"], initialized["dayId"]);
        assert_eq!(restored["tick"], initialized["tick"]);
        let restore_handle = handle(&restored)?;
        let restored_snapshot = response(&snapshot(restore_handle))?;
        assert_eq!(restored_snapshot["stateHash"], initial_hash);
        assert_eq!(response(&close(restore_handle))?["status"], "CLOSED");
        assert_eq!(
            response(&close(restore_handle))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-CLOSED"
        );

        let tampered = restore_request.replacen(initial_hash, &"0".repeat(64), 1);
        assert_eq!(
            response(&restore(&tampered))?["diagnosticCode"],
            "SXB-LIVE-CANONICAL"
        );
        assert_eq!(
            response(&restore(SNAPSHOT.trim_end_matches(['\r', '\n'])))?["diagnosticCode"],
            "SXB-LIVE-MIGRATION-REQUIRED"
        );
        let unknown_config = CONFIG.replacen(
            "\"generation\":\"0000000001\"",
            "\"generation\":\"0000000001\",\"unknown\":1",
            1,
        );
        assert_eq!(
            response(&initialize(&unknown_config))?["diagnosticCode"],
            "SXB-LIVE-MIGRATION-REQUIRED"
        );
        Ok(())
    }

    #[test]
    fn product_catalog_install_is_fenced_canonical_and_idempotent(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let runtime_state_hash = initialized["stateHash"]
            .as_str()
            .ok_or("initial stateHash is missing")?
            .to_owned();

        let absent = response(&read_product_catalog(
            handle_id,
            &product_catalog_read_request("0000000001", 0),
        ))?;
        assert_eq!(absent["status"], "NO_PRODUCT_CATALOG");
        assert_eq!(absent["sequence"], 0);
        assert!(absent["result"].is_null());
        assert_eq!(absent["stateHash"], runtime_state_hash);

        let mismatched_generation = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &product_catalog_json()?)?.replacen(
                "0000000001",
                "0000000002",
                1,
            ),
        ))?;
        assert_eq!(
            mismatched_generation["diagnosticCode"],
            "SXB-LIVE-HANDLE-GENERATION"
        );
        assert_eq!(mismatched_generation["sequence"], 0);

        let mismatched_sequence = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(1, &product_catalog_json()?)?,
        ))?;
        assert_eq!(
            mismatched_sequence["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(mismatched_sequence["sequence"], 0);

        let catalog_json = product_catalog_json()?;
        let mut noncanonical_request: Value =
            serde_json::from_str(&product_catalog_install_request(0, &catalog_json)?)?;
        noncanonical_request["catalogSnapshot"]
            .as_array_mut()
            .ok_or("catalogSnapshot is missing")?
            .push(Value::from(0));
        let noncanonical = noncanonical_request.to_string();
        let rejected = response(&install_product_catalog(handle_id, &noncanonical))?;
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-PRODUCT-CATALOG");
        assert_eq!(rejected["sequence"], 0);

        let installed = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &catalog_json)?,
        ))?;
        assert_eq!(installed["status"], "PRODUCT_CATALOG_INSTALLED");
        assert_eq!(installed["sequence"], 1);
        let installed_state_hash = installed["stateHash"]
            .as_str()
            .ok_or("installed stateHash is missing")?;
        assert_ne!(installed_state_hash, runtime_state_hash);
        assert_eq!(installed_state_hash.len(), 64);
        let catalog_snapshot = response(&snapshot(handle_id))?;
        assert_eq!(catalog_snapshot["stateHash"], installed_state_hash);
        assert_eq!(
            catalog_snapshot["result"]["committedStateHash"],
            installed_state_hash
        );
        assert_eq!(
            catalog_snapshot["result"]["runtimeStateHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
        assert_ne!(
            catalog_snapshot["result"]["runtimeStateHash"],
            runtime_state_hash
        );
        assert_eq!(
            catalog_snapshot["result"]["productCatalogJson"],
            catalog_json
        );
        assert!(catalog_snapshot["result"]["productQuoteJson"].is_null());
        let snapshot_runtime_hash = catalog_snapshot["result"]["runtimeStateHash"]
            .as_str()
            .ok_or("runtimeStateHash is missing")?;
        assert!(catalog_snapshot["snapshotJson"].as_str().is_some_and(
            |value| value.contains(&format!("\"state_hash\":\"{snapshot_runtime_hash}\""))
        ));
        assert_eq!(installed["result"]["changed"], true);
        assert!(installed["result"].get("catalogJson").is_none());
        let catalog_hash = installed["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalogStateHash is missing")?
            .to_owned();
        assert_eq!(catalog_hash.len(), 64);

        let lost_response_retry = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &catalog_json)?,
        ))?;
        assert_eq!(lost_response_retry["status"], "UNCHANGED");
        assert_eq!(lost_response_retry["sequence"], 1);
        assert_eq!(lost_response_retry["stateHash"], installed_state_hash);
        assert_eq!(lost_response_retry["result"]["changed"], false);

        let read = response(&read_product_catalog(
            handle_id,
            &product_catalog_read_request("0000000001", 1),
        ))?;
        assert_eq!(read["status"], "PRODUCT_CATALOG");
        assert_eq!(read["sequence"], 1);
        assert_eq!(read["stateHash"], installed_state_hash);
        let read_snapshot: Vec<u8> =
            serde_json::from_value(read["result"]["catalogSnapshot"].clone())?;
        let read_catalog = decode_product_catalog_binary(&read_snapshot)?;
        assert_eq!(
            read_catalog.catalog(),
            decode_product_catalog(&catalog_json)?.catalog()
        );
        assert_eq!(read["result"]["catalogStateHash"], catalog_hash);

        let repeated = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(1, &catalog_json)?,
        ))?;
        assert_eq!(repeated["status"], "UNCHANGED");
        assert_eq!(repeated["sequence"], 1);
        assert_eq!(repeated["stateHash"], installed_state_hash);
        assert_eq!(repeated["result"]["changed"], false);
        assert_eq!(repeated["result"]["catalogStateHash"], catalog_hash);

        let reserved = response(&reserve_margin_capacity(
            handle_id,
            &margin_reserve_request(1),
        ))?;
        assert_eq!(reserved["status"], "APPLIED");
        assert_eq!(reserved["sequence"], 2);
        assert_ne!(reserved["stateHash"], installed_state_hash);
        assert_eq!(
            response(&snapshot(handle_id))?["stateHash"],
            reserved["stateHash"]
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn committed_restore_rebuilds_all_five_domains_in_one_handle_transaction(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle_id = initialized_five_domain_handle()?;

        let before = response(&snapshot(handle_id))?;
        let restore_request = committed_restore_request_from_snapshot(&before)?;
        let restored = response(&restore(&restore_request))?;
        assert!(restored["status"] == "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 0);
        assert_eq!(restored["stateHash"], before["stateHash"]);
        let restored_handle = handle(&restored)?;
        let after = response(&snapshot(restored_handle))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        assert_eq!(after["result"], before["result"]);
        assert_eq!(response(&close(restored_handle))?["status"], "CLOSED");
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn committed_restore_rejects_incomplete_side_domain_closure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle_id = initialized_five_domain_handle()?;
        let snapshot = response(&snapshot(handle_id))?;
        let mut request: Value =
            serde_json::from_str(&committed_restore_request_from_snapshot(&snapshot)?)?;
        request["productCatalogJson"] = Value::Null;
        let rejected = response(&restore(&request.to_string()))?;
        assert_eq!(rejected["status"], "ERROR");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-CANONICAL");
        assert!(rejected["handleId"].is_null());
        Ok(())
    }

    #[test]
    fn product_indices_are_replaced_by_rust_with_canonical_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let runtime_state_hash = initialized["stateHash"]
            .as_str()
            .ok_or("initial stateHash is missing")?
            .to_owned();
        let installed = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &product_catalog_json()?)?,
        ))?;
        let installed_state_hash = installed["stateHash"]
            .as_str()
            .ok_or("installed stateHash is missing")?
            .to_owned();
        assert_ne!(installed_state_hash, runtime_state_hash);

        let replaced = response(&replace_product_indices(
            handle_id,
            &product_index_replacement_request(1),
        ))?;
        assert_eq!(replaced["status"], "PRODUCT_INDICES_REPLACED");
        assert_eq!(replaced["sequence"], 2);
        let replaced_state_hash = replaced["stateHash"]
            .as_str()
            .ok_or("replaced stateHash is missing")?;
        assert_ne!(replaced_state_hash, installed_state_hash);
        assert_ne!(replaced_state_hash, runtime_state_hash);
        let replaced_snapshot = response(&snapshot(handle_id))?;
        assert_eq!(replaced_snapshot["stateHash"], replaced_state_hash);
        let runtime_state_hash = replaced_snapshot["result"]["runtimeStateHash"]
            .as_str()
            .ok_or("runtimeStateHash is missing")?;
        assert!(replaced_snapshot["snapshotJson"].as_str().is_some_and(
            |value| value.contains(&format!("\"state_hash\":\"{runtime_state_hash}\""))
        ));
        assert_eq!(replaced["result"]["changed"], true);
        let catalog = read_product_catalog_snapshot(handle_id, 2)?;
        assert_eq!(catalog.catalog().indices().len(), 2);
        assert_eq!(
            catalog
                .catalog()
                .indices()
                .get("sxb-composite")
                .ok_or("composite index is missing")?
                .components()
                .len(),
            2
        );
        assert!(!catalog
            .catalog()
            .indices()
            .get("sxb-faction-starsector")
            .ok_or("faction index is missing")?
            .is_tradable_product());
        assert_eq!(replaced["result"]["catalogStateHash"], catalog.state_hash());

        let lost_response_retry = response(&replace_product_indices(
            handle_id,
            &product_index_replacement_request(1),
        ))?;
        assert_eq!(lost_response_retry["status"], "UNCHANGED");
        assert_eq!(lost_response_retry["sequence"], 2);
        assert_eq!(lost_response_retry["stateHash"], replaced_state_hash);
        assert_eq!(lost_response_retry["result"]["changed"], false);

        let before_failure = response(&snapshot(handle_id))?["sequence"]
            .as_u64()
            .ok_or("snapshot sequence is missing")?;
        let invalid_weight = product_index_replacement_request(2)
            .replace("\"weightPpm\":400000", "\"weightPpm\":399999");
        let rejected = response(&replace_product_indices(handle_id, &invalid_weight))?;
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-PRODUCT-INDEX");
        assert_eq!(rejected["sequence"], before_failure);
        assert_eq!(rejected["stateHash"], replaced_state_hash);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn current_commodity_contracts_are_derived_read_only_and_day_fenced(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let installed = response(&install_product_catalog(
            handle_id,
            &product_catalog_install_request(0, &product_catalog_json()?)?,
        ))?;
        let catalog_hash = installed["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalogStateHash is missing")?
            .to_owned();

        let read = response(&read_current_commodity_contracts(
            handle_id,
            &commodity_contract_read_request(1, 1),
        ))?;
        assert_eq!(read["status"], "PRODUCT_CONTRACTS");
        assert_eq!(read["sequence"], 1);
        assert_eq!(read["result"]["catalogStateHash"], catalog_hash);
        let contracts = read["result"]["contracts"]
            .as_array()
            .ok_or("contracts is missing")?;
        assert_eq!(contracts.len(), 1);
        assert_eq!(contracts[0]["commodityKey"]["sourceModId"], "vanilla");
        assert_eq!(contracts[0]["commodityKey"]["commodityId"], "ore");
        assert_eq!(contracts[0]["lastTradeGameDay"], 28);
        assert_eq!(contracts[0]["expiryGameDay"], 30);
        assert_eq!(contracts[0]["multiplierUnits"], 100);
        let contract_id = contracts[0]["contractInstrumentId"]
            .as_str()
            .ok_or("contractInstrumentId is missing")?
            .to_owned();

        let wrong_day = response(&read_current_commodity_contracts(
            handle_id,
            &commodity_contract_read_request(1, 2),
        ))?;
        assert_eq!(wrong_day["diagnosticCode"], "SXB-LIVE-PRODUCT-CONTRACT");
        assert_eq!(wrong_day["sequence"], 1);
        let same = response(&read_current_commodity_contracts(
            handle_id,
            &commodity_contract_read_request(1, 1),
        ))?;
        assert_eq!(
            same["result"]["contracts"][0]["contractInstrumentId"],
            contract_id
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn product_catalog_budget_excludes_a_replaced_unique_catalog() {
        assert_eq!(
            catalog_budget_after_replacement(
                MAX_ACTIVE_PRODUCT_CATALOG_BYTES,
                MAX_ACTIVE_PRODUCT_CATALOG_BYTES / 4,
                MAX_ACTIVE_PRODUCT_CATALOG_BYTES / 4,
            ),
            Some(MAX_ACTIVE_PRODUCT_CATALOG_BYTES)
        );
        assert_eq!(catalog_budget_after_replacement(16, 32, 1), None);
    }

    #[test]
    fn product_catalog_observations_accumulate_and_preserve_before_failures(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;

        let day_zero = response(&observe_product_catalog(
            handle_id,
            &product_catalog_observation_request(0, 0, true, false),
        ))?;
        assert_eq!(day_zero["status"], "PRODUCT_CATALOG_UPDATED");
        assert_eq!(day_zero["sequence"], 1);
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let day_zero_catalog = read_product_catalog_snapshot(handle_id, 1)?;
        let day_zero_record = day_zero_catalog
            .catalog()
            .registry()
            .record(&key)
            .ok_or("day zero commodity record is missing")?;
        assert_eq!(day_zero_record.first_seen_game_day(), 0);
        assert_eq!(day_zero_record.active_trade_game_days(), 1);

        let same_day = response(&observe_product_catalog(
            handle_id,
            &product_catalog_observation_request(1, 0, true, false),
        ))?;
        assert_eq!(same_day["status"], "UNCHANGED");
        assert_eq!(same_day["sequence"], 1);

        let day_one = response(&observe_product_catalog(
            handle_id,
            &product_catalog_observation_request(1, 1, true, false),
        ))?;
        assert_eq!(day_one["status"], "PRODUCT_CATALOG_UPDATED");
        assert_eq!(day_one["sequence"], 2);
        let day_one_catalog = read_product_catalog_snapshot(handle_id, 2)?;
        let day_one_record = day_one_catalog
            .catalog()
            .registry()
            .record(&key)
            .ok_or("day one commodity record is missing")?;
        assert_eq!(day_one_record.active_trade_game_days(), 2);

        let missing = response(&observe_product_catalog(
            handle_id,
            &product_catalog_observation_request(2, 2, false, true),
        ))?;
        assert_eq!(missing["status"], "PRODUCT_CATALOG_UPDATED");
        assert_eq!(missing["sequence"], 3);
        let missing_catalog = read_product_catalog_snapshot(handle_id, 3)?;
        let missing_record = missing_catalog
            .catalog()
            .registry()
            .record(&key)
            .ok_or("missing commodity record is missing")?;
        assert_eq!(missing_record.state(), CommodityListingStateV1::Suspended);
        assert_eq!(missing_record.active_trade_game_days(), 2);

        let policy_drift = response(&observe_product_catalog(
            handle_id,
            &product_catalog_observation_request(3, 3, true, false).replace(
                "\"minimumHistoryGameDays\":30",
                "\"minimumHistoryGameDays\":31",
            ),
        ))?;
        assert_eq!(
            policy_drift["diagnosticCode"],
            "SXB-LIVE-PRODUCT-CATALOG-POLICY"
        );
        assert_eq!(policy_drift["sequence"], 3);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn product_catalog_capacity_failure_preserves_before_observation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let previous_catalogs = {
            let mut catalogs = lock_product_catalogs();
            std::mem::take(&mut *catalogs)
        };
        let outcome = (|| -> Result<(Value, Value, Value), Box<dyn std::error::Error>> {
            let first = decode_product_catalog(&product_catalog_json_for("first")?)?;
            let second = decode_product_catalog(&product_catalog_json_for("second")?)?;
            let first_catalog = Arc::new(SharedProductCatalog {
                snapshot: first,
                canonical_bytes: MAX_ACTIVE_PRODUCT_CATALOG_BYTES / 2,
            });
            let second_catalog = Arc::new(SharedProductCatalog {
                snapshot: second,
                canonical_bytes: MAX_ACTIVE_PRODUCT_CATALOG_BYTES / 2,
            });
            {
                let mut catalogs = lock_product_catalogs();
                catalogs.insert(
                    first_catalog.snapshot.state_hash().to_owned(),
                    Arc::downgrade(&first_catalog),
                );
                catalogs.insert(
                    second_catalog.snapshot.state_hash().to_owned(),
                    Arc::downgrade(&second_catalog),
                );
            }

            let initialized = response(&initialize_test_fixture())?;
            let handle_id = handle(&initialized)?;
            let rejected = response(&install_product_catalog(
                handle_id,
                &product_catalog_install_request(0, &product_catalog_json_for("third")?)?,
            ))?;
            let closed = response(&close(handle_id))?;
            Ok((initialized, rejected, closed))
        })();
        *lock_product_catalogs() = previous_catalogs;
        let (initialized, rejected, closed) = outcome?;

        assert_eq!(closed["status"], "CLOSED");
        assert_eq!(
            rejected["diagnosticCode"],
            "SXB-LIVE-PRODUCT-CATALOG-CAPACITY"
        );
        assert_eq!(rejected["sequence"], 0);
        assert_eq!(rejected["stateHash"], initialized["stateHash"]);
        Ok(())
    }

    #[test]
    fn margin_capacity_commands_apply_replay_and_feed_read_risk(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;

        let reserved = response(&reserve_margin_capacity(
            handle_id,
            &margin_reserve_request(0),
        ))?;
        assert_eq!(reserved["status"], "APPLIED");
        assert_eq!(reserved["sequence"], 1);
        assert_eq!(reserved["result"]["accountId"], "acct-alpha");
        assert_eq!(reserved["result"]["status"], "RESERVED");
        assert_eq!(reserved["result"]["entry"]["status"], "HELD");
        assert_eq!(reserved["result"]["totalHeldMinorUnits"], 1_000);

        let reserve_replay = response(&reserve_margin_capacity(
            handle_id,
            &margin_reserve_request(1),
        ))?;
        assert_eq!(reserve_replay["status"], "REPLAYED");
        assert_eq!(reserve_replay["sequence"], 1);
        assert_eq!(reserve_replay["result"]["status"], "REPLAYED");
        assert_eq!(
            reserve_replay["result"]["journalStateHash"],
            reserved["result"]["journalStateHash"]
        );

        let risk_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "accountId": "acct-alpha",
            "riskPolicyId": "stock-risk-retail-2x-v1"
        })
        .to_string();
        let risk = response(&super::risk::read_risk(handle_id, &risk_request))?;
        assert_eq!(
            risk["result"]["snapshot"]["reservedMarginCapacityMinorUnits"],
            1_000
        );

        let settled = response(&settle_margin_capacity(
            handle_id,
            &margin_settle_request(1),
        ))?;
        assert_eq!(settled["status"], "APPLIED");
        assert_eq!(settled["sequence"], 2);
        assert_eq!(settled["result"]["accountId"], "acct-alpha");
        assert_eq!(settled["result"]["status"], "RELEASED");
        assert_eq!(settled["result"]["entry"]["status"], "RELEASED");
        assert_eq!(settled["result"]["totalHeldMinorUnits"], 0);
        assert_eq!(settled["result"]["entry"]["settlementTick"], 0);

        let settle_replay = response(&settle_margin_capacity(
            handle_id,
            &margin_settle_request(2),
        ))?;
        assert_eq!(settle_replay["status"], "REPLAYED");
        assert_eq!(settle_replay["sequence"], 2);
        assert_eq!(settle_replay["result"]["status"], "REPLAYED");
        assert_eq!(
            settle_replay["result"]["journalStateHash"],
            settled["result"]["journalStateHash"]
        );
        let stale_settle_replay = response(&settle_margin_capacity(
            handle_id,
            &margin_settle_request(0),
        ))?;
        assert_eq!(stale_settle_replay["status"], "REPLAYED");
        assert_eq!(stale_settle_replay["sequence"], 2);

        let terminal_reserve_replay = response(&reserve_margin_capacity(
            handle_id,
            &margin_reserve_request(0),
        ))?;
        assert_eq!(terminal_reserve_replay["status"], "REPLAYED");
        assert_eq!(terminal_reserve_replay["sequence"], 2);
        assert_eq!(
            terminal_reserve_replay["result"]["entry"]["status"],
            "RELEASED"
        );
        assert_eq!(terminal_reserve_replay["result"]["totalHeldMinorUnits"], 0);

        let snapshot = response(&snapshot(handle_id))?;
        assert!(snapshot["snapshotJson"]
            .as_str()
            .is_some_and(|value| value.contains("\"margin_capacity\":[")));
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn margin_long_preview_and_submit_use_margin_capacity() -> Result<(), Box<dyn std::error::Error>>
    {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;

        let preview = response(&preview_margin_long(
            handle_id,
            &fenced_leveraged_submission(0, "abi-margin-preview"),
        ))?;
        assert_eq!(preview["status"], "PREVIEWED");
        assert_eq!(preview["sequence"], 0);
        assert_eq!(preview["result"]["reservation"]["kind"], "OPEN_MARGIN_LONG");
        assert_eq!(
            preview["result"]["reservation"]["marginLeverageHalfUnits"],
            10
        );
        assert_eq!(preview["result"]["marginLong"]["leverageHalfUnits"], 10);
        assert!(
            preview["result"]["marginLong"]["estimatedInitialMarginMinorUnits"]
                .as_i64()
                .is_some_and(|value| value > 0)
        );
        let margin_amount = preview["result"]["reservation"]["marginAmountMinorUnits"]
            .as_i64()
            .ok_or("margin amount is missing")?;
        assert!(margin_amount > 0);
        assert!(
            preview["result"]["marginLong"]["maxBuyQuantityUnits"]
                .as_i64()
                .is_some_and(|value| value > 0),
            "margin preview must expose a positive max-buy quantity: {preview}"
        );
        assert_eq!(
            preview["result"]["reservedCashMinorUnits"],
            preview["result"]["reservation"]["feeBufferMinorUnits"]
                .as_i64()
                .ok_or("fee buffer is missing")?
                + preview["result"]["reservation"]["impactBufferMinorUnits"]
                    .as_i64()
                    .ok_or("impact buffer is missing")?
        );

        let submitted = response(&submit_margin_long(
            handle_id,
            &fenced_leveraged_submission(0, "abi-margin-submit"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");
        assert_eq!(submitted["sequence"], 1);
        assert_eq!(submitted["result"]["orderStatus"], "ACCEPTED");
        assert_eq!(
            submitted["result"]["reservation"]["kind"],
            "OPEN_MARGIN_LONG"
        );
        assert_eq!(
            submitted["result"]["reservation"]["marginAmountMinorUnits"],
            margin_amount
        );
        assert_eq!(
            submitted["result"]["reservation"]["marginLeverageHalfUnits"],
            10
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn high_price_margin_long_preview_keeps_max_buy_quantity_when_trial_overflows(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        // 2,000 信用点的股价对应 20,000,000 raw；旧二分搜索在首个 5e11 股试探点
        // 计算名义金额时溢出，并把整次“全部”预览误判为无法计算保证金。
        let initialized = response(&initialize_test_fixture_with_reference_price(
            20_000_000,
            10_000_000_000,
        ))?;
        let handle_id = handle(&initialized)?;

        let preview = response(&preview_margin_long(
            handle_id,
            &fenced_leveraged_submission(0, "abi-margin-high-price-preview"),
        ))?;
        assert_eq!(preview["status"], "PREVIEWED", "preview: {preview}");
        let max_buy_units = preview["result"]["marginLong"]["maxBuyQuantityUnits"]
            .as_i64()
            .ok_or("maxBuyQuantityUnits is missing")?;
        assert!(max_buy_units >= 100, "max buy units: {max_buy_units}");
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn margin_long_preview_and_submit_with_same_key_survive_the_next_tick(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;

        let mut first_value: Value =
            serde_json::from_str(&fenced_leveraged_submission(0, "abi-margin-same-key"))?;
        first_value["command"]["requestedQuantityUnits"] = json!(500);
        let first = first_value.to_string();
        let preview = response(&preview_margin_long(handle_id, &first))?;
        assert_eq!(preview["status"], "PREVIEWED");
        let submitted = response(&submit_margin_long(handle_id, &first))?;
        assert_eq!(submitted["status"], "APPLIED", "first submit: {submitted}");
        assert_eq!(submitted["sequence"], 1);

        let advanced = response(&advance_market_request(
            handle_id,
            1,
            "abi-margin-next-tick",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "advance: {advanced}");
        assert_eq!(advanced["sequence"], 2);
        assert_eq!(advanced["tick"], 1);

        let mut second_value: Value =
            serde_json::from_str(&fenced_leveraged_submission(3, "abi-margin-after-tick"))?;
        second_value["command"]["accountId"] = json!("acct-beta");
        second_value["command"]["requestedQuantityUnits"] = json!(1);
        let day_two_facts = market_day_open_facts_json(handle_id, 2)?;
        let rolled = response(&advance_market_request(
            handle_id,
            2,
            "abi-margin-rollover",
            2,
            0,
            day_two_facts,
        ))?;
        assert_eq!(rolled["status"], "APPLIED", "rollover: {rolled}");
        assert_eq!(rolled["sequence"], 3);
        assert_eq!(rolled["dayId"], 2);
        assert_eq!(rolled["tick"], 0);
        second_value["command"]["createdMoment"] = json!(0);
        let second = second_value.to_string();
        let second_preview = response(&preview_margin_long(handle_id, &second))?;
        assert_eq!(
            second_preview["status"], "PREVIEWED",
            "second preview: {second_preview}"
        );
        let second_submitted = response(&submit_margin_long(handle_id, &second))?;
        assert_eq!(
            second_submitted["status"], "APPLIED",
            "second submit: {second_submitted}"
        );
        assert_eq!(
            second_submitted["result"]["orderStatus"], "ACCEPTED",
            "second result: {second_submitted}"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn live_submission_preserves_remaining_active_fill_policy(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = response(&submit(
            handle_id,
            &fenced_auto_batch_submission(0, "abi-auto-batch"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");
        assert_eq!(
            submitted["result"]["order"]["fillPolicy"],
            "REMAINING_ACTIVE"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn worker_lease_temporarily_transfers_owner_and_restores_on_release(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let token = super::begin_handle_worker_lease(handle_id)
            .map_err(|error| format!("lease begin failed: {error:?}"))?;
        assert_eq!(
            super::begin_handle_worker_lease(handle_id),
            Err(super::HandleLeaseError::Busy)
        );

        // 签发后、认领前仍必须由原 owner 持有；worker 不能凭猜测令牌抢走 handle。
        assert_ne!(
            response(&snapshot(handle_id))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        let wrong_token = std::thread::spawn(move || {
            let claim = super::claim_handle_worker_lease(handle_id, token + 1);
            let denied = snapshot(handle_id);
            let release = super::release_handle_worker_lease(handle_id, token + 1);
            (claim, denied, release)
        })
        .join()
        .map_err(|_| "wrong-token worker panicked")?;
        assert_eq!(wrong_token.0, Err(super::HandleLeaseError::InvalidToken));
        assert_eq!(
            response(&wrong_token.1)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(wrong_token.2, Err(super::HandleLeaseError::InvalidToken));

        let leased = std::thread::spawn(move || {
            let claim = super::claim_handle_worker_lease(handle_id, token);
            let during = snapshot(handle_id);
            let release = super::release_handle_worker_lease(handle_id, token);
            (claim, during, release)
        })
        .join()
        .map_err(|_| "leased worker panicked")?;
        assert_eq!(leased.0, Ok(()));
        assert_ne!(
            response(&leased.1)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD",
            "leased worker must be able to use the transferred handle"
        );
        assert_eq!(leased.2, Ok(()));

        // 归还后原 owner 立即可继续使用；任何一次未归还都会在这里失败。
        assert_ne!(
            response(&snapshot(handle_id))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn live_commands_fence_sequence_and_only_commit_real_changes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let preview_result = response(&preview(handle_id, &fenced_submission(0, "abi-buy")))?;
        assert_eq!(
            preview_result["status"], "PREVIEWED",
            "preview response: {preview_result}"
        );
        assert_eq!(preview_result["sequence"], 0);
        assert_eq!(
            preview_result["result"]["reservation"]["reservationId"],
            "res-ord-acct-alpha-1"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["accountId"],
            "acct-alpha"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["generationId"],
            "0000000001"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["orderId"],
            "ord-acct-alpha-1"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["instrumentId"],
            "equity:aaa"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["kind"],
            "OPEN_CASH_BUY"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["reservedQuantityUnits"],
            1
        );
        assert_eq!(
            preview_result["result"]["reservation"]["referencePriceRaw"],
            101_000
        );
        assert_eq!(
            preview_result["result"]["reservation"]["marginAmountMinorUnits"],
            101_000
        );
        assert_eq!(
            preview_result["result"]["reservation"]["feeBufferMinorUnits"],
            0
        );
        // 本夹具的 inventoryPressureCapBps=100 minor units (0.01 bp)，
        // 新公式按快照携带的振幅取整后冲击缓冲应为 0；非零振幅由实盘快照验证。
        assert_eq!(
            preview_result["result"]["reservation"]["impactBufferMinorUnits"],
            0
        );
        assert_eq!(
            preview_result["result"]["reservation"]["cashBufferMinorUnits"],
            0
        );
        assert_eq!(
            preview_result["result"]["reservation"]["riskPolicyId"],
            "cash-standard"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["riskPolicyHash"],
            "f6c081f1d33e1ba89d0f9dddb29eddb2f692873fbdb6cdc600f8677078e50b55"
        );
        assert_eq!(
            preview_result["result"]["reservation"]["reservationVersion"],
            1
        );
        assert_eq!(preview_result["result"]["reservation"]["createdMoment"], 0);
        assert_eq!(preview_result["result"]["reservation"]["state"], "HELD");
        let submitted = response(&submit(handle_id, &fenced_submission(0, "abi-buy")))?;
        assert_eq!(submitted["status"], "APPLIED");
        assert_eq!(submitted["sequence"], 1);
        assert_eq!(submitted["result"]["order"]["accountId"], "acct-alpha");
        assert_eq!(submitted["result"]["order"]["generationId"], "0000000001");
        assert_eq!(submitted["result"]["order"]["orderId"], "ord-acct-alpha-1");
        assert_eq!(submitted["result"]["order"]["instrumentId"], "equity:aaa");
        assert_eq!(submitted["result"]["order"]["orderType"], "MARKET");
        assert_eq!(submitted["result"]["order"]["side"], "BUY");
        assert_eq!(submitted["result"]["order"]["requestedQuantityUnits"], 1);
        assert_eq!(submitted["result"]["order"]["remainingQuantityUnits"], 1);
        assert!(submitted["result"]["order"]["limitPriceRaw"].is_null());
        assert!(submitted["result"]["order"]["triggerPriceRaw"].is_null());
        assert!(submitted["result"]["order"]["protectionBps"].is_null());
        assert_eq!(submitted["result"]["order"]["timeInForce"], "GTC");
        assert_eq!(submitted["result"]["order"]["status"], "ACTIVE");
        assert_eq!(
            submitted["result"]["order"]["reservationId"],
            "res-ord-acct-alpha-1"
        );
        assert_eq!(submitted["result"]["order"]["fillPolicy"], "PARTIAL_CANCEL");
        assert_eq!(submitted["result"]["order"]["version"], 1);
        assert_eq!(submitted["result"]["order"]["idempotencyKey"], "abi-buy");
        assert_eq!(submitted["result"]["order"]["createdMoment"], 0);
        assert_eq!(submitted["result"]["order"]["sequenceNo"], 1);
        assert_eq!(submitted["result"]["order"]["globalSequenceNo"], 1);
        assert_eq!(submitted["result"]["order"]["reasonCode"], "ACCEPTED");
        assert_eq!(submitted["result"]["reservation"]["state"], "HELD");
        let submitted_events = submitted["result"]["events"]
            .as_array()
            .ok_or("submitted events are missing")?;
        assert_eq!(submitted_events.len(), 1);
        assert_eq!(submitted_events[0]["eventId"], "ord-acct-alpha-1-event-1");
        assert_eq!(submitted_events[0]["orderSequence"], 1);
        assert!(submitted_events[0]["fromStatus"].is_null());
        assert_eq!(submitted_events[0]["toStatus"], "ACTIVE");
        assert_eq!(submitted_events[0]["tick"], 0);
        assert!(submitted_events[0]["attemptId"].is_null());
        assert_eq!(submitted_events[0]["reservationDeltaMinorUnits"], 101_000);
        assert!(submitted_events[0]["tradeId"].is_null());
        assert_eq!(submitted_events[0]["reasonCode"], "ACCEPTED");
        assert_eq!(
            submitted_events[0]["correlationId"],
            "create-ord-acct-alpha-1"
        );
        assert!(submitted_events[0]["snapshotHash"].is_null());
        assert_eq!(
            submitted["result"],
            serde_json::from_str::<Value>(ORDER_SUBMIT_RESULT.trim_end_matches(['\r', '\n']))?,
            "submitted result drifted: {submitted}"
        );
        let before_failure = response(&snapshot(handle_id))?;
        let sequence_failure = response(&submit(handle_id, &fenced_submission(0, "abi-second")))?;
        assert_eq!(
            sequence_failure["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(sequence_failure["sequence"], 1);
        assert_eq!(response(&snapshot(handle_id))?, before_failure);
        let generation_failure = response(&preview(
            handle_id,
            &json!({
                "expectedGeneration": "0000000002",
                "expectedSequence": 1,
                "command": {
                    "accountId": "acct-alpha",
                    "instrumentId": "equity:aaa",
                    "orderType": "MARKET",
                    "side": "BUY",
                    "requestedQuantityUnits": 1,
                    "limitPriceRaw": null,
                    "triggerPriceRaw": null,
                    "protectionBps": null,
                    "timeInForce": "GTC",
                    "idempotencyKey": "abi-wrong-generation",
                    "createdMoment": 0,
                    "globalSequenceNo": 0
                }
            })
            .to_string(),
        ))?;
        assert_eq!(
            generation_failure["diagnosticCode"],
            "SXB-LIVE-HANDLE-GENERATION"
        );

        let cancel = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "command": {
                "accountId": "acct-alpha",
                "orderId": submitted["result"]["order"]["orderId"],
                "expectedVersion": submitted["result"]["order"]["version"],
                "targetStatus": "CANCELLED",
                "reasonCode": "USER_CANCELLED",
                "tick": 0,
                "idempotencyKey": "abi-cancel",
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let cancelled = response(&super::cancel(handle_id, &cancel))?;
        assert_eq!(cancelled["status"], "APPLIED");
        assert_eq!(cancelled["sequence"], 2);
        assert_eq!(cancelled["result"]["order"]["status"], "CANCELLED");
        assert_eq!(cancelled["result"]["order"]["version"], 2);
        assert_eq!(cancelled["result"]["order"]["reasonCode"], "USER_CANCELLED");
        assert_eq!(cancelled["result"]["reservation"]["state"], "RELEASED");
        assert_eq!(cancelled["result"]["reservation"]["reservationVersion"], 2);
        let cancelled_events = cancelled["result"]["events"]
            .as_array()
            .ok_or("cancelled events are missing")?;
        assert_eq!(cancelled_events.len(), 2);
        assert_eq!(cancelled_events[1]["orderSequence"], 2);
        assert_eq!(cancelled_events[1]["fromStatus"], "ACTIVE");
        assert_eq!(cancelled_events[1]["toStatus"], "CANCELLED");
        assert_eq!(cancelled_events[1]["reservationDeltaMinorUnits"], -101_000);
        let replay_cancel = response(&super::cancel(
            handle_id,
            &cancel.replace("\"expectedSequence\":1", "\"expectedSequence\":2"),
        ))?;
        assert_eq!(replay_cancel["status"], "REPLAYED");
        assert_eq!(replay_cancel["sequence"], 2);

        let config: Value = serde_json::from_str(CONFIG)?;
        let set_quotes_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 2,
            "quotes": config["quotes"]
        })
        .to_string();
        let unchanged = response(&set_quotes(handle_id, &set_quotes_request))?;
        assert_eq!(unchanged["status"], "REJECTED");
        assert_eq!(unchanged["result"]["reasonCode"], "OPERATION_REMOVED");
        assert_eq!(unchanged["sequence"], 2);
        let advanced = response(&advance_market_request(
            handle_id,
            2,
            "abi-advance",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED");
        assert_eq!(advanced["sequence"], 3);
        assert_eq!(advanced["tick"], 1);
        let malformed = response(&preview(handle_id, "{\"unknown\":1}"))?;
        assert_eq!(malformed["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(malformed["sequence"], 3);
        assert!(malformed["stateHash"].as_str().is_some());

        let other_thread = std::thread::spawn(move || snapshot(handle_id));
        let thread_result = other_thread.join().map_err(|_| "thread panicked")?;
        assert_eq!(
            response(&thread_result)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn wallet_ledger_event_after_day_rollover_remains_account_readable(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let first = response(&advance_market_request(
            handle_id,
            0,
            "advance-1",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(first["status"], "APPLIED", "{first}");
        assert_eq!(first["ledgerTick"], 1);

        let day_two_facts = market_day_open_facts_json(handle_id, 2)?;
        let second = response(&advance_market_request(
            handle_id,
            1,
            "advance-2",
            2,
            0,
            day_two_facts,
        ))?;
        assert_eq!(second["status"], "APPLIED", "{second}");
        assert_eq!(second["ledgerTick"], 2);

        let transaction = LedgerTransaction::new(
            "wallet-day-two-deposit".to_owned(),
            "acct-alpha".to_owned(),
            "wallet-day-two-deposit-key".to_owned(),
            2,
            LedgerTransactionKind::Deposit,
            LedgerStatus::Committed,
            Some("wallet-day-two".to_owned()),
            Some("wallet-day-two/source".to_owned()),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::CashFree,
                    Money::from_minor_units(25_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(25_000),
                )?,
            ],
        )?;
        let commit = format!(
            r#"{{"expectedGeneration":"0000000001","expectedSequence":2,"transaction":{}}}"#,
            encode_transaction_json(&transaction)?
        );
        let committed = response(&commit_ledger(handle_id, &commit))?;
        assert_eq!(committed["status"], "APPLIED", "{committed}");
        assert_eq!(committed["ledgerTick"], 2);

        let account = response(&account_snapshot(
            handle_id,
            &account_snapshot_request(3, "acct-alpha"),
        ))?;
        assert_eq!(account["status"], "ACCOUNT_SNAPSHOT");
        assert_eq!(account["ledgerTick"], 2);
        let deposit = account["result"]["recentLedgerEvents"]
            .as_array()
            .ok_or("account ledger events are missing")?
            .iter()
            .find(|event| event["eventId"] == "wallet-day-two-deposit")
            .ok_or("wallet deposit ledger event is missing")?;
        assert_eq!(deposit["gameDay"], 2);
        assert_eq!(deposit["transactionTick"], 0);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn limit_and_sell_commands_return_complete_owner_views_and_events(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let limit_buy = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "LIMIT",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": 50000,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "abi-limit-buy",
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let limit_preview = response(&preview(handle_id, &limit_buy))?;
        assert_eq!(
            limit_preview["result"]["reservation"]["kind"],
            "OPEN_CASH_BUY"
        );
        assert_eq!(
            limit_preview["result"]["reservation"]["referencePriceRaw"],
            50_000
        );
        assert_eq!(
            limit_preview["result"]["reservation"]["marginAmountMinorUnits"],
            50_000
        );
        let limit_submit = response(&submit(handle_id, &limit_buy))?;
        assert_eq!(limit_submit["sequence"], 1);
        assert_eq!(limit_submit["result"]["order"]["orderType"], "LIMIT");
        assert_eq!(limit_submit["result"]["order"]["side"], "BUY");
        assert_eq!(limit_submit["result"]["order"]["limitPriceRaw"], 50_000);
        assert_eq!(limit_submit["result"]["order"]["timeInForce"], "GTC");
        assert_eq!(
            limit_submit["result"]["events"]
                .as_array()
                .ok_or("limit events are missing")?
                .len(),
            1
        );

        let sell = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "SELL",
                "requestedQuantityUnits": 2,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "abi-market-sell",
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let sell_preview = response(&preview(handle_id, &sell))?;
        assert_eq!(sell_preview["result"]["reservation"]["kind"], "CLOSE_LONG");
        assert_eq!(
            sell_preview["result"]["reservation"]["marginAmountMinorUnits"],
            0
        );
        assert_eq!(
            sell_preview["result"]["reservation"]["referencePriceRaw"],
            99_000
        );
        let sell_submit = response(&submit(handle_id, &sell))?;
        assert_eq!(sell_submit["sequence"], 2);
        assert_eq!(sell_submit["result"]["order"]["side"], "SELL");
        assert_eq!(sell_submit["result"]["order"]["orderType"], "MARKET");
        assert_eq!(sell_submit["result"]["order"]["requestedQuantityUnits"], 2);
        assert_eq!(sell_submit["result"]["order"]["status"], "ACTIVE");
        assert_eq!(sell_submit["result"]["reservation"]["kind"], "CLOSE_LONG");
        assert_eq!(sell_submit["result"]["reservation"]["state"], "HELD");
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn day_consumed_read_is_a_small_non_mutating_projection(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0
        })
        .to_string();

        let read = response(&read_day_consumed(handle_id, &request))?;
        assert_eq!(read["status"], "DAY_CONSUMED");
        assert_eq!(read["sequence"], 0);
        assert!(read["snapshotJson"].is_null());
        assert_eq!(
            read["result"]["dayConsumed"]
                .as_array()
                .ok_or("dayConsumed must be an array")?
                .len(),
            2
        );
        assert_eq!(
            read["result"]["dayConsumed"][0]["instrumentId"],
            "equity:aaa"
        );
        assert_eq!(read["result"]["dayConsumed"][0]["consumedUnits"], 0);

        let snapshot_response = response(&snapshot(handle_id))?;
        assert_eq!(snapshot_response["sequence"], 0);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn external_quotes_bind_runtime_daily_consumption_and_snapshot_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let config: Value = serde_json::from_str(CONFIG)?;
        let quotes = external_quotes(&config, 0)?;
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "quotes": quotes
        })
        .to_string();

        let result = response(&set_external_quotes(handle_id, &request))?;
        assert_eq!(result["status"], "REJECTED");
        assert_eq!(result["result"]["reasonCode"], "OPERATION_REMOVED");
        assert_eq!(result["sequence"], 0);
        assert_eq!(result["stateHash"], initialized["stateHash"]);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn atomic_external_quotes_publish_only_after_advance_and_quote_validation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let config: Value = serde_json::from_str(CONFIG)?;
        let stale_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "command": {"requestId": "atomic-market-0"},
            "quotes": external_quotes(&config, 0)?
        })
        .to_string();

        let failed = response(&advance_and_set_external_quotes(handle_id, &stale_request))?;
        assert_eq!(failed["status"], "REJECTED");
        assert_eq!(failed["result"]["reasonCode"], "OPERATION_REMOVED");
        assert_eq!(failed["sequence"], 0);
        assert_eq!(failed["dayId"], 1);
        assert_eq!(failed["tick"], 0);

        let valid_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "command": {"requestId": "atomic-market-0"},
            "quotes": external_quotes(&config, 1)?
        })
        .to_string();
        let applied = response(&advance_and_set_external_quotes(handle_id, &valid_request))?;
        assert_eq!(applied["status"], "REJECTED");
        assert_eq!(applied["result"]["reasonCode"], "OPERATION_REMOVED");
        assert_eq!(applied["sequence"], 0);
        assert_eq!(applied["dayId"], 1);
        assert_eq!(applied["tick"], 0);
        assert_eq!(applied["stateHash"], initialized["stateHash"]);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn combined_tick_publishes_runtime_fund_and_dividend_once(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle_id = initialized_five_domain_handle()?;
        let before = response(&snapshot(handle_id))?;
        assert_eq!(before["sequence"], 4);
        let request = advance_market_request(
            handle_id,
            4,
            "combined-five-domain-tick-0",
            1,
            1,
            Vec::new(),
        );
        let applied = response(&request)?;
        assert_eq!(applied["status"], "APPLIED");
        assert_eq!(applied["sequence"], 5);
        assert_eq!(applied["dayId"], 1);
        assert_eq!(applied["tick"], 1);
        assert_ne!(applied["stateHash"], before["stateHash"]);
        let fund = response(&super::funds::read_fund_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(fund["result"]["serviceTick"], 3);
        assert_eq!(fund["result"]["serviceDay"], 1);
        let dividend = response(&super::dividends::read_dividend_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(dividend["result"]["serviceDay"], 1);
        let replayed = response(&advance_market_request(
            handle_id,
            5,
            "combined-five-domain-tick-0",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(replayed["status"], "REPLAYED");
        assert_eq!(replayed["sequence"], 5);
        assert_eq!(replayed["stateHash"], applied["stateHash"]);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn market_advance_across_day_updates_fund_and_dividend_service_clocks(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle_id = initialized_five_domain_handle()?;
        let facts = market_day_open_facts_json(handle_id, 2)?;
        let applied = response(&advance_market_request(
            handle_id,
            4,
            "five-domain-cross-day",
            2,
            0,
            facts,
        ))?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["sequence"], 5);
        assert_eq!(applied["dayId"], 2);
        assert_eq!(applied["tick"], 0);
        assert_eq!(applied["ledgerTick"], 2);
        let fund = response(&super::funds::read_fund_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(fund["result"]["serviceTick"], 4);
        assert_eq!(fund["result"]["serviceDay"], 2);
        let dividend = response(&super::dividends::read_dividend_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(dividend["result"]["serviceDay"], 2);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn market_advance_multi_day_derives_fund_and_dividend_clocks(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle_id = initialized_five_domain_handle()?;
        let mut facts = market_day_open_facts_json(handle_id, 2)?;
        facts.extend(market_day_open_facts_json(handle_id, 3)?);
        let applied = response(&advance_market_request(
            handle_id,
            4,
            "five-domain-multi-day",
            3,
            0,
            facts,
        ))?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["dayId"], 3);
        assert_eq!(applied["tick"], 0);
        assert_eq!(applied["ledgerTick"], 4);
        let fund = response(&super::funds::read_fund_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(fund["result"]["serviceTick"], 6);
        assert_eq!(fund["result"]["serviceDay"], 3);
        let dividend = response(&super::dividends::read_dividend_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 5
            })
            .to_string(),
        ))?;
        assert_eq!(dividend["result"]["serviceDay"], 3);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn combined_tick_failure_does_not_publish_runtime_or_side_domains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let handle_id = initialized_five_domain_handle()?;
        let before = response(&snapshot(handle_id))?;
        let request = json!({
            "schemaVersion": 1,
            "requestId": "combined-side-clock-failure",
            "expectedGeneration": "0000000001",
            "expectedSequence": 4,
            "target": {"dayId": 1, "localTick": 1},
            "dayOpenFacts": [],
            "fundServiceTick": 2
        });
        let output = dispatch_live_runtime_buffer_operation(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION,
            &request.to_string(),
        )
        .map_err(|status| format!("buffer status {status}"))?;
        let rejected = response(&output)?;
        assert_eq!(rejected["status"], "ERROR");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(rejected["sequence"], 4);
        assert_eq!(rejected["stateHash"], before["stateHash"]);
        let after = response(&snapshot(handle_id))?;
        assert_eq!(after["result"], before["result"]);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn cross_day_local_submission_reaches_ledger_fill_and_read_view(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let first_advanced = response(&advance_market_request(
            handle_id,
            0,
            "cross-day-market-0",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(first_advanced["status"], "APPLIED");
        assert_eq!(first_advanced["sequence"], 1);
        assert_eq!(first_advanced["dayId"], 1);
        assert_eq!(first_advanced["tick"], 1);

        let first_day_order = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "LIMIT",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": 50_000,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "cross-day-first-order",
                "createdMoment": 1,
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let first_preview = response(&preview(handle_id, &first_day_order))?;
        assert_eq!(first_preview["status"], "PREVIEWED");
        let first_submitted = response(&submit(handle_id, &first_day_order))?;
        assert_eq!(first_submitted["status"], "APPLIED");
        assert_eq!(first_submitted["sequence"], 2);
        assert_eq!(first_submitted["result"]["order"]["createdMoment"], 1);

        let day_two_facts = market_day_open_facts_json(handle_id, 2)?;
        let rolled = response(&advance_market_request(
            handle_id,
            2,
            "cross-day-market-1",
            2,
            0,
            day_two_facts,
        ))?;
        assert_eq!(rolled["status"], "APPLIED");
        assert_eq!(rolled["sequence"], 3);
        assert_eq!(rolled["dayId"], 2);
        assert_eq!(rolled["tick"], 0);

        let second_day_order = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 3,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:bbb",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "cross-day-second-order",
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let second_preview = response(&preview(handle_id, &second_day_order))?;
        assert_eq!(second_preview["status"], "PREVIEWED");
        assert_eq!(second_preview["result"]["reservation"]["createdMoment"], 0);
        let second_submitted = response(&submit(handle_id, &second_day_order))?;
        assert_eq!(
            second_submitted["status"], "APPLIED",
            "cross-day submit failed: {second_submitted}"
        );
        assert_eq!(second_submitted["sequence"], 4);
        assert_eq!(second_submitted["result"]["order"]["createdMoment"], 0);

        let filled = response(&advance_market_request(
            handle_id,
            4,
            "cross-day-market-2",
            2,
            1,
            Vec::new(),
        ))?;
        assert_eq!(filled["status"], "APPLIED");
        assert_eq!(filled["sequence"], 5);
        assert_eq!(filled["dayId"], 2);
        assert_eq!(filled["tick"], 1);
        assert_eq!(
            filled["result"]["ticks"][0]["fillIds"]
                .as_array()
                .ok_or("fillIds must be an array")?
                .len(),
            1,
            "cross-day fill did not execute: filled={filled} preview={second_preview}"
        );

        let read_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 5,
            "accountId": "acct-alpha",
            "instrumentId": "equity:bbb",
            "orderId": null
        })
        .to_string();
        let read = response(&read_view(handle_id, &read_request))?;
        assert_eq!(read["status"], "READ_VIEW");
        assert_eq!(
            read["result"]["positions"][0]["quantityUnits"], 3,
            "existing two shares plus the crossed-day fill must be visible"
        );
        assert_eq!(
            read["result"]["recentFills"].as_array().map(Vec::len),
            Some(1)
        );
        assert_eq!(read["result"]["recentFills"][0]["transactionTick"], 0);
        assert_eq!(
            read["result"]["orders"]["terminal"][0]["orderId"],
            second_submitted["result"]["order"]["orderId"]
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    fn external_quotes(
        config: &Value,
        tick: u64,
    ) -> Result<Vec<Value>, Box<dyn std::error::Error>> {
        let mut quotes = config["quotes"]
            .as_array()
            .ok_or("config quotes must be an array")?
            .clone();
        for quote in &mut quotes {
            let object = quote.as_object_mut().ok_or("quote must be an object")?;
            object.remove("dailyPlayerConsumed");
            object.remove("snapshotHash");
            object.insert("tick".to_owned(), json!(tick));
        }
        Ok(quotes)
    }

    #[test]
    fn committed_transaction_lookup_is_small_and_non_mutating(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "accountId": "acct-alpha",
            "transactionId": "open-acct-alpha"
        })
        .to_string();

        let found = response(&has_committed_transaction(handle_id, &request))?;
        assert_eq!(found["status"], "TRANSACTION_STATUS");
        assert_eq!(found["sequence"], 0);
        assert_eq!(found["result"]["committed"], true);
        assert!(found["snapshotJson"].is_null());

        let missing = request.replace("open-acct-alpha", "missing-transaction");
        let absent = response(&has_committed_transaction(handle_id, &missing))?;
        assert_eq!(absent["result"]["committed"], false);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn terminal_partial_cancel_replay_returns_full_history(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let restored = response(&initialize_test_fixture())?;
        let handle_id = handle(&restored)?;
        let submitted = response(&submit(
            handle_id,
            &fenced_submission(0, "terminal-cancel-order"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");
        let terminal_cancel = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "command": {
                "accountId": "acct-alpha",
                "orderId": submitted["result"]["order"]["orderId"],
                "expectedVersion": 1,
                "targetStatus": "CANCELLED",
                "reasonCode": "USER_CANCELLED",
                "tick": 0,
                "idempotencyKey": "inspect-terminal-partial",
                "globalSequenceNo": 0
            }
        })
        .to_string();
        let result = response(&super::cancel(handle_id, &terminal_cancel))?;
        assert_eq!(result["status"], "APPLIED");
        let replay = terminal_cancel.replace("\"expectedSequence\":1", "\"expectedSequence\":2");
        let result = response(&super::cancel(handle_id, &replay))?;
        assert_eq!(result["status"], "REPLAYED");
        assert_eq!(result["sequence"], 2);
        assert_eq!(result["result"]["order"]["status"], "CANCELLED");
        assert_eq!(result["result"]["order"]["version"], 2);
        assert_eq!(result["result"]["order"]["remainingQuantityUnits"], 1);
        assert_eq!(result["result"]["order"]["reasonCode"], "USER_CANCELLED");
        assert_eq!(result["result"]["reservation"]["state"], "RELEASED");
        let events = result["result"]["events"]
            .as_array()
            .ok_or("terminal events are missing")?;
        assert_eq!(events.len(), 2);
        assert_eq!(events[0]["orderSequence"], 1);
        assert_eq!(events[0]["toStatus"], "ACTIVE");
        assert_eq!(events[1]["orderSequence"], 2);
        assert_eq!(events[1]["toStatus"], "CANCELLED");
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn unreserved_sell_view_and_java_long_overflow_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generation = sxb_types::GenerationId::parse("0000000001")?;
        let order = sxb_orders::OrderV2::new(
            "acct-alpha".to_owned(),
            generation,
            "ord-acct-alpha-9".to_owned(),
            "equity:aaa".to_owned(),
            sxb_orders::OrderType::Limit,
            sxb_orders::OrderSide::Sell,
            sxb_types::Quantity::from_units(2)?,
            sxb_types::Quantity::from_units(2)?,
            Some(sxb_types::Price::from_raw(50_000)?),
            None,
            None,
            sxb_orders::TimeInForce::Day,
            sxb_orders::OrderStatus::Cancelled,
            None,
            sxb_orders::OrderFillPolicy::PartialCancel,
            2,
            "unreserved-sell".to_owned(),
            0,
            9,
            9,
            Some(sxb_orders::OrderReasonCode::UserCancelled),
        )?;
        let observation = super::Observation {
            sequence: 0,
            generation: "0000000001".to_owned(),
            day_id: 1,
            tick: 0,
            ledger_tick: 0,
            state_hash: "0".repeat(64),
        };
        let payload = super::OrderCommandPayload {
            order_status: "REPLAYED",
            reason_code: None,
            order: super::order_view(&order, &observation, 2)
                .map_err(|failure| failure.code.to_owned())?,
            reservation: None,
            events: Vec::new(),
        };
        let value = serde_json::to_value(payload)?;
        assert!(value["order"]["reservationId"].is_null());
        assert!(value["reservation"].is_null());
        assert_eq!(value["order"]["side"], "SELL");
        let failure = match super::checked_long(u64::MAX, "version", &observation) {
            Ok(_) => return Err("u64::MAX unexpectedly mapped to Java long".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code, "SXB-LIVE-OVERFLOW");
        Ok(())
    }

    #[test]
    fn handle_id_allocation_stops_before_signed_long_overflow() {
        assert_eq!(super::handle_id_successor(0), None);
        assert_eq!(super::handle_id_successor(1), Some(2));
        assert_eq!(
            super::handle_id_successor(i64::MAX as u64),
            Some(i64::MAX as u64 + 1)
        );
        assert_eq!(super::handle_id_successor(i64::MAX as u64 + 1), None);
        assert_eq!(super::handle_id_successor(u64::MAX), None);
    }

    #[test]
    fn retired_handles_are_classified_without_retaining_tombstones(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let output = super::guarded(None, || {
            std::panic::resume_unwind(Box::new("injected live panic"));
        });
        assert_eq!(response(&output)?["diagnosticCode"], "SXB-LIVE-ABI-PANIC");

        let before_count = super::lock_registry().len();
        let mut previous = 0u64;
        for _ in 0..300 {
            let initialized = response(&initialize_test_fixture())?;
            let handle_id = handle(&initialized)?;
            assert!(handle_id > previous);
            previous = handle_id;
            assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
            assert!(!super::lock_registry().contains_key(&handle_id));
        }
        assert_eq!(super::lock_registry().len(), before_count);
        Ok(())
    }

    #[test]
    fn read_view_projects_cash_positions_orders_fills_and_ledger_pnl(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let restored = response(&initialize_test_fixture())?;
        let handle_id = handle(&restored)?;
        assert_eq!(
            response(&submit(handle_id, &fenced_submission(0, "read-view-buy")))?["status"],
            "APPLIED"
        );
        assert_eq!(
            response(&advance_market_request(
                handle_id,
                1,
                "read-view-tick",
                1,
                1,
                Vec::new()
            ))?["status"],
            "APPLIED"
        );
        let before = response(&snapshot(handle_id))?;
        let read = response(&read_view(
            handle_id,
            &read_request(2, "acct-alpha", None, None),
        ))?;
        assert_eq!(read["status"], "READ_VIEW");
        assert_eq!(read["sequence"], 2);
        assert_eq!(read["generation"], "0000000001");
        assert_eq!(read["dayId"], 1);
        assert_eq!(read["tick"], 1);
        assert!(read["result"]["cash"]["freeMinorUnits"]
            .as_i64()
            .is_some_and(|value| value > 0));

        let positions = read["result"]["positions"]
            .as_array()
            .ok_or("positions are missing")?;
        assert_eq!(positions.len(), 2);
        assert_eq!(positions[0]["instrumentId"], "equity:aaa");
        assert_eq!(positions[0]["quantityUnits"], 8);
        assert_eq!(positions[0]["lotCount"], 3);
        assert_eq!(positions[1]["instrumentId"], "equity:bbb");
        assert_eq!(positions[1]["quantityUnits"], 2);
        assert_eq!(positions[1]["lotCount"], 1);

        let terminal_orders = read["result"]["orders"]["terminal"]
            .as_array()
            .ok_or("terminal orders are missing")?;
        assert_eq!(terminal_orders.len(), 1);
        assert_eq!(terminal_orders[0]["orderId"], "ord-acct-alpha-1");
        let fills = read["result"]["recentFills"]
            .as_array()
            .ok_or("fills are missing")?;
        assert_eq!(fills.len(), 1);
        assert_eq!(fills[0]["orderId"], "ord-acct-alpha-1");
        assert_eq!(read["result"]["realizedPnl"]["available"], true);
        assert_eq!(
            read["result"]["realizedPnl"]["source"],
            "LEDGER_REALIZED_PNL_POSTINGS"
        );

        let after = response(&snapshot(handle_id))?;
        assert_eq!(after, before);
        assert_eq!(after["sequence"], 2);
        assert_eq!(
            response(&read_view(
                handle_id,
                &read_request(1, "acct-alpha", None, None)
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(
            response(&read_view(
                handle_id,
                &read_request(2, "acct-unknown", None, None)
            ))?["diagnosticCode"],
            "SXB-LIVE-READ-ACCOUNT"
        );
        assert_eq!(
            response(&read_view(
                handle_id,
                &read_request(2, "acct-alpha", Some("equity:unknown"), None)
            ))?["diagnosticCode"],
            "SXB-LIVE-READ-INSTRUMENT"
        );
        assert_eq!(
            response(&read_view(
                handle_id,
                &read_request(2, "acct-alpha", None, Some("ord-unknown"))
            ))?["diagnosticCode"],
            "SXB-LIVE-READ-ORDER"
        );
        let malformed = response(&read_view(
            handle_id,
            "{\"expectedGeneration\":\"0000000001\",\"expectedSequence\":2,\
             \"accountId\":\"acct-alpha\",\"unknown\":1}",
        ))?;
        assert_eq!(malformed["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(malformed["sequence"], 2);
        assert!(malformed["stateHash"].as_str().is_some());
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn read_view_filters_and_reports_empty_accounts_without_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let restored = response(&initialize_test_fixture())?;
        let handle_id = handle(&restored)?;
        let filtered = response(&read_view(
            handle_id,
            &read_request(0, "acct-alpha", Some("equity:aaa"), None),
        ))?;
        assert_eq!(
            filtered["result"]["positions"]
                .as_array()
                .ok_or("filtered positions are missing")?
                .len(),
            1
        );
        assert_eq!(
            filtered["result"]["positions"][0]["instrumentId"],
            "equity:aaa"
        );
        let before_thread = response(&snapshot(handle_id))?;
        let thread_view = std::thread::spawn(move || {
            read_view(handle_id, &read_request(0, "acct-alpha", None, None))
        })
        .join()
        .map_err(|_| "read-view thread panicked")?;
        assert_eq!(
            response(&thread_view)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(response(&snapshot(handle_id))?, before_thread);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");

        let initialized = response(&initialize_test_fixture())?;
        let empty_handle = handle(&initialized)?;
        let empty = response(&read_view(
            empty_handle,
            &read_request(0, "acct-beta", None, None),
        ))?;
        assert_eq!(empty["result"]["cash"]["freeMinorUnits"], 5_000_000);
        assert_eq!(empty["result"]["cash"]["reservedMinorUnits"], 0);
        assert!(empty["result"]["positions"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert!(empty["result"]["orders"]["active"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert!(empty["result"]["orders"]["terminal"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert!(empty["result"]["recentFills"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert_eq!(empty["result"]["realizedPnl"]["valueMinorUnits"], 0);
        assert_eq!(response(&close(empty_handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn account_snapshot_projects_rust_lifecycle_terminal_statuses(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let restored = response(&initialize_test_fixture())?;
        let handle_id = handle(&restored)?;
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "accountId": "acct-alpha",
            "lifecycleMarkets": [
                {
                    "instrumentId": "equity:aaa",
                    "marketStatus": "ACTIVE",
                    "marketAvailability": "TRADABLE",
                    "companyPresent": true,
                    "companyLifecycle": "DELIST_PENDING",
                    "companyListed": true
                },
                {
                    "instrumentId": "equity:bbb",
                    "marketStatus": "TERMINATION_PENDING",
                    "marketAvailability": "HALTED",
                    "companyPresent": false,
                    "companyLifecycle": null,
                    "companyListed": null
                }
            ]
        })
        .to_string();
        let account = response(&account_snapshot(handle_id, &request))?;
        assert_eq!(account["status"], "ACCOUNT_SNAPSHOT");
        let statuses = account["result"]["lifecycleTerminalStatuses"]
            .as_array()
            .ok_or("lifecycle terminal statuses are missing")?;
        assert_eq!(statuses.len(), 2);
        assert_eq!(statuses[0]["instrumentId"], "equity:aaa");
        assert_eq!(statuses[0]["instrumentStatus"], "DELIST_PENDING");
        assert_eq!(statuses[0]["availability"], "TRADABLE");
        assert_eq!(statuses[0]["positionUnits"], 7);
        assert_eq!(statuses[0]["activeOrderCount"], 0);
        assert_eq!(statuses[0]["normallyTradable"], false);
        assert_eq!(statuses[0]["terminationPending"], true);
        assert_eq!(statuses[0]["hasResidualPosition"], true);
        assert_eq!(statuses[0]["blockedByActiveOrders"], false);
        assert_eq!(statuses[0]["cashSettlementReady"], true);
        assert_eq!(statuses[0]["noResidualPosition"], false);
        assert_eq!(statuses[0]["settled"], false);
        assert_eq!(statuses[1]["instrumentId"], "equity:bbb");
        assert_eq!(statuses[1]["instrumentStatus"], "TERMINATION_PENDING");
        assert_eq!(statuses[1]["positionUnits"], 2);
        assert_eq!(statuses[1]["activeOrderCount"], 0);
        assert_eq!(statuses[1]["blockedByActiveOrders"], false);
        assert_eq!(statuses[1]["cashSettlementReady"], true);

        let duplicate = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "accountId": "acct-alpha",
            "lifecycleMarkets": [
                {
                    "instrumentId": "equity:aaa",
                    "marketStatus": "ACTIVE",
                    "marketAvailability": "TRADABLE",
                    "companyPresent": false,
                    "companyLifecycle": null,
                    "companyListed": null
                },
                {
                    "instrumentId": "equity:aaa",
                    "marketStatus": "ACTIVE",
                    "marketAvailability": "TRADABLE",
                    "companyPresent": false,
                    "companyLifecycle": null,
                    "companyListed": null
                }
            ]
        })
        .to_string();
        assert_eq!(
            response(&account_snapshot(handle_id, &duplicate))?["diagnosticCode"],
            "SXB-LIVE-LIFECYCLE-INVALID"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn account_snapshot_projects_complete_account_and_canonical_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = response(&submit(
            handle_id,
            &fenced_submission(0, "account-snapshot-buy"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");
        let advanced = response(&advance_market_request(
            handle_id,
            1,
            "account-snapshot-tick",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        let before = response(&snapshot(handle_id))?;
        let account = response(&account_snapshot(
            handle_id,
            &account_snapshot_request(2, "acct-alpha"),
        ))?;
        assert_eq!(account["status"], "ACCOUNT_SNAPSHOT");
        assert_eq!(account["sequence"], 2);
        assert_eq!(account["result"]["accountId"], "acct-alpha");
        assert_eq!(account["result"]["cash"]["restrictedShortMinorUnits"], 0);
        assert_eq!(account["result"]["cash"]["settlementHoldbackMinorUnits"], 0);
        assert_eq!(account["result"]["cash"]["payableReserveMinorUnits"], 0);
        assert!(account["result"]["cash"]["ledgerVersion"]
            .as_u64()
            .is_some_and(|value| value > 0));
        assert_eq!(
            account["result"]["cash"]["ledgerHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
        let positions = account["result"]["positions"]
            .as_array()
            .ok_or("account positions are missing")?;
        assert_eq!(positions.len(), 2);
        assert_eq!(positions[0]["instrumentId"], "equity:aaa");
        assert_eq!(positions[0]["quantityUnits"], 8);
        assert_eq!(positions[1]["instrumentId"], "equity:bbb");
        assert_eq!(positions[1]["quantityUnits"], 2);
        assert_eq!(
            account["result"]["openReservations"]
                .as_array()
                .ok_or("open reservations are missing")?
                .len(),
            0
        );
        assert_eq!(
            account["result"]["recentFills"]
                .as_array()
                .ok_or("account fills are missing")?
                .len(),
            1
        );
        assert!(account["result"]["recentLedgerEvents"]
            .as_array()
            .is_some_and(|events| events.len() >= 3));
        let daily_history = account["result"]["dailyHistory"]
            .as_array()
            .ok_or("account daily history is missing")?;
        assert!(!daily_history.is_empty());
        let mut previous_day = -1_i64;
        for entry in daily_history {
            let day = entry["gameDay"].as_i64().ok_or("daily gameDay missing")?;
            assert!(day > previous_day);
            previous_day = day;
            assert!(entry["realizedPnlMinorDelta"].as_i64().is_some());
            assert!(entry["dividendIncomeMinorDelta"].as_i64().is_some());
            assert!(entry["expenseMinorDelta"].as_i64().is_some());
            assert!(entry["netPnlMinorDelta"].as_i64().is_some());
            assert!(entry["eventCount"].as_i64().is_some_and(|count| count >= 0));
        }
        assert_eq!(
            account["result"]["evidence"]["snapshotStateHash"],
            account["stateHash"]
        );
        assert_eq!(
            account["result"]["evidence"]["source"],
            "COMMITTED_LIVE_RUNTIME_STATE_HASH"
        );
        assert!(account["result"]["evidence"]
            .get("canonicalSnapshotJson")
            .is_none());
        let restore_request = committed_restore_request_from_snapshot(&before)?;
        let evidence_handle = response(&restore(&restore_request))?;
        assert_eq!(evidence_handle["status"], "RESTORED");
        assert_eq!(
            response(&close(handle(&evidence_handle)?))?["status"],
            "CLOSED"
        );
        let initial_hash = before["stateHash"].as_str().ok_or("stateHash is missing")?;
        let tampered_evidence = restore_request.replacen(initial_hash, &"0".repeat(64), 1);
        assert_eq!(
            response(&restore(&tampered_evidence))?["diagnosticCode"],
            "SXB-LIVE-CANONICAL"
        );
        assert_eq!(response(&snapshot(handle_id))?, before);
        assert_eq!(
            response(&account_snapshot(
                handle_id,
                &account_snapshot_request(1, "acct-alpha")
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(
            response(&account_snapshot(
                handle_id,
                &account_snapshot_request(2, "acct-alpha").replace("0000000001", "0000000002")
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-GENERATION"
        );
        assert_eq!(
            response(&account_snapshot(
                handle_id,
                &account_snapshot_request(2, "acct-unknown")
            ))?["diagnosticCode"],
            "SXB-LIVE-ACCOUNT-UNKNOWN"
        );
        let malformed = response(&account_snapshot(
            handle_id,
            "{\"expectedGeneration\":\"0000000001\",\"expectedSequence\":2,\
             \"accountId\":\"acct-alpha\",\"accountId\":\"acct-beta\"}",
        ))?;
        assert_eq!(malformed["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(malformed["sequence"], 2);
        let thread_result = std::thread::spawn(move || {
            account_snapshot(handle_id, &account_snapshot_request(2, "acct-alpha"))
        })
        .join()
        .map_err(|_| "account snapshot thread panicked")?;
        assert_eq!(
            response(&thread_result)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");

        let initialized = response(&initialize_test_fixture())?;
        let empty_handle = handle(&initialized)?;
        let empty = response(&account_snapshot(
            empty_handle,
            &account_snapshot_request(0, "acct-beta"),
        ))?;
        assert_eq!(empty["result"]["cash"]["freeMinorUnits"], 5_000_000);
        assert_eq!(empty["result"]["cash"]["reservedOrderMinorUnits"], 0);
        assert!(empty["result"]["cash"]["ledgerVersion"].is_u64());
        assert_eq!(
            empty["result"]["cash"]["ledgerHash"].as_str().map(str::len),
            Some(64)
        );
        assert!(empty["result"]["positions"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert!(empty["result"]["openReservations"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert!(empty["result"]["recentFills"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert_eq!(
            empty["result"]["recentLedgerEvents"]
                .as_array()
                .ok_or("empty account ledger events are missing")?
                .len(),
            1
        );
        assert_eq!(empty["result"]["realizedPnl"]["valueMinorUnits"], 0);
        assert_eq!(response(&close(empty_handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn account_snapshot_succeeds_at_closed_market_cursor_with_history(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = response(&submit(
            handle_id,
            &fenced_submission(0, "closed-snapshot-buy"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");

        // 目标是当日闭市哨兵：时钟保留 day=1、localTick=2，而账本 tick 已推进到下一日边界。
        // 账户快照必须仍能同时投影历史成交与日度账本，不得因基准日换算下溢而整体失败。
        let closed = response(&advance_market_request(
            handle_id,
            1,
            "closed-snapshot-close",
            1,
            2,
            Vec::new(),
        ))?;
        assert_eq!(closed["status"], "APPLIED", "{closed}");
        let account = response(&account_snapshot(
            handle_id,
            &account_snapshot_request(2, "acct-alpha"),
        ))?;
        assert_eq!(account["status"], "ACCOUNT_SNAPSHOT", "{account}");
        assert!(account["result"]["recentFills"]
            .as_array()
            .is_some_and(|fills| !fills.is_empty()));
        assert!(account["result"]["dailyHistory"]
            .as_array()
            .is_some_and(|history| !history.is_empty()));
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    #[ignore = "account snapshot performance evidence; run explicitly"]
    fn account_snapshot_latency_evidence() -> Result<(), Box<dyn std::error::Error>> {
        use std::time::{Duration, Instant};

        let _guard = test_guard();
        let restored = response(&restore(SNAPSHOT.trim_end_matches(['\r', '\n'])))?;
        let handle_id = handle(&restored)?;
        for _ in 0..10 {
            let raw = account_snapshot(handle_id, &account_snapshot_request(0, "acct-alpha"));
            assert_eq!(response(&raw)?["status"], "ACCOUNT_SNAPSHOT");
        }

        let mut durations = Vec::with_capacity(200);
        let mut total_bytes = 0_usize;
        for _ in 0..200 {
            let started = Instant::now();
            let raw = account_snapshot(handle_id, &account_snapshot_request(0, "acct-alpha"));
            durations.push(started.elapsed());
            total_bytes = total_bytes
                .checked_add(raw.len())
                .ok_or("account snapshot byte total overflowed")?;
        }
        durations.sort_unstable();
        let p50 = durations[durations.len() / 2];
        let p95 = durations[(durations.len() * 95) / 100];
        let maximum = durations[durations.len() - 1];
        let total: Duration = durations.iter().copied().sum();
        let average = total / u32::try_from(durations.len()).unwrap_or(1);
        println!(
            "accountSnapshot p50={:?} p95={:?} max={:?} avg={:?} avgBytes={}",
            p50,
            p95,
            maximum,
            average,
            total_bytes / durations.len()
        );

        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn order_snapshot_filters_complete_orders_events_and_reservations(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let restored = response(&initialize_test_fixture())?;
        let handle_id = handle(&restored)?;
        let first = response(&submit(
            handle_id,
            &fenced_submission(0, "order-snapshot-market"),
        ))?;
        assert_eq!(first["status"], "APPLIED");
        assert_eq!(
            response(&advance_market_request(
                handle_id,
                1,
                "order-snapshot-tick",
                1,
                1,
                Vec::new()
            ))?["status"],
            "APPLIED"
        );
        let second_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 2,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "LIMIT",
                "side": "BUY",
                "requestedQuantityUnits": 1,
                "limitPriceRaw": 50000,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "order-snapshot-limit",
                "createdMoment": 1,
                "globalSequenceNo": 0
            }
        });
        let second = response(&submit(handle_id, &second_request.to_string()))?;
        assert_eq!(second["status"], "APPLIED");
        let before = response(&snapshot(handle_id))?;
        let all = response(&order_snapshot(
            handle_id,
            &order_snapshot_request(3, "acct-alpha", None, None, Some("ALL")),
        ))?;
        assert_eq!(all["status"], "ORDER_SNAPSHOT");
        assert_eq!(all["sequence"], 3);
        let all_orders = all["result"]["orders"]
            .as_array()
            .ok_or("all orders are missing")?;
        assert_eq!(all_orders.len(), 2);
        assert_eq!(all_orders[0]["order"]["orderId"], "ord-acct-alpha-1");
        assert_eq!(all_orders[1]["order"]["orderId"], "ord-acct-alpha-2");
        assert_eq!(all_orders[1]["order"]["status"], "ACTIVE");
        assert_eq!(all_orders[1]["reservation"]["state"], "HELD");
        assert_eq!(
            all_orders[0]["events"]
                .as_array()
                .ok_or("order events are missing")?
                .len(),
            2
        );

        let active = response(&order_snapshot(
            handle_id,
            &order_snapshot_request(3, "acct-alpha", None, None, Some("ACTIVE")),
        ))?;
        assert_eq!(
            active["result"]["orders"]
                .as_array()
                .ok_or("active orders are missing")?
                .len(),
            1
        );
        let terminal = response(&order_snapshot(
            handle_id,
            &order_snapshot_request(3, "acct-alpha", None, None, Some("TERMINAL")),
        ))?;
        assert_eq!(
            terminal["result"]["orders"]
                .as_array()
                .ok_or("terminal orders are missing")?
                .len(),
            1
        );
        let exact = response(&order_snapshot(
            handle_id,
            &order_snapshot_request(
                3,
                "acct-alpha",
                Some("equity:aaa"),
                Some("ord-acct-alpha-1"),
                Some("ALL"),
            ),
        ))?;
        let exact_orders = exact["result"]["orders"]
            .as_array()
            .ok_or("exact orders are missing")?;
        assert_eq!(exact_orders.len(), 1);
        assert_eq!(exact_orders[0]["order"]["status"], "COMPLETED");
        assert_eq!(exact_orders[0]["reservation"]["state"], "CONSUMED");
        assert_eq!(
            exact_orders[0]["events"]
                .as_array()
                .ok_or("exact events are missing")?
                .len(),
            2
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-alpha", Some("equity:unknown"), None, Some("ALL"))
            ))?["diagnosticCode"],
            "SXB-LIVE-ORDER-INSTRUMENT"
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-alpha", None, Some("ord-unknown"), Some("ALL"))
            ))?["diagnosticCode"],
            "SXB-LIVE-ORDER-UNKNOWN"
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-alpha", None, None, Some("BROKEN"))
            ))?["diagnosticCode"],
            "SXB-LIVE-ORDER-FILTER"
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-unknown", None, None, Some("ALL"))
            ))?["diagnosticCode"],
            "SXB-LIVE-ORDER-ACCOUNT"
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(1, "acct-alpha", None, None, Some("ALL"))
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(
            response(&order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-alpha", None, None, Some("ALL"))
                    .replace("0000000001", "0000000002")
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-GENERATION"
        );
        let malformed = response(&order_snapshot(
            handle_id,
            "{\"expectedGeneration\":\"0000000001\",\"expectedSequence\":3,\
             \"accountId\":\"acct-alpha\",\"accountId\":\"acct-beta\",\"scope\":\"ALL\"}",
        ))?;
        assert_eq!(malformed["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(malformed["sequence"], 3);
        assert_eq!(response(&snapshot(handle_id))?, before);
        let thread_result = std::thread::spawn(move || {
            order_snapshot(
                handle_id,
                &order_snapshot_request(3, "acct-alpha", None, None, Some("ALL")),
            )
        })
        .join()
        .map_err(|_| "order snapshot thread panicked")?;
        assert_eq!(
            response(&thread_result)?["diagnosticCode"],
            "SXB-LIVE-HANDLE-THREAD"
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");

        let initialized = response(&initialize_test_fixture())?;
        let empty_handle = handle(&initialized)?;
        let empty = response(&order_snapshot(
            empty_handle,
            &order_snapshot_request(0, "acct-beta", None, None, None),
        ))?;
        assert_eq!(empty["result"]["scope"], "ALL");
        assert!(empty["result"]["orders"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert_eq!(response(&close(empty_handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn advanced_submission_round_trips_through_abi() -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = response(&submit(
            handle_id,
            &fenced_advanced_submission(0, "abi-advanced"),
        ))?;
        assert_eq!(submitted["status"], "APPLIED");
        assert_eq!(submitted["sequence"], 1);
        assert_eq!(submitted["result"]["order"]["status"], "ACTIVE");
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn contextual_dispatch_preserves_retry_identity_on_success_and_error(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let operation_id = sxb_operation_context::OperationId::derive_v1(
            sxb_operation_context::Origin::UiClick,
            "diag02/contextual-read/1",
        )?;
        let attempt_one = sxb_operation_context::AttemptId::derive_v1(&operation_id, 1)?;
        let attempt_two = sxb_operation_context::AttemptId::derive_v1(&operation_id, 2)?;
        let context_one = format!(
            "{{\"schemaVersion\":1,\"origin\":\"UI_CLICK\",\"operationId\":\"{}\",\"attemptNumber\":1,\"attemptId\":\"{}\"}}",
            operation_id.as_str(),
            attempt_one.as_str()
        );
        let success = response(
            &crate::dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_SNAPSHOT,
                &format!("{{\"operationContext\":{context_one}}}"),
            )
            .map_err(|status| format!("snapshot status {status}"))?,
        )?;
        assert_eq!(success["status"], "SNAPSHOT");
        assert_eq!(
            success["operationContext"]["operationId"],
            operation_id.as_str()
        );
        assert_eq!(
            success["operationContext"]["attemptId"],
            attempt_one.as_str()
        );
        assert_eq!(success["operationContext"]["attemptNumber"], 1);
        assert!(success["operationContext"]["incidentId"]
            .as_str()
            .is_some_and(|value| value.starts_with("sxb-incident-v1-")));

        let first_error = response(
            &crate::dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_READ_VIEW,
                &format!("{{\"operationContext\":{context_one}}}"),
            )
            .map_err(|status| format!("read status {status}"))?,
        )?;
        let second_error = response(
            &crate::dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_READ_VIEW,
                &format!(
                    "{{\"operationContext\":{{\"schemaVersion\":1,\"origin\":\"UI_CLICK\",\"operationId\":\"{}\",\"attemptNumber\":2,\"attemptId\":\"{}\"}}}}",
                    operation_id.as_str(),
                    attempt_two.as_str()
                ),
            )
            .map_err(|status| format!("read retry status {status}"))?,
        )?;
        assert_eq!(first_error["status"], "ERROR");
        assert_eq!(second_error["status"], "ERROR");
        assert_eq!(first_error["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(second_error["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(
            first_error["operationContext"]["operationId"],
            second_error["operationContext"]["operationId"]
        );
        assert_ne!(
            first_error["operationContext"]["attemptId"],
            second_error["operationContext"]["attemptId"]
        );
        assert_eq!(
            first_error["operationContext"]["incidentId"],
            second_error["operationContext"]["incidentId"]
        );
        assert_eq!(
            first_error["operationId"],
            first_error["operationContext"]["operationId"]
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn malformed_context_request_fails_closed_without_publishing_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&snapshot(handle_id))?;
        let malformed = response(
            &crate::dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_SNAPSHOT,
                "{\"operationContext\":{\"schemaVersion\":2,\"origin\":\"UI_CLICK\",\"operationId\":\"sxb-op-v1-bad\",\"attemptNumber\":1,\"attemptId\":\"sxb-attempt-v1-bad\"}}",
            )
            .map_err(|status| format!("malformed context status {status}"))?,
        )?;
        assert_eq!(malformed["status"], "ERROR");
        assert_eq!(
            malformed["diagnosticCode"],
            "SXB-LIVE-OPERATION-CONTEXT-VERSION"
        );
        assert!(malformed["operationContext"].is_null());
        assert_eq!(response(&snapshot(handle_id))?, before);
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn contextual_dispatch_round_trips_committed_snapshot_and_preserves_legacy_shape(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&initialize_test_fixture())?;
        assert!(initialized.get("operationContext").is_none());
        let handle_id = handle(&initialized)?;
        let operation_id = sxb_operation_context::OperationId::derive_v1(
            sxb_operation_context::Origin::Save,
            "diag02/contextual-snapshot/1",
        )?;
        let attempt_id = sxb_operation_context::AttemptId::derive_v1(&operation_id, 1)?;
        let context = format!(
            "{{\"schemaVersion\":1,\"origin\":\"SAVE\",\"operationId\":\"{}\",\"attemptNumber\":1,\"attemptId\":\"{}\"}}",
            operation_id.as_str(),
            attempt_id.as_str()
        );
        let exported = response(
            &crate::dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
                &format!("{{\"operationContext\":{context}}}"),
            )
            .map_err(|status| format!("export status {status}"))?,
        )?;
        assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
        assert_eq!(
            exported["operationContext"]["operationId"],
            operation_id.as_str()
        );
        let snapshot = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?;

        let restore_operation = sxb_operation_context::OperationId::derive_v1(
            sxb_operation_context::Origin::Load,
            "diag02/contextual-restore/1",
        )?;
        let restore_attempt = sxb_operation_context::AttemptId::derive_v1(&restore_operation, 1)?;
        let restore_context = format!(
            "{{\"schemaVersion\":1,\"origin\":\"LOAD\",\"operationId\":\"{}\",\"attemptNumber\":1,\"attemptId\":\"{}\"}}",
            restore_operation.as_str(),
            restore_attempt.as_str()
        );
        let restore_request = json!({
            "singleKeySnapshot": snapshot,
            "operationContext": {
                "schemaVersion": 1,
                "origin": "LOAD",
                "operationId": restore_operation.as_str(),
                "attemptNumber": 1,
                "attemptId": restore_attempt.as_str(),
            }
        });
        let restored = response(
            &crate::dispatch_live_runtime_buffer_operation(
                0,
                crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
                &restore_request.to_string(),
            )
            .map_err(|status| format!("restore status {status}"))?,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(
            restored["operationContext"]["operationId"],
            restore_operation.as_str()
        );
        let restored_handle = handle(&restored)?;

        let malformed = response(
            &crate::dispatch_live_runtime_buffer_operation(
                0,
                crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
                &format!("{{\"singleKeySnapshot\":1,\"operationContext\":{restore_context}}}"),
            )
            .map_err(|status| format!("malformed restore status {status}"))?,
        )?;
        assert_eq!(malformed["status"], "ERROR");
        assert_eq!(malformed["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(
            malformed["operationContext"]["operationId"],
            restore_operation.as_str()
        );

        let unexpected_snapshot_payload = response(
            &crate::dispatch_live_runtime_buffer_operation(
                restored_handle,
                crate::LIVE_BUFFER_OPERATION_SNAPSHOT,
                &format!("{{\"unexpected\":true,\"operationContext\":{restore_context}}}"),
            )
            .map_err(|status| format!("snapshot payload status {status}"))?,
        )?;
        assert_eq!(unexpected_snapshot_payload["status"], "ERROR");
        assert_eq!(
            unexpected_snapshot_payload["diagnosticCode"],
            "SXB-LIVE-REQUEST"
        );
        assert_eq!(
            unexpected_snapshot_payload["operationContext"]["operationId"],
            restore_operation.as_str()
        );

        let closed = response(
            &crate::dispatch_live_runtime_buffer_operation(
                restored_handle,
                crate::LIVE_BUFFER_OPERATION_CLOSE,
                &format!("{{\"operationContext\":{restore_context}}}"),
            )
            .map_err(|status| format!("close status {status}"))?,
        )?;
        assert_eq!(closed["status"], "CLOSED");
        assert_eq!(
            closed["operationContext"]["attemptId"],
            restore_attempt.as_str()
        );
        assert_eq!(response(&close(handle_id))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn outstanding_debt_gate_only_blocks_new_risk_intents() {
        assert!(SubmissionIntent::Cash.opens_new_risk(OrderSide::Buy));
        assert!(!SubmissionIntent::Cash.opens_new_risk(OrderSide::Sell));
        assert!(SubmissionIntent::MarginLong.opens_new_risk(OrderSide::Buy));
        assert!(!SubmissionIntent::CloseShort.opens_new_risk(OrderSide::Buy));
    }
}
