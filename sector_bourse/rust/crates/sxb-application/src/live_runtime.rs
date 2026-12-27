//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime.rs
//! Crate：sxb-application
//!
//! 职责：
//!   组合已提交行情、订单预占、持仓和分段复式账本，执行现金股票预览、成交、撤单、tick 推进、
//!   高级条件单调度、商品合约现金交易、规范快照恢复。商品路径提供 preview/open/FIFO close、
//!   认证 mark 和多账户到期现金结算，先在同一运行时候选上提交商品 book 与平衡账本。
//!   日切会推进高级调度日切游标、GTD 扫描、借券费计提/支付、自动召回和到期强制回补。
//!   该运行时由 ABI handle 持有，并作为 Rust 权威六域存档中的 HISTORY 载荷。每个 tick 还会
//!   推进两 tick 强平确认和熔断状态，并将其写入 live snapshot v8；v9 再保存强平计划严格快照，
//!   v10 保存冻结的商品合约策略、保证金策略和商品合约 book；v11 保存官方收盘认证历史。
//!   股票保证金多头支持逐单 1x-5x 杠杆，融资费率随订单预占和成交批次持久化。
//!
//! 边界与不变量：
//!   宿主必须保证同一实例只有一个逻辑写线程。跨 owner 发布失败时不得留下半状态；反序列化重建
//!   后必须再次通过完整账本、持仓、订单、行情和预算闭包校验。
//!   订单、预占、事件和账本统一使用全局单调 tick；日 local tick 只存在于 ABI/报价边界。
//!
//! 已知风险：
//!   行情开盘仍由外部已提交报价提供；玩家成交会更新待消费的冲击状态，下一次开日再将该压力
//!   转换为 clean mark、bid 和 ask。当前已覆盖现金多头、保证金多头、空头
//!   开仓、买入回补、借券召回、强制买券和借券费日计提；借券池与空头开仓委托预占进入
//!   live snapshot v5，空头批次账本进入 v6，强平确认进入 v7，熔断状态和历史样本进入 v8，
//!   强平计划快照进入 v9；商品 owner 与 Rust 现金交易闭环进入 v10。当前商品仅支持 LONG 和
//!   100% 全额现金担保；开仓时从 pristine 默认策略切换到冻结的 1x 策略，旧 2x book 仍可读取、
//!   mark、平仓和到期，但不能继续新开仓。商品 ABI、UI、自动日终调度和自动到期触发仍未接线。
//!   同一 tick 不允许改变 clean mark、bid 或 ask；股票多头和空头强平都会生成真实 GTC
//!   减仓/回补订单，并由下一 tick 的既有订单/账本执行器结算。混合多空账户按同一风险快照
//!   选择候选；v9 的持久计划现在参与生产执行，计划、待执行批次和成交身份跨快照恢复；
//!   风险确认或风险价暂时缺失时保留计划但关闭活动批次，多空头批次拆分回补和强平 UI 仍未完成。
//!   自动召回后的 BUY_IN 宽限目前固定为两个游戏日，尚不能由玩家配置；借券费先以自由现金支付，
//!   强制回补和剩余费用缺口使用无担保 `DEBT`。自由现金还债和按日债务利息已有内核路径；
//!   认证借款顺序、强制偿还排序和风险 UI 尚未完成。
//!   高级条件单现已绑定当前已提交 quote、day/tick 和稳定观测序列；OCO 原子 ABI/UI 入口仍未接入。
//!   商品目录和报价仍由 HISTORY owner 持有，本运行时只接受调用方给出的已提交状态哈希和快照；
//!   调用方必须保证二者来自同一保存代。商品 mark 已进入 book 风险证据，但尚未汇入股票强平风险
//!   计算器，也没有商品专用强平。物理存档写入和跨进程恢复仍由外层适配器负责。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END
use crate::live_termination::{
    execute_termination_cash_settlement_with_loan_capacity, LiveTerminationReceiptStoreV1,
    LiveTerminationSettlementCommandV1, LiveTerminationSettlementReceiptV1,
    LiveTerminationSettlementRecordV1,
};
use crate::official_close::OfficialCloseHistoryV1;
use crate::{
    commodity_cashflow_transaction, dividend_payment_item_transaction, fund_settlement_transaction,
    AccountsRuntimeV1, CompanyCatalogRustRekeyV1, FundSettlementLedgerPlanV1,
};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_corporate::{DividendPaymentItemV1, DividendPaymentStatusV1, DividendRuntimeOwnerV1};
use sxb_funds::{FundRuntimeOwnerV1, FundSettlementIntentV1};
use sxb_ledger::{
    AccountCode, AtomicPublicationStatus, AtomicTransactionRequest, CommitResult, InMemoryLedger,
    InMemoryStagedLedger, LedgerErrorCode, LedgerPartitionVersion, LedgerPosting, LedgerSnapshot,
    LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::LiquiditySnapshot;
use sxb_math::{checked_multiply, mul_div_ceiling};
use sxb_orders::{
    AdvancedOrderSchedulerV1, AdvancedSchedulerDayBoundaryCommandV1,
    AdvancedSchedulerTickCommandV1, CashFillExecutionCommandV1, CashTradingTickCommandV1,
    ExecutionDayTickFenceV1, ExecutionProjectionReasonCode, FillProposalV1, InMemoryOrderOwner,
    MarketObservationV1, OrderCancelCommandV1, OrderCommandStatus, OrderFillPolicy,
    OrderReasonCode, OrderReservationPolicyV1, OrderResultV1, OrderSide, OrderStatus,
    OrderSubmissionCommandV1, OrderType, OrderV2, PositionLotV1, RemainderAction,
    RemainderInstructionV1, ReservationKind, ReservationState, ReservationV1,
    RuntimeCashOrderSnapshotV1, ScheduledMarketObservationV1, TimeInForce,
};
use sxb_positions::{InMemoryPositionLotStore, RuntimePositionSnapshotV1};
use sxb_products::{
    commodity_notional, decode_commodity_contract_book, encode_commodity_contract_book,
    CommodityCashflowIntentV1, CommodityCashflowKindV1, CommodityCloseCommandV1,
    CommodityContractBookSnapshotV1, CommodityContractBookV1, CommodityContractPolicyV1,
    CommodityContractV1, CommodityExpireToCashCommandV1, CommodityExpirySettlementV1,
    CommodityKeyV1, CommodityListingStateV1, CommodityMarginPolicyV1, CommodityMarkOutcomeV1,
    CommodityMarkToMarketCommandV1, CommodityMutationStatusV1, CommodityOpenCommandV1,
    CommodityPositionSideV1, CommodityQuoteSnapshotV1, CommodityQuoteV1, CommoditySettlementMarkV1,
    CommodityTradeOutcomeV1, ProductCatalogSnapshotV1,
};
use sxb_risk::{
    encode_circuit_breaker_state, CircuitBreakerPolicyV1, CircuitBreakerStateV1,
    LiquidationBatchDecisionV1, LiquidationBudgetSnapshotV1, LiquidationCandidateV1,
    LiquidationConfirmationInputV1, LiquidationConfirmationPolicyV1,
    LiquidationConfirmationStateV1, LiquidationConfirmationStatusV1, LiquidationInstrumentBudgetV1,
    LiquidationPlanCauseV1, LiquidationPlanPolicyV1, LiquidationPlanSnapshotV1, LiquidationPlanV1,
    LiquidationRemainderCloseReasonV1, LiquidationRiskEvidenceV1, LiquidationRiskMetricsV1,
    MarginCapacityBookV1, MarginCapacityJournalErrorCode, MarginCapacityReserveResultV1,
    MarginCapacitySettleResultV1, ReserveRequestV1, SettleCommandV1, StockBorrowAccrualResultV1,
    StockBorrowAccrualStatusV1, StockBorrowContractStatusV1, StockBorrowPoolPolicyV1,
    StockBorrowPoolSnapshotV1, StockBorrowPoolV1, StockBorrowRecallResultV1, StockRiskPolicyV1,
    StockRiskResultV1,
};
use sxb_settlement::TerminationPositionAccountV1;
use sxb_short::{
    encode_short_position_book_snapshot, ShortCoverFillInputV1, ShortCoverFillPlanV1,
    ShortOpenFillInputV1, ShortOpenFillPlanV1, ShortPositionBookV1, ShortTradeError,
    ShortTradeErrorCode,
};
use sxb_types::{
    GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps, RatePpm, MAX_QUANTITY_UNITS,
    RATE_BPS_RATIO_DENOMINATOR, RATE_PPM_UNIT_DENOMINATOR,
};

// 旧双 owner 测试依赖已删除的 runtime quote/tick API，由 live_market_session_tests 替代。
#[cfg(any())]
mod advanced_scheduler_runtime_tests;

pub(crate) const SNAPSHOT_SCHEMA_VERSION: u32 = 2;
mod types;
pub use types::*;
mod support;
use support::*;
mod orders;
use orders::*;
mod ledger;
use ledger::*;
mod market;
mod risk;
use risk::*;
mod corporate;
mod recovery;

/// 面向单个逻辑写入方的最小权威现金股票运行时。
///
/// 类型有意不使用同步。ABI 或宿主适配器必须对同一运行时实例串行化每个可变调用，
/// 且不得在多个写入方之间共享该实例。
#[derive(Clone)]
pub struct LiveCashStockRuntimeV1 {
    generation_id: GenerationId,
    max_active_orders: u64,
    reservation_policy: OrderReservationPolicyV1,
    account_ids: BTreeSet<String>,
    accounts: AccountsRuntimeV1,
    margin_capacity: MarginCapacityBookV1,
    stock_borrow_pools: BTreeMap<String, StockBorrowPoolV1>,
    short_position_books: BTreeMap<String, ShortPositionBookV1>,
    risk_confirmation_states: BTreeMap<String, LiquidationConfirmationStateV1>,
    circuit_breaker_states: BTreeMap<String, CircuitBreakerStateV1>,
    liquidation_plans: BTreeMap<String, LiquidationPlanV1>,
    commodity_contract_policy: CommodityContractPolicyV1,
    commodity_margin_policy: CommodityMarginPolicyV1,
    commodity_contract_book: CommodityContractBookV1,
    termination_receipts: LiveTerminationReceiptStoreV1,
}

impl LiveCashStockRuntimeV1 {
    /// 返回现金订单预占策略。
    #[must_use]
    pub const fn reservation_policy(&self) -> &OrderReservationPolicyV1 {
        &self.reservation_policy
    }

    /// 从账户引导值和唯一 committed 市场视图初始化执行运行时。
    pub fn initialize(
        config: LiveCashStockConfigV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Self, LiveRuntimeError> {
        let mut ledger = InMemoryStagedLedger::new(InMemoryLedger::new());
        let mut positions = InMemoryPositionLotStore::empty();
        for account in &config.accounts {
            if let Some(transaction) = opening_balance_transaction(account, market.ledger_tick())? {
                ledger
                    .commit_direct(transaction)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            }
            if !account.positions.is_empty() {
                positions
                    .commit(account.account_id(), 1, account.positions.clone())
                    .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
            }
        }
        let orders = InMemoryOrderOwner::empty()
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let accounts = AccountsRuntimeV1::restore(
            &ledger
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            &positions
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
            &orders.capture_snapshot(),
        )
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("initial owner composition failed: {error}"),
            )
        })?;
        let borrow_policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let mut stock_borrow_pools = Vec::new();
        for state in market.clock().lanes().markets().values() {
            let quote = state.snapshot();
            if !is_equity_instrument(quote.instrument_id()) {
                continue;
            }
            stock_borrow_pools.push(
                borrow_policy
                    .pool_for(
                        stock_borrow_pool_id(quote.instrument_id()),
                        quote.instrument_id().to_owned(),
                        quote.base_volume_at_open(),
                    )
                    .map_err(|error| {
                        child(
                            LiveRuntimeErrorCode::InvalidConfig,
                            format!("stock borrow pool is invalid: {error}"),
                        )
                    })?,
            );
        }
        let quotes = market
            .clock()
            .lanes()
            .markets()
            .values()
            .map(|state| state.snapshot().clone())
            .collect::<Vec<_>>();
        let circuit_breaker_states =
            initial_circuit_breaker_states(&quotes, market.ledger_tick(), market.day_id())?;
        let snapshot = LiveCashStockSnapshotV1::new_with_termination_receipts(
            SNAPSHOT_SCHEMA_VERSION,
            config.generation_id,
            0,
            0,
            1,
            config.max_active_orders,
            config.reservation_policy,
            Vec::new(),
            config
                .accounts
                .iter()
                .map(|account| account.account_id().to_owned())
                .collect(),
            accounts
                .ledger()
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            accounts
                .positions()
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
            accounts.orders().capture_snapshot(),
            MarginCapacityBookV1::new(
                config.generation_id,
                StockRiskPolicyV1::current_retail_default()
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
            stock_borrow_pools,
            Vec::new(),
            Vec::new(),
            circuit_breaker_states,
            Vec::new(),
            BTreeMap::new(),
            BTreeMap::new(),
            Vec::new(),
            Vec::new(),
        )?;
        Self::restore(snapshot, market)
    }
    /// 恢复完整直接快照，并重新校验所有跨 owner 闭包。
    pub fn restore(
        snapshot: LiveCashStockSnapshotV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Self, LiveRuntimeError> {
        let recomputed = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        if snapshot.state_hash != recomputed {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "live snapshot state hash does not re-derive",
            ));
        }
        let accounts =
            AccountsRuntimeV1::restore(&snapshot.ledger, &snapshot.positions, &snapshot.orders)
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("owner snapshot restore failed: {error}"),
                    )
                })?;
        let termination_receipts =
            LiveTerminationReceiptStoreV1::new(snapshot.termination_receipts).map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("termination receipt restore failed: {error}"),
                )
            })?;
        let quote_map = market
            .clock()
            .lanes()
            .markets()
            .iter()
            .map(|(id, state)| (id.clone(), state.snapshot().clone()))
            .collect::<BTreeMap<_, _>>();
        let circuit_breaker_states = restore_circuit_breaker_states(
            &quote_map,
            snapshot.circuit_breaker_states,
            market.ledger_tick(),
            market.day_id(),
        )?;
        let borrow_policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let legacy_wrong_default = RateBps::from_minor_units(50)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?;
        let mut stock_borrow_pools = snapshot.stock_borrow_pools;
        for pool in stock_borrow_pools.values_mut() {
            if pool.daily_fee_rate() == legacy_wrong_default {
                *pool = pool
                    .clone()
                    .with_daily_fee_rate(borrow_policy.daily_fee_rate())
                    .map_err(|error| {
                        child(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            format!("legacy stock borrow fee migration failed: {error}"),
                        )
                    })?;
            }
        }
        let runtime = Self {
            generation_id: snapshot.generation_id,
            max_active_orders: snapshot.max_active_orders,
            reservation_policy: snapshot.reservation_policy,
            account_ids: snapshot.account_ids,
            accounts,
            margin_capacity: snapshot.margin_capacity,
            stock_borrow_pools,
            short_position_books: snapshot.short_position_books,
            risk_confirmation_states: snapshot.risk_confirmation_states,
            circuit_breaker_states,
            liquidation_plans: snapshot.liquidation_plans,
            commodity_contract_policy: snapshot.commodity_contract_policy,
            commodity_margin_policy: snapshot.commodity_margin_policy,
            commodity_contract_book: snapshot.commodity_contract_book,
            termination_receipts,
        };
        runtime.validate_state_with_market(market)?;
        Ok(runtime)
    }
    /// 捕获一个独立直接快照。
    pub fn capture_snapshot(&self) -> Result<LiveCashStockSnapshotV1, LiveRuntimeError> {
        LiveCashStockSnapshotV1::new_with_termination_receipts_and_commodity(
            SNAPSHOT_SCHEMA_VERSION,
            self.generation_id,
            0,
            0,
            1,
            self.max_active_orders,
            self.reservation_policy.clone(),
            Vec::new(),
            self.account_ids.iter().cloned().collect(),
            self.accounts
                .ledger()
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            self.accounts
                .positions()
                .capture_snapshot()
                .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
            self.accounts.orders().capture_snapshot(),
            self.margin_capacity.clone(),
            self.stock_borrow_pools.values().cloned().collect(),
            self.short_position_books.values().cloned().collect(),
            self.risk_confirmation_states.values().cloned().collect(),
            self.circuit_breaker_states.values().cloned().collect(),
            self.liquidation_plans.values().cloned().collect(),
            self.commodity_contract_policy.clone(),
            self.commodity_margin_policy.clone(),
            self.commodity_contract_book.clone(),
            OfficialCloseHistoryV1::empty()
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?,
            BTreeMap::new(),
            BTreeMap::new(),
            Vec::new(),
            self.termination_receipts.records().cloned().collect(),
        )
    }
    /// 直接派生与完整快照一致的组合状态哈希，不复制或重建账户、订单与历史交易索引。
    pub fn state_hash(&self) -> Result<String, LiveRuntimeError> {
        let ledger_state_hash = self
            .accounts
            .ledger()
            .state_hash()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let position_state_hash = self
            .accounts
            .positions()
            .state_hash()
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
        let order_state_hash = self.accounts.orders().snapshot().state_hash();
        crate::live_runtime_codec::compute_state_hash_parts(
            crate::live_runtime_codec::RuntimeStateHashParts {
                generation_id: self.generation_id,
                max_active_orders: self.max_active_orders,
                reservation_policy: &self.reservation_policy,
                account_ids: &self.account_ids,
                ledger_state_hash: &ledger_state_hash,
                position_state_hash: &position_state_hash,
                order_state_hash,
                margin_capacity: &self.margin_capacity,
                stock_borrow_pools: &self.stock_borrow_pools,
                short_position_books: &self.short_position_books,
                risk_confirmation_states: &self.risk_confirmation_states,
                circuit_breaker_states: &self.circuit_breaker_states,
                liquidation_plans: &self.liquidation_plans,
                commodity_contract_policy: &self.commodity_contract_policy,
                commodity_margin_policy: &self.commodity_margin_policy,
                commodity_contract_book: &self.commodity_contract_book,
                termination_receipt_count: self.termination_receipts.len(),
            },
            self.termination_receipts.records(),
        )
    }
    /// 将当前运行时快照编码为精确规范 JSON。
    pub fn encode_canonical_snapshot(&self) -> Result<String, LiveRuntimeError> {
        crate::live_runtime_codec::encode_live_cash_stock_snapshot(&self.capture_snapshot()?)
    }
    /// 将当前运行时快照编码为版本化强类型二进制载荷。
    pub fn encode_binary_snapshot(&self) -> Result<Vec<u8>, LiveRuntimeError> {
        crate::live_runtime_codec::encode_live_cash_stock_snapshot_binary(&self.capture_snapshot()?)
    }
    /// 从严格规范 JSON 恢复运行时。
    pub fn restore_canonical_snapshot(
        source: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Self, LiveRuntimeError> {
        let snapshot = crate::live_runtime_codec::decode_live_cash_stock_snapshot(source)?;
        Self::restore(snapshot, market)
    }
    /// 从版本化强类型二进制快照恢复运行时。
    pub fn restore_binary_snapshot(
        source: &[u8],
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Self, LiveRuntimeError> {
        let snapshot = crate::live_runtime_codec::decode_live_cash_stock_snapshot_binary(source)?;
        Self::restore(snapshot, market)
    }
    /// 返回当前保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回全部运行时账户身份。
    #[must_use]
    pub const fn account_ids(&self) -> &BTreeSet<String> {
        &self.account_ids
    }
    /// 返回已提交账本 owner。
    #[must_use]
    pub const fn ledger(&self) -> &InMemoryStagedLedger {
        self.accounts.ledger()
    }
    /// 返回已提交持仓 owner。
    #[must_use]
    pub const fn positions(&self) -> &InMemoryPositionLotStore {
        self.accounts.positions()
    }
    /// 返回已提交订单 owner。
    #[must_use]
    pub const fn orders(&self) -> &InMemoryOrderOwner {
        self.accounts.orders()
    }
    /// 返回多账户影子保证金容量 registry。
    #[must_use]
    pub const fn margin_capacity(&self) -> &MarginCapacityBookV1 {
        &self.margin_capacity
    }
    /// 返回按池身份排序的股票借券池。
    #[must_use]
    pub const fn stock_borrow_pools(&self) -> &BTreeMap<String, StockBorrowPoolV1> {
        &self.stock_borrow_pools
    }
    /// 返回按账户身份索引的空头批次账本。
    #[must_use]
    pub const fn short_position_books(&self) -> &BTreeMap<String, ShortPositionBookV1> {
        &self.short_position_books
    }
    /// 返回按标的身份索引的熔断状态。
    #[must_use]
    pub const fn circuit_breaker_states(&self) -> &BTreeMap<String, CircuitBreakerStateV1> {
        &self.circuit_breaker_states
    }
    /// 返回按账户身份保存的强平计划。
    #[must_use]
    pub const fn liquidation_plans(&self) -> &BTreeMap<String, LiquidationPlanV1> {
        &self.liquidation_plans
    }
    /// 返回冻结的商品合约选择策略。
    #[must_use]
    pub const fn commodity_contract_policy(&self) -> &CommodityContractPolicyV1 {
        &self.commodity_contract_policy
    }
    /// 返回冻结的商品保证金策略。
    #[must_use]
    pub const fn commodity_margin_policy(&self) -> &CommodityMarginPolicyV1 {
        &self.commodity_margin_policy
    }
    /// 返回商品合约 book。
    #[must_use]
    pub const fn commodity_contract_book(&self) -> &CommodityContractBookV1 {
        &self.commodity_contract_book
    }
    /// 为一个账户预留影子保证金容量；风险快照只能由当前 runtime 派生，失败不修改 registry。
    pub fn reserve_margin_capacity(
        &mut self,
        account_id: &str,
        request: &ReserveRequestV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<MarginCapacityReserveResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        let replay = self
            .margin_capacity
            .reserve_replay(account_id, request)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!("margin capacity replay failed: {error}"),
                )
            })?;
        if let Some(result) = replay {
            return Ok(result);
        }
        let current_ledger_version = i64::try_from(
            self.accounts.ledger().current_version(account_id).value(),
        )
        .map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "current ledger version exceeds Java long",
            )
        })?;
        if request.account_ledger_version() > current_ledger_version {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "margin capacity request references a future ledger version",
            ));
        }
        let risk = self.stock_risk_result(account_id, market)?;
        let snapshot = match risk {
            StockRiskResultV1::Available(snapshot) => snapshot,
            StockRiskResultV1::Unavailable(reason) => {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    reason.as_str(),
                ));
            }
        };
        let mut candidate = self.margin_capacity.clone();
        let result = candidate
            .reserve(account_id, request, snapshot.as_ref())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    format!("margin capacity reserve failed: {error}"),
                )
            })?;
        self.margin_capacity = candidate;
        Ok(result)
    }
}

#[cfg(any())]
mod tests {
    use super::*;
    use crate::{decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot};
    use sxb_products::{
        CommodityContractBookV1, CommodityContractPolicyV1, CommodityKeyV1,
        CommodityListingPolicyV1, CommodityMarginPolicyV1, CommodityMarketQuoteV1,
        CommodityObservationV1, CommodityOpenCommandV1, CommodityPositionSideV1,
        CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityRegistryV1,
        ExchangeVenuePolicyV1, ProductCatalogSnapshotV1, ProductCatalogV1,
    };
    use sxb_short::{ShortOpenFillInputV1, ShortOpenFillPlanV1};
    use sxb_types::RatePpm;

    #[test]
    fn tick_receipt_evidence_is_sorted_across_numeric_fill_boundaries() {
        let fill_ids = sorted_evidence_ids(vec![
            "fill-10".to_owned(),
            "fill-2".to_owned(),
            "fill-9".to_owned(),
        ]);

        assert_eq!(fill_ids, vec!["fill-10", "fill-2", "fill-9"]);
        assert!(LiveTickReceiptV1::new(
            "tick-receipt-order".to_owned(),
            1,
            0,
            1,
            1,
            fill_ids,
            Vec::new(),
        )
        .is_ok());
    }

    fn plan_runtime(
        account_id: &str,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        let instrument_id = "equity:plan-v9";
        let policy = OrderReservationPolicyV1::new(
            "cash-standard".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            Money::zero(),
        )?;
        let quote = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            1,
            generation_id.to_string(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_000)?,
            Price::from_raw(101_000)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(100)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?;
        Ok(LiveCashStockRuntimeV1::initialize(
            LiveCashStockConfigV1::new(
                generation_id,
                1,
                0,
                2,
                16,
                policy,
                vec![quote],
                vec![LiveAccountBootstrapV1::new(
                    account_id.to_owned(),
                    Money::from_minor_units(10_000_000),
                    Vec::new(),
                )?],
            )?,
        )?)
    }

    fn plan_quote(
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
    ) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        Ok(LiquiditySnapshot::new(
            1,
            1,
            "equity:plan-v9".to_owned(),
            tick,
            day_id,
            generation_id.to_string(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_000)?,
            Price::from_raw(101_000)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(100)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?)
    }

    fn single_tick_runtime(
        account_id: &str,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let policy = OrderReservationPolicyV1::new(
            "cash-standard".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            Money::zero(),
        )?;
        single_tick_runtime_with_order_policy(account_id, policy)
    }

    fn single_tick_runtime_with_order_policy(
        account_id: &str,
        policy: OrderReservationPolicyV1,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        Ok(LiveCashStockRuntimeV1::initialize(
            LiveCashStockConfigV1::new(
                generation_id,
                1,
                0,
                1,
                16,
                policy,
                vec![plan_quote(generation_id, 1, 0)?],
                vec![LiveAccountBootstrapV1::new(
                    account_id.to_owned(),
                    Money::from_minor_units(10_000_000),
                    Vec::new(),
                )?],
            )?,
        )?)
    }

    fn single_tick_margin_runtime(
        account_id: &str,
        policy: OrderReservationPolicyV1,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        Ok(LiveCashStockRuntimeV1::initialize(
            LiveCashStockConfigV1::new(
                generation_id,
                1,
                0,
                1,
                16,
                policy,
                vec![margin_policy_quote(generation_id, 1, 0)?],
                vec![LiveAccountBootstrapV1::new(
                    account_id.to_owned(),
                    Money::from_minor_units(10_000_000),
                    Vec::new(),
                )?],
            )?,
        )?)
    }

    fn margin_policy_quote(
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
    ) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        Ok(LiquiditySnapshot::new(
            1,
            1,
            "equity:plan-v9".to_owned(),
            tick,
            day_id,
            generation_id.to_string(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_000)?,
            Price::from_raw(101_000)?,
            RateBps::from_bps(10)?,
            RateBps::from_bps(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(10)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::default(),
            RateBps::from_bps(400)?,
            RateBps::from_bps(400)?,
            RateBps::default(),
            RateBps::from_bps(400)?,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?)
    }

    fn margin_long_command(
        account_id: &str,
        generation_id: GenerationId,
        created_moment: u64,
        quantity: i64,
        leverage: MarginLeverageV1,
        fill_policy: OrderFillPolicy,
        idempotency_key: &str,
    ) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
        Ok(
            OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
                account_id.to_owned(),
                "equity:plan-v9".to_owned(),
                OrderType::Market,
                OrderSide::Buy,
                Quantity::from_units(quantity)?,
                None,
                None,
                None,
                TimeInForce::Gtc,
                generation_id,
                idempotency_key.to_owned(),
                created_moment,
                0,
                None,
                leverage,
                fill_policy,
            )?,
        )
    }

    fn single_tick_runtime_with_long(
        account_id: &str,
        units: u64,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        let policy = OrderReservationPolicyV1::new(
            "cash-standard".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            Money::zero(),
        )?;
        let lot = PositionLotV1::new(
            "auto-batch-seed-lot".to_owned(),
            "equity:plan-v9".to_owned(),
            units,
            0,
            Money::from_minor_units(100_000),
            "auto-batch-seed-fill".to_owned(),
        )?;
        Ok(LiveCashStockRuntimeV1::initialize(
            LiveCashStockConfigV1::new(
                generation_id,
                1,
                0,
                1,
                16,
                policy,
                vec![plan_quote(generation_id, 1, 0)?],
                vec![LiveAccountBootstrapV1::new(
                    account_id.to_owned(),
                    Money::from_minor_units(10_000_000),
                    vec![lot],
                )?],
            )?,
        )?)
    }

    #[test]
    fn order_created_moment_uses_global_tick_after_day_rollover(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-rollover-submit";
        let mut runtime = single_tick_runtime(account_id)?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "rollover-before-order".to_owned(),
        )?)?;
        assert_eq!(runtime.day_id(), 2);
        assert_eq!(runtime.tick(), 1);
        assert_eq!(runtime.local_tick(), 0);
        runtime.set_quotes(vec![plan_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;

        let command = OrderSubmissionCommandV1::new(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(1)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "rollover-order-idempotency".to_owned(),
            runtime.tick(),
            0,
        )?;
        let preview = runtime.preview_with_reservation(&command)?;
        assert_eq!(preview.1.created_moment(), runtime.tick());
        let submitted = runtime.submit(&command)?;
        assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
        Ok(())
    }

    #[test]
    fn margin_preview_rejects_capacity_shortage_before_submit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-margin-capacity-preview";
        let mut runtime = single_tick_runtime(account_id)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(1_000)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "margin-capacity-preview".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::PartialCancel,
        )?;

        assert_eq!(
            runtime
                .preview_margin_long(&command)
                .map(|_| ())
                .map_err(|error| error.code()),
            Err(LiveRuntimeErrorCode::InsufficientMargin)
        );
        assert_eq!(
            runtime
                .submit_margin_long(&command)
                .map(|_| ())
                .map_err(|error| error.code()),
            Err(LiveRuntimeErrorCode::InsufficientMargin)
        );
        Ok(())
    }

    #[test]
    fn margin_max_buy_accounts_for_combined_margin_and_cash_reservation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-margin-combined-preview";
        let policy = OrderReservationPolicyV1::new(
            "margin-combined-preview".to_owned(),
            RateBps::from_bps(10)?,
            RateBps::from_bps(400)?,
            RateBps::from_bps(10)?,
            Money::from_minor_units(1),
        )?;
        let runtime = single_tick_margin_runtime(account_id, policy)?;
        let leverage = MarginLeverageV1::from_half_units(10)?;
        let probe = margin_long_command(
            account_id,
            runtime.generation_id(),
            runtime.tick(),
            1,
            leverage,
            OrderFillPolicy::RemainingActive,
            "margin-combined-probe",
        )?;
        let (preview, _) = runtime.preview_margin_long(&probe)?;
        let max_units = preview
            .margin_long()
            .ok_or("margin preview is missing margin economics")?
            .max_buy_quantity()
            .units();
        assert!(max_units > 1);

        let at_max = margin_long_command(
            account_id,
            runtime.generation_id(),
            runtime.tick(),
            max_units,
            leverage,
            OrderFillPolicy::RemainingActive,
            "margin-combined-max",
        )?;
        let (_, reservation) = runtime.preview_margin_long(&at_max)?;
        let StockRiskResultV1::Available(risk) = runtime.stock_risk_result(account_id)? else {
            return Err("margin preview risk snapshot is unavailable".into());
        };
        let combined = money_add(
            reservation.margin_capacity_amount(),
            reservation.total_cash_reservation()?,
        )?;
        assert!(
            combined <= risk.available_margin(),
            "max-buy {} requires combined {} above available margin {}",
            max_units,
            combined.minor_units(),
            risk.available_margin().minor_units()
        );

        let above_max = margin_long_command(
            account_id,
            runtime.generation_id(),
            runtime.tick(),
            max_units + 1,
            leverage,
            OrderFillPolicy::RemainingActive,
            "margin-combined-above-max",
        )?;
        assert_eq!(
            runtime
                .preview_margin_long(&above_max)
                .map(|_| ())
                .map_err(|error| error.code()),
            Err(LiveRuntimeErrorCode::InsufficientMargin)
        );
        Ok(())
    }

    #[test]
    fn remaining_active_all_in_margin_long_survives_first_fill_without_double_counting(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-margin-all-in-auto-batch";
        let policy = OrderReservationPolicyV1::new(
            "margin-all-in-auto-batch".to_owned(),
            RateBps::from_bps(10)?,
            RateBps::from_bps(400)?,
            RateBps::from_bps(10)?,
            Money::from_minor_units(1),
        )?;
        let mut runtime = single_tick_margin_runtime(account_id, policy)?;
        let leverage = MarginLeverageV1::from_half_units(10)?;
        let probe = margin_long_command(
            account_id,
            runtime.generation_id(),
            runtime.tick(),
            1,
            leverage,
            OrderFillPolicy::RemainingActive,
            "margin-all-in-probe",
        )?;
        let (preview, _) = runtime.preview_margin_long(&probe)?;
        let max_units = preview
            .margin_long()
            .ok_or("margin preview is missing margin economics")?
            .max_buy_quantity()
            .units();
        assert!(max_units > 1);
        let command = margin_long_command(
            account_id,
            runtime.generation_id(),
            runtime.tick(),
            max_units,
            leverage,
            OrderFillPolicy::RemainingActive,
            "margin-all-in-submit",
        )?;
        let (_, reservation) = runtime.preview_margin_long(&command)?;
        let StockRiskResultV1::Available(risk_before) = runtime.stock_risk_result(account_id)?
        else {
            return Err("pre-submit risk snapshot is unavailable".into());
        };
        assert!(
            money_add(
                reservation.margin_capacity_amount(),
                reservation.total_cash_reservation()?,
            )? <= risk_before.available_margin()
        );

        let submitted = runtime.submit_margin_long(&command)?;
        assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
        let order_id = submitted
            .order()
            .ok_or("submitted all-in auto-batch order is missing")?
            .order_id()
            .to_owned();
        let StockRiskResultV1::Available(after_submit) = runtime.stock_risk_result(account_id)?
        else {
            return Err("post-submit risk snapshot is unavailable".into());
        };
        assert!(after_submit.can_open_risk());
        assert!(after_submit.available_margin().minor_units() >= 0);

        for day in 1_u64..=2 {
            runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
                "margin-all-in-day-{day}"
            ))?)?;
            runtime.set_quotes(vec![margin_policy_quote(
                runtime.generation_id(),
                runtime.day_id(),
                runtime.local_tick(),
            )?])?;
            let order = runtime
                .accounts
                .orders()
                .order(account_id, &order_id)
                .ok_or("all-in auto-batch order disappeared")?;
            assert_eq!(
                order.status(),
                OrderStatus::PartiallyFilled,
                "day {day} status"
            );
            assert!(order.remaining_quantity().units() < max_units);
            let StockRiskResultV1::Available(risk) = runtime.stock_risk_result(account_id)? else {
                return Err("post-fill risk snapshot is unavailable".into());
            };
            assert!(
                risk.can_open_risk(),
                "day {day} available margin is {}",
                risk.available_margin().minor_units()
            );
            assert!(risk.available_margin().minor_units() >= 0);
        }
        assert!(runtime.position_quantity(account_id, "equity:plan-v9")? > 0);

        let encoded = encode_live_cash_stock_snapshot(&runtime.capture_snapshot()?)?;
        let mut restored =
            LiveCashStockRuntimeV1::restore(decode_live_cash_stock_snapshot(&encoded)?)?;
        assert_eq!(restored.capture_snapshot()?, runtime.capture_snapshot()?);
        let order = restored
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("restored auto-batch order disappeared")?;
        assert_eq!(order.status(), OrderStatus::PartiallyFilled);
        restored.advance_tick(&LiveTickAdvanceCommandV1::new(
            "margin-all-in-after-restore".to_owned(),
        )?)?;
        restored.set_quotes(vec![margin_policy_quote(
            restored.generation_id(),
            restored.day_id(),
            restored.local_tick(),
        )?])?;
        let restored_order = restored
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch order disappeared after restored tick")?;
        assert_eq!(restored_order.status(), OrderStatus::PartiallyFilled);
        let StockRiskResultV1::Available(restored_risk) = restored.stock_risk_result(account_id)?
        else {
            return Err("restored risk snapshot is unavailable".into());
        };
        assert!(restored_risk.can_open_risk());
        Ok(())
    }

    #[test]
    fn remaining_active_buy_slices_once_per_day_and_keeps_reservation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-auto-batch";
        let mut runtime = single_tick_runtime(account_id)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(25)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "auto-batch-submit".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        let submitted = runtime.submit(&command)?;
        let order_id = submitted
            .order()
            .ok_or("submitted auto-batch order is missing")?
            .order_id()
            .to_owned();

        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-day-1".to_owned(),
        )?)?;
        let first = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch order disappeared after day one")?;
        assert_eq!(OrderStatus::PartiallyFilled, first.status());
        assert_eq!(15, first.remaining_quantity().units());
        let reservation = runtime
            .accounts
            .orders()
            .reservation(first.reservation_id().ok_or("missing reservation id")?)
            .ok_or("auto-batch reservation disappeared")?;
        assert_eq!(ReservationState::Held, reservation.state());

        let encoded = encode_live_cash_stock_snapshot(&runtime.capture_snapshot()?)?;
        runtime = LiveCashStockRuntimeV1::restore(decode_live_cash_stock_snapshot(&encoded)?)?;

        runtime.set_quotes(vec![plan_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-day-2".to_owned(),
        )?)?;
        let second = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch order disappeared after day two")?;
        assert_eq!(OrderStatus::PartiallyFilled, second.status());
        assert_eq!(5, second.remaining_quantity().units());

        runtime.set_quotes(vec![plan_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-day-3".to_owned(),
        )?)?;
        let completed = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch order disappeared after completion")?;
        assert_eq!(OrderStatus::Completed, completed.status());
        assert_eq!(0, completed.remaining_quantity().units());
        Ok(())
    }

    #[test]
    fn remaining_active_margin_long_keeps_entry_held_and_releases_unfilled_capacity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-auto-margin-batch";
        let mut runtime = single_tick_runtime(account_id)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(25)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "auto-margin-submit".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        let submitted = runtime.submit_margin_long(&command)?;
        let order_id = submitted
            .order()
            .ok_or("submitted auto-margin order is missing")?
            .order_id()
            .to_owned();
        let reservation_id = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .and_then(OrderV2::reservation_id)
            .ok_or("auto-margin reservation id is missing")?
            .to_owned();
        let held_before = runtime.margin_capacity().total_held(account_id);
        assert!(held_before.minor_units() > 0);
        let mut previous_held = held_before;

        for day in 1_u64..=3 {
            if day > 1 {
                runtime.set_quotes(vec![plan_quote(
                    runtime.generation_id(),
                    runtime.day_id(),
                    runtime.local_tick(),
                )?])?;
            }
            runtime.advance_tick(&LiveTickAdvanceCommandV1::new(format!(
                "auto-margin-day-{day}"
            ))?)?;
            let order = runtime
                .accounts
                .orders()
                .order(account_id, &order_id)
                .ok_or("auto-margin order disappeared")?;
            let entry = runtime
                .margin_capacity()
                .journal(account_id)
                .and_then(|journal| journal.entry(&reservation_id))
                .ok_or("auto-margin capacity entry disappeared")?;
            if day < 3 {
                assert_eq!(order.status(), OrderStatus::PartiallyFilled);
                assert!(entry.is_held());
                assert_eq!(entry.amount(), held_before);
                assert!(entry.released_amount().minor_units() > 0);
                assert!(entry.released_amount() < held_before);
                let held = runtime.margin_capacity().total_held(account_id);
                assert_eq!(held, held_before.checked_sub(entry.released_amount())?);
                assert!(held < previous_held);
                previous_held = held;
            } else {
                assert_eq!(order.status(), OrderStatus::Completed);
                assert!(!entry.is_held());
                assert_eq!(
                    runtime.margin_capacity().total_held(account_id),
                    Money::zero()
                );
            }
        }
        assert_eq!(runtime.position_quantity(account_id, "equity:plan-v9")?, 25);
        Ok(())
    }

    #[test]
    fn remaining_active_margin_long_cancel_releases_held_capacity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-auto-margin-cancel";
        let mut runtime = single_tick_runtime(account_id)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(25)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "auto-margin-cancel-submit".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        let submitted = runtime.submit_margin_long(&command)?;
        let order_id = submitted
            .order()
            .ok_or("submitted auto-margin cancel order is missing")?
            .order_id()
            .to_owned();
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-margin-cancel-day-1".to_owned(),
        )?)?;
        let partial = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .cloned()
            .ok_or("auto-margin cancel order disappeared")?;
        assert_eq!(partial.status(), OrderStatus::PartiallyFilled);
        assert!(
            runtime
                .margin_capacity()
                .total_held(account_id)
                .minor_units()
                > 0
        );
        let cancel = OrderCancelCommandV1::new(
            account_id.to_owned(),
            order_id,
            partial.version(),
            OrderStatus::Cancelled,
            OrderReasonCode::UserCancelled,
            runtime.tick(),
            runtime.generation_id(),
            "auto-margin-cancel".to_owned(),
            0,
        )?;
        let cancel_result = runtime.cancel(&cancel)?;
        assert_eq!(
            cancel_result.status(),
            OrderCommandStatus::Cancelled,
            "reason={:?}",
            cancel_result.reason_code()
        );
        assert_eq!(
            runtime.margin_capacity().total_held(account_id),
            Money::zero()
        );
        Ok(())
    }

    #[test]
    fn remaining_active_sell_slices_existing_long_once_per_day(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-auto-batch-sell";
        let mut runtime = single_tick_runtime_with_long(account_id, 25)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Sell,
            Quantity::from_units(25)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "auto-batch-sell-submit".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        let submitted = runtime.submit(&command)?;
        let order_id = submitted
            .order()
            .ok_or("submitted auto-batch sell is missing")?
            .order_id()
            .to_owned();

        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-sell-day-1".to_owned(),
        )?)?;
        let first = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch sell disappeared after day one")?;
        assert_eq!(OrderStatus::PartiallyFilled, first.status());
        assert_eq!(15, first.remaining_quantity().units());
        assert_eq!(15, runtime.position_quantity(account_id, "equity:plan-v9")?);

        runtime.set_quotes(vec![plan_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-sell-day-2".to_owned(),
        )?)?;
        runtime.set_quotes(vec![plan_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-sell-day-3".to_owned(),
        )?)?;
        let completed = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch sell disappeared after completion")?;
        assert_eq!(OrderStatus::Completed, completed.status());
        assert_eq!(0, runtime.position_quantity(account_id, "equity:plan-v9")?);
        Ok(())
    }

    #[test]
    fn remaining_active_order_can_cancel_after_first_slice(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-auto-batch-cancel";
        let mut runtime = single_tick_runtime(account_id)?;
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            "equity:plan-v9".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(25)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "auto-batch-cancel-submit".to_owned(),
            runtime.tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        let order_id = runtime
            .submit(&command)?
            .order()
            .ok_or("submitted cancellable auto-batch order is missing")?
            .order_id()
            .to_owned();
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(
            "auto-batch-cancel-day-1".to_owned(),
        )?)?;
        let current = runtime
            .accounts
            .orders()
            .order(account_id, &order_id)
            .ok_or("auto-batch order missing before cancel")?
            .version();
        let cancel = OrderCancelCommandV1::new(
            account_id.to_owned(),
            order_id.clone(),
            current,
            OrderStatus::Cancelled,
            OrderReasonCode::UserCancelled,
            runtime.tick(),
            runtime.generation_id(),
            "auto-batch-cancel".to_owned(),
            0,
        )?;
        assert_eq!(
            runtime.cancel(&cancel)?.status(),
            OrderCommandStatus::Cancelled
        );
        Ok(())
    }

    fn commodity_runtime(
        account_ids: &[&str],
        cash: Money,
    ) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        let policy = OrderReservationPolicyV1::new(
            "cash-commodity".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::from_minor_units(10)?,
            Money::from_minor_units(1),
        )?;
        let quote = commodity_stock_quote(generation_id, 1, 0)?;
        let accounts = account_ids
            .iter()
            .map(|account_id| {
                LiveAccountBootstrapV1::new((*account_id).to_owned(), cash, Vec::new())
            })
            .collect::<Result<Vec<_>, _>>()?;
        let mut runtime = LiveCashStockRuntimeV1::initialize(LiveCashStockConfigV1::new(
            generation_id,
            1,
            0,
            2,
            16,
            policy,
            vec![quote],
            accounts,
        )?)?;
        let margin_policy = CommodityMarginPolicyV1::new(
            "commodity-margin-test-1x".to_owned(),
            RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR)?,
            RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR)?,
        )?;
        runtime.commodity_contract_policy = CommodityContractPolicyV1::new(
            "commodity-contract-test".to_owned(),
            2,
            1,
            Quantity::from_units(100)?,
            margin_policy.policy_id().to_owned(),
        )?;
        runtime.commodity_margin_policy = margin_policy;
        Ok(runtime)
    }

    fn commodity_stock_quote(
        generation_id: GenerationId,
        day: u64,
        tick: u64,
    ) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        Ok(LiquiditySnapshot::new(
            1,
            1,
            "equity:commodity-live".to_owned(),
            tick,
            day,
            generation_id.to_string(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_000)?,
            Price::from_raw(101_000)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(100)?,
            RateBps::default(),
            RateBps::from_minor_units(100)?,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?)
    }

    fn commodity_catalog(
        key: &CommodityKeyV1,
    ) -> Result<ProductCatalogSnapshotV1, Box<dyn std::error::Error>> {
        let policy =
            CommodityListingPolicyV1::new("commodity-listing-test".to_owned(), 1, 1, 1, 1, 1)?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        registry.observe(CommodityObservationV1::new(
            key.clone(),
            0,
            0,
            1,
            1,
            1,
            1,
            1,
            true,
            true,
            false,
            false,
            false,
            false,
        )?)?;
        Ok(ProductCatalogSnapshotV1::new(ProductCatalogV1::new(
            registry,
            Vec::new(),
        )?)?)
    }

    fn commodity_quotes(
        catalog: &ProductCatalogSnapshotV1,
        key: &CommodityKeyV1,
        day: u64,
        tick: u64,
        ask: i64,
        bid: i64,
    ) -> Result<CommodityQuoteSnapshotV1, Box<dyn std::error::Error>> {
        let observation = CommodityMarketQuoteV1::new(
            "market-a".to_owned(),
            key.clone(),
            day,
            tick,
            Some(Price::from_raw(ask)?),
            Some(Price::from_raw(bid)?),
            Quantity::from_units(20)?,
            Quantity::from_units(20)?,
        )?;
        let mut registry = CommodityQuoteRegistryV1::empty()?;
        registry.observe(catalog.catalog(), &[observation])?;
        Ok(CommodityQuoteSnapshotV1::new(registry))
    }

    fn commodity_evidence<'a>(
        catalog: &'a ProductCatalogSnapshotV1,
        quotes: &'a CommodityQuoteSnapshotV1,
    ) -> CommodityMarketEvidenceV1<'a> {
        CommodityMarketEvidenceV1::new(
            catalog,
            quotes,
            catalog.state_hash(),
            quotes.registry().state_hash(),
        )
    }

    fn advance_commodity_tick(
        runtime: &mut LiveCashStockRuntimeV1,
        request_id: &str,
    ) -> Result<(), Box<dyn std::error::Error>> {
        runtime.advance_tick(&LiveTickAdvanceCommandV1::new(request_id.to_owned())?)?;
        runtime.set_quotes(vec![commodity_stock_quote(
            runtime.generation_id(),
            runtime.day_id(),
            runtime.local_tick(),
        )?])?;
        Ok(())
    }

    fn advance_commodity_one_day(
        runtime: &mut LiveCashStockRuntimeV1,
    ) -> Result<(), Box<dyn std::error::Error>> {
        advance_commodity_tick(runtime, "commodity-advance-1")?;
        advance_commodity_tick(runtime, "commodity-advance-2")?;
        assert_eq!((runtime.day_id(), runtime.tick()), (2, 2));
        Ok(())
    }

    fn commodity_owner_fixture(
        account_id: &str,
    ) -> Result<
        (
            CommodityContractBookV1,
            CommodityContractPolicyV1,
            CommodityMarginPolicyV1,
        ),
        Box<dyn std::error::Error>,
    > {
        let contract_policy = CommodityContractPolicyV1::current_default()?;
        let margin_policy = CommodityMarginPolicyV1::current_default()?;
        let commodity = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let contract = contract_policy.current_contract(&commodity, 1)?;
        let mut book = CommodityContractBookV1::empty()?;
        let command = CommodityOpenCommandV1::new(
            "commodity-live-open".to_owned(),
            account_id.to_owned(),
            contract,
            CommodityPositionSideV1::Long,
            Quantity::from_units(1)?,
            Price::from_raw(100_000)?,
            1,
            Money::from_minor_units(25),
            "commodity-live-margin".to_owned(),
        )?;
        book.open(&command, &contract_policy, &margin_policy)?;
        Ok((book, contract_policy, margin_policy))
    }

    fn snapshot_with_commodity_owner(
        runtime: &LiveCashStockRuntimeV1,
        book: CommodityContractBookV1,
        contract_policy: CommodityContractPolicyV1,
        margin_policy: CommodityMarginPolicyV1,
    ) -> Result<LiveCashStockSnapshotV1, Box<dyn std::error::Error>> {
        let mut candidate = runtime.clone();
        candidate.commodity_contract_book = book;
        candidate.commodity_contract_policy = contract_policy;
        candidate.commodity_margin_policy = margin_policy;
        for intent in candidate.commodity_contract_book.intents().values() {
            let plan = commodity_cashflow_transaction(intent)?;
            candidate
                .accounts
                .commit_ledger_transaction(plan.transaction().clone())?;
        }
        Ok(candidate.capture_snapshot()?)
    }

    #[test]
    fn empty_default_commodity_owner_preserves_pre_v10_encoding(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let runtime = plan_runtime("acct-commodity-empty")?;
        let snapshot = runtime.capture_snapshot()?;
        assert!(snapshot.commodity_contract_book().positions().is_empty());
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        let document = serde_json::from_str::<serde_json::Value>(&canonical)?;
        let version = document["canonical_encoding_version"]
            .as_u64()
            .ok_or("canonical encoding version is missing")?;
        assert!(version < 10);
        assert!(document.get("commodity_contract_policy").is_none());
        assert!(document.get("commodity_contract_book").is_none());
        assert_eq!(decode_live_cash_stock_snapshot(&canonical)?, snapshot);
        Ok(())
    }

    #[test]
    fn commodity_owner_round_trips_in_v10_and_policy_hashes_close(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-v10";
        let runtime = plan_runtime(account_id)?;
        let (book, contract_policy, margin_policy) = commodity_owner_fixture(account_id)?;
        let snapshot =
            snapshot_with_commodity_owner(&runtime, book, contract_policy, margin_policy)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        assert!(canonical.contains("\"canonical_encoding_version\":10"));
        assert!(canonical.contains("\"commodity_contract_policy\""));
        assert!(canonical.contains("\"commodity_contract_book_state_hash\""));
        let decoded = decode_live_cash_stock_snapshot(&canonical)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(
            decoded
                .commodity_contract_book()
                .positions()
                .values()
                .next()
                .ok_or("decoded commodity position is missing")?
                .margin_policy_hash(),
            decoded.commodity_margin_policy().policy_hash()
        );
        assert_eq!(
            LiveCashStockRuntimeV1::restore(decoded)?.capture_snapshot()?,
            snapshot
        );
        Ok(())
    }

    #[test]
    fn non_default_commodity_policy_with_empty_book_uses_v10(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let runtime = plan_runtime("acct-commodity-policy")?;
        let contract_policy = CommodityContractPolicyV1::current_default()?;
        let margin_policy = CommodityMarginPolicyV1::new(
            "commodity-margin-v1".to_owned(),
            RatePpm::from_unit_interval(1_000_000)?,
            RatePpm::from_unit_interval(1_000_000)?,
        )?;
        let snapshot = snapshot_with_commodity_owner(
            &runtime,
            CommodityContractBookV1::empty()?,
            contract_policy,
            margin_policy,
        )?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        assert!(canonical.contains("\"canonical_encoding_version\":10"));
        assert_eq!(decode_live_cash_stock_snapshot(&canonical)?, snapshot);
        Ok(())
    }

    #[test]
    fn commodity_v10_rejects_missing_hashes_wrong_versions_and_tampering(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-tamper";
        let runtime = plan_runtime(account_id)?;
        let (book, contract_policy, margin_policy) = commodity_owner_fixture(account_id)?;
        let snapshot =
            snapshot_with_commodity_owner(&runtime, book, contract_policy, margin_policy)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;

        let mut missing_policy = serde_json::from_str::<serde_json::Value>(&canonical)?;
        missing_policy
            .as_object_mut()
            .ok_or("v10 snapshot is not an object")?
            .remove("commodity_contract_policy");
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&missing_policy)?).is_err());

        let mut missing_book_hash = serde_json::from_str::<serde_json::Value>(&canonical)?;
        missing_book_hash
            .as_object_mut()
            .ok_or("v10 snapshot is not an object")?
            .remove("commodity_contract_book_state_hash");
        assert!(
            decode_live_cash_stock_snapshot(&serde_json::to_string(&missing_book_hash)?).is_err()
        );

        let mut missing_book = serde_json::from_str::<serde_json::Value>(&canonical)?;
        missing_book
            .as_object_mut()
            .ok_or("v10 snapshot is not an object")?
            .remove("commodity_contract_book");
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&missing_book)?).is_err());

        let mut wrong_version = serde_json::from_str::<serde_json::Value>(&canonical)?;
        wrong_version["canonical_encoding_version"] = serde_json::Value::from(9);
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&wrong_version)?).is_err());

        let mut unknown_field = serde_json::from_str::<serde_json::Value>(&canonical)?;
        unknown_field["unexpected_commodity_state"] = serde_json::Value::Bool(true);
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&unknown_field)?).is_err());

        let mut bad_margin_hash = serde_json::from_str::<serde_json::Value>(&canonical)?;
        bad_margin_hash["commodity_margin_policy"]["policy_hash"] =
            serde_json::Value::String("0".repeat(64));
        assert!(
            decode_live_cash_stock_snapshot(&serde_json::to_string(&bad_margin_hash)?).is_err()
        );

        let mut bad_contract_hash = serde_json::from_str::<serde_json::Value>(&canonical)?;
        bad_contract_hash["commodity_contract_policy"]["policy_hash"] =
            serde_json::Value::String("0".repeat(64));
        assert!(
            decode_live_cash_stock_snapshot(&serde_json::to_string(&bad_contract_hash)?).is_err()
        );

        let mut bad_book_hash = serde_json::from_str::<serde_json::Value>(&canonical)?;
        bad_book_hash["commodity_contract_book_state_hash"] =
            serde_json::Value::String("0".repeat(64));
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&bad_book_hash)?).is_err());
        Ok(())
    }

    #[test]
    fn commodity_v10_rejects_policy_identity_mismatch() -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-policy-mismatch";
        let runtime = plan_runtime(account_id)?;
        let contract_policy = CommodityContractPolicyV1::new(
            "commodity-contract-mismatch".to_owned(),
            30,
            2,
            Quantity::from_units(100)?,
            "orphan-margin-v1".to_owned(),
        )?;
        let margin_policy = CommodityMarginPolicyV1::current_default()?;
        let mut snapshot = runtime.capture_snapshot()?;
        snapshot.commodity_contract_book = CommodityContractBookV1::empty()?;
        snapshot.commodity_contract_policy = contract_policy;
        snapshot.commodity_margin_policy = margin_policy;
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        assert!(decode_live_cash_stock_snapshot(&canonical).is_err());
        Ok(())
    }

    #[test]
    fn commodity_v10_rejects_nested_book_tampering() -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-book-tamper";
        let runtime = plan_runtime(account_id)?;
        let (book, contract_policy, margin_policy) = commodity_owner_fixture(account_id)?;
        let snapshot =
            snapshot_with_commodity_owner(&runtime, book, contract_policy, margin_policy)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        let mut tampered = serde_json::from_str::<serde_json::Value>(&canonical)?;
        let position = tampered["commodity_contract_book"]["positions"]
            .as_array_mut()
            .and_then(|positions| positions.first_mut())
            .ok_or("v10 commodity position is missing")?;
        let quantity = position["quantity"]
            .as_i64()
            .ok_or("v10 commodity position quantity is missing")?;
        position["quantity"] = serde_json::Value::from(quantity + 1);
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&tampered)?).is_err());
        Ok(())
    }

    #[test]
    fn commodity_v10_does_not_require_optional_circuit_breaker_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-without-circuit-state";
        let runtime = plan_runtime(account_id)?;
        let (book, contract_policy, margin_policy) = commodity_owner_fixture(account_id)?;
        let mut snapshot =
            snapshot_with_commodity_owner(&runtime, book, contract_policy, margin_policy)?;
        snapshot.circuit_breaker_states.clear();
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        let decoded = decode_live_cash_stock_snapshot(&canonical)?;
        assert_eq!(decoded, snapshot);
        assert!(!LiveCashStockRuntimeV1::restore(decoded)?
            .capture_snapshot()?
            .circuit_breaker_states()
            .is_empty());
        Ok(())
    }

    #[test]
    fn commodity_open_previews_uses_full_cash_and_publishes_book_and_ledger(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-live";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(500_000_000))?;
        let evidence = commodity_evidence(&catalog, &quotes);
        let preview = runtime.preview_commodity_open(
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(10)?,
            evidence,
        )?;
        assert_eq!(preview.kind(), CommodityCashflowKindV1::Open);
        assert_eq!(preview.notional(), Money::from_minor_units(100_000_000));
        assert_eq!(preview.margin_delta(), preview.notional());
        assert_eq!(
            preview.required_cash(),
            preview.notional().checked_add(preview.fee())?
        );
        assert!(preview.has_sufficient_cash());

        let outcome = runtime.open_commodity_contract(
            "commodity-open-1",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(10)?,
            evidence,
        )?;
        assert_eq!(outcome.status(), CommodityMutationStatusV1::Applied);
        assert_eq!(runtime.commodity_contract_book().positions().len(), 1);
        let position = runtime
            .commodity_contract_book()
            .positions()
            .values()
            .next()
            .ok_or("commodity position missing")?;
        let (cash, reserved) = runtime.cash_free_and_reserved(account_id)?;
        assert_eq!(reserved, position.initial_margin());
        assert_eq!(
            cash,
            Money::from_minor_units(500_000_000)
                .checked_sub(position.initial_margin())?
                .checked_sub(outcome.intent().fee())?
        );
        assert_eq!(
            runtime.commodity_margin_policy().initial_margin_ppm().ppm(),
            RATE_PPM_UNIT_DENOMINATOR
        );
        Ok(())
    }

    #[test]
    fn commodity_open_book_success_ledger_failure_keeps_runtime_unchanged(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-ledger-fail";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(10_000_000))?;
        let before = runtime.encode_canonical_snapshot()?;
        let result = runtime.open_commodity_contract(
            "commodity-open-insufficient-fee",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(10)?,
            commodity_evidence(&catalog, &quotes),
        );
        assert_eq!(
            result.map_err(|error| error.code()),
            Err(LiveRuntimeErrorCode::InsufficientCash)
        );
        assert_eq!(runtime.encode_canonical_snapshot()?, before);
        assert!(runtime.commodity_contract_book().positions().is_empty());
        assert_eq!(
            runtime.cash_free_and_reserved(account_id)?,
            (Money::from_minor_units(10_000_000), Money::zero())
        );
        Ok(())
    }

    #[test]
    fn commodity_open_rejects_quote_time_and_state_hash_mismatch_without_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-evidence";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let stale_quotes = commodity_quotes(&catalog, &key, 1, 1, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(100_000_000))?;
        let before = runtime.encode_canonical_snapshot()?;
        assert!(runtime
            .open_commodity_contract(
                "commodity-open-stale-quote",
                account_id,
                &key,
                CommodityPositionSideV1::Long,
                Quantity::from_units(1)?,
                commodity_evidence(&catalog, &stale_quotes),
            )
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before);

        let current_quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let wrong_hash = "0".repeat(64);
        let bad_evidence = CommodityMarketEvidenceV1::new(
            &catalog,
            &current_quotes,
            catalog.state_hash(),
            &wrong_hash,
        );
        assert!(runtime
            .open_commodity_contract(
                "commodity-open-wrong-hash",
                account_id,
                &key,
                CommodityPositionSideV1::Long,
                Quantity::from_units(1)?,
                bad_evidence,
            )
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before);
        assert!(runtime
            .open_commodity_contract(
                "commodity-open-short",
                account_id,
                &key,
                CommodityPositionSideV1::Short,
                Quantity::from_units(1)?,
                commodity_evidence(&catalog, &current_quotes),
            )
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before);
        Ok(())
    }

    #[test]
    fn commodity_open_replays_conflicts_and_round_trips_live_snapshot_v10(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-replay";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(50_000_000))?;
        let evidence = commodity_evidence(&catalog, &quotes);
        let original = runtime.open_commodity_contract(
            "commodity-open-replay",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(3)?,
            evidence,
        )?;
        let canonical = runtime.encode_canonical_snapshot()?;
        assert!(canonical.contains("\"canonical_encoding_version\":10"));
        let decoded = decode_live_cash_stock_snapshot(&canonical)?;
        let mut restored = LiveCashStockRuntimeV1::restore(decoded)?;
        let before_cash = restored.cash_free_and_reserved(account_id)?;
        let replay = restored.open_commodity_contract(
            "commodity-open-replay",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(3)?,
            evidence,
        )?;
        assert_eq!(replay.status(), CommodityMutationStatusV1::Replayed);
        assert_eq!(replay.intent(), original.intent());
        assert_eq!(restored.cash_free_and_reserved(account_id)?, before_cash);
        let before_conflict = restored.encode_canonical_snapshot()?;
        assert!(restored
            .open_commodity_contract(
                "commodity-open-replay",
                account_id,
                &key,
                CommodityPositionSideV1::Long,
                Quantity::from_units(4)?,
                evidence,
            )
            .is_err());
        assert_eq!(restored.encode_canonical_snapshot()?, before_conflict);
        Ok(())
    }

    #[test]
    fn commodity_ledger_success_then_validation_failure_does_not_publish(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-pre-publish";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(50_000_000))?;
        let (mut candidate, _) = runtime.prepare_commodity_open_candidate(
            "commodity-open-pre-publish",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(2)?,
            commodity_evidence(&catalog, &quotes),
        )?;
        assert!(!candidate.commodity_contract_book().positions().is_empty());
        assert!(
            candidate
                .accounts
                .ledger()
                .account_projection(account_id)
                .balance_of(AccountCode::CashReservedOrder)
                .net_debit()?
                .minor_units()
                > 0
        );
        candidate.account_ids.remove(account_id);
        let before = runtime.capture_snapshot()?;
        assert!(runtime.publish_commodity_candidate(candidate).is_err());
        assert_eq!(runtime.capture_snapshot()?, before);
        Ok(())
    }

    #[test]
    fn commodity_partial_close_uses_fifo_releases_margin_and_realizes_pnl(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-close";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let open_quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(500_000_000))?;
        runtime.open_commodity_contract(
            "commodity-open-close",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(10)?,
            commodity_evidence(&catalog, &open_quotes),
        )?;
        let contract = runtime
            .commodity_contract_book()
            .positions()
            .values()
            .next()
            .ok_or("commodity position missing")?
            .contract()
            .clone();
        let position_id = runtime
            .commodity_contract_book()
            .positions()
            .keys()
            .next()
            .ok_or("commodity position id missing")?
            .clone();
        assert_eq!(
            runtime.commodity_contract_book().positions()[&position_id].quantity(),
            Quantity::from_units(10)?
        );
        advance_commodity_tick(&mut runtime, "commodity-close-advance")?;
        let close_quotes = commodity_quotes(&catalog, &key, 1, 1, 100_000, 110_000)?;
        let preview = runtime.preview_commodity_close(
            account_id,
            &contract,
            CommodityPositionSideV1::Long,
            Quantity::from_units(4)?,
            commodity_evidence(&catalog, &close_quotes),
        )?;
        assert_eq!(preview.realized_pnl(), Money::from_minor_units(4_000_000));
        assert!(preview.margin_delta().is_negative());
        assert_eq!(preview.required_cash(), Money::zero());

        let closed = runtime.close_commodity_contract(
            "commodity-close-1",
            account_id,
            &contract,
            CommodityPositionSideV1::Long,
            Quantity::from_units(4)?,
            commodity_evidence(&catalog, &close_quotes),
        )?;
        assert_eq!(closed.status(), CommodityMutationStatusV1::Applied);
        assert_eq!(
            closed.affected_position_ids(),
            std::slice::from_ref(&position_id)
        );
        assert_eq!(
            closed.intent().realized_pnl(),
            Money::from_minor_units(4_000_000)
        );
        assert_eq!(
            runtime.commodity_contract_book().positions()[&position_id].quantity(),
            Quantity::from_units(6)?
        );
        let position = &runtime.commodity_contract_book().positions()[&position_id];
        assert_eq!(
            position.initial_margin(),
            Money::from_minor_units(60_000_000)
        );
        assert_eq!(
            runtime.cash_free_and_reserved(account_id)?.1,
            position.initial_margin()
        );
        assert_eq!(runtime.commodity_contract_book().intents().len(), 2);
        Ok(())
    }

    #[test]
    fn commodity_mark_is_cashless_and_rejects_same_day_conflict_and_regression(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-commodity-mark";
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let open_quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&[account_id], Money::from_minor_units(100_000_000))?;
        runtime.commodity_contract_policy = CommodityContractPolicyV1::new(
            "commodity-contract-mark-test".to_owned(),
            3,
            1,
            Quantity::from_units(100)?,
            runtime.commodity_margin_policy().policy_id().to_owned(),
        )?;
        runtime.open_commodity_contract(
            "commodity-open-mark",
            account_id,
            &key,
            CommodityPositionSideV1::Long,
            Quantity::from_units(2)?,
            commodity_evidence(&catalog, &open_quotes),
        )?;
        let contract = runtime
            .commodity_contract_book()
            .positions()
            .values()
            .next()
            .ok_or("commodity position missing")?
            .contract()
            .clone();
        let ledger_before = runtime.ledger().capture_snapshot()?;
        let mark = CommoditySettlementMarkV1::new(
            "commodity-mark-1".to_owned(),
            contract.clone(),
            1,
            Price::from_raw(101_000)?,
            0,
            1,
            "commodity-test-source".to_owned(),
            open_quotes
                .registry()
                .quote(&key)
                .ok_or("open quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        let outcome = runtime.mark_commodity_contract(
            &contract,
            mark,
            commodity_evidence(&catalog, &open_quotes),
        )?;
        assert_eq!(outcome.status(), CommodityMutationStatusV1::Applied);
        assert_eq!(runtime.ledger().capture_snapshot()?, ledger_before);

        let before_conflict = runtime.encode_canonical_snapshot()?;
        let same_day_conflict = CommoditySettlementMarkV1::new(
            "commodity-mark-conflict".to_owned(),
            contract.clone(),
            1,
            Price::from_raw(102_000)?,
            0,
            1,
            "commodity-test-source".to_owned(),
            open_quotes
                .registry()
                .quote(&key)
                .ok_or("open quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        assert!(runtime
            .mark_commodity_contract(
                &contract,
                same_day_conflict,
                commodity_evidence(&catalog, &open_quotes),
            )
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before_conflict);

        advance_commodity_one_day(&mut runtime)?;
        let expiry_quotes = commodity_quotes(&catalog, &key, 2, 0, 100_000, 99_000)?;
        let day_two_mark = CommoditySettlementMarkV1::new(
            "commodity-mark-2".to_owned(),
            contract.clone(),
            2,
            Price::from_raw(103_000)?,
            0,
            2,
            "commodity-test-source".to_owned(),
            expiry_quotes
                .registry()
                .quote(&key)
                .ok_or("expiry quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        runtime.mark_commodity_contract(
            &contract,
            day_two_mark,
            commodity_evidence(&catalog, &expiry_quotes),
        )?;
        let before_regression = runtime.encode_canonical_snapshot()?;
        let day_one_mark = CommoditySettlementMarkV1::new(
            "commodity-mark-regression".to_owned(),
            contract.clone(),
            1,
            Price::from_raw(100_000)?,
            0,
            2,
            "commodity-test-source".to_owned(),
            open_quotes
                .registry()
                .quote(&key)
                .ok_or("open quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        assert!(runtime
            .mark_commodity_contract(
                &contract,
                day_one_mark,
                commodity_evidence(&catalog, &open_quotes),
            )
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before_regression);
        Ok(())
    }

    #[test]
    fn commodity_expiry_settles_all_accounts_atomically_and_replays(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let accounts = ["acct-commodity-expiry-a", "acct-commodity-expiry-b"];
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let open_quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&accounts, Money::from_minor_units(100_000_000))?;
        for (index, account_id) in accounts.iter().enumerate() {
            runtime.open_commodity_contract(
                &format!("commodity-expiry-open-{index}"),
                account_id,
                &key,
                CommodityPositionSideV1::Long,
                Quantity::from_units(2)?,
                commodity_evidence(&catalog, &open_quotes),
            )?;
        }
        let contract = runtime
            .commodity_contract_book()
            .positions()
            .values()
            .next()
            .ok_or("commodity position missing")?
            .contract()
            .clone();
        advance_commodity_one_day(&mut runtime)?;
        let final_quotes = commodity_quotes(&catalog, &key, 2, 0, 100_000, 100_000)?;
        let final_price = final_quotes
            .registry()
            .quote(&key)
            .ok_or("final commodity quote missing")?
            .mid();
        let final_mark = CommoditySettlementMarkV1::new(
            "commodity-expiry-final-mark".to_owned(),
            contract.clone(),
            2,
            final_price,
            0,
            2,
            "commodity-expiry-source".to_owned(),
            final_quotes
                .registry()
                .quote(&key)
                .ok_or("final commodity quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        let evidence = commodity_evidence(&catalog, &final_quotes);
        let settled = runtime.expire_commodity_contract(
            "commodity-expiry-request",
            &contract,
            &final_mark,
            evidence,
        )?;
        assert_eq!(settled.status(), CommodityMutationStatusV1::Applied);
        assert_eq!(settled.settlements().len(), 2);
        assert!(runtime.commodity_contract_book().positions().is_empty());
        for account_id in accounts {
            assert_eq!(runtime.cash_free_and_reserved(account_id)?.1, Money::zero());
        }
        let replay = runtime.expire_commodity_contract(
            "commodity-expiry-request",
            &contract,
            &final_mark,
            evidence,
        )?;
        assert_eq!(replay.status(), CommodityMutationStatusV1::Replayed);
        assert_eq!(replay.settlements(), settled.settlements());
        advance_commodity_tick(&mut runtime, "commodity-expiry-post-settle-advance")?;
        let late_replay = runtime.expire_commodity_contract(
            "commodity-expiry-request",
            &contract,
            &final_mark,
            evidence,
        )?;
        assert_eq!(late_replay.status(), CommodityMutationStatusV1::Replayed);
        assert_eq!(late_replay.settlements(), settled.settlements());
        Ok(())
    }

    #[test]
    fn commodity_expiry_second_account_ledger_failure_rolls_back_every_account(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let accounts = ["acct-commodity-expiry-a", "acct-commodity-expiry-b"];
        let key = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let catalog = commodity_catalog(&key)?;
        let open_quotes = commodity_quotes(&catalog, &key, 1, 0, 100_000, 99_000)?;
        let mut runtime = commodity_runtime(&accounts, Money::from_minor_units(100_000_000))?;
        for (index, account_id) in accounts.iter().enumerate() {
            runtime.open_commodity_contract(
                &format!("commodity-expiry-atomic-open-{index}"),
                account_id,
                &key,
                CommodityPositionSideV1::Long,
                Quantity::from_units(2)?,
                commodity_evidence(&catalog, &open_quotes),
            )?;
        }
        let contract = runtime
            .commodity_contract_book()
            .positions()
            .values()
            .next()
            .ok_or("commodity position missing")?
            .contract()
            .clone();
        advance_commodity_one_day(&mut runtime)?;
        let final_quotes = commodity_quotes(&catalog, &key, 2, 0, 100_000, 100_000)?;
        let final_mark = CommoditySettlementMarkV1::new(
            "commodity-expiry-atomic-mark".to_owned(),
            contract.clone(),
            2,
            final_quotes
                .registry()
                .quote(&key)
                .ok_or("final commodity quote missing")?
                .mid(),
            0,
            2,
            "commodity-expiry-atomic-source".to_owned(),
            final_quotes
                .registry()
                .quote(&key)
                .ok_or("final commodity quote missing")?
                .source_hash()
                .to_owned(),
        )?;
        let evidence = commodity_evidence(&catalog, &final_quotes);
        let mut probe = runtime.clone();
        let probe_outcome = probe.expire_commodity_contract(
            "commodity-expiry-atomic",
            &contract,
            &final_mark,
            evidence,
        )?;
        let second_intent = probe_outcome
            .settlements()
            .last()
            .and_then(|settlement| settlement.intents().first())
            .ok_or("second expiry intent missing")?;
        let second_transaction = commodity_cashflow_transaction(second_intent)?;
        let conflict = LedgerTransaction::new(
            second_transaction.transaction().transaction_id().to_owned(),
            accounts[1].to_owned(),
            "commodity-expiry-ledger-conflict".to_owned(),
            runtime.tick(),
            LedgerTransactionKind::Deposit,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(1))?,
                LedgerPosting::credit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(1),
                )?,
            ],
        )?;
        runtime.commit_ledger_transaction(conflict)?;
        let before = runtime.encode_canonical_snapshot()?;
        assert!(runtime
            .expire_commodity_contract("commodity-expiry-atomic", &contract, &final_mark, evidence,)
            .is_err());
        assert_eq!(runtime.encode_canonical_snapshot()?, before);
        assert_eq!(runtime.commodity_contract_book().positions().len(), 2);
        for account_id in accounts {
            assert!(runtime.cash_free_and_reserved(account_id)?.1 != Money::zero());
        }
        Ok(())
    }

    #[test]
    fn live_snapshot_v9_round_trips_terminal_liquidation_plan(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let account_id = "acct-plan-v9";
        let instrument_id = "equity:plan-v9";
        let runtime = plan_runtime(account_id)?;
        let risk_policy = StockRiskPolicyV1::current_retail_default()?;
        let mark =
            sxb_risk::StockRiskMarkV1::available(Price::from_raw(100_000)?, 0, "f".repeat(64))?;
        let position = sxb_risk::StockRiskPositionV1::new(instrument_id.to_owned(), 100, mark)?;
        let input = sxb_risk::StockRiskInputV1::new(
            account_id.to_owned(),
            risk_policy.clone(),
            0,
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::from_minor_units(20_000_000),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            vec![position],
        )?;
        let risk = match sxb_risk::StockRiskCalculator.evaluate(&input) {
            StockRiskResultV1::Available(snapshot) => snapshot,
            StockRiskResultV1::Unavailable(reason) => {
                return Err(format!("risk fixture unavailable: {}", reason.as_str()).into());
            }
        };
        let metrics = LiquidationRiskMetricsV1::new(
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            RateBps::default(),
        )?;
        let candidate = LiquidationCandidateV1::new(
            instrument_id.to_owned(),
            "lot-plan-v9".to_owned(),
            100,
            risk.initial_margin(),
            risk.maintenance_margin(),
            metrics,
            false,
            "1".repeat(64),
        )?;
        let evidence = LiquidationRiskEvidenceV1::new(0, runtime.generation_id(), "2".repeat(64))?;
        let mut plan = LiquidationPlanV1::new(
            "plan-live-v9".to_owned(),
            account_id.to_owned(),
            LiquidationPlanCauseV1::UserFullLiquidation,
            &risk,
            evidence,
            vec![candidate],
            LiquidationPlanPolicyV1::new(Quantity::from_units(100)?, 2)?,
        )?;
        let mut active_plan = plan.clone();
        active_plan.approve()?;
        let mut active_snapshot = runtime.capture_snapshot()?;
        active_snapshot
            .liquidation_plans
            .insert(account_id.to_owned(), active_plan);
        active_snapshot.state_hash =
            crate::live_runtime_codec::compute_state_hash(&active_snapshot)?;
        assert!(LiveCashStockRuntimeV1::restore(active_snapshot).is_ok());

        let mut completed_plan = plan.clone();
        completed_plan.approve()?;
        let budget = LiquidationBudgetSnapshotV1::new(
            0,
            "4".repeat(64),
            vec![(
                instrument_id.to_owned(),
                LiquidationInstrumentBudgetV1::new(
                    Quantity::from_units(1)?,
                    Quantity::from_units(100)?,
                    Quantity::from_units(100)?,
                )?,
            )],
        )?;
        let completed_evidence = completed_plan.last_risk_evidence().clone();
        let batch = match completed_plan.prepare_batch(&risk, &budget, &completed_evidence)? {
            LiquidationBatchDecisionV1::Execute(batch) => *batch,
            _ => return Err("completed plan fixture did not prepare a batch".into()),
        };
        completed_plan.record_fill(
            batch.batch_sequence(),
            "fill-plan-v9".to_owned(),
            batch.quantity(),
        )?;
        assert_eq!(
            completed_plan.status(),
            sxb_risk::LiquidationPlanStatusV1::Completed
        );
        let mut completed_snapshot = runtime.capture_snapshot()?;
        completed_snapshot
            .liquidation_plans
            .insert(account_id.to_owned(), completed_plan);
        completed_snapshot.state_hash =
            crate::live_runtime_codec::compute_state_hash(&completed_snapshot)?;
        let mut completed_runtime = LiveCashStockRuntimeV1::restore(completed_snapshot)?;
        completed_runtime.reconcile_liquidation_lifecycle()?;
        plan.abort_for_audit("3".repeat(64))?;

        let mut snapshot = runtime.capture_snapshot()?;
        snapshot
            .liquidation_plans
            .insert(account_id.to_owned(), plan.clone());
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        assert!(canonical.contains("\"canonical_encoding_version\":9"));
        assert!(canonical.contains("\"liquidation_plans\""));
        let decoded = decode_live_cash_stock_snapshot(&canonical)?;
        assert_eq!(decoded.liquidation_plans().get(account_id), Some(&plan));
        assert!(decoded.commodity_contract_book().positions().is_empty());
        assert_eq!(
            decoded.commodity_contract_policy(),
            &CommodityContractPolicyV1::current_default()?
        );
        assert_eq!(
            decoded.commodity_margin_policy(),
            &CommodityMarginPolicyV1::current_default()?
        );
        assert_eq!(
            LiveCashStockRuntimeV1::restore(decoded)?.capture_snapshot()?,
            snapshot
        );

        let mut missing = serde_json::from_str::<serde_json::Value>(&canonical)?;
        missing
            .as_object_mut()
            .ok_or("v9 snapshot is not an object")?
            .remove("liquidation_plans");
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&missing)?).is_err());

        let mut wrong_version = serde_json::from_str::<serde_json::Value>(&canonical)?;
        wrong_version["canonical_encoding_version"] = serde_json::Value::from(8);
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&wrong_version)?).is_err());

        let mut duplicate = serde_json::from_str::<serde_json::Value>(&canonical)?;
        let duplicate_plan = duplicate["liquidation_plans"][0].clone();
        duplicate["liquidation_plans"]
            .as_array_mut()
            .ok_or("v9 liquidation plans are not an array")?
            .push(duplicate_plan);
        assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&duplicate)?).is_err());
        Ok(())
    }

    #[test]
    fn short_book_snapshot_round_trips_and_legacy_borrow_fee_migrates(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generation_id = GenerationId::parse("0000000001")?;
        let account_id = "acct-short-v6";
        let instrument_id = "equity:short-v6";
        let policy = OrderReservationPolicyV1::new(
            "cash-standard".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            Money::zero(),
        )?;
        let quote = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            1,
            generation_id.to_string(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_000)?,
            Price::from_raw(101_000)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(10)?,
            Quantity::from_units(1)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(100)?,
            Quantity::from_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "c".repeat(64),
            "participant-open".to_owned(),
            "d".repeat(64),
            "participant-liquidity".to_owned(),
            "e".repeat(64),
            1,
        )?;
        let runtime = LiveCashStockRuntimeV1::initialize(LiveCashStockConfigV1::new(
            generation_id,
            1,
            0,
            2,
            16,
            policy,
            vec![quote],
            vec![LiveAccountBootstrapV1::new(
                account_id.to_owned(),
                Money::from_minor_units(10_000_000),
                Vec::new(),
            )?],
        )?)?;
        let mut snapshot = runtime.capture_snapshot()?;
        let pool = snapshot
            .stock_borrow_pools
            .values_mut()
            .find(|pool| pool.instrument_id() == instrument_id)
            .ok_or("short-v6 borrow pool is missing")?;
        pool.reserve("short-v6-reserve".to_owned(), Quantity::from_units(10)?, 0)?;
        let contract = pool
            .commit(
                "short-v6-reserve".to_owned(),
                "short-v6-borrow".to_owned(),
                account_id.to_owned(),
                0,
                0,
            )?
            .contract()
            .clone();
        let open = ShortOpenFillPlanV1::create(
            ShortOpenFillInputV1::new(
                "short-v6-transaction".to_owned(),
                "short-v6-idempotency".to_owned(),
                account_id.to_owned(),
                instrument_id.to_owned(),
                contract.borrow_id().to_owned(),
                "short-v6-fill".to_owned(),
                "short-v6-lot".to_owned(),
                0,
                Quantity::from_units(10)?,
                Price::from_raw(99_000)?,
                Money::zero(),
                Money::zero(),
            )?,
            &contract,
        )?;
        let mut book = ShortPositionBookV1::new(account_id.to_owned())?;
        book.apply_open(open)?;
        snapshot
            .short_position_books
            .insert(account_id.to_owned(), book);
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;

        let restored = LiveCashStockRuntimeV1::restore(snapshot.clone())?;
        assert_eq!(restored.capture_snapshot()?, snapshot);
        let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
        assert!(canonical.contains("\"canonical_encoding_version\":8"));
        let decoded = decode_live_cash_stock_snapshot(&canonical)?;
        assert_eq!(decoded, snapshot);

        // 旧 v8 快照可能把“50 bps”误写成原始值 50。恢复时必须保留旧 canonical 证据，
        // 同时把后续合同费率迁移到当前策略；既有合同和历史计提仍按各自冻结费率解释。
        let mut legacy_snapshot = runtime.capture_snapshot()?;
        let legacy_fee = RateBps::from_minor_units(50)?;
        for pool in legacy_snapshot.stock_borrow_pools.values_mut() {
            *pool = pool.clone().with_daily_fee_rate(legacy_fee)?;
        }
        legacy_snapshot.state_hash =
            crate::live_runtime_codec::compute_state_hash(&legacy_snapshot)?;
        let legacy_canonical = encode_live_cash_stock_snapshot(&legacy_snapshot)?;
        let decoded_legacy = decode_live_cash_stock_snapshot(&legacy_canonical)?;
        assert_eq!(decoded_legacy, legacy_snapshot);
        assert_eq!(
            encode_live_cash_stock_snapshot(&decoded_legacy)?,
            legacy_canonical
        );

        let migrated = LiveCashStockRuntimeV1::restore(decoded_legacy)?.capture_snapshot()?;
        assert_ne!(migrated.state_hash, legacy_snapshot.state_hash);
        assert!(!migrated.stock_borrow_pools.is_empty());
        let corrected_fee = StockBorrowPoolPolicyV1::current_default()?.daily_fee_rate();
        assert!(migrated
            .stock_borrow_pools
            .values()
            .all(|pool| pool.daily_fee_rate() == corrected_fee));
        Ok(())
    }

    #[test]
    fn liquidation_target_derives_initial_margin_from_target_margin_ratio(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = sxb_risk::StockRiskPolicyV1::current_retail_default()?;
        let mark = sxb_risk::StockRiskMarkV1::available(Price::from_raw(10)?, 0, "a".repeat(64))?;
        let position = sxb_risk::StockRiskPositionV1::new("equity:target".to_owned(), 400, mark)?;
        let input = sxb_risk::StockRiskInputV1::new(
            "acct-target".to_owned(),
            policy,
            0,
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::from_minor_units(3_000),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            vec![position],
        )?;
        let result = sxb_risk::StockRiskCalculator.evaluate(&input);
        let snapshot = match result {
            StockRiskResultV1::Available(snapshot) => snapshot,
            StockRiskResultV1::Unavailable(reason) => {
                return Err(format!("risk snapshot unavailable: {reason:?}").into());
            }
        };

        assert_eq!(snapshot.margin_equity(), Money::from_minor_units(1_000));
        assert_eq!(snapshot.initial_margin(), Money::from_minor_units(2_000));
        assert_eq!(
            snapshot.margin_ratio_ppm(),
            Some(RATE_PPM_UNIT_DENOMINATOR / 4)
        );
        assert_eq!(
            liquidation_target_units(&snapshot, "equity:target", 400, 1)?,
            165
        );
        Ok(())
    }
}
