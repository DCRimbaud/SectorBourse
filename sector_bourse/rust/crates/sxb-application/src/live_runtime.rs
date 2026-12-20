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
use crate::official_close::{
    OfficialCloseErrorV1, OfficialCloseHistoryV1, MAX_OFFICIAL_CLOSE_TICKS_PER_DAY,
};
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
    InMemoryStagedLedger, LedgerErrorCode, LedgerPosting, LedgerSnapshot, LedgerStatus,
    LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{ImpactState, LiquiditySnapshot};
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
use sxb_short::{
    encode_short_position_book_snapshot, ShortCoverFillInputV1, ShortCoverFillPlanV1,
    ShortOpenFillInputV1, ShortOpenFillPlanV1, ShortPositionBookV1, ShortTradeError,
    ShortTradeErrorCode,
};
use sxb_types::{
    GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps, RatePpm, MAX_QUANTITY_UNITS,
    RATE_BPS_RATIO_DENOMINATOR, RATE_PPM_UNIT_DENOMINATOR,
};

#[cfg(test)]
mod advanced_scheduler_runtime_tests;

pub(crate) const SNAPSHOT_SCHEMA_VERSION: u32 = 1;
const MAX_IDENTIFIER_BYTES: usize = 256;
const AUTO_BATCH_MAX_PARTICIPATION_BPS: u64 = 1_000;
const MARKET_MATH_ALGORITHM_VERSION: &str = "market-math-liquidity-v2";
const DEBT_DAILY_INTEREST_BPS: i64 = 5;
const COMMODITY_FULL_CASH_CONTRACT_POLICY_ID: &str = "commodity-contract-cash-1x-v1";
const COMMODITY_FULL_CASH_MARGIN_POLICY_ID: &str = "commodity-margin-cash-1x-v1";

/// live runtime 的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum LiveRuntimeErrorCode {
    /// 配置或快照结构无效。
    InvalidConfig,
    /// 同一账户身份重复出现。
    DuplicateAccount,
    /// 同一标的身份重复出现。
    DuplicateInstrument,
    /// 市场报价与运行时的代、日或 tick 不匹配。
    GenerationMismatch,
    /// 报价、哈希或价格内部不一致。
    InvalidMarketState,
    /// 命令要求报价位于运行时当前日和当前 tick。
    QuoteNotAdvanced,
    /// 缺少标的报价。
    UnknownInstrument,
    /// 请求的订单类型超出当前最小运行时支持范围。
    UnsupportedOrderType,
    /// 可用现金不足以形成目标订单预占。
    InsufficientCash,
    /// 可用借券供应不足以建立目标空头。
    InsufficientBorrow,
    /// 可用于成交的未预占多头数量不足。
    InsufficientPosition,
    /// 订单 owner 已拒绝命令。
    OrderRejected,
    /// 账本已拒绝操作。
    LedgerRejected,
    /// 持仓 owner 已拒绝操作。
    PositionRejected,
    /// 跨 owner 发布被拒绝，且没有发布半状态。
    AtomicPublication,
    /// 跨 owner 状态可能要求显式恢复。
    RecoveryRequired,
    /// 快照中的 owner 引用或会计闭包不一致。
    SnapshotMismatch,
    /// 受检算术溢出。
    Overflow,
    /// 幂等身份被复用，但载荷不同。
    IdempotencyConflict,
    /// 命令或标识符对当前运行时无效。
    InvalidCommand,
    /// 当前账户没有足够完整且同源的风险证据。
    RiskUnavailable,
    /// 当前报价的熔断状态禁止该方向的新开仓。
    CircuitBreakerBlocked,
    /// 可用保证金容量不足以形成目标保证金订单。
    InsufficientMargin,
    /// 规范快照文本格式错误、不是规范编码，或恢复后闭包校验失败。
    InvalidCanonicalJson,
}

/// 债务偿还命令是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DebtRepaymentStatusV1 {
    /// 新偿还交易已经提交。
    Applied,
    /// 同一幂等键和载荷已经提交。
    Replayed,
}

/// 单次债务偿还的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DebtRepaymentResultV1 {
    status: DebtRepaymentStatusV1,
    transaction_id: String,
    amount: Money,
    outstanding_debt: Money,
    cash_free: Money,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct ObligationPaymentSplitV1 {
    cash_paid: Money,
    loan_drawn: Money,
    debt_rolled: Money,
}

struct ResolvedCommodityOpenV1 {
    contract_policy: CommodityContractPolicyV1,
    margin_policy: CommodityMarginPolicyV1,
    contract: CommodityContractV1,
    quantity: Quantity,
    price: Price,
    fee: Money,
}

impl DebtRepaymentResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> DebtRepaymentStatusV1 {
        self.status
    }

    /// 返回账本交易身份。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        &self.transaction_id
    }

    /// 返回本次偿还金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回偿还后的剩余债务。
    #[must_use]
    pub const fn outstanding_debt(&self) -> Money {
        self.outstanding_debt
    }

    /// 返回偿还后的自由现金。
    #[must_use]
    pub const fn cash_free(&self) -> Money {
        self.cash_free
    }
}

/// live runtime 的稳定失败结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveRuntimeError {
    code: LiveRuntimeErrorCode,
    diagnostic: Option<String>,
}

impl LiveRuntimeError {
    pub(crate) fn new(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: Some(diagnostic.into()),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> LiveRuntimeErrorCode {
        self.code
    }

    /// 返回可选诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for LiveRuntimeError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self.code {
            LiveRuntimeErrorCode::InvalidConfig => "invalid live-runtime configuration",
            LiveRuntimeErrorCode::DuplicateAccount => "duplicate live-runtime account",
            LiveRuntimeErrorCode::DuplicateInstrument => "duplicate live-runtime instrument",
            LiveRuntimeErrorCode::GenerationMismatch => "live-runtime generation mismatch",
            LiveRuntimeErrorCode::InvalidMarketState => "invalid live market state",
            LiveRuntimeErrorCode::QuoteNotAdvanced => "live market quote has not advanced",
            LiveRuntimeErrorCode::UnknownInstrument => "unknown live instrument",
            LiveRuntimeErrorCode::UnsupportedOrderType => "unsupported live order type",
            LiveRuntimeErrorCode::InsufficientCash => "insufficient free cash",
            LiveRuntimeErrorCode::InsufficientBorrow => "insufficient borrow supply",
            LiveRuntimeErrorCode::InsufficientPosition => "insufficient long position",
            LiveRuntimeErrorCode::OrderRejected => "live order rejected",
            LiveRuntimeErrorCode::LedgerRejected => "live ledger rejected",
            LiveRuntimeErrorCode::PositionRejected => "live position rejected",
            LiveRuntimeErrorCode::AtomicPublication => "live atomic publication rejected",
            LiveRuntimeErrorCode::RecoveryRequired => "live recovery is required",
            LiveRuntimeErrorCode::SnapshotMismatch => "live snapshot mismatch",
            LiveRuntimeErrorCode::Overflow => "live arithmetic overflow",
            LiveRuntimeErrorCode::IdempotencyConflict => "live idempotency conflict",
            LiveRuntimeErrorCode::InvalidCommand => "invalid live command",
            LiveRuntimeErrorCode::RiskUnavailable => "live stock risk is unavailable",
            LiveRuntimeErrorCode::CircuitBreakerBlocked => "live circuit breaker blocks new risk",
            LiveRuntimeErrorCode::InsufficientMargin => "insufficient available margin",
            LiveRuntimeErrorCode::InvalidCanonicalJson => "invalid live canonical JSON",
        })?;
        if let Some(diagnostic) = &self.diagnostic {
            write!(formatter, ": {diagnostic}")?;
        }
        Ok(())
    }
}

impl Error for LiveRuntimeError {}

/// 一个账户的现金和多头持仓引导值。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveAccountBootstrapV1 {
    account_id: String,
    cash: Money,
    positions: Vec<PositionLotV1>,
}

impl LiveAccountBootstrapV1 {
    /// 创建已校验的账户引导值。
    pub fn new(
        account_id: String,
        cash: Money,
        positions: Vec<PositionLotV1>,
    ) -> Result<Self, LiveRuntimeError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if cash.is_negative() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "bootstrap cash must be non-negative",
            ));
        }
        let mut lot_ids = BTreeSet::new();
        for lot in &positions {
            if !lot_ids.insert(lot.lot_id().to_owned()) {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "bootstrap account has duplicate lot identity",
                ));
            }
        }
        Ok(Self {
            account_id,
            cash,
            positions,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回期初可用现金。
    #[must_use]
    pub const fn cash(&self) -> Money {
        self.cash
    }

    /// 返回期初多头批次。
    #[must_use]
    pub fn positions(&self) -> &[PositionLotV1] {
        &self.positions
    }
}

/// 最小 live 现金股票运行时的完整初始化输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveCashStockConfigV1 {
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: OrderReservationPolicyV1,
    quotes: Vec<LiquiditySnapshot>,
    accounts: Vec<LiveAccountBootstrapV1>,
}

impl LiveCashStockConfigV1 {
    /// 创建确定性的多标的初始化值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
        ticks_per_day: u32,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        mut quotes: Vec<LiquiditySnapshot>,
        mut accounts: Vec<LiveAccountBootstrapV1>,
    ) -> Result<Self, LiveRuntimeError> {
        if ticks_per_day == 0 || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "ticksPerDay must be between one and the supported official close range",
            ));
        }
        if tick >= u64::from(ticks_per_day) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "initial tick must be below ticksPerDay",
            ));
        }
        if max_active_orders == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "maxActiveOrders must be positive",
            ));
        }
        if quotes.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "at least one market quote is required",
            ));
        }
        if accounts.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "at least one account is required",
            ));
        }
        quotes.sort_by(|left, right| left.instrument_id().cmp(right.instrument_id()));
        let mut instruments = BTreeSet::new();
        for quote in &quotes {
            if !instruments.insert(quote.instrument_id().to_owned()) {
                return Err(failure(
                    LiveRuntimeErrorCode::DuplicateInstrument,
                    quote.instrument_id(),
                ));
            }
            if quote.generation_id() != generation_id.to_string()
                || quote.day_id() != day_id
                || quote.tick() != tick
            {
                return Err(failure(
                    LiveRuntimeErrorCode::GenerationMismatch,
                    format!(
                        "quote {} is not fenced to the initial runtime",
                        quote.instrument_id()
                    ),
                ));
            }
            let recomputed = quote
                .recompute_hash()
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
            if recomputed != quote.snapshot_hash() {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "market quote hash does not re-derive",
                ));
            }
        }
        accounts.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        let mut account_ids = BTreeSet::new();
        let mut lot_ids = BTreeSet::new();
        for account in &accounts {
            if !account_ids.insert(account.account_id().to_owned()) {
                return Err(failure(
                    LiveRuntimeErrorCode::DuplicateAccount,
                    account.account_id(),
                ));
            }
            for lot in account.positions() {
                if !instruments.contains(lot.instrument_id()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::UnknownInstrument,
                        lot.instrument_id(),
                    ));
                }
                if !lot_ids.insert(lot.lot_id().to_owned()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidConfig,
                        "bootstrap lot identity is not globally unique",
                    ));
                }
            }
        }
        Ok(Self {
            generation_id,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            reservation_policy,
            quotes,
            accounts,
        })
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回初始交易日身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回初始全局单调 live tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回当前游戏日内的局部 tick；跨日时从零重新开始。
    #[must_use]
    pub fn local_tick(&self) -> u64 {
        local_tick_for(self.tick, self.ticks_per_day)
    }

    /// 返回每个交易日的 tick 数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回每个账户的活动订单上限。
    #[must_use]
    pub const fn max_active_orders(&self) -> u64 {
        self.max_active_orders
    }

    /// 返回现金预占策略。
    #[must_use]
    pub const fn reservation_policy(&self) -> &OrderReservationPolicyV1 {
        &self.reservation_policy
    }

    /// 返回按标的身份确定性排序的报价。
    #[must_use]
    pub fn quotes(&self) -> &[LiquiditySnapshot] {
        &self.quotes
    }

    /// 返回按账户身份确定性排序的账户引导值。
    #[must_use]
    pub fn accounts(&self) -> &[LiveAccountBootstrapV1] {
        &self.accounts
    }
}

/// 一次玩家成交对报价的候选冲击；成交成功后由同一运行时候选发布。
#[derive(Clone, Debug)]
struct PlayerImpactPlanV1 {
    next_quote: LiquiditySnapshot,
    temporary_impact: RateBps,
}

/// 单个现金股票订单的纯预览结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveOrderPreviewV1 {
    order_id: String,
    account_id: String,
    instrument_id: String,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    side: OrderSide,
    order_type: OrderType,
    requested_quantity: Quantity,
    limit_price: Option<Price>,
    reference_price: Price,
    expected_fill_price: Price,
    estimated_notional: Money,
    estimated_fee: Money,
    reserved_cash: Money,
    limit_satisfied: bool,
    margin_long: Option<MarginLongPreviewEconomicsV1>,
}

impl LiveOrderPreviewV1 {
    /// 返回提交时将使用的确定性订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回所属账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当前日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回当前 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回订单方向。
    #[must_use]
    pub const fn side(&self) -> OrderSide {
        self.side
    }

    /// 返回订单类型。
    #[must_use]
    pub const fn order_type(&self) -> OrderType {
        self.order_type
    }

    /// 返回请求的数量。
    #[must_use]
    pub const fn requested_quantity(&self) -> Quantity {
        self.requested_quantity
    }

    /// 返回可选上限。
    #[must_use]
    pub const fn limit_price(&self) -> Option<Price> {
        self.limit_price
    }

    /// 返回用于保守预占的参考价格。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回当前 tick 的预期执行价格。
    #[must_use]
    pub const fn expected_fill_price(&self) -> Price {
        self.expected_fill_price
    }

    /// 返回按参考价格估算的名义金额。
    #[must_use]
    pub const fn estimated_notional(&self) -> Money {
        self.estimated_notional
    }

    /// 返回估算费用。
    #[must_use]
    pub const fn estimated_fee(&self) -> Money {
        self.estimated_fee
    }

    /// 返回订单预占的现金；卖出订单返回零。
    #[must_use]
    pub const fn reserved_cash(&self) -> Money {
        self.reserved_cash
    }

    /// 判断当前报价是否穿越限价。
    #[must_use]
    pub const fn limit_satisfied(&self) -> bool {
        self.limit_satisfied
    }

    /// 返回保证金多头专属经济预览；现金和卖出订单为空。
    #[must_use]
    pub const fn margin_long(&self) -> Option<&MarginLongPreviewEconomicsV1> {
        self.margin_long.as_ref()
    }
}

/// 保证金多头订单的只读经济预览。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginLongPreviewEconomicsV1 {
    leverage: MarginLeverageV1,
    estimated_initial_margin: Money,
    estimated_maintenance_margin: Money,
    max_buy_quantity: Quantity,
    estimated_liquidation_price: Option<Price>,
}

impl MarginLongPreviewEconomicsV1 {
    /// 返回选择的逐单杠杆。
    #[must_use]
    pub const fn leverage(&self) -> MarginLeverageV1 {
        self.leverage
    }

    /// 返回当前请求数量对应的估算初始保证金。
    #[must_use]
    pub const fn estimated_initial_margin(&self) -> Money {
        self.estimated_initial_margin
    }

    /// 返回当前请求数量对应的估算维持保证金。
    #[must_use]
    pub const fn estimated_maintenance_margin(&self) -> Money {
        self.estimated_maintenance_margin
    }

    /// 返回当前风险容量允许的最大买入数量。
    #[must_use]
    pub const fn max_buy_quantity(&self) -> Quantity {
        self.max_buy_quantity
    }

    /// 返回仅考虑本笔持仓时的估算强平价格。
    #[must_use]
    pub const fn estimated_liquidation_price(&self) -> Option<Price> {
        self.estimated_liquidation_price
    }
}

/// 股票空头开仓的只读经济预览。
///
/// 该结果不预留借券额度、不预占现金、不创建订单，只把当前报价、借券池和风险容量组合成可解释
/// 的开仓票据。`canOpen` 为真仍不代表订单已提交或成交。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveShortPreviewV1 {
    order_id: String,
    account_id: String,
    instrument_id: String,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    order_type: OrderType,
    requested_quantity: Quantity,
    limit_price: Option<Price>,
    reference_price: Price,
    expected_fill_price: Price,
    limit_satisfied: bool,
    gross_proceeds: Money,
    estimated_order_fee: Money,
    borrow_pool_id: Option<String>,
    borrow_pool_state_hash: Option<String>,
    borrow_daily_fee_rate_bps: Option<i64>,
    estimated_daily_borrow_fee: Money,
    available_borrow_units: i64,
    cash_free: Money,
    estimated_initial_margin: Money,
    estimated_maintenance_margin: Money,
    risk_policy_id: String,
    risk_policy_hash: String,
    risk_status: Option<&'static str>,
    risk_reason_code: Option<&'static str>,
    can_open: bool,
    reason_code: Option<&'static str>,
}

impl LiveShortPreviewV1 {
    /// 返回预览使用的确定性订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回全局 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回订单类型。
    #[must_use]
    pub const fn order_type(&self) -> OrderType {
        self.order_type
    }

    /// 返回请求数量。
    #[must_use]
    pub const fn requested_quantity(&self) -> Quantity {
        self.requested_quantity
    }

    /// 返回可选限价。
    #[must_use]
    pub const fn limit_price(&self) -> Option<Price> {
        self.limit_price
    }

    /// 返回用于保守经济计算的参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回当前 tick 预期卖出成交价。
    #[must_use]
    pub const fn expected_fill_price(&self) -> Price {
        self.expected_fill_price
    }

    /// 返回当前报价是否穿越限价。
    #[must_use]
    pub const fn limit_satisfied(&self) -> bool {
        self.limit_satisfied
    }

    /// 返回卖出毛收入，也是空头现金担保的来源。
    #[must_use]
    pub const fn gross_proceeds(&self) -> Money {
        self.gross_proceeds
    }

    /// 返回订单费用估算。
    #[must_use]
    pub const fn estimated_order_fee(&self) -> Money {
        self.estimated_order_fee
    }

    /// 返回借券池身份。
    #[must_use]
    pub fn borrow_pool_id(&self) -> Option<&str> {
        self.borrow_pool_id.as_deref()
    }

    /// 返回借券池状态哈希。
    #[must_use]
    pub fn borrow_pool_state_hash(&self) -> Option<&str> {
        self.borrow_pool_state_hash.as_deref()
    }

    /// 返回借券日费率。
    #[must_use]
    pub const fn borrow_daily_fee_rate_bps(&self) -> Option<i64> {
        self.borrow_daily_fee_rate_bps
    }

    /// 返回一个游戏日的借券费估算。
    #[must_use]
    pub const fn estimated_daily_borrow_fee(&self) -> Money {
        self.estimated_daily_borrow_fee
    }

    /// 返回当前可借数量。
    #[must_use]
    pub const fn available_borrow_units(&self) -> i64 {
        self.available_borrow_units
    }

    /// 返回当前自由现金。
    #[must_use]
    pub const fn cash_free(&self) -> Money {
        self.cash_free
    }

    /// 返回该笔空头估算初始保证金。
    #[must_use]
    pub const fn estimated_initial_margin(&self) -> Money {
        self.estimated_initial_margin
    }

    /// 返回该笔空头估算维持保证金。
    #[must_use]
    pub const fn estimated_maintenance_margin(&self) -> Money {
        self.estimated_maintenance_margin
    }

    /// 返回固定风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回固定风险策略哈希。
    #[must_use]
    pub fn risk_policy_hash(&self) -> &str {
        &self.risk_policy_hash
    }

    /// 返回当前账户风险状态。
    #[must_use]
    pub const fn risk_status(&self) -> Option<&'static str> {
        self.risk_status
    }

    /// 返回风险不可用原因。
    #[must_use]
    pub const fn risk_reason_code(&self) -> Option<&'static str> {
        self.risk_reason_code
    }

    /// 判断交易经济条件是否允许提交空头意图。
    #[must_use]
    pub const fn can_open(&self) -> bool {
        self.can_open
    }

    /// 返回拒绝提交原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<&'static str> {
        self.reason_code
    }
}

/// 一个幂等 tick 推进命令的不可变回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveTickReceiptV1 {
    request_id: String,
    from_day_id: u64,
    from_tick: u64,
    to_day_id: u64,
    to_tick: u64,
    fill_ids: Vec<String>,
    expired_order_ids: Vec<String>,
}

impl LiveTickReceiptV1 {
    pub(crate) fn new(
        request_id: String,
        from_day_id: u64,
        from_tick: u64,
        to_day_id: u64,
        to_tick: u64,
        fill_ids: Vec<String>,
        expired_order_ids: Vec<String>,
    ) -> Result<Self, LiveRuntimeError> {
        let request_id = require_identifier(request_id, "requestId", MAX_IDENTIFIER_BYTES)?;
        if fill_ids.windows(2).any(|pair| pair[0] >= pair[1]) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "tick receipt fill identities are not strictly ordered",
            ));
        }
        if expired_order_ids.windows(2).any(|pair| pair[0] >= pair[1]) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "tick receipt expired identities are not strictly ordered",
            ));
        }
        Ok(Self {
            request_id,
            from_day_id,
            from_tick,
            to_day_id,
            to_tick,
            fill_ids,
            expired_order_ids,
        })
    }

    /// 返回调用方幂等身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回推进前的日。
    #[must_use]
    pub const fn from_day_id(&self) -> u64 {
        self.from_day_id
    }

    /// 返回推进前的全局单调 tick。
    #[must_use]
    pub const fn from_tick(&self) -> u64 {
        self.from_tick
    }

    /// 返回推进后的日。
    #[must_use]
    pub const fn to_day_id(&self) -> u64 {
        self.to_day_id
    }

    /// 返回推进后的全局单调 tick。
    #[must_use]
    pub const fn to_tick(&self) -> u64 {
        self.to_tick
    }

    /// 返回按确定性顺序排列的已提交成交身份。
    #[must_use]
    pub fn fill_ids(&self) -> &[String] {
        &self.fill_ids
    }

    /// 返回按确定性顺序排列的已过期订单身份。
    #[must_use]
    pub fn expired_order_ids(&self) -> &[String] {
        &self.expired_order_ids
    }
}

/// 一个已校验的幂等 tick 推进请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveTickAdvanceCommandV1 {
    request_id: String,
}

impl LiveTickAdvanceCommandV1 {
    /// 创建 tick 推进的幂等栅栏。
    pub fn new(request_id: String) -> Result<Self, LiveRuntimeError> {
        Ok(Self {
            request_id: require_identifier(request_id, "requestId", MAX_IDENTIFIER_BYTES)?,
        })
    }

    /// 返回幂等身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }
}

/// 推进一个 tick 的结果，包括精确重放。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveTickAdvanceResultV1 {
    receipt: LiveTickReceiptV1,
    replayed: bool,
}

impl LiveTickAdvanceResultV1 {
    /// 返回已提交回执。
    #[must_use]
    pub const fn receipt(&self) -> &LiveTickReceiptV1 {
        &self.receipt
    }

    /// 判断本次请求是否精确重放了既有回执。
    #[must_use]
    pub const fn replayed(&self) -> bool {
        self.replayed
    }
}

/// 调用方已经提交并校验过的商品目录与报价证据。
///
/// 两个 expected hash 必须来自同一保存代；运行时用它们拒绝“目录是新的、报价是旧的”
/// 或调用方误传其它代状态的情况。该结构只借用快照，不建立第二套报价 owner。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CommodityMarketEvidenceV1<'a> {
    catalog: &'a ProductCatalogSnapshotV1,
    quotes: &'a CommodityQuoteSnapshotV1,
    expected_catalog_state_hash: &'a str,
    expected_quote_state_hash: &'a str,
}

impl<'a> CommodityMarketEvidenceV1<'a> {
    /// 创建只读商品市场证据。
    #[must_use]
    pub const fn new(
        catalog: &'a ProductCatalogSnapshotV1,
        quotes: &'a CommodityQuoteSnapshotV1,
        expected_catalog_state_hash: &'a str,
        expected_quote_state_hash: &'a str,
    ) -> Self {
        Self {
            catalog,
            quotes,
            expected_catalog_state_hash,
            expected_quote_state_hash,
        }
    }

    /// 返回产品目录快照。
    #[must_use]
    pub const fn catalog(&self) -> &'a ProductCatalogSnapshotV1 {
        self.catalog
    }

    /// 返回商品报价快照。
    #[must_use]
    pub const fn quotes(&self) -> &'a CommodityQuoteSnapshotV1 {
        self.quotes
    }
}

/// 商品开仓或平仓前的只读经济预览。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityTradePreviewV1 {
    kind: CommodityCashflowKindV1,
    account_id: String,
    contract: CommodityContractV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    price: Price,
    notional: Money,
    fee: Money,
    margin_delta: Money,
    realized_pnl: Money,
    cash_delta: Money,
    available_cash: Money,
    required_cash: Money,
}

impl CommodityTradePreviewV1 {
    /// 返回现金流类型。
    #[must_use]
    pub const fn kind(&self) -> CommodityCashflowKindV1 {
        self.kind
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结合约。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> CommodityPositionSideV1 {
        self.side
    }

    /// 返回数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回预计成交或平仓价格。
    #[must_use]
    pub const fn price(&self) -> Price {
        self.price
    }

    /// 返回合约名义价值。
    #[must_use]
    pub const fn notional(&self) -> Money {
        self.notional
    }

    /// 返回预计费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回保证金占用或释放；占用为正，释放为负。
    #[must_use]
    pub const fn margin_delta(&self) -> Money {
        self.margin_delta
    }

    /// 返回预计已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }

    /// 返回现金流 intent 声明的现金变化。
    #[must_use]
    pub const fn cash_delta(&self) -> Money {
        self.cash_delta
    }

    /// 返回当前自由现金。
    #[must_use]
    pub const fn available_cash(&self) -> Money {
        self.available_cash
    }

    /// 返回交易后仍需从自由现金支付的金额。
    #[must_use]
    pub const fn required_cash(&self) -> Money {
        self.required_cash
    }

    /// 判断当前自由现金是否足够完成预览交易。
    #[must_use]
    pub fn has_sufficient_cash(&self) -> bool {
        self.available_cash >= self.required_cash
    }
}

/// 多账户到期现金结算的原子结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveCommodityExpiryOutcomeV1 {
    status: CommodityMutationStatusV1,
    settlements: Vec<CommodityExpirySettlementV1>,
}

impl LiveCommodityExpiryOutcomeV1 {
    /// 返回整体应用状态。
    #[must_use]
    pub const fn status(&self) -> CommodityMutationStatusV1 {
        self.status
    }

    /// 返回按账户身份排序的一次性结算记录。
    #[must_use]
    pub fn settlements(&self) -> &[CommodityExpirySettlementV1] {
        &self.settlements
    }
}

/// 完整的内存中 live runtime 直接快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveCashStockSnapshotV1 {
    schema_version: u32,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: OrderReservationPolicyV1,
    quotes: BTreeMap<String, LiquiditySnapshot>,
    account_ids: BTreeSet<String>,
    ledger: LedgerSnapshot,
    positions: RuntimePositionSnapshotV1,
    orders: RuntimeCashOrderSnapshotV1,
    margin_capacity: MarginCapacityBookV1,
    stock_borrow_pools: BTreeMap<String, StockBorrowPoolV1>,
    short_position_books: BTreeMap<String, ShortPositionBookV1>,
    risk_confirmation_states: BTreeMap<String, LiquidationConfirmationStateV1>,
    circuit_breaker_states: BTreeMap<String, CircuitBreakerStateV1>,
    liquidation_plans: BTreeMap<String, LiquidationPlanV1>,
    commodity_contract_policy: CommodityContractPolicyV1,
    commodity_margin_policy: CommodityMarginPolicyV1,
    commodity_contract_book: CommodityContractBookV1,
    official_close_history: OfficialCloseHistoryV1,
    tick_consumed: BTreeMap<String, u64>,
    day_consumed: BTreeMap<String, u64>,
    tick_receipts: BTreeMap<String, LiveTickReceiptV1>,
    termination_receipts: Vec<LiveTerminationSettlementRecordV1>,
    state_hash: String,
}

impl LiveCashStockSnapshotV1 {
    /// 创建直接快照值；完整闭包由运行时恢复路径再次校验。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
        ticks_per_day: u32,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        quotes: Vec<LiquiditySnapshot>,
        account_ids: Vec<String>,
        ledger: LedgerSnapshot,
        positions: RuntimePositionSnapshotV1,
        orders: RuntimeCashOrderSnapshotV1,
        tick_consumed: BTreeMap<String, u64>,
        day_consumed: BTreeMap<String, u64>,
        tick_receipts: Vec<LiveTickReceiptV1>,
    ) -> Result<Self, LiveRuntimeError> {
        let margin_capacity = MarginCapacityBookV1::new(
            generation_id,
            StockRiskPolicyV1::current_retail_default()
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        Self::new_with_termination_receipts(
            schema_version,
            generation_id,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            reservation_policy,
            quotes,
            account_ids,
            ledger,
            positions,
            orders,
            margin_capacity,
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            tick_consumed,
            day_consumed,
            tick_receipts,
            Vec::new(),
        )
    }

    /// 创建带持久化终止回执的直接快照。
    ///
    /// `canonical_encoding_version` 由终止回执和保证金容量账本共同决定：空状态保持 v1，
    /// 普通终止回执进入 v2，带审计批身份的终止回执进入 v3，存在保证金容量账本时进入 v4。
    /// 存在股票借券池时进入 v5；存在已提交空头批次账本时进入 v6。v6 同时允许终止回执、保证金
    /// 容量账本和股票借券池存在。
    /// 该函数仍会重建双索引，因此重复幂等键或交易身份会在快照发布前失败。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_with_termination_receipts(
        schema_version: u32,
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
        ticks_per_day: u32,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        quotes: Vec<LiquiditySnapshot>,
        account_ids: Vec<String>,
        ledger: LedgerSnapshot,
        positions: RuntimePositionSnapshotV1,
        orders: RuntimeCashOrderSnapshotV1,
        margin_capacity: MarginCapacityBookV1,
        stock_borrow_pools: Vec<StockBorrowPoolV1>,
        short_position_books: Vec<ShortPositionBookV1>,
        risk_confirmation_states: Vec<LiquidationConfirmationStateV1>,
        circuit_breaker_states: Vec<CircuitBreakerStateV1>,
        liquidation_plans: Vec<LiquidationPlanV1>,
        tick_consumed: BTreeMap<String, u64>,
        day_consumed: BTreeMap<String, u64>,
        tick_receipts: Vec<LiveTickReceiptV1>,
        termination_receipts: Vec<LiveTerminationSettlementRecordV1>,
    ) -> Result<Self, LiveRuntimeError> {
        let commodity_contract_policy =
            CommodityContractPolicyV1::current_default().map_err(|error| {
                child(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("default commodity contract policy is invalid: {error}"),
                )
            })?;
        let commodity_margin_policy =
            CommodityMarginPolicyV1::current_default().map_err(|error| {
                child(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("default commodity margin policy is invalid: {error}"),
                )
            })?;
        let commodity_contract_book = CommodityContractBookV1::empty().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("empty commodity contract book is invalid: {error}"),
            )
        })?;
        Self::new_with_termination_receipts_and_commodity(
            schema_version,
            generation_id,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            reservation_policy,
            quotes,
            account_ids,
            ledger,
            positions,
            orders,
            margin_capacity,
            stock_borrow_pools,
            short_position_books,
            risk_confirmation_states,
            circuit_breaker_states,
            liquidation_plans,
            commodity_contract_policy,
            commodity_margin_policy,
            commodity_contract_book,
            OfficialCloseHistoryV1::empty()
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?,
            tick_consumed,
            day_consumed,
            tick_receipts,
            termination_receipts,
        )
    }

    /// 创建带商品合约 owner 的直接快照。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_with_termination_receipts_and_commodity(
        schema_version: u32,
        generation_id: GenerationId,
        day_id: u64,
        tick: u64,
        ticks_per_day: u32,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        mut quotes: Vec<LiquiditySnapshot>,
        mut account_ids: Vec<String>,
        ledger: LedgerSnapshot,
        positions: RuntimePositionSnapshotV1,
        orders: RuntimeCashOrderSnapshotV1,
        margin_capacity: MarginCapacityBookV1,
        mut stock_borrow_pools: Vec<StockBorrowPoolV1>,
        mut short_position_books: Vec<ShortPositionBookV1>,
        risk_confirmation_states: Vec<LiquidationConfirmationStateV1>,
        mut circuit_breaker_states: Vec<CircuitBreakerStateV1>,
        mut liquidation_plans: Vec<LiquidationPlanV1>,
        commodity_contract_policy: CommodityContractPolicyV1,
        commodity_margin_policy: CommodityMarginPolicyV1,
        commodity_contract_book: CommodityContractBookV1,
        official_close_history: OfficialCloseHistoryV1,
        tick_consumed: BTreeMap<String, u64>,
        day_consumed: BTreeMap<String, u64>,
        mut tick_receipts: Vec<LiveTickReceiptV1>,
        termination_receipts: Vec<LiveTerminationSettlementRecordV1>,
    ) -> Result<Self, LiveRuntimeError> {
        if schema_version != SNAPSHOT_SCHEMA_VERSION {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot schema version mismatch",
            ));
        }
        if ticks_per_day == 0
            || ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY
            || max_active_orders == 0
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot ticksPerDay or order limit is invalid",
            ));
        }
        quotes.sort_by(|left, right| left.instrument_id().cmp(right.instrument_id()));
        let mut quote_map = BTreeMap::new();
        for quote in quotes {
            let key = quote.instrument_id().to_owned();
            if quote_map.insert(key.clone(), quote).is_some() {
                return Err(failure(LiveRuntimeErrorCode::DuplicateInstrument, key));
            }
        }
        if quote_map.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot requires at least one quote",
            ));
        }
        account_ids.sort();
        let mut checked_accounts = BTreeSet::new();
        for account_id in account_ids {
            let account_id = require_identifier(account_id, "accountId", 64)?;
            if !checked_accounts.insert(account_id.clone()) {
                return Err(failure(LiveRuntimeErrorCode::DuplicateAccount, account_id));
            }
        }
        if checked_accounts.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot requires at least one account",
            ));
        }
        official_close_history
            .validate()
            .map_err(|error| child(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string()))?;
        official_close_history
            .validate_against_runtime(
                day_id,
                tick.checked_rem(u64::from(ticks_per_day)).unwrap_or(0),
                ticks_per_day,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string()))?;
        if !official_close_history
            .instrument_ids()
            .iter()
            .all(|instrument_id| quote_map.contains_key(instrument_id))
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "official close history references an unknown quote instrument",
            ));
        }
        if margin_capacity.generation_id() != generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "live snapshot margin-capacity generation differs",
            ));
        }
        let expected_risk_policy = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if margin_capacity.policy() != &expected_risk_policy {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot margin-capacity risk policy differs",
            ));
        }
        for account_id in margin_capacity.journals().keys() {
            if !checked_accounts.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("margin-capacity account {account_id} is outside the runtime registry"),
                ));
            }
        }
        stock_borrow_pools.sort_by(|left, right| left.pool_id().cmp(right.pool_id()));
        let mut borrow_pools = BTreeMap::new();
        let mut borrow_instruments = BTreeSet::new();
        for pool in stock_borrow_pools {
            let pool_id = pool.pool_id().to_owned();
            for contract in pool.contracts() {
                if !checked_accounts.contains(contract.account_id()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "stock borrow pool {pool_id} contains account {} outside the registry",
                            contract.account_id()
                        ),
                    ));
                }
            }
            if !borrow_instruments.insert(pool.instrument_id().to_owned())
                || borrow_pools.insert(pool_id.clone(), pool).is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("duplicate stock borrow pool identity: {pool_id}"),
                ));
            }
        }
        short_position_books.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        let mut short_books = BTreeMap::new();
        for book in short_position_books {
            let account_id = book.account_id().to_owned();
            if !checked_accounts.contains(&account_id)
                || short_books.insert(account_id.clone(), book).is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "short position book account {account_id} is outside the runtime registry"
                    ),
                ));
            }
        }
        let risk_policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        let mut confirmation_states = BTreeMap::new();
        for state in risk_confirmation_states {
            let account_id = state.account_id().to_owned();
            if !checked_accounts.contains(&account_id)
                || state.risk_policy_id() != risk_policy_id
                || confirmation_states
                    .insert(account_id.clone(), state)
                    .is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "risk confirmation account {account_id} is outside the runtime registry"
                    ),
                ));
            }
        }
        circuit_breaker_states
            .sort_by(|left, right| left.instrument_id().cmp(right.instrument_id()));
        let expected_breaker_policy = CircuitBreakerPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let mut circuit_breakers = BTreeMap::new();
        for state in circuit_breaker_states {
            let instrument_id = state.instrument_id().to_owned();
            if !quote_map.contains_key(&instrument_id)
                || state.policy() != expected_breaker_policy
                || circuit_breakers
                    .insert(instrument_id.clone(), state)
                    .is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "circuit breaker instrument {instrument_id} is outside the runtime or duplicated"
                    ),
                ));
            }
        }
        if !circuit_breakers.is_empty() && circuit_breakers.len() != quote_map.len() {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "circuit breaker state set does not cover every quote",
            ));
        }
        liquidation_plans.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        let expected_risk_policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        let current_tick = i64::try_from(tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let mut liquidation_plan_map = BTreeMap::new();
        for plan in liquidation_plans {
            LiquidationPlanSnapshotV1::new(plan.clone()).map_err(|error| {
                child(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("liquidation plan snapshot is invalid: {error}"),
                )
            })?;
            let account_id = plan.account_id().to_owned();
            if !checked_accounts.contains(&account_id)
                || plan.risk_policy_id() != expected_risk_policy_id
                || plan.last_risk_evidence().state_generation() != generation_id
                || plan.last_risk_evidence().as_of_tick() > current_tick
                || liquidation_plan_map
                    .insert(account_id.clone(), plan)
                    .is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("liquidation plan account {account_id} is outside the runtime"),
                ));
            }
        }
        tick_receipts.sort_by(|left, right| left.request_id.cmp(&right.request_id));
        let mut receipts = BTreeMap::new();
        for receipt in tick_receipts {
            if receipts
                .insert(receipt.request_id.clone(), receipt)
                .is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::IdempotencyConflict,
                    "duplicate tick receipt identity",
                ));
            }
        }
        let commodity_contract_book = validate_commodity_contract_owner(
            &checked_accounts,
            day_id,
            &commodity_contract_policy,
            &commodity_margin_policy,
            &commodity_contract_book,
        )?;
        let termination_store = LiveTerminationReceiptStoreV1::new(termination_receipts)?;
        let mut snapshot = Self {
            schema_version,
            generation_id,
            day_id,
            tick,
            ticks_per_day,
            max_active_orders,
            reservation_policy,
            quotes: quote_map,
            account_ids: checked_accounts,
            ledger,
            positions,
            orders,
            margin_capacity,
            stock_borrow_pools: borrow_pools,
            short_position_books: short_books,
            risk_confirmation_states: confirmation_states,
            circuit_breaker_states: circuit_breakers,
            liquidation_plans: liquidation_plan_map,
            commodity_contract_policy,
            commodity_margin_policy,
            commodity_contract_book,
            official_close_history,
            tick_consumed,
            day_consumed,
            tick_receipts: receipts,
            termination_receipts: termination_store.records().cloned().collect(),
            state_hash: String::new(),
        };
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        Ok(snapshot)
    }

    /// 返回快照 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当前日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回当前全局单调 live tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回当前游戏日内的局部 tick；跨日时从零重新开始。
    #[must_use]
    pub fn local_tick(&self) -> u64 {
        local_tick_for(self.tick, self.ticks_per_day)
    }

    /// 返回每个交易日的 tick 数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回每个账户的活动订单上限。
    #[must_use]
    pub const fn max_active_orders(&self) -> u64 {
        self.max_active_orders
    }

    /// 返回现金预占策略。
    #[must_use]
    pub const fn reservation_policy(&self) -> &OrderReservationPolicyV1 {
        &self.reservation_policy
    }

    /// 返回按标的身份索引的规范报价。
    #[must_use]
    pub const fn quotes(&self) -> &BTreeMap<String, LiquiditySnapshot> {
        &self.quotes
    }

    /// 返回全部运行时账户身份。
    #[must_use]
    pub const fn account_ids(&self) -> &BTreeSet<String> {
        &self.account_ids
    }

    /// 返回已提交账本快照。
    #[must_use]
    pub const fn ledger(&self) -> &LedgerSnapshot {
        &self.ledger
    }

    /// 返回已提交持仓快照。
    #[must_use]
    pub const fn positions(&self) -> &RuntimePositionSnapshotV1 {
        &self.positions
    }

    /// 返回已提交订单快照。
    #[must_use]
    pub const fn orders(&self) -> &RuntimeCashOrderSnapshotV1 {
        &self.orders
    }

    /// 返回多账户影子保证金容量 owner。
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

    /// 返回按账户索引的强平确认状态。
    #[must_use]
    pub const fn risk_confirmation_states(
        &self,
    ) -> &BTreeMap<String, LiquidationConfirmationStateV1> {
        &self.risk_confirmation_states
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

    /// 返回认证官方收盘观测与历史。
    #[must_use]
    pub const fn official_close_history(&self) -> &OfficialCloseHistoryV1 {
        &self.official_close_history
    }

    /// 返回各标的已消耗的 tick 预算。
    #[must_use]
    pub const fn tick_consumed(&self) -> &BTreeMap<String, u64> {
        &self.tick_consumed
    }

    /// 返回各标的已消耗的日预算。
    #[must_use]
    pub const fn day_consumed(&self) -> &BTreeMap<String, u64> {
        &self.day_consumed
    }

    /// 返回按请求身份索引的 tick 回执。
    #[must_use]
    pub const fn tick_receipts(&self) -> &BTreeMap<String, LiveTickReceiptV1> {
        &self.tick_receipts
    }

    /// 返回持久化终止回执数量。
    #[must_use]
    pub fn termination_receipt_count(&self) -> usize {
        self.termination_receipts.len()
    }

    pub(crate) fn termination_receipts(&self) -> &[LiveTerminationSettlementRecordV1] {
        &self.termination_receipts
    }

    /// 按公司目录迁移映射重建完整 live 快照，并重新验证全部跨 owner 闭包与状态哈希。
    pub fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, LiveRuntimeError> {
        let empty = BTreeMap::new();
        self.rekey_company_catalog_with_dividend_identities(rekey, &empty, &empty)
    }

    pub(crate) fn rekey_company_catalog_with_dividend_identities(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
        dividend_claim_ids: &BTreeMap<String, String>,
        dividend_payment_item_identities: &BTreeMap<String, String>,
    ) -> Result<Self, LiveRuntimeError> {
        rekey.validate()?;
        let mut quotes = Vec::with_capacity(self.quotes.len());
        for quote in self.quotes.values() {
            quotes.push(
                quote
                    .rekey_company_catalog(
                        &rekey.instrument_ids,
                        &rekey.impact_state_hashes,
                        &rekey.participant_open_input_hashes,
                    )
                    .map_err(|error| {
                        failure(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            format!("live quote company migration failed: {error}"),
                        )
                    })?,
            );
        }
        let ledger = self
            .ledger
            .rekey_company_catalog_with_dividend_identities(
                &rekey.instrument_ids,
                &rekey.termination_batch_identity_hashes,
                dividend_claim_ids,
                dividend_payment_item_identities,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::LedgerRejected,
                    format!("live ledger company migration failed: {error}"),
                )
            })?;
        let positions = self
            .positions
            .rekey_company_catalog(&rekey.instrument_ids)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    format!("live position company migration failed: {error}"),
                )
            })?;
        let orders = self
            .orders
            .rekey_company_catalog(
                &rekey.instrument_ids,
                &rekey.termination_batch_identity_hashes,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("live order company migration failed: {error}"),
                )
            })?;
        let margin_capacity = self
            .margin_capacity
            .rekey_company_catalog(&rekey.instrument_ids)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("margin capacity company migration failed: {error}"),
                )
            })?;
        let mut borrow_pool_ids = BTreeMap::new();
        for pool in self.stock_borrow_pools.values() {
            let mapped_instrument = rekey.rekey_instrument_id(pool.instrument_id())?;
            borrow_pool_ids.insert(
                pool.pool_id().to_owned(),
                stock_borrow_pool_id(&mapped_instrument),
            );
        }
        let mut stock_borrow_pools = Vec::with_capacity(self.stock_borrow_pools.len());
        for pool in self.stock_borrow_pools.values() {
            stock_borrow_pools.push(
                pool.rekey_company_catalog(&rekey.instrument_ids, &borrow_pool_ids)
                    .map_err(|error| {
                        failure(
                            LiveRuntimeErrorCode::InvalidConfig,
                            format!("stock borrow pool company migration failed: {error}"),
                        )
                    })?,
            );
        }
        let mut short_position_books = Vec::with_capacity(self.short_position_books.len());
        for book in self.short_position_books.values() {
            short_position_books.push(
                book.rekey_company_catalog(
                    &rekey.instrument_ids,
                    &rekey.termination_batch_identity_hashes,
                )
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::InvalidConfig,
                        format!("short position book company migration failed: {error}"),
                    )
                })?,
            );
        }
        let mut circuit_breaker_states = Vec::with_capacity(self.circuit_breaker_states.len());
        for state in self.circuit_breaker_states.values() {
            circuit_breaker_states.push(
                state
                    .rekey_company_catalog(&rekey.instrument_ids)
                    .map_err(|error| {
                        failure(
                            LiveRuntimeErrorCode::InvalidConfig,
                            format!("circuit breaker company migration failed: {error}"),
                        )
                    })?,
            );
        }
        let mut liquidation_plans = Vec::with_capacity(self.liquidation_plans.len());
        for plan in self.liquidation_plans.values() {
            liquidation_plans.push(plan.rekey_company_catalog(&rekey.instrument_ids).map_err(
                |error| {
                    failure(
                        LiveRuntimeErrorCode::InvalidConfig,
                        format!("liquidation plan company migration failed: {error}"),
                    )
                },
            )?);
        }
        let official_close_history = self
            .official_close_history
            .rekey_company_catalog(rekey)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("official close company migration failed: {error}"),
                )
            })?;
        let tick_consumed = remap_consumption(&self.tick_consumed, rekey)?;
        let day_consumed = remap_consumption(&self.day_consumed, rekey)?;
        let termination_store =
            LiveTerminationReceiptStoreV1::new(self.termination_receipts.clone())?;
        let termination_receipts = termination_store
            .rekey_company_catalog(rekey)?
            .records()
            .cloned()
            .collect();
        Self::new_with_termination_receipts_and_commodity(
            self.schema_version,
            self.generation_id,
            self.day_id,
            self.tick,
            self.ticks_per_day,
            self.max_active_orders,
            self.reservation_policy.clone(),
            quotes,
            self.account_ids.iter().cloned().collect(),
            ledger,
            positions,
            orders,
            margin_capacity,
            stock_borrow_pools,
            short_position_books,
            self.risk_confirmation_states.values().cloned().collect(),
            circuit_breaker_states,
            liquidation_plans,
            self.commodity_contract_policy.clone(),
            self.commodity_margin_policy.clone(),
            self.commodity_contract_book.clone(),
            official_close_history,
            tick_consumed,
            day_consumed,
            self.tick_receipts.values().cloned().collect(),
            termination_receipts,
        )
    }

    /// 返回按域分隔计算的规范快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 面向单个逻辑写入方的最小权威现金股票运行时。
///
/// 类型有意不使用同步。ABI 或宿主适配器必须对同一运行时实例串行化每个可变调用，
/// 且不得在多个写入方之间共享该实例。
#[derive(Clone)]
pub struct LiveCashStockRuntimeV1 {
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: OrderReservationPolicyV1,
    quotes: BTreeMap<String, LiquiditySnapshot>,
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
    official_close_history: OfficialCloseHistoryV1,
    tick_consumed: BTreeMap<String, u64>,
    day_consumed: BTreeMap<String, u64>,
    tick_receipts: BTreeMap<String, LiveTickReceiptV1>,
    termination_receipts: LiveTerminationReceiptStoreV1,
}

impl LiveCashStockRuntimeV1 {
    /// 从报价和账户引导值初始化确定性运行时。
    pub fn initialize(config: LiveCashStockConfigV1) -> Result<Self, LiveRuntimeError> {
        let mut ledger = InMemoryStagedLedger::new(InMemoryLedger::new());
        let mut positions = InMemoryPositionLotStore::empty();
        for account in &config.accounts {
            if let Some(transaction) = opening_balance_transaction(account, config.tick)? {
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
        let mut day_consumed = BTreeMap::new();
        for quote in &config.quotes {
            day_consumed.insert(
                quote.instrument_id().to_owned(),
                u64::try_from(quote.daily_player_consumed().units()).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "daily consumed quantity is negative",
                    )
                })?,
            );
        }
        let borrow_policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let mut stock_borrow_pools = Vec::new();
        for quote in &config.quotes {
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
        let circuit_breaker_states =
            initial_circuit_breaker_states(&config.quotes, config.tick, config.day_id)?;
        let snapshot = LiveCashStockSnapshotV1::new_with_termination_receipts(
            SNAPSHOT_SCHEMA_VERSION,
            config.generation_id,
            config.day_id,
            config.tick,
            config.ticks_per_day,
            config.max_active_orders,
            config.reservation_policy,
            config.quotes,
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
            day_consumed,
            Vec::new(),
            Vec::new(),
        )?;
        Self::restore(snapshot)
    }

    /// 恢复完整直接快照，并重新校验所有跨 owner 闭包。
    pub fn restore(snapshot: LiveCashStockSnapshotV1) -> Result<Self, LiveRuntimeError> {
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
        let circuit_breaker_states = restore_circuit_breaker_states(
            &snapshot.quotes,
            snapshot.circuit_breaker_states,
            snapshot.tick,
            snapshot.day_id,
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
            day_id: snapshot.day_id,
            tick: snapshot.tick,
            ticks_per_day: snapshot.ticks_per_day,
            max_active_orders: snapshot.max_active_orders,
            reservation_policy: snapshot.reservation_policy,
            quotes: snapshot.quotes,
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
            official_close_history: snapshot.official_close_history,
            tick_consumed: snapshot.tick_consumed,
            day_consumed: snapshot.day_consumed,
            tick_receipts: snapshot.tick_receipts,
            termination_receipts,
        };
        runtime.validate_state()?;
        Ok(runtime)
    }

    /// 捕获一个独立直接快照。
    pub fn capture_snapshot(&self) -> Result<LiveCashStockSnapshotV1, LiveRuntimeError> {
        LiveCashStockSnapshotV1::new_with_termination_receipts_and_commodity(
            SNAPSHOT_SCHEMA_VERSION,
            self.generation_id,
            self.day_id,
            self.tick,
            self.ticks_per_day,
            self.max_active_orders,
            self.reservation_policy.clone(),
            self.quotes.values().cloned().collect(),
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
            self.official_close_history.clone(),
            self.tick_consumed.clone(),
            self.day_consumed.clone(),
            self.tick_receipts.values().cloned().collect(),
            self.termination_receipts.records().cloned().collect(),
        )
    }

    /// 将当前运行时快照编码为精确规范 JSON。
    pub fn encode_canonical_snapshot(&self) -> Result<String, LiveRuntimeError> {
        crate::live_runtime_codec::encode_live_cash_stock_snapshot(&self.capture_snapshot()?)
    }

    /// 从严格规范 JSON 恢复运行时。
    pub fn restore_canonical_snapshot(source: &str) -> Result<Self, LiveRuntimeError> {
        let snapshot = crate::live_runtime_codec::decode_live_cash_stock_snapshot(source)?;
        Self::restore(snapshot)
    }

    /// 返回当前保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当前日 身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回当前全局单调 live tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回当前游戏日内的局部 tick；跨日时从零重新开始。
    #[must_use]
    pub fn local_tick(&self) -> u64 {
        local_tick_for(self.tick, self.ticks_per_day)
    }

    /// 返回指定交易日内的 tick 序号。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 按标的身份返回规范报价。
    #[must_use]
    pub const fn quotes(&self) -> &BTreeMap<String, LiquiditySnapshot> {
        &self.quotes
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

    /// 返回认证官方收盘观测与历史。
    #[must_use]
    pub const fn official_close_history(&self) -> &OfficialCloseHistoryV1 {
        &self.official_close_history
    }

    /// 返回各标的当前 tick 已消耗的玩家流动性预算。
    #[must_use]
    pub const fn tick_consumed(&self) -> &BTreeMap<String, u64> {
        &self.tick_consumed
    }

    /// 返回各标的当前日已消耗的玩家流动性预算。
    #[must_use]
    pub const fn day_consumed(&self) -> &BTreeMap<String, u64> {
        &self.day_consumed
    }

    /// 为一个账户预留影子保证金容量；风险快照只能由当前 runtime 派生，失败不修改 registry。
    pub fn reserve_margin_capacity(
        &mut self,
        account_id: &str,
        request: &ReserveRequestV1,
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
        let risk = self.stock_risk_result(account_id)?;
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

    /// 结算一个账户的影子保证金容量预占；失败不修改 registry。
    pub fn settle_margin_capacity(
        &mut self,
        account_id: &str,
        command: &SettleCommandV1,
    ) -> Result<MarginCapacitySettleResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        let mut candidate = self.margin_capacity.clone();
        let result = candidate.settle(account_id, command).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("margin capacity settlement failed: {error}"),
            )
        })?;
        self.margin_capacity = candidate;
        Ok(result)
    }

    /// 在当前 tick 召回一个账户的借券合同，冻结强制买券截止 tick。
    pub fn recall_borrow(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        recall_tick: i64,
        buy_in_window_ticks: i64,
    ) -> Result<StockBorrowRecallResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.recall_borrow_inner(
            account_id,
            borrow_id,
            recall_tick,
            buy_in_window_ticks,
        )?;
        candidate.validate_state()?;
        *self = candidate;
        Ok(result)
    }

    fn recall_borrow_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        recall_tick: i64,
        buy_in_window_ticks: i64,
    ) -> Result<StockBorrowRecallResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        let current_tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        if recall_tick != current_tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "recall tick must equal the current runtime tick",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow contract is not owned by the requested account",
                )
            })?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow pool disappeared",
                )
            })?
            .recall_borrow(borrow_id, recall_tick, buy_in_window_ticks)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    /// 在宽限期结束后用当前卖价强制买入回补整个剩余空头批次。
    pub fn execute_buy_in(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        evidence_hash: String,
        execution_tick: u64,
    ) -> Result<String, LiveRuntimeError> {
        self.require_account(account_id)?;
        if execution_tick != self.tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in tick must equal the current runtime tick",
            ));
        }
        let transaction_id = stable_id(
            "buy-in-transaction",
            &[borrow_id, &execution_tick.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            self.validate_state()?;
            return Ok(transaction_id);
        }
        let mut candidate = self.clone();
        let instrument_id = candidate.borrow_instrument_id(account_id, borrow_id)?;
        candidate.cancel_close_short_orders_for_instrument(
            account_id,
            &instrument_id,
            "buy-in-priority",
        )?;
        candidate.require_buy_in_inner(account_id, borrow_id, evidence_hash, execution_tick)?;
        let transaction_id =
            candidate.execute_buy_in_fill_inner(account_id, borrow_id, execution_tick)?;
        candidate.validate_state()?;
        *self = candidate;
        Ok(transaction_id)
    }

    fn require_buy_in_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        evidence_hash: String,
        execution_tick: u64,
    ) -> Result<(), LiveRuntimeError> {
        self.require_account(account_id)?;
        if execution_tick != self.tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in tick must equal the current runtime tick",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow contract disappeared",
                )
            })?;
        let tick = i64::try_from(execution_tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow pool disappeared",
                )
            })?
            .require_buy_in(borrow_id, evidence_hash, tick)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    fn execute_buy_in_fill_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        execution_tick: u64,
    ) -> Result<String, LiveRuntimeError> {
        if execution_tick != self.tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in fill tick must equal the current runtime tick",
            ));
        }
        let transaction_id = stable_id(
            "buy-in-transaction",
            &[borrow_id, &execution_tick.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(transaction_id);
        }
        let tick = i64::try_from(execution_tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow contract disappeared",
                )
            })?;
        let lot = self
            .short_position_books
            .get(account_id)
            .and_then(|book| {
                book.lots()
                    .values()
                    .find(|lot| lot.borrow_id() == borrow_id)
            })
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientPosition,
                    "buy-in has no matching short lot",
                )
            })?;
        let quote = self.require_current_instrument(lot.instrument_id())?;
        let fill_price = quote.ask();
        let quantity = lot.quantity();
        let notional = checked_notional(fill_price, quantity)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let fill_id = stable_id("buy-in-fill", &[borrow_id, &execution_tick.to_string()]);
        let idempotency_key = stable_token(
            "live-buy-in-transaction",
            &[account_id, borrow_id, &execution_tick.to_string()],
        );
        let plan = ShortCoverFillPlanV1::create(
            ShortCoverFillInputV1::new(
                transaction_id.clone(),
                idempotency_key,
                fill_id,
                execution_tick,
                quantity,
                fill_price,
                fee,
                self.cash_balance(account_id)?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
            .with_loan_financing(self.certified_loan_capacity(account_id)?)
            .with_debt_financing(Money::from_minor_units(i64::MAX)),
            &lot,
        )
        .map_err(short_trade_failure)?;
        let mut short_book = self
            .short_position_books
            .get(account_id)
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "buy-in short position book disappeared",
                )
            })?;
        short_book
            .apply_cover(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow pool disappeared after recall",
                )
            })?
            .close_borrowed(
                borrow_id.to_owned(),
                stable_id("buy-in-close", &[borrow_id, &execution_tick.to_string()]),
                quantity,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.accounts
            .commit_ledger_transaction(plan.transaction().clone())
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.short_position_books
            .insert(account_id.to_owned(), short_book);
        Ok(transaction_id)
    }

    /// 按当前交易日和干净标记价为借券合同计提一天费用。
    ///
    /// 费用先形成 `BORROW_FEE_EXPENSE` 与 `BORROW_FEE_PAYABLE`，不从现金或受限空头担保直接扣款。
    pub fn accrue_borrow_fee(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
    ) -> Result<StockBorrowAccrualResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.accrue_borrow_fee_inner(account_id, borrow_id, game_day)?;
        candidate.validate_state()?;
        *self = candidate;
        Ok(result)
    }

    fn accrue_borrow_fee_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
    ) -> Result<StockBorrowAccrualResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        if game_day != self.day_id {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "borrow fee day must equal the current runtime day",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow fee contract is not owned by the requested account",
                )
            })?;
        let risk_mark = self
            .stock_borrow_pools
            .get(&pool_id)
            .and_then(|pool| {
                pool.contracts()
                    .find(|contract| contract.borrow_id() == borrow_id)
            })
            .map(|contract| contract.instrument_id().to_owned())
            .and_then(|instrument_id| self.quotes.get(&instrument_id))
            .map(LiquiditySnapshot::clean_mark)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "borrow fee risk mark is unavailable",
                )
            })?;
        let result = self
            .stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow fee pool disappeared",
                )
            })?
            .accrue_borrow_fee(borrow_id, game_day, risk_mark)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let fee = result.accrual().fee();
        if fee.minor_units() > 0 {
            let transaction_id = stable_id(
                "borrow-fee",
                &[account_id, borrow_id, &game_day.to_string()],
            );
            if result.status() == StockBorrowAccrualStatusV1::Applied {
                let transaction = Self::build_borrow_fee_transaction(
                    account_id, borrow_id, game_day, self.tick, fee,
                )?;
                self.accounts
                    .commit_ledger_transaction(transaction)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            } else {
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(account_id, &transaction_id)
                    .cloned()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "replayed borrow fee is missing its ledger transaction",
                        )
                    })?;
                let expected = Self::build_borrow_fee_transaction(
                    account_id,
                    borrow_id,
                    game_day,
                    existing.tick(),
                    fee,
                )?;
                if existing != expected {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "replayed borrow fee ledger transaction differs",
                    ));
                }
            }
        }
        Ok(result)
    }

    fn build_borrow_fee_transaction(
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
        tick: u64,
        fee: Money,
    ) -> Result<LedgerTransaction, LiveRuntimeError> {
        let day = game_day.to_string();
        LedgerTransaction::new(
            stable_id("borrow-fee", &[account_id, borrow_id, &day]),
            account_id.to_owned(),
            stable_token("live-borrow-fee", &[account_id, borrow_id, &day]),
            tick,
            LedgerTransactionKind::BorrowFeeAccrual,
            LedgerStatus::Committed,
            Some(stable_id(
                "borrow-fee-event",
                &[account_id, borrow_id, &day],
            )),
            Some(format!("sector_bourse.borrow-fee/{borrow_id}/{game_day}")),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::BorrowFeeExpense, fee)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::BorrowFeePayable, fee)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }

    fn settle_borrow_fee_payable(
        &mut self,
        account_id: &str,
        game_day: u64,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id(
            "borrow-fee-settlement",
            &[account_id, &game_day.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let balance = projection.balance_of(AccountCode::BorrowFeePayable);
        let payable = balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if payable.minor_units() <= 0 {
            return Ok(());
        }
        let split = self.certified_obligation_payment_split(account_id, payable)?;
        let cash_paid = split.cash_paid;
        let loan_drawn = split.loan_drawn;
        let debt_rolled = split.debt_rolled;
        let mut postings = Vec::with_capacity(4);
        postings.push(
            LedgerPosting::debit_posting(AccountCode::BorrowFeePayable, payable)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
        if cash_paid.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, cash_paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if loan_drawn.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::MarginLoan, loan_drawn)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if debt_rolled.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::Debt, debt_rolled)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-borrow-fee-settlement", &[account_id, &day]),
            self.tick,
            LedgerTransactionKind::ObligationPayment,
            LedgerStatus::Committed,
            Some(stable_id(
                "borrow-fee-settlement-event",
                &[account_id, &day],
            )),
            Some(format!(
                "sector_bourse.borrow-fee-settlement/{account_id}/{game_day}"
            )),
            None,
            None,
            postings,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok(())
    }

    fn settle_borrow_day_end(&mut self) -> Result<(), LiveRuntimeError> {
        let game_day = self.day_id;
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let fee_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter(|contract| contract.status() != StockBorrowContractStatusV1::Closed)
            .map(|contract| {
                (
                    contract.account_id().to_owned(),
                    contract.borrow_id().to_owned(),
                    contract.last_accrual_day(),
                )
            })
            .collect::<Vec<_>>();
        for (account_id, borrow_id, last_accrual_day) in fee_targets {
            if last_accrual_day != Some(game_day) {
                self.accrue_borrow_fee_inner(&account_id, &borrow_id, game_day)?;
            }
        }
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            self.settle_borrow_fee_payable(&account_id, game_day)?;
        }

        let recall_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter(|contract| {
                contract.status() == StockBorrowContractStatusV1::Active
                    && contract.opened_tick() < tick
                    && contract.recall_eligible_tick() <= tick
            })
            .map(|contract| {
                (
                    contract.account_id().to_owned(),
                    contract.borrow_id().to_owned(),
                )
            })
            .collect::<Vec<_>>();
        let buy_in_window_ticks = i64::from(self.ticks_per_day)
            .checked_mul(2)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "buy-in window overflow"))?;
        for (account_id, borrow_id) in recall_targets {
            self.recall_borrow_inner(&account_id, &borrow_id, tick, buy_in_window_ticks)?;
        }

        let due_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter_map(|contract| {
                let deadline = contract.buy_in_deadline_tick()?;
                if deadline > tick {
                    return None;
                }
                let evidence = automatic_buy_in_evidence(contract.borrow_id(), deadline);
                let automatic = contract.status() == StockBorrowContractStatusV1::Recalled
                    || (contract.status() == StockBorrowContractStatusV1::BuyInRequired
                        && contract.buy_in_evidence_hash() == Some(evidence.as_str()));
                automatic.then(|| {
                    (
                        contract.account_id().to_owned(),
                        contract.borrow_id().to_owned(),
                        contract.instrument_id().to_owned(),
                        evidence,
                    )
                })
            })
            .collect::<Vec<_>>();
        for (account_id, borrow_id, instrument_id, evidence) in due_targets {
            self.cancel_close_short_orders_for_instrument(
                &account_id,
                &instrument_id,
                "buy-in-priority",
            )?;
            self.require_buy_in_inner(&account_id, &borrow_id, evidence, self.tick)?;
            match self.execute_buy_in_fill_inner(&account_id, &borrow_id, self.tick) {
                Ok(_) => {}
                Err(error) if error.code() == LiveRuntimeErrorCode::InsufficientCash => {
                    // 进入 BUY_IN_REQUIRED 后保留强制回补义务，避免现金不足冻结整个市场时钟。
                }
                Err(error) => return Err(error),
            }
        }
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            self.accrue_debt_interest(&account_id, game_day)?;
            self.settle_interest_payable(&account_id, game_day)?;
        }
        Ok(())
    }

    fn cancel_close_short_orders_for_instrument(
        &mut self,
        account_id: &str,
        instrument_id: &str,
        reason: &str,
    ) -> Result<(), LiveRuntimeError> {
        // CloseShort 订单当前只绑定账户和标的，成交器按 FIFO 选择空头批次。
        // 强制买券会改变 lot/borrow 基础，因此同一标的上的活动回补单必须先全部撤销。
        let active = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.account_id() == account_id
                    && order.instrument_id() == instrument_id
                    && order.side() == OrderSide::Buy
                    && !order.status().is_terminal()
                    && self
                        .reservation_for_order(order)
                        .is_some_and(|reservation| {
                            reservation.kind() == ReservationKind::CloseShort
                        })
            })
            .map(|order| {
                (
                    order.order_id().to_owned(),
                    order.version(),
                    order.created_moment(),
                )
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                self.tick,
                self.generation_id,
                stable_id(
                    reason,
                    &[
                        account_id,
                        instrument_id,
                        &order_id,
                        &created_moment.to_string(),
                    ],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command)?;
        }
        Ok(())
    }

    fn borrow_instrument_id(
        &self,
        account_id: &str,
        borrow_id: &str,
    ) -> Result<String, LiveRuntimeError> {
        self.stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .find(|contract| {
                contract.account_id() == account_id && contract.borrow_id() == borrow_id
            })
            .map(|contract| contract.instrument_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow contract is not owned by the requested account",
                )
            })
    }

    fn observe_risk_confirmations(&mut self) -> Result<(), LiveRuntimeError> {
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let risk = self.stock_risk_result(&account_id)?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                continue;
            };
            let risk_price_valid = self.risk_price_valid_for_account(&account_id)?;
            let snapshot_hash = self.risk_evidence_hash(&account_id, &snapshot)?;
            let evidence = LiquidationRiskEvidenceV1::new(tick, self.generation_id, snapshot_hash)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let input = LiquidationConfirmationInputV1::new(
                account_id.clone(),
                policy_id.clone(),
                snapshot.status(),
                evidence,
                risk_price_valid,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut state = self
                .risk_confirmation_states
                .get(&account_id)
                .cloned()
                .unwrap_or(
                    LiquidationConfirmationStateV1::new(
                        account_id.clone(),
                        policy_id.clone(),
                        LiquidationConfirmationPolicyV1::current_default(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
                );
            let result = state
                .observe(&input)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            if matches!(
                result.status(),
                LiquidationConfirmationStatusV1::NotBreached
                    | LiquidationConfirmationStatusV1::ResetByRecovery
            ) {
                self.risk_confirmation_states.remove(&account_id);
            } else {
                self.risk_confirmation_states.insert(account_id, state);
            }
        }
        Ok(())
    }

    fn risk_price_valid_for_account(&self, account_id: &str) -> Result<bool, LiveRuntimeError> {
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let mut instruments = self
            .accounts
            .positions()
            .lots(account_id)
            .iter()
            .map(|lot| lot.instrument_id().to_owned())
            .collect::<Vec<_>>();
        if let Some(book) = self.short_position_books.get(account_id) {
            instruments.extend(
                book.lots()
                    .values()
                    .map(|lot| lot.instrument_id().to_owned()),
            );
        }
        instruments.sort_unstable();
        instruments.dedup();
        for instrument_id in &instruments {
            let state = self
                .circuit_breaker_states
                .get(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("circuit breaker state for {instrument_id} is missing"),
                    )
                })?;
            if state.last_tick() != Some(tick)
                || state.paused_until_tick().is_some_and(|until| tick < until)
            {
                return Ok(false);
            }
        }
        Ok(true)
    }

    fn liquidation_risk_evidence(
        &self,
        account_id: &str,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
    ) -> Result<LiquidationRiskEvidenceV1, LiveRuntimeError> {
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        LiquidationRiskEvidenceV1::new(
            tick,
            self.generation_id,
            self.risk_evidence_hash(account_id, snapshot)?,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))
    }

    fn liquidation_order_for_plan(
        &self,
        plan: &LiquidationPlanV1,
    ) -> Result<Option<OrderV2>, LiveRuntimeError> {
        let Some(batch) = plan.pending_batch() else {
            return Ok(None);
        };
        let expected_key = liquidation_order_key(plan.plan_id(), batch.batch_sequence());
        let mut found = None;
        for submission in self.accounts.orders().snapshot().submissions() {
            if submission.account_id() != plan.account_id()
                || submission.command().idempotency_key() != expected_key
            {
                continue;
            }
            if found.is_some() {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "liquidation plan has duplicate order submissions",
                ));
            }
            found = Some(
                self.accounts
                    .orders()
                    .order(plan.account_id(), submission.order_id())
                    .cloned()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation plan submission is missing its order",
                        )
                    })?,
            );
        }
        Ok(found)
    }

    fn close_liquidation_plan_pending(
        plan: &mut LiquidationPlanV1,
        reason: LiquidationRemainderCloseReasonV1,
    ) -> Result<bool, LiveRuntimeError> {
        let Some(batch) = plan.pending_batch() else {
            return Ok(false);
        };
        let sequence = batch.batch_sequence();
        plan.close_pending_remainder(
            sequence,
            stable_id(
                "liquidation-close",
                &[
                    plan.plan_id(),
                    &sequence.to_string(),
                    reason.persisted_name(),
                ],
            ),
            reason,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        Ok(true)
    }

    fn record_liquidation_plan_fills(&mut self) -> Result<(), LiveRuntimeError> {
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let Some(mut plan) = self.liquidation_plans.remove(&account_id) else {
                continue;
            };
            if plan.pending_batch().is_none() {
                self.liquidation_plans.insert(account_id, plan);
                continue;
            }
            let Some(order) = self.liquidation_order_for_plan(&plan)? else {
                // 批次可能已经冻结但订单提交尚未完成；保留它并用同一计划/序号重试，
                // 不能在这里创建第二笔订单。
                self.liquidation_plans.insert(account_id, plan);
                continue;
            };
            let mut batch_sequence = plan
                .pending_batch()
                .map(|batch| batch.batch_sequence())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "liquidation pending batch disappeared during fill reconciliation",
                    )
                })?;
            for fill in self.accounts.orders().snapshot().fills() {
                if fill.command().order_id() != order.order_id() {
                    continue;
                }
                let fill_id = fill.command().fill_id();
                if plan.has_applied_fill(fill_id) {
                    continue;
                }
                let current_sequence = plan
                    .pending_batch()
                    .map(|batch| batch.batch_sequence())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation fill arrived after its batch was consumed",
                        )
                    })?;
                if current_sequence != batch_sequence {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "liquidation fill targets a different pending batch",
                    ));
                }
                plan.record_fill(
                    batch_sequence,
                    fill_id.to_owned(),
                    fill.command().proposal().executable_quantity(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                batch_sequence = current_sequence;
            }
            if plan.pending_batch().is_some() && order.status().is_terminal() {
                let reason = match order.status() {
                    OrderStatus::Completed => {
                        // 目标减仓量可能小于计划批次上限；订单按目标量全部成交后，
                        // 剩余批次必须显式关闭，否则下一次准备会误判为仍在执行。
                        LiquidationRemainderCloseReasonV1::TargetReached
                    }
                    OrderStatus::Cancelled | OrderStatus::PartiallyFilledCancelled => {
                        LiquidationRemainderCloseReasonV1::LiquidityStall
                    }
                    OrderStatus::Expired => LiquidationRemainderCloseReasonV1::Expired,
                    OrderStatus::Rejected => LiquidationRemainderCloseReasonV1::RiskGate,
                    _ => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation order terminal state is unsupported",
                        ));
                    }
                };
                Self::close_liquidation_plan_pending(&mut plan, reason)?;
            }
            self.liquidation_plans.insert(account_id, plan);
        }
        Ok(())
    }

    fn submit_confirmed_liquidation_batches(&mut self) -> Result<Vec<String>, LiveRuntimeError> {
        let mut order_ids = Vec::new();
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let Some(confirmation) = self.risk_confirmation_states.get(&account_id).cloned() else {
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            };
            if !confirmation.is_confirmed() {
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            }
            let confirmed_tick = confirmation.confirmed_tick().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "confirmed liquidation state has no confirmed tick",
                )
            })?;
            if !self.risk_price_valid_for_account(&account_id)? {
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            }
            let risk = self.stock_risk_result(&account_id)?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            };
            if !snapshot.requires_liquidation() || snapshot.positions().is_empty() {
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            }
            self.cancel_open_risk_orders_for_account(&account_id)?;

            let existing_plan = match self.liquidation_plans.get(&account_id).cloned() {
                Some(plan) if plan.status().is_active() => Some(plan),
                Some(plan) if plan.status() == sxb_risk::LiquidationPlanStatusV1::Completed => {
                    if confirmed_tick <= plan.trigger_tick() {
                        continue;
                    }
                    None
                }
                Some(_) => continue,
                None => None,
            };
            if let Some(plan) = existing_plan.as_ref() {
                if plan.pending_batch().is_some()
                    && self
                        .liquidation_order_for_plan(plan)?
                        .is_some_and(|order| !order.status().is_terminal())
                {
                    continue;
                }
            }

            let elapsed = self
                .tick
                .checked_sub(u64::try_from(confirmed_tick).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "confirmed liquidation tick is negative",
                    )
                })?);
            if existing_plan
                .as_ref()
                .is_none_or(|plan| plan.pending_batch().is_none())
                && elapsed.is_none_or(|value| value.checked_rem(2) != Some(0))
            {
                continue;
            }
            let (order_id, updated_plan) = self.submit_liquidation_batch(
                &account_id,
                confirmed_tick,
                &snapshot,
                existing_plan,
            )?;
            if let Some(plan) = updated_plan {
                self.liquidation_plans.insert(account_id, plan);
            }
            if let Some(order_id) = order_id {
                order_ids.push(order_id);
            }
        }
        order_ids.sort();
        Ok(order_ids)
    }

    fn reconcile_liquidation_lifecycle(&mut self) -> Result<(), LiveRuntimeError> {
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let risk = self.stock_risk_result(&account_id)?;
            if matches!(
                &risk,
                StockRiskResultV1::Available(snapshot) if !snapshot.can_open_risk()
            ) {
                self.cancel_open_risk_orders_for_account(&account_id)?;
            }
            let risk_snapshot = match &risk {
                StockRiskResultV1::Available(snapshot) => Some(snapshot),
                StockRiskResultV1::Unavailable(_) => None,
            };
            let confirmed = self
                .risk_confirmation_states
                .get(&account_id)
                .is_some_and(LiquidationConfirmationStateV1::is_confirmed);
            let risk_price_valid = self.risk_price_valid_for_account(&account_id)?;
            let requires_liquidation =
                risk_snapshot.is_some_and(|snapshot| snapshot.requires_liquidation());
            let stop_plan = !confirmed || !risk_price_valid || !requires_liquidation;

            let Some(mut plan) = self.liquidation_plans.remove(&account_id) else {
                // 没有持久计划时，任何活动强平订单都是孤儿订单，不能继续执行。
                self.cancel_active_liquidation_orders(&account_id)?;
                continue;
            };

            let had_pending = plan.pending_batch().is_some();
            if stop_plan || plan.pending_batch().is_none() {
                self.cancel_active_liquidation_orders(&account_id)?;
            }
            if stop_plan && had_pending {
                Self::close_liquidation_plan_pending(
                    &mut plan,
                    LiquidationRemainderCloseReasonV1::RiskGate,
                )?;
            }
            if stop_plan && plan.status().is_active() {
                if let (Some(snapshot), true) = (risk_snapshot, risk_price_valid) {
                    let evidence = self.liquidation_risk_evidence(&account_id, snapshot)?;
                    plan.complete_if_target_reached(snapshot, &evidence)
                        .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                }
            } else {
                self.cancel_open_risk_orders_for_account(&account_id)?;
            }
            self.liquidation_plans.insert(account_id, plan);
        }
        Ok(())
    }

    fn is_liquidation_order(&self, order: &OrderV2) -> bool {
        self.accounts
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .any(|submission| {
                submission.order_id() == order.order_id()
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
            })
    }

    fn cancel_active_liquidation_orders(
        &mut self,
        account_id: &str,
    ) -> Result<(), LiveRuntimeError> {
        let active = self
            .accounts
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .filter(|submission| {
                submission.account_id() == account_id
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
            })
            .filter_map(|submission| {
                self.accounts
                    .orders()
                    .order(account_id, submission.order_id())
                    .filter(|order| !order.status().is_terminal())
                    .map(|order| {
                        (
                            order.order_id().to_owned(),
                            order.version(),
                            order.created_moment(),
                        )
                    })
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                self.tick,
                self.generation_id,
                stable_id(
                    "liquidation-cancel",
                    &[account_id, &order_id, &created_moment.to_string()],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command)?;
        }
        Ok(())
    }

    fn cancel_open_risk_orders_for_account(
        &mut self,
        account_id: &str,
    ) -> Result<(), LiveRuntimeError> {
        let active = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.account_id() == account_id
                    && !order.status().is_terminal()
                    && self
                        .reservation_for_order(order)
                        .is_some_and(|reservation| {
                            matches!(
                                reservation.kind(),
                                ReservationKind::OpenCashBuy
                                    | ReservationKind::OpenMarginLong
                                    | ReservationKind::OpenShort
                            )
                        })
            })
            .map(|order| {
                (
                    order.order_id().to_owned(),
                    order.version(),
                    order.created_moment(),
                )
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                self.tick,
                self.generation_id,
                stable_id(
                    "liquidation-cancel-open-risk",
                    &[account_id, &order_id, &created_moment.to_string()],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command)?;
        }
        Ok(())
    }

    fn liquidation_budget_snapshot(
        &self,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
    ) -> Result<LiquidationBudgetSnapshotV1, LiveRuntimeError> {
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let mut budgets = Vec::with_capacity(snapshot.positions().len());
        let mut budget_tokens = Vec::with_capacity(snapshot.positions().len());
        for position in snapshot.positions() {
            let quote = self.require_current_instrument(position.instrument_id())?;
            let tick_consumed = self
                .tick_consumed
                .get(position.instrument_id())
                .copied()
                .unwrap_or(0);
            let day_consumed = self
                .day_consumed
                .get(position.instrument_id())
                .copied()
                .unwrap_or(0);
            let remaining_tick = quantity_remaining(
                quote.tick_budget().units(),
                tick_consumed,
                "liquidation tick budget",
            )?;
            let remaining_day = quantity_remaining(
                quote.daily_player_budget().units(),
                day_consumed,
                "liquidation day budget",
            )?;
            budgets.push((
                position.instrument_id().to_owned(),
                LiquidationInstrumentBudgetV1::new(
                    quote.lot_size_units(),
                    Quantity::from_units(remaining_tick)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
                    Quantity::from_units(remaining_day)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            ));
            budget_tokens.push(format!(
                "{}:{}:{}:{}:{}",
                position.instrument_id(),
                quote.snapshot_hash(),
                quote.lot_size_units().units(),
                remaining_tick,
                remaining_day
            ));
        }
        let budget_refs = budget_tokens.iter().map(String::as_str).collect::<Vec<_>>();
        let budget_hash = stable_token("liquidation-budget", &budget_refs);
        LiquidationBudgetSnapshotV1::new(tick, budget_hash, budgets)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))
    }

    fn create_liquidation_plan(
        &self,
        account_id: &str,
        confirmed_tick: i64,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        evidence: &LiquidationRiskEvidenceV1,
    ) -> Result<Option<LiquidationPlanV1>, LiveRuntimeError> {
        let position_version = self.accounts.positions().committed_version(account_id);
        let position_hash = self
            .accounts
            .positions()
            .committed_payload_hash(account_id)
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
        let mut largest_position_units = 0_i64;
        let mut maximum_lot_size = 1_i64;
        for position in snapshot.positions() {
            let signed_units = i64::try_from(position.signed_units().unsigned_abs())
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
            largest_position_units = largest_position_units.max(signed_units);
            maximum_lot_size = maximum_lot_size.max(
                self.require_current_instrument(position.instrument_id())?
                    .lot_size_units()
                    .units(),
            );
        }
        let quarter_position = largest_position_units
            .checked_div(4)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "liquidation batch cap"))?;
        let maximum_batch_units = quarter_position.max(maximum_lot_size).max(1);
        let mut candidates = Vec::with_capacity(snapshot.positions().len());
        for position in snapshot.positions() {
            if position.initial_margin().minor_units() <= 0 {
                return Ok(None);
            }
            let quote = self.require_current_instrument(position.instrument_id())?;
            let gap_raw = if position.is_long() {
                quote.clean_mark().raw().checked_sub(quote.bid().raw())
            } else {
                quote.ask().raw().checked_sub(quote.clean_mark().raw())
            }
            .filter(|value| *value >= 0)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "liquidation quote is inverted",
                )
            })?;
            let absolute_units = i64::try_from(position.signed_units().unsigned_abs())
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
            let exit_cost = checked_multiply(gap_raw, absolute_units)
                .map(Money::from_minor_units)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let evidence_hash = stable_token(
                "liquidation-position-evidence",
                &[
                    account_id,
                    position.instrument_id(),
                    &position.signed_units().to_string(),
                    &position_version.to_string(),
                    &position_hash,
                ],
            );
            let metrics = LiquidationRiskMetricsV1::new(
                Money::zero(),
                Money::zero(),
                exit_cost,
                Money::zero(),
                Money::zero(),
                Money::zero(),
                Money::zero(),
                RateBps::default(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            let recalled_buy_in = !position.is_long()
                && self.short_borrow_requires_buy_in(account_id, position.instrument_id());
            candidates.push(
                LiquidationCandidateV1::new(
                    position.instrument_id().to_owned(),
                    stable_id(
                        "liquidation-position",
                        &[account_id, position.instrument_id()],
                    ),
                    position.signed_units(),
                    position.initial_margin(),
                    position.maintenance_margin(),
                    metrics,
                    recalled_buy_in,
                    evidence_hash,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
            );
        }
        let plan_id = stable_id(
            "liquidation-plan",
            &[
                account_id,
                &confirmed_tick.to_string(),
                &self.tick.to_string(),
                evidence.snapshot_hash(),
            ],
        );
        let maximum_batch_quantity = Quantity::from_units(maximum_batch_units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let policy = LiquidationPlanPolicyV1::new(maximum_batch_quantity, 2)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let mut plan = LiquidationPlanV1::new(
            plan_id,
            account_id.to_owned(),
            LiquidationPlanCauseV1::MarginCall,
            snapshot,
            evidence.clone(),
            candidates,
            policy,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        plan.approve()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        Ok(Some(plan))
    }

    fn submit_liquidation_batch(
        &mut self,
        account_id: &str,
        confirmed_tick: i64,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        existing_plan: Option<LiquidationPlanV1>,
    ) -> Result<(Option<String>, Option<LiquidationPlanV1>), LiveRuntimeError> {
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let evidence = self.liquidation_risk_evidence(account_id, snapshot)?;
        let budget = self.liquidation_budget_snapshot(snapshot)?;
        let mut plan = match existing_plan {
            Some(plan) => {
                if plan.account_id() != account_id {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "liquidation plan account differs from submission account",
                    ));
                }
                plan
            }
            None => {
                let Some(plan) =
                    self.create_liquidation_plan(account_id, confirmed_tick, snapshot, &evidence)?
                else {
                    return Ok((None, None));
                };
                plan
            }
        };

        if let Some(order) = self.liquidation_order_for_plan(&plan)? {
            if !order.status().is_terminal() {
                return Ok((None, Some(plan)));
            }
            // 已终结订单应由成交/取消对账先行消费；若仍留在待执行批次中，
            // 本轮不创建第二笔订单，下一轮由对账路径明确关闭。
            return Ok((None, Some(plan)));
        }

        let batch = match plan
            .prepare_batch(snapshot, &budget, &evidence)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
        {
            LiquidationBatchDecisionV1::Execute(batch) => *batch,
            LiquidationBatchDecisionV1::TargetReached
            | LiquidationBatchDecisionV1::Completed
            | LiquidationBatchDecisionV1::LiquidityStall(_) => return Ok((None, Some(plan))),
        };
        if batch.tick() != tick {
            let sequence = batch.batch_sequence();
            plan.discard_pending_batch(sequence)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            return Ok((None, Some(plan)));
        }
        let maximum_units = if batch.side() == sxb_risk::LiquidationSideV1::BuyToCover {
            let single_lot_units =
                self.maximum_single_short_lot_units(account_id, batch.instrument_id());
            if single_lot_units <= 0 {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "short liquidation plan has no coverable lot",
                ));
            }
            batch.quantity().units().min(single_lot_units)
        } else {
            batch.quantity().units()
        };
        let target_units = liquidation_target_units(
            snapshot,
            batch.instrument_id(),
            maximum_units,
            batch.lot_size().units(),
        )?;
        if target_units <= 0 {
            let sequence = batch.batch_sequence();
            plan.discard_pending_batch(sequence)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            return Ok((None, Some(plan)));
        }
        let target_quantity = Quantity::from_units(target_units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let side = match batch.side() {
            sxb_risk::LiquidationSideV1::SellLong => OrderSide::Sell,
            sxb_risk::LiquidationSideV1::BuyToCover => OrderSide::Buy,
        };
        let command = OrderSubmissionCommandV1::new(
            account_id.to_owned(),
            batch.instrument_id().to_owned(),
            OrderType::Market,
            side,
            target_quantity,
            None,
            None,
            None,
            TimeInForce::Gtc,
            self.generation_id,
            liquidation_order_key(plan.plan_id(), batch.batch_sequence()),
            self.tick,
            0,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = match batch.side() {
            sxb_risk::LiquidationSideV1::SellLong => self.submit(&command)?,
            sxb_risk::LiquidationSideV1::BuyToCover => self.submit_close_short(&command)?,
        };
        match result.status() {
            OrderCommandStatus::Accepted | OrderCommandStatus::Replayed => {
                let order_id = result
                    .order()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "accepted liquidation order is missing its owner record",
                        )
                    })?
                    .order_id()
                    .to_owned();
                let order = self
                    .accounts
                    .orders()
                    .order(account_id, &order_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "accepted liquidation order is missing after publication",
                        )
                    })?;
                let reservation = self.reservation_for_order(order).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "accepted liquidation order is missing its reservation",
                    )
                })?;
                if order.status().is_terminal() || reservation.state() != ReservationState::Held {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        format!(
                            "accepted liquidation order has status {:?} and reservation state {:?}",
                            order.status(),
                            reservation.state()
                        ),
                    ));
                }
                Ok((Some(order_id), Some(plan)))
            }
            OrderCommandStatus::Rejected => {
                let sequence = batch.batch_sequence();
                plan.discard_pending_batch(sequence)
                    .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                Ok((None, Some(plan)))
            }
            _ => Err(failure(
                LiveRuntimeErrorCode::OrderRejected,
                "liquidation submission returned an unsupported command status",
            )),
        }
    }

    fn short_borrow_requires_buy_in(&self, account_id: &str, instrument_id: &str) -> bool {
        self.stock_borrow_pools
            .values()
            .filter(|pool| pool.instrument_id() == instrument_id)
            .flat_map(StockBorrowPoolV1::contracts)
            .any(|contract| {
                contract.account_id() == account_id
                    && contract.remaining_quantity().units() > 0
                    && matches!(
                        contract.status(),
                        StockBorrowContractStatusV1::Recalled
                            | StockBorrowContractStatusV1::BuyInRequired
                    )
            })
    }

    fn maximum_single_short_lot_units(&self, account_id: &str, instrument_id: &str) -> i64 {
        self.short_position_books
            .get(account_id)
            .into_iter()
            .flat_map(|book| book.lots().values())
            .filter(|lot| lot.instrument_id() == instrument_id)
            .map(|lot| lot.quantity().units())
            .max()
            .unwrap_or(0)
    }

    fn risk_evidence_hash(
        &self,
        account_id: &str,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
    ) -> Result<String, LiveRuntimeError> {
        let mut quote_evidence = String::new();
        for (instrument_id, quote) in &self.quotes {
            quote_evidence.push_str(instrument_id);
            quote_evidence.push('=');
            quote_evidence.push_str(quote.snapshot_hash());
            quote_evidence.push(';');
        }
        Ok(stable_token(
            "risk-evidence",
            &[
                account_id,
                snapshot.status().as_str(),
                &self.generation_id.to_string(),
                &self.day_id.to_string(),
                &self.tick.to_string(),
                &self
                    .accounts
                    .ledger()
                    .current_version(account_id)
                    .value()
                    .to_string(),
                &self.ledger_partition_hash(account_id)?,
                &self
                    .accounts
                    .positions()
                    .committed_version(account_id)
                    .to_string(),
                &self
                    .accounts
                    .positions()
                    .committed_payload_hash(account_id)
                    .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
                &quote_evidence,
            ],
        ))
    }

    fn margin_long_initial_margin(
        &self,
        notional: Money,
        leverage: MarginLeverageV1,
    ) -> Result<Money, LiveRuntimeError> {
        let units = mul_div_ceiling(
            notional.minor_units(),
            leverage.initial_margin_ppm(),
            RATE_PPM_UNIT_DENOMINATOR,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        Ok(Money::from_minor_units(units))
    }

    fn maximum_margin_long_buy_quantity(
        &self,
        quote: &LiquiditySnapshot,
        reference_price: Price,
        leverage: MarginLeverageV1,
        available_margin: Money,
        cash_free: Money,
    ) -> Result<Quantity, LiveRuntimeError> {
        let available_margin = Money::from_minor_units(available_margin.minor_units().max(0));
        let reserve_price =
            buffered_buy_price(reference_price, self.reservation_policy.price_buffer_bps())?;
        let mut low = 0_i64;
        let mut high = MAX_QUANTITY_UNITS;
        while low < high {
            let span = high
                .checked_sub(low)
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search span overflow",
                    )
                })?;
            let middle = low
                .checked_add(span.checked_div(2).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search midpoint overflow",
                    )
                })?)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search midpoint overflow",
                    )
                })?;
            let quantity = Quantity::from_units(middle)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let principal = checked_notional(reserve_price, quantity)?;
            let fee = self
                .reservation_policy
                .fee_for(principal)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let impact = buy_impact_buffer(
                reserve_price,
                quantity,
                execution_impact_bps(quote, middle, OrderSide::Buy)?,
            )?;
            let initial =
                self.margin_long_initial_margin(money_add(principal, impact)?, leverage)?;
            let cash_required = money_add(fee, impact)?;
            let combined_required = money_add(initial, cash_required)?;
            if combined_required <= available_margin && cash_required <= cash_free {
                low = middle;
            } else {
                high = middle.checked_sub(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search lower bound overflow",
                    )
                })?;
            }
        }
        Quantity::from_units(low)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    fn estimated_margin_long_liquidation_price(
        &self,
        entry_price: Price,
        leverage: MarginLeverageV1,
    ) -> Result<Option<Price>, LiveRuntimeError> {
        let initial_ppm = leverage.initial_margin_ppm();
        let liquidation_ppm = leverage.liquidation_margin_ppm();
        if initial_ppm >= RATE_PPM_UNIT_DENOMINATOR || liquidation_ppm >= RATE_PPM_UNIT_DENOMINATOR
        {
            return Ok(None);
        }
        let borrowed_ppm = RATE_PPM_UNIT_DENOMINATOR
            .checked_sub(initial_ppm)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "initial margin exceeds the unit denominator",
                )
            })?;
        let remaining_equity_ppm = RATE_PPM_UNIT_DENOMINATOR
            .checked_sub(liquidation_ppm)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "liquidation margin exceeds the unit denominator",
                )
            })?;
        let raw = mul_div_ceiling(entry_price.raw(), borrowed_ppm, remaining_equity_ppm)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if raw <= 0 {
            return Ok(None);
        }
        Price::from_raw(raw)
            .map(Some)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    fn margin_long_repayment_for_allocations(
        &self,
        account_id: &str,
        instrument_id: &str,
        allocations: &[LotAllocationV1],
    ) -> Result<Money, LiveRuntimeError> {
        let lots = self
            .accounts
            .positions()
            .lots(account_id)
            .iter()
            .filter(|lot| lot.instrument_id() == instrument_id)
            .map(|lot| (lot.lot_id(), lot))
            .collect::<BTreeMap<_, _>>();
        let mut repayment = Money::zero();
        for allocation in allocations {
            let lot = lots.get(allocation.lot_id.as_str()).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "sell allocation references a missing lot",
                )
            })?;
            let Some(fill) = self.accounts.orders().fill_by_id(lot.source_fill_id()) else {
                continue;
            };
            let order = self
                .accounts
                .orders()
                .order(account_id, fill.command().order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "margin-financed lot references a missing order",
                    )
                })?;
            let reservation = self.reservation_for_order(order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "margin-financed lot references a missing reservation",
                )
            })?;
            if reservation.kind() != ReservationKind::OpenMarginLong {
                continue;
            }
            let amount = checked_multiply(lot.cost_per_unit().minor_units(), allocation.taken)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            repayment = repayment
                .checked_add(Money::from_minor_units(amount))
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let loan_balance = projection.balance_of(AccountCode::MarginLoan);
        let outstanding = loan_balance
            .credit()
            .checked_sub(loan_balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        if repayment > outstanding {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "margin-financed lot repayment exceeds the account loan",
            ));
        }
        Ok(repayment)
    }

    /// 返回持久化终止回执数量。
    #[must_use]
    pub fn termination_receipt_count(&self) -> usize {
        self.termination_receipts.len()
    }

    fn current_circuit_breaker_access(
        &self,
        instrument_id: &str,
    ) -> Result<CircuitBreakerAccessV1, LiveRuntimeError> {
        let state = self
            .circuit_breaker_states
            .get(instrument_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("circuit breaker state for {instrument_id} is missing"),
                )
            })?;
        circuit_breaker_access(state, self.tick, self.day_id)
    }

    pub(crate) fn circuit_breaker_evidence_hash(
        &self,
        instrument_id: &str,
        state: &CircuitBreakerStateV1,
    ) -> Result<String, LiveRuntimeError> {
        let encoded = encode_circuit_breaker_state(state)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        Ok(stable_token(
            "circuit-breaker-evidence",
            &[instrument_id, &encoded],
        ))
    }

    /// 替换运行时当前日且当前 tick 的完整报价集合。
    ///
    /// 报价集合必须包含完全相同的标的，并携带本运行时已经观察到的累计日内消耗；
    /// 过期或未来报价都会被拒绝。
    pub fn set_quotes(
        &mut self,
        mut quotes: Vec<LiquiditySnapshot>,
    ) -> Result<(), LiveRuntimeError> {
        quotes.sort_by(|left, right| left.instrument_id().cmp(right.instrument_id()));
        let mut replacement = BTreeMap::new();
        for quote in quotes {
            let instrument_id = quote.instrument_id().to_owned();
            if replacement.insert(instrument_id.clone(), quote).is_some() {
                return Err(failure(
                    LiveRuntimeErrorCode::DuplicateInstrument,
                    instrument_id,
                ));
            }
        }
        if replacement.keys().ne(self.quotes.keys()) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "quote update changes the runtime instrument set",
            ));
        }
        for (instrument_id, quote) in &replacement {
            validate_current_quote(
                quote,
                self.generation_id,
                self.day_id,
                self.local_tick(),
                self.day_consumed.get(instrument_id).copied().unwrap_or(0),
            )?;
            let state = self
                .circuit_breaker_states
                .get(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("circuit breaker state for {instrument_id} is missing"),
                    )
                })?;
            let current_tick = i64::try_from(self.tick)
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
            if state
                .last_tick()
                .is_some_and(|last_tick| last_tick > current_tick)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "circuit breaker state is ahead of the runtime tick",
                ));
            }
            if state.last_tick() == Some(current_tick)
                && self.quotes.get(instrument_id).is_some_and(|previous| {
                    previous.clean_mark() != quote.clean_mark()
                        || previous.bid() != quote.bid()
                        || previous.ask() != quote.ask()
                })
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "same-tick quote replacement cannot change market prices",
                ));
            }
        }
        let mut breaker_candidate = self.circuit_breaker_states.clone();
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        for (instrument_id, quote) in &replacement {
            let state = breaker_candidate.get_mut(instrument_id).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("circuit breaker state for {instrument_id} is missing"),
                )
            })?;
            if state.last_tick().is_none_or(|last_tick| last_tick < tick) {
                state
                    .observe_market_quote(
                        tick,
                        self.day_id,
                        quote.clean_mark(),
                        quote.bid(),
                        quote.ask(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
            }
        }
        self.quotes = replacement;
        self.circuit_breaker_states = breaker_candidate;
        Ok(())
    }

    /// 返回当前可用现金用于一个账户。
    pub fn cash_balance(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        self.accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }

    /// 判断指定账户是否已提交某笔账本交易。
    pub fn has_committed_transaction(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Result<bool, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, transaction_id)
            .is_some())
    }

    /// 返回一个账户当前可用且扣除订单预占后的现金。
    pub fn cash_free_and_reserved(
        &self,
        account_id: &str,
    ) -> Result<(Money, Money), LiveRuntimeError> {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        let free = projection
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let reserved = projection
            .balance_of(AccountCode::CashReservedOrder)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok((free, reserved))
    }

    /// 按稳定账本顺序返回五个已提交现金分桶。
    ///
    /// 顺序为 FREE、RESERVED_ORDER、RESTRICTED_SHORT、SETTLEMENT_HOLDBACK、PAYABLE_RESERVE。
    pub fn cash_buckets(&self, account_id: &str) -> Result<[Money; 5], LiveRuntimeError> {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        let buckets = [
            AccountCode::CashFree,
            AccountCode::CashReservedOrder,
            AccountCode::CashRestrictedShort,
            AccountCode::CashSettlementHoldback,
            AccountCode::CashPayableReserve,
        ];
        let mut result = [Money::zero(); 5];
        for (index, account_code) in buckets.into_iter().enumerate() {
            let value = projection
                .balance_of(account_code)
                .net_debit()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            result[index] = value;
        }
        Ok(result)
    }

    /// 预览商品 LONG 开仓；不修改 book、账本或策略。
    pub fn preview_commodity_open(
        &self,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let resolved = self.resolve_commodity_open(commodity, quantity, evidence)?;
        let command = self.commodity_open_command(
            self.unique_commodity_preview_request_id(account_id, CommodityCashflowKindV1::Open),
            account_id,
            &resolved,
            evidence,
        )?;
        let mut book = self.commodity_contract_book.clone();
        let outcome = book
            .open(&command, &resolved.contract_policy, &resolved.margin_policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.commodity_trade_preview(account_id, outcome.intent(), &resolved.contract)
    }

    /// 以完整候选事务执行商品 LONG 开仓。
    ///
    /// 合约由已提交产品目录和运行时冻结策略派生，调用方不能自行提交价格、乘数或合约。
    /// book 和账本必须同时成功，否则原运行时保持不变。
    pub fn open_commodity_contract(
        &mut self,
        client_request_id: &str,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityTradeOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_open_candidate(
            client_request_id,
            account_id,
            commodity,
            side,
            quantity,
            evidence,
        )?;
        self.publish_commodity_candidate(candidate)?;
        Ok(outcome)
    }

    /// 预览商品 LONG FIFO 平仓；不修改任何 owner。
    pub fn preview_commodity_close(
        &self,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let command = self.commodity_close_command(
            self.unique_commodity_preview_request_id(account_id, CommodityCashflowKindV1::Close),
            account_id,
            contract,
            side,
            quantity,
            evidence,
        )?;
        let mut book = self.commodity_contract_book.clone();
        let outcome = book
            .close(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.commodity_trade_preview(account_id, outcome.intent(), contract)
    }

    /// 以完整候选事务执行商品 LONG FIFO 平仓。
    pub fn close_commodity_contract(
        &mut self,
        client_request_id: &str,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityTradeOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_close_candidate(
            client_request_id,
            account_id,
            contract,
            side,
            quantity,
            evidence,
        )?;
        self.publish_commodity_candidate(candidate)?;
        Ok(outcome)
    }

    /// 应用调用方认证的商品日终 mark；只更新商品风险标记，不产生账本交易。
    pub fn mark_commodity_contract(
        &mut self,
        contract: &CommodityContractV1,
        mark: CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityMarkOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) =
            self.prepare_commodity_mark_candidate(contract, mark, evidence)?;
        self.publish_commodity_candidate(candidate)?;
        Ok(outcome)
    }

    /// 对一个冻结合约的全部账户执行一次性认证最终价现金结算。
    ///
    /// 每个账户先由商品 book 生成完整 intent，再映射为平衡账本交易。任一账户或任一笔
    /// 账本失败都不会发布任何账户的 book 或现金变化；不会自动移仓。
    pub fn expire_commodity_contract(
        &mut self,
        client_request_id: &str,
        contract: &CommodityContractV1,
        final_mark: &CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<LiveCommodityExpiryOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_expiry_candidate(
            client_request_id,
            contract,
            final_mark,
            evidence,
        )?;
        self.publish_commodity_candidate(candidate)?;
        Ok(outcome)
    }

    /// 提交一笔外部钱包充提产生的账本交易。
    ///
    /// <p>交易必须已经是 COMMITTED，账户必须存在且 tick 不得倒退。方法在私有候选上完成
    /// 全部账本校验和状态哈希验证后才发布，因此拒绝或溢出不会留下半状态。</p>
    pub fn commit_ledger_transaction(
        &mut self,
        transaction: LedgerTransaction,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            transaction,
            &[
                LedgerTransactionKind::Deposit,
                LedgerTransactionKind::Withdrawal,
            ],
            "external cash command accepts DEPOSIT or WITHDRAWAL only",
        )
    }

    /// 提交一笔由 NPC 分红 claim 计划生成的账本交易。
    ///
    /// 只接受 `DividendAccrual` 或 `DividendPayment`；交易仍然通过候选账本、状态闭包和
    /// 原子发布路径提交，不能让分红层直接修改现金、应收或债务科目。
    pub fn commit_dividend_transaction(
        &mut self,
        transaction: LedgerTransaction,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            transaction,
            &[
                LedgerTransactionKind::DividendAccrual,
                LedgerTransactionKind::DividendPayment,
            ],
            "dividend command accepts DIVIDEND_ACCRUAL or DIVIDEND_PAYMENT only",
        )
    }

    /// 原子提交基金结算账本交易并回报基金订单已结算。
    ///
    /// 账本和基金 owner 先分别在候选上完成校验；只有账本交易、份额/现金分录和
    /// `MARK_SETTLED` 全部成功后才同时发布两个候选。任一侧失败时两个 owner 都保持调用前状态，
    /// 不允许出现“现金和份额已记、订单仍待结算”的半提交。
    pub fn settle_fund_order(
        &mut self,
        funds: &mut FundRuntimeOwnerV1,
        intent: &FundSettlementIntentV1,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(intent.account_id())?;
        let plan = fund_settlement_transaction(intent)
            .map_err(|error| failure(LiveRuntimeErrorCode::LedgerRejected, error.to_string()))?;
        let mut runtime_candidate = self.clone();
        let mut fund_candidate = funds.clone();
        let ledger_result = runtime_candidate.commit_fund_settlement_plan(&plan)?;
        let ledger_transaction_id = plan.transaction().transaction_id().to_owned();
        fund_candidate
            .acknowledge_settlement(intent.order_id(), ledger_transaction_id)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("fund order settlement acknowledgement failed: {error}"),
                )
            })?;
        runtime_candidate.validate_state()?;
        *self = runtime_candidate;
        *funds = fund_candidate;
        Ok(ledger_result)
    }

    /// 原子结算一条当前分红支付批次项。
    ///
    /// 先克隆 runtime 和分红 owner，账本交易只在 runtime 候选上提交；随后使用实际账本
    /// transaction id 在分红候选上记录完整支付回执。任何一步失败都不发布任一候选。
    pub fn settle_dividend_payment(
        &mut self,
        dividends: &mut DividendRuntimeOwnerV1,
        item: &DividendPaymentItemV1,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(item.account_id())?;
        if dividends
            .service_day()
            .is_none_or(|service_day| service_day < self.day_id)
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend runtime service day must not trail the live runtime day",
            ));
        }
        let claim = dividends.registry().claim(item.claim_id()).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item references an unknown claim",
            )
        })?;
        let action = dividends
            .registry()
            .action(item.action_id())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "dividend payment item references an unknown action",
                )
            })?;
        if claim.action_id() != item.action_id()
            || claim.account_id() != item.account_id()
            || claim.instrument_id() != item.instrument_id()
            || claim.direction() != item.direction()
            || claim.amount() != item.claim_amount()
            || action.instrument_id() != item.instrument_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item does not close with the dividend owner",
            ));
        }
        let current_batch = dividends
            .prepare_payment_batch(item.action_id())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("dividend payment batch is not available: {error}"),
                )
            })?;
        let is_current_item = current_batch.items().iter().any(|current| current == item);
        let available_cash = self.cash_balance(item.account_id())?;
        let tick = self.tick;
        let plan = dividend_payment_item_transaction(item, available_cash, tick)
            .map_err(|error| failure(LiveRuntimeErrorCode::LedgerRejected, error.to_string()))?;
        let transaction_id = plan.transaction().transaction_id().to_owned();
        let observed_day = dividends.service_day().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend runtime service day is required",
            )
        })?;

        if !is_current_item {
            if let Some(receipt) = dividends.payment_receipt(item.claim_id()) {
                if receipt.status() == DividendPaymentStatusV1::Paid
                    && receipt.previous_cumulative_paid_amount() == item.cumulative_paid_amount()
                    && receipt.payment_amount() == item.remaining_amount()
                    && self
                        .accounts
                        .ledger()
                        .find_committed_transaction(item.account_id(), &transaction_id)
                        .is_some()
                {
                    return Ok(CommitResult::Replayed);
                }
            }
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item is not in the current payable batch",
            ));
        }

        let mut runtime_candidate = self.clone();
        let mut dividend_candidate = dividends.clone();
        let ledger_result =
            runtime_candidate.commit_dividend_transaction(plan.transaction().clone())?;
        let cumulative_paid = item
            .cumulative_paid_amount()
            .checked_add(item.remaining_amount())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        dividend_candidate
            .record_payment_result(
                item.claim_id(),
                Some(transaction_id),
                DividendPaymentStatusV1::Paid,
                cumulative_paid,
                observed_day,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("dividend payment acknowledgement failed: {error}"),
                )
            })?;
        runtime_candidate.validate_state()?;
        *self = runtime_candidate;
        *dividends = dividend_candidate;
        Ok(ledger_result)
    }

    fn commit_fund_settlement_plan(
        &mut self,
        plan: &FundSettlementLedgerPlanV1,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            plan.transaction().clone(),
            &[LedgerTransactionKind::TradeSettlement],
            "fund settlement command accepts TRADE_SETTLEMENT only",
        )
    }

    fn commit_ledger_transaction_for_kinds(
        &mut self,
        transaction: LedgerTransaction,
        allowed_kinds: &[LedgerTransactionKind],
        rejection: &'static str,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(transaction.account_id())?;
        if transaction.status() != LedgerStatus::Committed {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "ledger transaction must be COMMITTED",
            ));
        }
        if !allowed_kinds.contains(&transaction.kind()) {
            return Err(failure(LiveRuntimeErrorCode::LedgerRejected, rejection));
        }
        let mut candidate = self.clone();
        let result = candidate
            .accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        if result == CommitResult::Committed {
            candidate.validate_state()?;
            *self = candidate;
        }
        Ok(result)
    }

    fn prepare_commodity_open_candidate(
        &self,
        client_request_id: &str,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(Self, CommodityTradeOutcomeV1), LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        let resolved = self.resolve_commodity_open(commodity, quantity, evidence)?;
        let command =
            self.commodity_open_command(client_request_id, account_id, &resolved, evidence)?;
        let mut candidate = self.clone();
        candidate.commodity_contract_policy = resolved.contract_policy.clone();
        candidate.commodity_margin_policy = resolved.margin_policy.clone();
        let outcome = candidate
            .commodity_contract_book
            .open(&command, &resolved.contract_policy, &resolved.margin_policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        candidate.commit_commodity_intent(outcome.intent(), outcome.status())?;
        Ok((candidate, outcome))
    }

    fn prepare_commodity_close_candidate(
        &self,
        client_request_id: &str,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(Self, CommodityTradeOutcomeV1), LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        let command = self.commodity_close_command(
            client_request_id,
            account_id,
            contract,
            side,
            quantity,
            evidence,
        )?;
        let mut candidate = self.clone();
        let outcome = candidate
            .commodity_contract_book
            .close(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        candidate.commit_commodity_intent(outcome.intent(), outcome.status())?;
        Ok((candidate, outcome))
    }

    fn prepare_commodity_mark_candidate(
        &self,
        contract: &CommodityContractV1,
        mark: CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(Self, CommodityMarkOutcomeV1), LiveRuntimeError> {
        self.validate_commodity_market_evidence(evidence)?;
        if mark.contract() != contract {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark contract differs from the requested contract",
            ));
        }
        if mark.game_day() != self.day_id
            || mark.certified_at_tick() > self.local_tick()
            || mark.valid_until_tick() < self.local_tick()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark is not valid for the current live day and tick",
            ));
        }
        let quote = self.commodity_quote_from_evidence(contract.commodity(), evidence, false)?;
        if quote.game_day() != mark.game_day()
            || quote.tick() != mark.certified_at_tick()
            || quote.source_hash() != mark.source_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark source does not match the committed quote evidence",
            ));
        }
        let command = CommodityMarkToMarketCommandV1::new(self.day_id, self.local_tick(), mark)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut candidate = self.clone();
        let outcome = candidate
            .commodity_contract_book
            .mark_to_market(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        Ok((candidate, outcome))
    }

    fn prepare_commodity_expiry_candidate(
        &self,
        client_request_id: &str,
        contract: &CommodityContractV1,
        final_mark: &CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(Self, LiveCommodityExpiryOutcomeV1), LiveRuntimeError> {
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        if self.day_id < contract.expiry_game_day() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity contract has not reached its expiry day",
            ));
        }
        let mut candidate = self.clone();
        let mut accounts = candidate
            .commodity_contract_book
            .positions()
            .values()
            .filter(|position| position.contract() == contract)
            .map(|position| position.account_id().to_owned())
            .collect::<BTreeSet<_>>();
        let mut existing = candidate
            .commodity_contract_book
            .expiries()
            .values()
            .filter(|settlement| settlement.contract() == contract)
            .cloned()
            .collect::<Vec<_>>();
        existing.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        if accounts.is_empty() {
            if existing.is_empty() {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "commodity expiry has no remaining position",
                ));
            }
            for settlement in &existing {
                let request_id = stable_id(
                    "commodity-expire",
                    &[
                        &client_request_id,
                        settlement.account_id(),
                        contract.contract_instrument_id(),
                    ],
                );
                let command = CommodityExpireToCashCommandV1::new(
                    request_id,
                    settlement.account_id().to_owned(),
                    contract.clone(),
                    settlement.game_day(),
                    final_mark.certified_at_tick(),
                    final_mark.clone(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                let replay = candidate
                    .commodity_contract_book
                    .expire_to_cash(&command)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                if replay.status() != CommodityMutationStatusV1::Replayed {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "commodity expiry replay did not match its existing settlement",
                    ));
                }
                for intent in settlement.intents() {
                    self.validate_existing_commodity_intent_ledger(intent)?;
                }
            }
            return Ok((
                candidate,
                LiveCommodityExpiryOutcomeV1 {
                    status: CommodityMutationStatusV1::Replayed,
                    settlements: existing,
                },
            ));
        }
        if !existing.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "commodity expiry has both settled records and remaining positions",
            ));
        }

        self.validate_commodity_market_evidence(evidence)?;
        if final_mark.contract() != contract
            || final_mark.game_day() != contract.expiry_game_day()
            || final_mark.certified_at_tick() > self.local_tick()
            || final_mark.valid_until_tick() < self.local_tick()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity final mark is not the certified expiry mark",
            ));
        }
        let quote = self.commodity_quote_from_evidence(contract.commodity(), evidence, false)?;
        if quote.game_day() != final_mark.game_day()
            || quote.tick() != final_mark.certified_at_tick()
            || quote.source_hash() != final_mark.source_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity final mark source does not match the committed quote evidence",
            ));
        }

        let mut settlements = Vec::with_capacity(accounts.len());
        for account_id in std::mem::take(&mut accounts) {
            let request_id = stable_id(
                "commodity-expire",
                &[
                    &client_request_id,
                    &account_id,
                    contract.contract_instrument_id(),
                ],
            );
            let command = CommodityExpireToCashCommandV1::new(
                request_id,
                account_id,
                contract.clone(),
                self.day_id,
                final_mark.certified_at_tick(),
                final_mark.clone(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let outcome = candidate
                .commodity_contract_book
                .expire_to_cash(&command)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            if outcome.status() != CommodityMutationStatusV1::Applied {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "commodity expiry unexpectedly replayed before owner publication",
                ));
            }
            settlements.push(outcome.settlement().clone());
        }
        for settlement in &settlements {
            for intent in settlement.intents() {
                candidate.commit_commodity_intent(intent, CommodityMutationStatusV1::Applied)?;
            }
        }
        Ok((
            candidate,
            LiveCommodityExpiryOutcomeV1 {
                status: CommodityMutationStatusV1::Applied,
                settlements,
            },
        ))
    }

    fn resolve_commodity_open(
        &self,
        commodity: &CommodityKeyV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<ResolvedCommodityOpenV1, LiveRuntimeError> {
        if quantity.units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity quantity must be positive",
            ));
        }
        self.validate_commodity_market_evidence(evidence)?;
        let record = evidence
            .catalog
            .catalog()
            .registry()
            .record(commodity)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    commodity.canonical_key(),
                )
            })?;
        if record.state() != CommodityListingStateV1::Listed {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("commodity {} is not listed", commodity.canonical_key()),
            ));
        }
        let (contract_policy, margin_policy) = self.commodity_open_policies()?;
        let contract = contract_policy
            .current_contract(commodity, self.day_id)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if !contract.allows_new_position(self.day_id) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity current contract no longer allows new positions",
            ));
        }
        let quote = self.commodity_quote_from_evidence(commodity, evidence, true)?;
        let price = quote.ask().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote has no executable ask",
            )
        })?;
        if price.raw() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity ask must be positive",
            ));
        }
        let notional = commodity_notional(price, quantity, contract.multiplier_units())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let margin = margin_policy
            .initial_margin(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if margin.minor_units() != notional.minor_units() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "commodity opening margin must equal the full notional",
            ));
        }
        Ok(ResolvedCommodityOpenV1 {
            contract_policy,
            margin_policy,
            contract,
            quantity,
            price,
            fee,
        })
    }

    fn commodity_close_command(
        &self,
        client_request_id: String,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityCloseCommandV1, LiveRuntimeError> {
        if quantity.units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity close quantity must be positive",
            ));
        }
        let quote = self.commodity_quote_from_evidence(contract.commodity(), evidence, true)?;
        let price = quote.bid().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote has no executable bid",
            )
        })?;
        if price.raw() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity bid must be positive",
            ));
        }
        let notional = commodity_notional(price, quantity, contract.multiplier_units())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        CommodityCloseCommandV1::new(
            client_request_id,
            account_id.to_owned(),
            contract.clone(),
            side,
            quantity,
            price,
            self.day_id,
            fee,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    fn commodity_open_command(
        &self,
        client_request_id: String,
        account_id: &str,
        resolved: &ResolvedCommodityOpenV1,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<CommodityOpenCommandV1, LiveRuntimeError> {
        let margin_reservation_id = stable_id(
            "commodity-margin",
            &[
                account_id,
                &client_request_id,
                evidence.expected_catalog_state_hash,
                evidence.expected_quote_state_hash,
            ],
        );
        CommodityOpenCommandV1::new(
            client_request_id,
            account_id.to_owned(),
            resolved.contract.clone(),
            CommodityPositionSideV1::Long,
            resolved.quantity,
            resolved.price,
            self.day_id,
            resolved.fee,
            margin_reservation_id,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }

    fn commodity_open_policies(
        &self,
    ) -> Result<(CommodityContractPolicyV1, CommodityMarginPolicyV1), LiveRuntimeError> {
        let default_contract = CommodityContractPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let default_margin = CommodityMarginPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if self.commodity_contract_book_is_pristine()
            && self.commodity_contract_policy == default_contract
            && self.commodity_margin_policy == default_margin
        {
            let margin_policy = CommodityMarginPolicyV1::new(
                COMMODITY_FULL_CASH_MARGIN_POLICY_ID.to_owned(),
                RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR).map_err(|error| {
                    child(LiveRuntimeErrorCode::InvalidConfig, error.to_string())
                })?,
                RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR).map_err(|error| {
                    child(LiveRuntimeErrorCode::InvalidConfig, error.to_string())
                })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            let contract_policy = CommodityContractPolicyV1::new(
                COMMODITY_FULL_CASH_CONTRACT_POLICY_ID.to_owned(),
                default_contract.cycle_game_days(),
                default_contract.settlement_window_game_days(),
                default_contract.multiplier_units(),
                margin_policy.policy_id().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            return Ok((contract_policy, margin_policy));
        }
        if self.commodity_margin_policy.initial_margin_ppm().ppm() != RATE_PPM_UNIT_DENOMINATOR
            || self.commodity_contract_policy.margin_policy_id()
                != self.commodity_margin_policy.policy_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "commodity opening requires a frozen 100% cash margin policy",
            ));
        }
        Ok((
            self.commodity_contract_policy.clone(),
            self.commodity_margin_policy.clone(),
        ))
    }

    fn commodity_contract_book_is_pristine(&self) -> bool {
        let book = &self.commodity_contract_book;
        book.positions().is_empty()
            && book.intents().is_empty()
            && book.receipts().is_empty()
            && book.marks().is_empty()
            && book.expiries().is_empty()
            && book.next_open_sequence() == 1
            && book.current_game_day() == 0
    }

    fn unique_commodity_preview_request_id(
        &self,
        account_id: &str,
        kind: CommodityCashflowKindV1,
    ) -> String {
        let receipts = self.commodity_contract_book.receipts();
        for sequence in 0..=receipts.len() {
            let candidate = format!("commodity-preview-{sequence}");
            if !receipts.values().any(|receipt| {
                receipt.account_id() == account_id
                    && receipt.kind() == kind
                    && receipt.client_request_id() == candidate
            }) {
                return candidate;
            }
        }
        format!("commodity-preview-{}", receipts.len().saturating_add(1))
    }

    fn commodity_trade_preview(
        &self,
        account_id: &str,
        intent: &CommodityCashflowIntentV1,
        contract: &CommodityContractV1,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        let notional = commodity_notional(
            intent.price(),
            intent.quantity(),
            contract.multiplier_units(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let net_free_cash_change = intent
            .cash_delta()
            .checked_sub(intent.margin_delta())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        let required_cash = if net_free_cash_change.is_negative() {
            Money::from_minor_units(
                net_free_cash_change
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "commodity preview cash requirement overflow",
                        )
                    })?,
            )
        } else {
            Money::zero()
        };
        Ok(CommodityTradePreviewV1 {
            kind: intent.kind(),
            account_id: account_id.to_owned(),
            contract: contract.clone(),
            side: intent.side(),
            quantity: intent.quantity(),
            price: intent.price(),
            notional,
            fee: intent.fee(),
            margin_delta: intent.margin_delta(),
            realized_pnl: intent.realized_pnl(),
            cash_delta: intent.cash_delta(),
            available_cash: self.cash_balance(account_id)?,
            required_cash,
        })
    }

    fn validate_commodity_market_evidence(
        &self,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        if evidence.catalog.state_hash() != evidence.expected_catalog_state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity product catalog state hash does not match the committed evidence",
            ));
        }
        if evidence.quotes.registry().state_hash() != evidence.expected_quote_state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote state hash does not match the committed evidence",
            ));
        }
        Ok(())
    }

    fn commodity_quote_from_evidence(
        &self,
        commodity: &CommodityKeyV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        require_current: bool,
    ) -> Result<CommodityQuoteV1, LiveRuntimeError> {
        self.validate_commodity_market_evidence(evidence)?;
        let quote = evidence
            .quotes
            .registry()
            .quote(commodity)
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    commodity.canonical_key(),
                )
            })?;
        if require_current && (quote.game_day() != self.day_id || quote.tick() != self.local_tick())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote day or tick does not match the live runtime",
            ));
        }
        Ok(quote)
    }

    fn commit_commodity_intent(
        &mut self,
        intent: &CommodityCashflowIntentV1,
        book_status: CommodityMutationStatusV1,
    ) -> Result<CommitResult, LiveRuntimeError> {
        let plan = commodity_cashflow_transaction(intent)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let ledger_result = self
            .accounts
            .commit_ledger_transaction(plan.transaction().clone())
            .map_err(|error| {
                let code = if error.code() == LedgerErrorCode::NegativeCashSubaccount {
                    LiveRuntimeErrorCode::InsufficientCash
                } else {
                    LiveRuntimeErrorCode::LedgerRejected
                };
                child(code, error)
            })?;
        match (book_status, ledger_result) {
            (CommodityMutationStatusV1::Applied, CommitResult::Committed)
            | (CommodityMutationStatusV1::Replayed, CommitResult::Replayed) => Ok(ledger_result),
            _ => Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "commodity book and ledger replay status disagree",
            )),
        }
    }

    fn validate_existing_commodity_intent_ledger(
        &self,
        intent: &CommodityCashflowIntentV1,
    ) -> Result<(), LiveRuntimeError> {
        let plan = commodity_cashflow_transaction(intent)
            .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        let existing = self
            .accounts
            .ledger()
            .find_committed_transaction(intent.account_id(), plan.transaction().transaction_id())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "existing commodity expiry intent has no committed ledger transaction",
                )
            })?;
        if existing != plan.transaction() {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "existing commodity expiry ledger transaction differs from its intent",
            ));
        }
        Ok(())
    }

    fn publish_commodity_candidate(&mut self, candidate: Self) -> Result<(), LiveRuntimeError> {
        candidate.validate_state()?;
        *self = candidate;
        Ok(())
    }

    /// 使用自由现金偿还无担保债务。
    ///
    /// 交易只减少 `DEBT` 与 `CASH_FREE`，不会自动修改借款或借券合同。
    pub fn repay_debt(
        &mut self,
        account_id: &str,
        amount: Money,
        idempotency_key: &str,
    ) -> Result<DebtRepaymentResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        if amount.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "debt repayment amount must be positive",
            ));
        }
        let transaction_id = stable_id("debt-repayment", &[account_id, idempotency_key]);
        if let Some(existing) = self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .cloned()
        {
            let expected = Self::build_debt_repayment_transaction(
                account_id,
                amount,
                idempotency_key,
                existing.tick(),
            )?;
            if existing != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "debt repayment replay differs",
                ));
            }
            self.validate_state()?;
            return Ok(DebtRepaymentResultV1 {
                status: DebtRepaymentStatusV1::Replayed,
                transaction_id,
                amount,
                outstanding_debt: self.debt_balance(account_id)?,
                cash_free: self.cash_balance(account_id)?,
            });
        }
        let outstanding = self.debt_balance(account_id)?;
        if amount > outstanding {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "debt repayment exceeds outstanding debt",
            ));
        }
        if amount > self.cash_balance(account_id)? {
            return Err(failure(
                LiveRuntimeErrorCode::InsufficientCash,
                "debt repayment exceeds free cash",
            ));
        }
        let mut candidate = self.clone();
        let transaction = Self::build_debt_repayment_transaction(
            account_id,
            amount,
            idempotency_key,
            candidate.tick,
        )?;
        candidate
            .accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        candidate.validate_state()?;
        *self = candidate;
        Ok(DebtRepaymentResultV1 {
            status: DebtRepaymentStatusV1::Applied,
            transaction_id,
            amount,
            outstanding_debt: self.debt_balance(account_id)?,
            cash_free: self.cash_balance(account_id)?,
        })
    }

    fn debt_balance(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        let balance = self
            .accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::Debt);
        balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
    }

    fn build_debt_repayment_transaction(
        account_id: &str,
        amount: Money,
        idempotency_key: &str,
        tick: u64,
    ) -> Result<LedgerTransaction, LiveRuntimeError> {
        LedgerTransaction::new(
            stable_id("debt-repayment", &[account_id, idempotency_key]),
            account_id.to_owned(),
            stable_token("live-debt-repayment", &[account_id, idempotency_key]),
            tick,
            LedgerTransactionKind::DebtRepayment,
            LedgerStatus::Committed,
            Some(stable_id(
                "debt-repayment-event",
                &[account_id, idempotency_key],
            )),
            Some(format!(
                "sector_bourse.debt-repayment/{account_id}/{idempotency_key}"
            )),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::Debt, amount)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::CashFree, amount)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }

    fn accrue_debt_interest(
        &mut self,
        account_id: &str,
        game_day: u64,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id("debt-interest", &[account_id, &game_day.to_string()]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let principal = self.debt_balance(account_id)?;
        let interest_minor = mul_div_ceiling(
            principal.minor_units(),
            DEBT_DAILY_INTEREST_BPS,
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if interest_minor <= 0 {
            return Ok(());
        }
        let interest = Money::from_minor_units(interest_minor);
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-debt-interest", &[account_id, &day]),
            self.tick,
            LedgerTransactionKind::InterestAccrual,
            LedgerStatus::Committed,
            Some(stable_id("debt-interest-event", &[account_id, &day])),
            Some(format!(
                "sector_bourse.debt-interest/{account_id}/{game_day}"
            )),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::InterestExpense, interest)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::InterestPayable, interest)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok(())
    }

    fn settle_interest_payable(
        &mut self,
        account_id: &str,
        game_day: u64,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id("interest-settlement", &[account_id, &game_day.to_string()]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let balance = projection.balance_of(AccountCode::InterestPayable);
        let payable = balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if payable.minor_units() <= 0 {
            return Ok(());
        }
        let split = self.certified_obligation_payment_split(account_id, payable)?;
        let cash_paid = split.cash_paid;
        let loan_drawn = split.loan_drawn;
        let debt_rolled = split.debt_rolled;
        let mut postings = Vec::with_capacity(4);
        postings.push(
            LedgerPosting::debit_posting(AccountCode::InterestPayable, payable)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
        if cash_paid.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, cash_paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if loan_drawn.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::MarginLoan, loan_drawn)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if debt_rolled.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::Debt, debt_rolled)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-interest-settlement", &[account_id, &day]),
            self.tick,
            LedgerTransactionKind::ObligationPayment,
            LedgerStatus::Committed,
            Some(stable_id("interest-settlement-event", &[account_id, &day])),
            Some(format!(
                "sector_bourse.interest-settlement/{account_id}/{game_day}"
            )),
            None,
            None,
            postings,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok(())
    }

    fn certified_obligation_payment_split(
        &self,
        account_id: &str,
        payable: Money,
    ) -> Result<ObligationPaymentSplitV1, LiveRuntimeError> {
        if payable.is_negative() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "obligation payment amount must be non-negative",
            ));
        }
        let cash_free = self.cash_balance(account_id)?;
        let cash_paid = Money::from_minor_units(cash_free.minor_units().min(payable.minor_units()));
        let shortfall = payable
            .checked_sub(cash_paid)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if shortfall.minor_units() == 0 {
            return Ok(ObligationPaymentSplitV1 {
                cash_paid,
                loan_drawn: Money::zero(),
                debt_rolled: Money::zero(),
            });
        }
        let certified_capacity = self.certified_loan_capacity(account_id)?;
        let loan_drawn = Money::from_minor_units(
            shortfall
                .minor_units()
                .min(certified_capacity.minor_units()),
        );
        let debt_rolled = shortfall
            .checked_sub(loan_drawn)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        Ok(ObligationPaymentSplitV1 {
            cash_paid,
            loan_drawn,
            debt_rolled,
        })
    }

    /// 读取当前账户风险快照中的认证融资容量；不可用风险证据不能凭空产生借款。
    fn certified_loan_capacity(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        Ok(match self.stock_risk_result(account_id)? {
            StockRiskResultV1::Available(snapshot) => {
                Money::from_minor_units(snapshot.available_margin().minor_units().max(0))
            }
            StockRiskResultV1::Unavailable(_) => Money::zero(),
        })
    }

    /// 执行一次全量 NPC 股票终止结算。
    ///
    /// 账本交易和持仓移除先在隔离候选上完成全部校验，随后一次性替换运行时 owner。
    /// 任一步骤失败时当前运行时保持不变；相同命令和相同经济条款会从账本证据返回稳定重放回执。
    pub fn settle_termination(
        &mut self,
        command: &LiveTerminationSettlementCommandV1,
    ) -> Result<LiveTerminationSettlementReceiptV1, LiveRuntimeError> {
        let loan_capacity = self.certified_loan_capacity(command.settlement().account_id())?;
        let execution = execute_termination_cash_settlement_with_loan_capacity(
            command,
            self.generation_id,
            self.day_id,
            self.tick,
            self.accounts.ledger(),
            self.accounts.positions(),
            self.accounts.orders(),
            &self.termination_receipts,
            loan_capacity,
        )?;
        let mut candidate = self.clone();
        candidate
            .accounts
            .replace_ledger_and_positions(execution.ledger().clone(), execution.positions())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("termination owner replacement failed: {error}"),
                )
            })?;
        candidate.termination_receipts = execution.receipts().clone();
        candidate.validate_state()?;
        let receipt = execution.receipt().clone();
        *self = candidate;
        Ok(receipt)
    }

    /// 按账户和幂等键读取已持久化终止回执。
    ///
    /// 该操作不推进状态或 mutation sequence。缺少回执时返回 `None`；记录属于其他账户时
    /// 返回 generation/identity 错误，不能通过跨账户查询获得终止证据。
    pub fn termination_receipt_by_idempotency_key(
        &self,
        account_id: &str,
        idempotency_key: &str,
    ) -> Result<Option<LiveTerminationSettlementReceiptV1>, LiveRuntimeError> {
        self.require_account(account_id)?;
        let key = require_identifier(idempotency_key.to_owned(), "idempotencyKey", 256)?;
        let Some(record) = self.termination_receipts.by_idempotency_key(&key) else {
            return Ok(None);
        };
        if record.command().settlement().account_id() != account_id {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "termination receipt belongs to another account",
            ));
        }
        Ok(Some(record.read_receipt()))
    }

    /// 按账户和交易 ID 读取已持久化终止回执。
    pub fn termination_receipt_by_transaction_id(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Result<Option<LiveTerminationSettlementReceiptV1>, LiveRuntimeError> {
        self.require_account(account_id)?;
        let transaction_id = require_identifier(transaction_id.to_owned(), "transactionId", 128)?;
        let Some(record) = self.termination_receipts.by_transaction_id(&transaction_id) else {
            return Ok(None);
        };
        if record.command().settlement().account_id() != account_id {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "termination receipt belongs to another account",
            ));
        }
        Ok(Some(record.read_receipt()))
    }

    /// 返回账户账本分区的已提交交易版本。
    pub fn ledger_partition_version(&self, account_id: &str) -> Result<u64, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self.accounts.ledger().current_version(account_id).value())
    }

    /// 返回账户最近的已提交账本交易，按规范时间从新到旧排列。
    ///
    /// 查询直接读取账户有序索引，不捕获完整账本快照；limit 由 ABI 层固定为有界值。
    pub fn recent_ledger_transactions(
        &self,
        account_id: &str,
        limit: usize,
    ) -> Result<Vec<&LedgerTransaction>, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self
            .accounts
            .ledger()
            .recent_committed_transactions(account_id, limit))
    }

    /// 返回账户账本分区的规范小写 SHA-256。
    pub fn ledger_partition_hash(&self, account_id: &str) -> Result<String, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self.accounts.ledger().ledger_hash(account_id))
    }

    /// 从已提交账本分录返回账户已实现 PnL。
    pub fn realized_pnl(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        let snapshot = self
            .accounts
            .ledger()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let mut total = Money::zero();
        if let Some(transactions) = snapshot.transactions_by_account().get(account_id) {
            for transaction in transactions {
                for posting in transaction.postings() {
                    if posting.account_code() == AccountCode::RealizedPnl {
                        let delta = posting
                            .credit_amount()
                            .checked_sub(posting.debit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                        total = total
                            .checked_add(delta)
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                }
            }
        }
        Ok(total)
    }

    /// 返回一个账户在指定标的上的已提交多头单位。
    pub fn position_quantity(
        &self,
        account_id: &str,
        instrument_id: &str,
    ) -> Result<u64, LiveRuntimeError> {
        self.require_account(account_id)?;
        self.require_instrument(instrument_id)?;
        total_position_units(self.accounts.positions().lots(account_id), instrument_id)
    }

    /// 预览 MARKET 或 LIMIT 买卖订单，不修改运行状态。
    pub fn preview(
        &self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<LiveOrderPreviewV1, LiveRuntimeError> {
        Ok(self
            .plan_submission(command, true, ReservationIntentV1::Cash, true)?
            .preview)
    }

    /// 预览一个最多 2 倍杠杆的保证金多头 MARKET 或 LIMIT 订单。
    pub fn preview_margin_long(
        &self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        if command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "margin-long preview requires BUY",
            ));
        }
        let plan = self.plan_submission(command, true, ReservationIntentV1::MarginLong, true)?;
        Ok((plan.preview, plan.reservation))
    }

    /// 预览一笔股票空头开仓，不预留借券额度、不冻结现金、不创建订单。
    ///
    /// 结果把当前 bid、借券池未占用供应、订单费用、受限担保、估算初始/维持保证金和当前风险
    /// 容量组合成同一张票据。`canOpen=false` 时，`reasonCode` 说明最小阻断原因；限价未穿越
    /// 只通过 `limitSatisfied=false` 表达，不阻断挂单。
    pub fn preview_open_short(
        &self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<LiveShortPreviewV1, LiveRuntimeError> {
        if command.side() != OrderSide::Sell {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short preview requires SELL",
            ));
        }
        if !matches!(command.order_type(), OrderType::Market | OrderType::Limit) {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short preview accepts MARKET and LIMIT only",
            ));
        }
        if command.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "short preview generation differs from runtime",
            ));
        }
        self.require_account(command.account_id())?;
        let quote = self.require_current_instrument(command.instrument_id())?;
        let circuit_access = self.current_circuit_breaker_access(command.instrument_id())?;
        let allowed = match command.order_type() {
            OrderType::Market => circuit_access.allow_market_open,
            OrderType::Limit => circuit_access.allow_limit_open,
            OrderType::BasicStop => false,
        };
        if !allowed {
            return Err(failure(
                LiveRuntimeErrorCode::CircuitBreakerBlocked,
                format!(
                    "circuit breaker does not allow {} short risk on {}",
                    command.order_type().persisted_name(),
                    command.instrument_id()
                ),
            ));
        }
        let reference_price = match command.order_type() {
            OrderType::Market => quote.bid(),
            OrderType::Limit => command.limit_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "LIMIT short preview is missing its limit price",
                )
            })?,
            OrderType::BasicStop => {
                return Err(failure(
                    LiveRuntimeErrorCode::UnsupportedOrderType,
                    "BASIC_STOP is outside short preview",
                ));
            }
        };
        let expected_fill_price = quote.bid();
        let limit_satisfied = match command.order_type() {
            OrderType::Market => true,
            OrderType::Limit => quote.bid() >= reference_price,
            OrderType::BasicStop => false,
        };
        let gross_proceeds = checked_notional(expected_fill_price, command.requested_quantity())?;
        let estimated_order_fee = self
            .reservation_policy
            .fee_for(gross_proceeds)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let cash_free = self.cash_balance(command.account_id())?;
        let pool = self
            .stock_borrow_pools()
            .values()
            .find(|pool| pool.instrument_id() == command.instrument_id());
        let available_borrow_units = pool
            .map(|value| value.unencumbered_quantity().units())
            .unwrap_or(0);
        let borrow_pool_id = pool.map(|value| value.pool_id().to_owned());
        let borrow_pool_state_hash = match pool {
            Some(value) => Some(
                StockBorrowPoolSnapshotV1::new(value.clone())
                    .map_err(|error| {
                        child(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string())
                    })?
                    .state_hash()
                    .to_owned(),
            ),
            None => None,
        };
        let borrow_daily_fee_rate_bps = pool.map(|value| value.daily_fee_rate().minor_units());
        let estimated_daily_borrow_fee = match borrow_daily_fee_rate_bps {
            Some(rate) => rate_amount_bps(gross_proceeds, rate)?,
            None => Money::zero(),
        };
        let risk_policy = StockRiskPolicyV1::current_retail_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("short risk policy is invalid: {error}"),
            )
        })?;
        let estimated_initial_margin =
            rate_amount_ppm(gross_proceeds, risk_policy.initial_margin_rate().ppm())?;
        let estimated_maintenance_margin =
            rate_amount_ppm(gross_proceeds, risk_policy.maintenance_margin_rate().ppm())?;
        let (risk_status, risk_reason_code, risk_capacity_ok) = match self
            .stock_risk_result(command.account_id())?
        {
            StockRiskResultV1::Available(snapshot) => (
                Some(snapshot.status().as_str()),
                None,
                snapshot.can_open_risk() && snapshot.available_margin() >= estimated_initial_margin,
            ),
            StockRiskResultV1::Unavailable(reason) => (None, Some(reason.as_str()), false),
        };
        let reason_code = if pool.is_none() {
            Some("NO_BORROW_POOL")
        } else if available_borrow_units < command.requested_quantity().units() {
            Some("INSUFFICIENT_BORROW")
        } else if estimated_order_fee > cash_free {
            Some("INSUFFICIENT_CASH")
        } else if !risk_capacity_ok {
            Some(risk_reason_code.unwrap_or("INSUFFICIENT_RISK_CAPACITY"))
        } else {
            None
        };
        let order_number = self
            .accounts
            .orders()
            .snapshot()
            .next_order_numbers()
            .get(command.account_id())
            .copied()
            .unwrap_or(1);
        Ok(LiveShortPreviewV1 {
            order_id: format!("ord-{}-{order_number}", command.account_id()),
            account_id: command.account_id().to_owned(),
            instrument_id: command.instrument_id().to_owned(),
            generation_id: self.generation_id,
            day_id: self.day_id,
            tick: self.tick,
            order_type: command.order_type(),
            requested_quantity: command.requested_quantity(),
            limit_price: command.limit_price(),
            reference_price,
            expected_fill_price,
            limit_satisfied,
            gross_proceeds,
            estimated_order_fee,
            borrow_pool_id,
            borrow_pool_state_hash,
            borrow_daily_fee_rate_bps,
            estimated_daily_borrow_fee,
            available_borrow_units,
            cash_free,
            estimated_initial_margin,
            estimated_maintenance_margin,
            risk_policy_id: risk_policy.policy_id().to_owned(),
            risk_policy_hash: risk_policy.policy_hash().to_owned(),
            risk_status,
            risk_reason_code,
            can_open: reason_code.is_none(),
            reason_code,
        })
    }

    /// 返回预览以及提交时将采用的精确预占计划。
    pub fn preview_with_reservation(
        &self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        let plan = self.plan_submission(command, true, ReservationIntentV1::Cash, true)?;
        Ok((plan.preview, plan.reservation))
    }

    /// 返回股票空头买入回补的预览与精确预占计划。
    pub fn preview_close_short(
        &self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        let plan = self.plan_submission(command, true, ReservationIntentV1::CloseShort, true)?;
        Ok((plan.preview, plan.reservation))
    }

    /// 提交基础 MARKET 或 LIMIT 现金买卖订单。
    pub fn submit(
        &mut self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        self.submit_inner(command, ReservationIntentV1::Cash)
    }

    /// 提交一个保证金多头订单；失败不会发布订单、账本或 margin registry 半状态。
    pub fn submit_margin_long(
        &mut self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::MarginLong)?;
        *self = candidate;
        Ok(result)
    }

    /// 提交一笔股票空头开仓委托，只预占借券额度和订单；成交与空头批次由后续 tick 路径处理。
    ///
    /// 失败不会发布订单、借券池、风险容量或账本半状态。该入口在成交路径完成前不会把订单视为
    /// 已成交，玩家 UI 必须保持明确等待状态。
    pub fn submit_open_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::Short)?;
        *self = candidate;
        Ok(result)
    }

    /// 提交一笔买入回补空头委托，现金和空头数量同时预占。
    pub fn submit_close_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::CloseShort)?;
        *self = candidate;
        Ok(result)
    }

    fn submit_inner(
        &mut self,
        command: &OrderSubmissionCommandV1,
        intent: ReservationIntentV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        if intent == ReservationIntentV1::MarginLong && command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "margin-long submission requires BUY",
            ));
        }
        if intent == ReservationIntentV1::Short && command.side() != OrderSide::Sell {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short submission requires SELL",
            ));
        }
        if intent == ReservationIntentV1::CloseShort && command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short-cover submission requires BUY",
            ));
        }
        if command.generation_id() != self.generation_id {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let existing = self
            .accounts
            .orders()
            .submission(command.account_id(), command.idempotency_key())
            .cloned();
        if let Some(ref existing) = existing {
            if existing.command() != command {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            let order = self
                .accounts
                .orders()
                .order(existing.account_id(), existing.order_id())
                .cloned()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission evidence exists without its order",
                    )
                })?;
            let reservation = self.reservation_for_order(&order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "submission replay is missing its reservation",
                )
            })?;
            if reservation.kind() != intent.expected_kind(command.side()) {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            self.verify_submission_replay(command, &order, &reservation)?;
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        } else if command.created_moment() != self.tick {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let plan = match self.plan_submission(command, true, intent, true) {
            Ok(plan) => plan,
            Err(error)
                if matches!(
                    error.code(),
                    LiveRuntimeErrorCode::InsufficientCash
                        | LiveRuntimeErrorCode::InsufficientBorrow
                        | LiveRuntimeErrorCode::InsufficientPosition
                        | LiveRuntimeErrorCode::CircuitBreakerBlocked
                ) =>
            {
                let reason = match error.code() {
                    LiveRuntimeErrorCode::InsufficientCash => OrderReasonCode::InsufficientCash,
                    LiveRuntimeErrorCode::InsufficientBorrow => {
                        OrderReasonCode::ReservationRejected
                    }
                    LiveRuntimeErrorCode::InsufficientPosition => {
                        OrderReasonCode::InsufficientPosition
                    }
                    LiveRuntimeErrorCode::CircuitBreakerBlocked => {
                        OrderReasonCode::InstrumentSuspended
                    }
                    _ => unreachable!("guarded insufficient order error"),
                };
                return Ok(OrderResultV1::rejected(reason));
            }
            Err(error) => return Err(error),
        };
        let mut candidate = self.accounts.orders().clone();
        let result = match intent {
            ReservationIntentV1::Cash => candidate.submit(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::MarginLong => candidate.submit_margin_long(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::Short => candidate.submit_open_short(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::CloseShort => candidate.submit_close_short(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
        }
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if result.status() == OrderCommandStatus::Rejected {
            return Ok(result);
        }
        if result.status() != OrderCommandStatus::Accepted
            || result
                .order()
                .is_none_or(|order| order.order_id() != plan.order_id)
        {
            return Err(failure(
                LiveRuntimeErrorCode::OrderRejected,
                "order owner allocated an unexpected order identity",
            ));
        }
        if command.side() == OrderSide::Buy {
            let mut margin_candidate = self.margin_capacity.clone();
            if intent == ReservationIntentV1::MarginLong {
                let risk = self.stock_risk_result(command.account_id())?;
                let StockRiskResultV1::Available(snapshot) = risk else {
                    return Err(failure(
                        LiveRuntimeErrorCode::RiskUnavailable,
                        "margin-long submission requires available risk",
                    ));
                };
                let reserve = ReserveRequestV1::new(
                    plan.reservation.reservation_id().to_owned(),
                    plan.order_id.clone(),
                    command.instrument_id().to_owned(),
                    plan.reservation.margin_capacity_amount(),
                    i64::try_from(
                        self.accounts
                            .ledger()
                            .current_version(command.account_id())
                            .value(),
                    )
                    .map_err(|_| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "ledger version exceeds Java long",
                        )
                    })?,
                    i64::try_from(self.tick).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    stable_id(
                        "margin-reserve",
                        &[command.account_id(), command.idempotency_key()],
                    ),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .reserve(command.account_id(), &reserve, snapshot.as_ref())
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let reserved_cash = plan
                .reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() == 0 {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
            } else {
                let transaction = reservation_transaction(command, &plan.reservation)?;
                let request = AtomicTransactionRequest::new(
                    transaction,
                    self.generation_id,
                    self.accounts.ledger().current_version(command.account_id()),
                );
                let publication = self.accounts.publish_order_owner_atomically(
                    request,
                    self.generation_id,
                    candidate,
                );
                match publication.status() {
                    AtomicPublicationStatus::Committed => {
                        self.margin_capacity = margin_candidate;
                    }
                    AtomicPublicationStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            publication.error().map_or_else(
                                || "ledger rejected reservation".to_owned(),
                                ToString::to_string,
                            ),
                        ));
                    }
                    AtomicPublicationStatus::RecoveryRequired => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            publication
                                .recovery_evidence()
                                .unwrap_or("atomic order publication rollback failed"),
                        ));
                    }
                    AtomicPublicationStatus::Replayed => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "ledger reservation replayed before the order owner was published",
                        ));
                    }
                }
            }
        } else if intent == ReservationIntentV1::Short {
            let risk = self.stock_risk_result(command.account_id())?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "short submission requires available risk",
                ));
            };
            let mut margin_candidate = self.margin_capacity.clone();
            let reserve = ReserveRequestV1::new(
                plan.reservation.reservation_id().to_owned(),
                plan.order_id.clone(),
                command.instrument_id().to_owned(),
                plan.reservation.margin_capacity_amount(),
                i64::try_from(
                    self.accounts
                        .ledger()
                        .current_version(command.account_id())
                        .value(),
                )
                .map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "ledger version exceeds Java long",
                    )
                })?,
                i64::try_from(self.tick).map_err(|_| {
                    failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                })?,
                stable_id(
                    "short-margin-reserve",
                    &[command.account_id(), command.idempotency_key()],
                ),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            margin_candidate
                .reserve(command.account_id(), &reserve, snapshot.as_ref())
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut borrow_candidate = self.stock_borrow_pools.clone();
            let pool_id = borrow_candidate
                .values()
                .find(|pool| pool.instrument_id() == command.instrument_id())
                .map(|pool| pool.pool_id().to_owned())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InsufficientBorrow,
                        "short submission borrow pool disappeared",
                    )
                })?;
            borrow_candidate
                .get_mut(&pool_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InsufficientBorrow,
                        "short submission borrow pool is unavailable",
                    )
                })?
                .reserve(
                    plan.reservation.reservation_id().to_owned(),
                    plan.reservation.reserved_quantity(),
                    i64::try_from(self.tick).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let reserved_cash = plan
                .reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() == 0 {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
                self.stock_borrow_pools = borrow_candidate;
            } else {
                let transaction = reservation_transaction(command, &plan.reservation)?;
                let request = AtomicTransactionRequest::new(
                    transaction,
                    self.generation_id,
                    self.accounts.ledger().current_version(command.account_id()),
                );
                let publication = self.accounts.publish_order_owner_atomically(
                    request,
                    self.generation_id,
                    candidate,
                );
                match publication.status() {
                    AtomicPublicationStatus::Committed => {
                        self.margin_capacity = margin_candidate;
                        self.stock_borrow_pools = borrow_candidate;
                    }
                    AtomicPublicationStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            publication.error().map_or_else(
                                || "ledger rejected short reservation".to_owned(),
                                ToString::to_string,
                            ),
                        ));
                    }
                    AtomicPublicationStatus::RecoveryRequired => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            publication
                                .recovery_evidence()
                                .unwrap_or("atomic short publication rollback failed"),
                        ));
                    }
                    AtomicPublicationStatus::Replayed => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short fee reservation replayed before order publication",
                        ));
                    }
                }
            }
        } else {
            *self.accounts.orders_mut() = candidate;
        }
        Ok(result)
    }

    /// 撤销或过期现金订单，并原子释放对应的买入现金预占。
    pub fn cancel(
        &mut self,
        command: &OrderCancelCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.cancel_inner(command)?;
        *self = candidate;
        Ok(result)
    }

    fn cancel_inner(
        &mut self,
        command: &OrderCancelCommandV1,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        if command.generation_id() != self.generation_id {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let Some(order) = self
            .accounts
            .orders()
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        let matching_event = self
            .accounts
            .orders()
            .events(command.account_id(), command.order_id())
            .iter()
            .find(|event| {
                event.correlation_id() == command.idempotency_key()
                    && event.to_status() == command.target_status()
            })
            .is_some();
        if matching_event {
            let reservation = self.reservation_for_order(&order);
            if let Some(reservation) = reservation.as_ref().filter(|value| {
                matches!(
                    value.kind(),
                    ReservationKind::OpenCashBuy
                        | ReservationKind::OpenMarginLong
                        | ReservationKind::OpenShort
                        | ReservationKind::CloseShort
                )
            }) {
                if reservation
                    .total_cash_reservation()
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
                    .minor_units()
                    > 0
                    && !(fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                        && self
                            .accounts
                            .orders()
                            .snapshot()
                            .fills()
                            .iter()
                            .any(|fill| fill.command().order_id() == order.order_id()))
                {
                    let transaction = release_transaction(command, reservation)?;
                    let existing = self.accounts.ledger().find_committed_transaction(
                        command.account_id(),
                        transaction.transaction_id(),
                    );
                    if existing != Some(&transaction) {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "cancel replay is missing its ledger release transaction",
                        ));
                    }
                }
            }
            if let Some(reservation) = reservation
                .as_ref()
                .filter(|value| value.kind().is_margin_open())
            {
                let terminal = self
                    .margin_capacity
                    .journal(command.account_id())
                    .and_then(|journal| journal.entry(reservation.reservation_id()))
                    .is_some_and(|entry| !entry.is_held());
                if !terminal {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "cancel replay is missing its terminal margin-capacity entry",
                    ));
                }
            }
            if let Some(reservation) = reservation
                .as_ref()
                .filter(|value| value.kind().is_short_open())
            {
                let released = self
                    .stock_borrow_pools()
                    .values()
                    .find(|pool| pool.instrument_id() == reservation.instrument_id())
                    .is_some_and(|pool| pool.has_released_request(reservation.reservation_id()));
                if !released {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "cancel replay is missing its borrow reservation release",
                    ));
                }
            }
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        }
        if order.status().is_terminal() {
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        }
        if command.tick() != self.tick {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let reservation = self.reservation_for_order(&order);
        let mut candidate = self.accounts.orders().clone();
        let result = candidate
            .cancel(command)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if result.status() == OrderCommandStatus::Rejected {
            return Ok(result);
        }
        if !matches!(
            result.status(),
            OrderCommandStatus::Cancelled | OrderCommandStatus::Expired
        ) {
            return Ok(result);
        }
        let release = reservation.as_ref().filter(|value| {
            matches!(
                value.kind(),
                ReservationKind::OpenCashBuy
                    | ReservationKind::OpenMarginLong
                    | ReservationKind::OpenShort
                    | ReservationKind::CloseShort
            ) && value.state() == ReservationState::Held
        });
        if let Some(reservation) = release {
            let mut margin_candidate = self.margin_capacity.clone();
            if reservation.kind().is_margin_open() {
                let settle = SettleCommandV1::new(
                    reservation.reservation_id().to_owned(),
                    Money::zero(),
                    i64::try_from(command.tick()).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    command.idempotency_key().to_owned(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .settle(command.account_id(), &settle)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let mut borrow_candidate = self.stock_borrow_pools.clone();
            if reservation.kind().is_short_open() {
                let pool_id = borrow_candidate
                    .values()
                    .find(|pool| pool.instrument_id() == reservation.instrument_id())
                    .map(|pool| pool.pool_id().to_owned())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short cancel borrow pool is missing",
                        )
                    })?;
                borrow_candidate
                    .get_mut(&pool_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short cancel borrow pool is unavailable",
                        )
                    })?
                    .release(
                        command.idempotency_key().to_owned(),
                        reservation.reservation_id().to_owned(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let release_amount = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let reservation_already_released =
                fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                    && self
                        .accounts
                        .orders()
                        .snapshot()
                        .fills()
                        .iter()
                        .any(|fill| fill.command().order_id() == order.order_id());
            if release_amount.minor_units() == 0 || reservation_already_released {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
                self.stock_borrow_pools = borrow_candidate;
                return Ok(result);
            }
            let transaction = release_transaction(command, reservation)?;
            let request = AtomicTransactionRequest::new(
                transaction,
                self.generation_id,
                self.accounts.ledger().current_version(command.account_id()),
            );
            let publication = self.accounts.publish_order_owner_atomically(
                request,
                self.generation_id,
                candidate,
            );
            match publication.status() {
                AtomicPublicationStatus::Committed => {
                    self.margin_capacity = margin_candidate;
                    self.stock_borrow_pools = borrow_candidate;
                }
                AtomicPublicationStatus::Rejected => {
                    return Err(failure(
                        LiveRuntimeErrorCode::LedgerRejected,
                        publication.error().map_or_else(
                            || "ledger rejected release".to_owned(),
                            ToString::to_string,
                        ),
                    ));
                }
                AtomicPublicationStatus::RecoveryRequired => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        publication
                            .recovery_evidence()
                            .unwrap_or("atomic cancel publication rollback failed"),
                    ));
                }
                AtomicPublicationStatus::Replayed => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "ledger release replayed before the order owner was published",
                    ));
                }
            }
        } else {
            *self.accounts.orders_mut() = candidate;
        }
        Ok(result)
    }

    /// 推进一个 tick，执行符合条件订单，并在日切时过期 DAY 和 GTD 订单。
    ///
    /// 执行顺序固定为：强平生命周期、以当前已提交报价推进高级条件单、普通订单成交、
    /// 强平成交登记/人工风险确认/已确认强平批次、DAY 过期、借券日终、日切 GTD 扫描。
    /// 所有变更都发生在
    /// 恢复出的候选运行时上；任一账户的调度拒绝或硬失败都会保持当前运行时不变。
    pub fn advance_tick(
        &mut self,
        command: &LiveTickAdvanceCommandV1,
    ) -> Result<LiveTickAdvanceResultV1, LiveRuntimeError> {
        if let Some(receipt) = self.tick_receipts.get(command.request_id()) {
            return Ok(LiveTickAdvanceResultV1 {
                receipt: receipt.clone(),
                replayed: true,
            });
        }
        self.ensure_quotes_current()?;
        let mut candidate = self.mutation_candidate_without_tick_receipts();
        candidate.observe_official_close_quotes()?;
        let from_day = candidate.day_id;
        let from_tick = candidate.tick;
        candidate.reconcile_liquidation_lifecycle()?;
        let mut expired_order_ids = candidate.process_advanced_scheduler_tick()?;
        let fill_ids = sorted_evidence_ids(candidate.execute_eligible_orders()?);
        candidate.record_liquidation_plan_fills()?;
        candidate.observe_risk_confirmations()?;
        candidate.submit_confirmed_liquidation_batches()?;
        let next_tick = from_tick
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "tick advancement overflow"))?;
        let rollover = next_tick
            .checked_rem(u64::from(candidate.ticks_per_day))
            .is_some_and(|value| value == 0);
        if rollover {
            expired_order_ids.extend(candidate.expire_day_orders()?);
            candidate.settle_borrow_day_end()?;
            candidate
                .official_close_history
                .certify_day(from_day, candidate.ticks_per_day)
                .map_err(official_close_failure)?;
            candidate.day_id = candidate.day_id.checked_add(1).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "day advancement overflow")
            })?;
            candidate.day_consumed.clear();
            candidate.tick = next_tick;
            expired_order_ids.extend(candidate.process_advanced_scheduler_day_boundary()?);
        }
        candidate.tick = next_tick;
        candidate.tick_consumed.clear();
        let expired_order_ids = sorted_unique_evidence_ids(expired_order_ids);
        let receipt = LiveTickReceiptV1::new(
            command.request_id().to_owned(),
            from_day,
            from_tick,
            candidate.day_id,
            candidate.tick,
            fill_ids,
            expired_order_ids,
        )?;
        candidate.validate_state_after_advance(&receipt)?;
        self.quotes = candidate.quotes;
        self.accounts = candidate.accounts;
        self.margin_capacity = candidate.margin_capacity;
        self.stock_borrow_pools = candidate.stock_borrow_pools;
        self.short_position_books = candidate.short_position_books;
        self.risk_confirmation_states = candidate.risk_confirmation_states;
        self.circuit_breaker_states = candidate.circuit_breaker_states;
        self.liquidation_plans = candidate.liquidation_plans;
        self.official_close_history = candidate.official_close_history;
        self.day_id = candidate.day_id;
        self.tick = candidate.tick;
        self.tick_consumed = candidate.tick_consumed;
        self.day_consumed = candidate.day_consumed;
        self.tick_receipts
            .insert(receipt.request_id.clone(), receipt.clone());
        Ok(LiveTickAdvanceResultV1 {
            receipt,
            replayed: false,
        })
    }

    fn process_advanced_scheduler_tick(&mut self) -> Result<Vec<String>, LiveRuntimeError> {
        let active_streams = self.advanced_order_streams();
        if active_streams.is_empty() {
            return Ok(Vec::new());
        }
        let all_streams = self.all_market_streams();
        let total_streams = u64::try_from(all_streams.len()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "advanced scheduler stream count exceeds u64",
            )
        })?;
        if total_streams == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "advanced scheduler has an order but no market stream",
            ));
        }
        let stream_ordinals = all_streams
            .iter()
            .enumerate()
            .map(|(index, (account_id, instrument_id))| {
                let ordinal_index = index.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler stream ordinal overflow",
                    )
                })?;
                let ordinal = u64::try_from(ordinal_index).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler stream ordinal exceeds u64",
                    )
                })?;
                Ok(((account_id.clone(), instrument_id.clone()), ordinal))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let mut observations = Vec::with_capacity(active_streams.len());
        for (account_id, instrument_id) in active_streams {
            let ordinal = stream_ordinals
                .get(&(account_id.clone(), instrument_id.clone()))
                .copied()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "advanced order stream is outside the runtime registry",
                    )
                })?;
            let sequence = self
                .tick
                .checked_mul(total_streams)
                .and_then(|base| base.checked_add(ordinal))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler observation sequence overflow",
                    )
                })?;
            let quote = self.require_current_instrument(&instrument_id)?;
            let observation = MarketObservationV1::new(
                self.tick,
                quote.bid(),
                quote.ask(),
                quote.clean_mark().max(quote.ask()),
                quote.clean_mark().min(quote.bid()),
                quote.snapshot_hash().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
            observations.push(
                ScheduledMarketObservationV1::new(
                    account_id,
                    instrument_id,
                    sequence,
                    self.day_id,
                    self.tick,
                    observation,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?,
            );
        }
        let idempotency_key = stable_token(
            "live-advanced-tick",
            &[
                &self.generation_id.to_string(),
                &self.day_id.to_string(),
                &self.tick.to_string(),
            ],
        );
        let command =
            AdvancedSchedulerTickCommandV1::new(self.generation_id, idempotency_key, observations)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = AdvancedOrderSchedulerV1::new()
            .process_tick(self.accounts.orders_mut(), &command)
            .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        match result.status() {
            OrderCommandStatus::Accepted | OrderCommandStatus::Replayed => {}
            OrderCommandStatus::Rejected => {
                return Err(failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!(
                        "advanced scheduler tick rejected: {:?}",
                        result.reason_code()
                    ),
                ));
            }
            status => {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("unexpected advanced scheduler tick status: {status:?}"),
                ));
            }
        }
        Ok(result
            .expired_orders()
            .iter()
            .map(|order| order.order_id().to_owned())
            .collect())
    }

    fn process_advanced_scheduler_day_boundary(&mut self) -> Result<Vec<String>, LiveRuntimeError> {
        let accounts = self
            .advanced_order_streams()
            .into_iter()
            .map(|(account_id, _)| account_id)
            .collect::<BTreeSet<_>>();
        let mut expired_order_ids = Vec::new();
        for account_id in accounts {
            let idempotency_key = stable_token(
                "live-advanced-boundary",
                &[
                    &self.generation_id.to_string(),
                    &account_id,
                    &self.day_id.to_string(),
                    &self.tick.to_string(),
                ],
            );
            let command = AdvancedSchedulerDayBoundaryCommandV1::new(
                account_id,
                self.generation_id,
                self.day_id,
                self.tick,
                idempotency_key,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let result = AdvancedOrderSchedulerV1::new()
                .process_day_boundary(self.accounts.orders_mut(), &command)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            match result.status() {
                OrderCommandStatus::Accepted
                | OrderCommandStatus::Expired
                | OrderCommandStatus::Replayed => {}
                OrderCommandStatus::Rejected => {
                    return Err(failure(
                        LiveRuntimeErrorCode::OrderRejected,
                        format!(
                            "advanced scheduler day boundary rejected: {:?}",
                            result.reason_code()
                        ),
                    ));
                }
                status => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        format!("unexpected advanced day-boundary status: {status:?}"),
                    ));
                }
            }
            expired_order_ids.extend(
                result
                    .expired_orders()
                    .iter()
                    .map(|order| order.order_id().to_owned()),
            );
        }
        Ok(expired_order_ids)
    }

    fn all_market_streams(&self) -> Vec<(String, String)> {
        let mut streams =
            Vec::with_capacity(self.account_ids.len().saturating_mul(self.quotes.len()));
        for account_id in &self.account_ids {
            for instrument_id in self.quotes.keys() {
                streams.push((account_id.clone(), instrument_id.clone()));
            }
        }
        streams
    }

    fn advanced_order_streams(&self) -> Vec<(String, String)> {
        self.accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| order.advanced_terms().is_some())
            .map(|order| {
                (
                    order.account_id().to_owned(),
                    order.instrument_id().to_owned(),
                )
            })
            .collect::<BTreeSet<_>>()
            .into_iter()
            .collect()
    }

    fn plan_submission(
        &self,
        command: &OrderSubmissionCommandV1,
        enforce_capacity: bool,
        intent: ReservationIntentV1,
        enforce_circuit_breaker: bool,
    ) -> Result<SubmissionPlanV1, LiveRuntimeError> {
        if command.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "submission generation differs from the live runtime",
            ));
        }
        if intent != ReservationIntentV1::MarginLong
            && command.margin_leverage() != MarginLeverageV1::defaults()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "non-margin orders must use the default leverage marker",
            ));
        }
        if !matches!(
            command.order_type(),
            OrderType::Market | OrderType::Limit | OrderType::BasicStop
        ) {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "live runtime accepts MARKET, LIMIT and advanced BASIC_STOP only",
            ));
        }
        if command.order_type() == OrderType::BasicStop && command.advanced_spec().is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "BASIC_STOP requires an advanced scheduler specification",
            ));
        }
        self.require_account(command.account_id())?;
        let quote = self.require_current_instrument(command.instrument_id())?;
        let circuit_access = self.current_circuit_breaker_access(command.instrument_id())?;
        let opens_new_risk = match intent {
            ReservationIntentV1::Cash => command.side() == OrderSide::Buy,
            ReservationIntentV1::MarginLong | ReservationIntentV1::Short => true,
            ReservationIntentV1::CloseShort => false,
        };
        if enforce_circuit_breaker && opens_new_risk {
            let allowed = match command.order_type() {
                OrderType::Market | OrderType::BasicStop => circuit_access.allow_market_open,
                OrderType::Limit => circuit_access.allow_limit_open,
            };
            if !allowed {
                return Err(failure(
                    LiveRuntimeErrorCode::CircuitBreakerBlocked,
                    format!(
                        "circuit breaker does not allow {} new risk on {}",
                        command.order_type().persisted_name(),
                        command.instrument_id()
                    ),
                ));
            }
            let risk = self.stock_risk_result(command.account_id())?;
            match risk {
                StockRiskResultV1::Available(snapshot) if !snapshot.can_open_risk() => {
                    return Err(failure(
                        LiveRuntimeErrorCode::CircuitBreakerBlocked,
                        "stock risk state blocks new risk",
                    ));
                }
                StockRiskResultV1::Available(_) => {}
                StockRiskResultV1::Unavailable(reason) => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RiskUnavailable,
                        reason.as_str(),
                    ));
                }
            }
        } else if enforce_circuit_breaker && !circuit_access.allow_risk_reduction {
            return Err(failure(
                LiveRuntimeErrorCode::CircuitBreakerBlocked,
                "circuit breaker does not allow risk reduction",
            ));
        }
        let reference_price = match command.order_type() {
            OrderType::Market => quote_side_price(quote, command.side()),
            OrderType::Limit => command.limit_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "LIMIT order is missing its limit price",
                )
            })?,
            OrderType::BasicStop => command.trigger_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "BASIC_STOP is missing its trigger price",
                )
            })?,
        };
        let base_expected_fill_price = quote_side_price(quote, command.side());
        let estimated_impact_bps =
            execution_impact_bps(quote, command.requested_quantity().units(), command.side())?;
        let expected_fill_price = apply_impact_to_price(
            base_expected_fill_price,
            command.side(),
            estimated_impact_bps,
        )?;
        let limit_satisfied = match command.order_type() {
            OrderType::Market => true,
            OrderType::Limit => match (command.side(), command.limit_price()) {
                (OrderSide::Buy, Some(limit)) => expected_fill_price <= limit,
                (OrderSide::Sell, Some(limit)) => expected_fill_price >= limit,
                _ => false,
            },
            OrderType::BasicStop => false,
        };
        let estimated_fill_notional =
            checked_notional(expected_fill_price, command.requested_quantity())?;
        let estimated_fee = self
            .reservation_policy
            .fee_for(estimated_fill_notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let existing = self
            .accounts
            .orders()
            .submission(command.account_id(), command.idempotency_key())
            .cloned();
        // live runtime 的订单、预占和账本统一使用全局单调 tick；ABI 在入口完成 local→global 转换。
        if existing.is_none() && command.created_moment() != self.tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "new submission is not fenced to the current live tick",
            ));
        }
        let enforce_new_capacity = enforce_capacity && existing.is_none();
        let new_submission = existing.is_none();
        let (order_id, reservation, reserved_cash) = if let Some(evidence) = existing {
            if evidence.command() != command {
                return Err(failure(
                    LiveRuntimeErrorCode::IdempotencyConflict,
                    "submission idempotency key was reused with another command",
                ));
            }
            let order = self
                .accounts
                .orders()
                .order(evidence.account_id(), evidence.order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission evidence exists without its order",
                    )
                })?;
            let reservation = self.reservation_for_order(order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "submitted order exists without its reservation",
                )
            })?;
            let reserved_cash = if matches!(
                reservation.kind(),
                ReservationKind::OpenCashBuy | ReservationKind::CloseShort
            ) {
                reservation
                    .total_cash_reservation()
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
            } else {
                Money::zero()
            };
            (order.order_id().to_owned(), reservation, reserved_cash)
        } else {
            let order_number = self
                .accounts
                .orders()
                .snapshot()
                .next_order_numbers()
                .get(command.account_id())
                .copied()
                .unwrap_or(1);
            let order_id = format!("ord-{}-{order_number}", command.account_id());
            let reservation_id = format!("res-{order_id}");
            let (reservation, reserved_cash) = match command.side() {
                OrderSide::Buy => {
                    let reserve_price = buffered_buy_price(
                        reference_price,
                        self.reservation_policy.price_buffer_bps(),
                    )?;
                    let principal = checked_notional(reserve_price, command.requested_quantity())?;
                    let fee_buffer = self
                        .reservation_policy
                        .fee_for(principal)
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
                    let impact_bps = execution_impact_bps(
                        quote,
                        command.requested_quantity().units(),
                        command.side(),
                    )?;
                    let impact_buffer = match command.side() {
                        OrderSide::Buy => buy_impact_buffer(
                            reserve_price,
                            command.requested_quantity(),
                            impact_bps,
                        )?,
                        OrderSide::Sell => {
                            apply_bps_ceiling(principal, impact_bps, "impact reservation")?
                        }
                    };
                    let (kind, margin_amount, total, leverage) = match intent {
                        ReservationIntentV1::Cash => (
                            ReservationKind::OpenCashBuy,
                            principal,
                            money_add(money_add(principal, fee_buffer)?, impact_buffer)?,
                            MarginLeverageV1::cash(),
                        ),
                        ReservationIntentV1::MarginLong => {
                            let leverage = command.margin_leverage();
                            (
                                ReservationKind::OpenMarginLong,
                                self.margin_long_initial_margin(
                                    money_add(principal, impact_buffer)?,
                                    leverage,
                                )?,
                                money_add(fee_buffer, impact_buffer)?,
                                leverage,
                            )
                        }
                        ReservationIntentV1::Short => {
                            return Err(failure(
                                LiveRuntimeErrorCode::UnsupportedOrderType,
                                "short intent cannot submit BUY",
                            ));
                        }
                        ReservationIntentV1::CloseShort => {
                            let available = self.available_short_quantity(
                                command.account_id(),
                                command.instrument_id(),
                                None,
                            )?;
                            if enforce_new_capacity
                                && command.requested_quantity().units() > available
                            {
                                return Err(failure(
                                    LiveRuntimeErrorCode::InsufficientPosition,
                                    format!(
                                        "requested {} exceeds available short quantity {}",
                                        command.requested_quantity().units(),
                                        available
                                    ),
                                ));
                            }
                            let total =
                                money_add(money_add(principal, fee_buffer)?, impact_buffer)?;
                            let free_cash = self.cash_balance(command.account_id())?;
                            if enforce_new_capacity && total > free_cash {
                                return Err(failure(
                                    LiveRuntimeErrorCode::InsufficientCash,
                                    format!(
                                        "short-cover reservation {} exceeds free cash {}",
                                        total.minor_units(),
                                        free_cash.minor_units()
                                    ),
                                ));
                            }
                            (
                                ReservationKind::CloseShort,
                                principal,
                                total,
                                MarginLeverageV1::cash(),
                            )
                        }
                    };
                    let free_cash = self.cash_balance(command.account_id())?;
                    if enforce_new_capacity && total > free_cash {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            format!(
                                "reservation {} exceeds free cash {}",
                                total.minor_units(),
                                free_cash.minor_units()
                            ),
                        ));
                    }
                    if enforce_new_capacity && kind == ReservationKind::OpenCashBuy {
                        // 保证金仓位存在时，cashFree 中的质押现金不能被现金买单再次使用。
                        // 可用保证金已扣除持仓初始保证金、在途保证金容量和订单现金预占；
                        // 现金买单会等额消耗现金并增加同额初始保证金，因此必须同时满足可用保证金上限。
                        let risk = self.stock_risk_result(command.account_id())?;
                        let StockRiskResultV1::Available(snapshot) = risk else {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "cash buy requires available risk capacity",
                            ));
                        };
                        if !snapshot.can_open_risk() || snapshot.available_margin() < total {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientCash,
                                format!(
                                    "cash buy reservation {} exceeds spendable margin {}",
                                    total.minor_units(),
                                    snapshot.available_margin().minor_units()
                                ),
                            ));
                        }
                    }
                    (
                        ReservationV1::new_with_leverage(
                            reservation_id,
                            command.account_id().to_owned(),
                            self.generation_id,
                            order_id.clone(),
                            command.instrument_id().to_owned(),
                            kind,
                            command.requested_quantity(),
                            reserve_price,
                            margin_amount,
                            fee_buffer,
                            impact_buffer,
                            Money::zero(),
                            leverage,
                            self.reservation_policy.policy_id().to_owned(),
                            self.reservation_policy.policy_hash().to_owned(),
                            1,
                            command.created_moment(),
                            ReservationState::Held,
                        )
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                        total,
                    )
                }
                OrderSide::Sell => match intent {
                    ReservationIntentV1::Short => {
                        let pool = self
                            .stock_borrow_pools()
                            .values()
                            .find(|pool| pool.instrument_id() == command.instrument_id())
                            .ok_or_else(|| {
                                failure(
                                    LiveRuntimeErrorCode::InsufficientBorrow,
                                    "short submission requires a borrow pool",
                                )
                            })?;
                        if enforce_new_capacity
                            && command.requested_quantity().units()
                                > pool.unencumbered_quantity().units()
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientBorrow,
                                format!(
                                    "requested {} exceeds unencumbered borrow {}",
                                    command.requested_quantity().units(),
                                    pool.unencumbered_quantity().units()
                                ),
                            ));
                        }
                        let gross =
                            checked_notional(expected_fill_price, command.requested_quantity())?;
                        let margin_amount =
                            self.margin_long_initial_margin(gross, MarginLeverageV1::defaults())?;
                        let fee_buffer = self
                            .reservation_policy
                            .fee_for(gross)
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
                        let impact_buffer = apply_bps_ceiling(
                            gross,
                            execution_impact_bps(
                                quote,
                                command.requested_quantity().units(),
                                command.side(),
                            )?,
                            "short impact reservation",
                        )?;
                        let total_cash = money_add(fee_buffer, impact_buffer)?;
                        let free_cash = self.cash_balance(command.account_id())?;
                        if enforce_new_capacity && total_cash > free_cash {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientCash,
                                format!(
                                    "short fee reservation {} exceeds free cash {}",
                                    total_cash.minor_units(),
                                    free_cash.minor_units()
                                ),
                            ));
                        }
                        let risk = self.stock_risk_result(command.account_id())?;
                        let StockRiskResultV1::Available(risk_snapshot) = risk else {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "short submission requires available risk",
                            ));
                        };
                        if enforce_new_capacity
                            && (!risk_snapshot.can_open_risk()
                                || risk_snapshot.available_margin() < margin_amount)
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "short submission exceeds available risk capacity",
                            ));
                        }
                        let risk_policy = StockRiskPolicyV1::current_retail_default()
                            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
                        (
                            ReservationV1::new(
                                reservation_id,
                                command.account_id().to_owned(),
                                self.generation_id,
                                order_id.clone(),
                                command.instrument_id().to_owned(),
                                ReservationKind::OpenShort,
                                command.requested_quantity(),
                                reference_price,
                                margin_amount,
                                fee_buffer,
                                impact_buffer,
                                Money::zero(),
                                risk_policy.policy_id().to_owned(),
                                risk_policy.policy_hash().to_owned(),
                                1,
                                command.created_moment(),
                                ReservationState::Held,
                            )
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                            total_cash,
                        )
                    }
                    ReservationIntentV1::Cash => {
                        let available = self.available_position(
                            command.account_id(),
                            command.instrument_id(),
                            None,
                        )?;
                        if enforce_new_capacity && command.requested_quantity().units() > available
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientPosition,
                                format!(
                                    "requested {} exceeds available {}",
                                    command.requested_quantity().units(),
                                    available
                                ),
                            ));
                        }
                        (
                            ReservationV1::new(
                                reservation_id,
                                command.account_id().to_owned(),
                                self.generation_id,
                                order_id.clone(),
                                command.instrument_id().to_owned(),
                                ReservationKind::CloseLong,
                                command.requested_quantity(),
                                reference_price,
                                Money::zero(),
                                Money::zero(),
                                Money::zero(),
                                Money::zero(),
                                self.reservation_policy.policy_id().to_owned(),
                                self.reservation_policy.policy_hash().to_owned(),
                                1,
                                command.created_moment(),
                                ReservationState::Held,
                            )
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                            Money::zero(),
                        )
                    }
                    ReservationIntentV1::MarginLong => {
                        return Err(failure(
                            LiveRuntimeErrorCode::UnsupportedOrderType,
                            "margin-long intent cannot submit SELL",
                        ));
                    }
                    ReservationIntentV1::CloseShort => {
                        return Err(failure(
                            LiveRuntimeErrorCode::UnsupportedOrderType,
                            "short-cover intent cannot submit SELL",
                        ));
                    }
                },
            };
            (order_id, reservation, reserved_cash)
        };
        if enforce_new_capacity
            && new_submission
            && reservation.kind() == ReservationKind::OpenMarginLong
        {
            let StockRiskResultV1::Available(snapshot) =
                self.stock_risk_result(command.account_id())?
            else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "margin preview requires available risk",
                ));
            };
            let ledger_version = i64::try_from(
                self.accounts
                    .ledger()
                    .current_version(command.account_id())
                    .value(),
            )
            .map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "ledger version exceeds Java long",
                )
            })?;
            let tick = i64::try_from(self.tick)
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
            let cash_required = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let combined_required = money_add(reservation.margin_capacity_amount(), cash_required)?;
            if combined_required > snapshot.available_margin() {
                return Err(failure(
                    LiveRuntimeErrorCode::InsufficientMargin,
                    format!(
                        "margin reservation {} plus cash buffer {} exceeds available margin {}",
                        reservation.margin_capacity_amount().minor_units(),
                        cash_required.minor_units(),
                        snapshot.available_margin().minor_units()
                    ),
                ));
            }
            let reserve = ReserveRequestV1::new(
                reservation.reservation_id().to_owned(),
                order_id.clone(),
                command.instrument_id().to_owned(),
                reservation.margin_capacity_amount(),
                ledger_version,
                tick,
                stable_id(
                    "margin-reserve",
                    &[command.account_id(), command.idempotency_key()],
                ),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut journal = self.margin_capacity.clone();
            journal
                .reserve(command.account_id(), &reserve, snapshot.as_ref())
                .map_err(|error| {
                    let code = if error.code()
                        == MarginCapacityJournalErrorCode::InsufficientAvailableMargin
                    {
                        LiveRuntimeErrorCode::InsufficientMargin
                    } else {
                        LiveRuntimeErrorCode::InvalidCommand
                    };
                    failure(code, format!("margin capacity reserve failed: {error}"))
                })?;
        }
        let margin_long = if intent == ReservationIntentV1::MarginLong {
            let StockRiskResultV1::Available(risk) =
                self.stock_risk_result(command.account_id())?
            else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "margin-long preview requires available risk",
                ));
            };
            let leverage = command.margin_leverage();
            let max_buy_quantity = self.maximum_margin_long_buy_quantity(
                quote,
                reference_price,
                leverage,
                risk.available_margin(),
                self.cash_balance(command.account_id())?,
            )?;
            Some(MarginLongPreviewEconomicsV1 {
                leverage,
                estimated_initial_margin: reservation.margin_capacity_amount(),
                estimated_maintenance_margin: rate_amount_ppm(
                    estimated_fill_notional,
                    leverage.maintenance_margin_ppm(),
                )?,
                max_buy_quantity,
                estimated_liquidation_price: self
                    .estimated_margin_long_liquidation_price(expected_fill_price, leverage)?,
            })
        } else {
            None
        };
        Ok(SubmissionPlanV1 {
            order_id: order_id.clone(),
            reservation,
            preview: LiveOrderPreviewV1 {
                order_id,
                account_id: command.account_id().to_owned(),
                instrument_id: command.instrument_id().to_owned(),
                generation_id: self.generation_id,
                day_id: self.day_id,
                tick: self.tick,
                side: command.side(),
                order_type: command.order_type(),
                requested_quantity: command.requested_quantity(),
                limit_price: command.limit_price(),
                reference_price,
                expected_fill_price,
                estimated_notional: estimated_fill_notional,
                estimated_fee,
                reserved_cash,
                limit_satisfied,
                margin_long,
            },
        })
    }

    fn verify_submission_replay(
        &self,
        command: &OrderSubmissionCommandV1,
        order: &OrderV2,
        reservation: &ReservationV1,
    ) -> Result<(), LiveRuntimeError> {
        if order.reservation_id() != Some(reservation.reservation_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "submission replay reservation identity differs",
            ));
        }
        if command.side() == OrderSide::Buy {
            let reserved_cash = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() != 0 {
                let transaction = reservation_transaction(command, reservation)?;
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(command.account_id(), transaction.transaction_id());
                if existing != Some(&transaction) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission replay is missing its ledger reservation",
                    ));
                }
            }
            if reservation.kind() == ReservationKind::OpenMarginLong {
                let entry = self
                    .margin_capacity
                    .journal(command.account_id())
                    .and_then(|journal| journal.entry(reservation.reservation_id()));
                if !entry.is_some_and(|entry| {
                    entry.is_held()
                        && entry.amount() == reservation.margin_capacity_amount()
                        && entry.order_id() == order.order_id()
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission replay is missing its margin capacity reservation",
                    ));
                }
            }
            if reserved_cash.minor_units() == 0
                && reservation.kind() != ReservationKind::OpenMarginLong
            {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "cash-buy reservation replay has zero reserved cash",
                ));
            }
        } else if reservation.kind().is_short_open() {
            let reserved_cash = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() > 0 {
                let transaction = reservation_transaction(command, reservation)?;
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(command.account_id(), transaction.transaction_id());
                if existing != Some(&transaction) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "short submission replay is missing its fee reservation",
                    ));
                }
            }
            let entry = self
                .margin_capacity
                .journal(command.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()));
            if !entry.is_some_and(|entry| {
                entry.is_held()
                    && entry.amount() == reservation.margin_capacity_amount()
                    && entry.order_id() == order.order_id()
            }) {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "short submission replay is missing its margin reservation",
                ));
            }
            let borrow_reserved = self
                .stock_borrow_pools()
                .values()
                .find(|pool| pool.instrument_id() == command.instrument_id())
                .is_some_and(|pool| pool.has_active_reservation(reservation.reservation_id()));
            if !borrow_reserved {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "short submission replay is missing its borrow reservation",
                ));
            }
        }
        Ok(())
    }

    fn execute_eligible_orders(&mut self) -> Result<Vec<String>, LiveRuntimeError> {
        let mut orders: Vec<(String, String)> = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                matches!(
                    order.status(),
                    OrderStatus::Active | OrderStatus::PartiallyFilled
                )
            })
            .filter(|order| {
                matches!(
                    order.order_type(),
                    OrderType::Market | OrderType::Limit | OrderType::BasicStop
                )
            })
            .map(|order| (order.account_id().to_owned(), order.order_id().to_owned()))
            .collect();
        orders.sort();
        let mut fill_ids = Vec::new();
        for (account_id, order_id) in orders {
            let Some(order) = self
                .accounts
                .orders()
                .order(&account_id, &order_id)
                .cloned()
            else {
                continue;
            };
            if !matches!(
                order.status(),
                OrderStatus::Active | OrderStatus::PartiallyFilled
            ) {
                continue;
            }
            if let Some(fill_id) = self.try_fill_order(&order)? {
                fill_ids.push(fill_id);
            }
        }
        Ok(fill_ids)
    }

    fn plan_player_impact(
        &self,
        quote: &LiquiditySnapshot,
        side: OrderSide,
        quantity: Quantity,
        fill_id: &str,
        fill_sequence: u64,
    ) -> Result<PlayerImpactPlanV1, LiveRuntimeError> {
        let base_volume = quote.base_volume_at_open().units();
        if base_volume <= 0 || quantity.units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "player impact requires positive quantity and base volume",
            ));
        }
        // 冲击振幅随快照格栅携带；旧档保留 400 bps，新市场使用新政策值。
        let slope = quote.inventory_pressure_cap_bps();
        let pressure_cap = quote.inventory_pressure_cap_bps().minor_units();
        let old_pressure = quote.inventory_pressure_bps().minor_units();
        let signed_quantity = match side {
            OrderSide::Buy => quantity.units(),
            OrderSide::Sell => quantity.units().checked_neg().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "player impact sell quantity exceeds i64",
                )
            })?,
        };
        let requested_pressure = liquidity_pressure_delta(
            slope.minor_units(),
            signed_quantity,
            base_volume,
            old_pressure,
        )?;
        let next_pressure = old_pressure
            .checked_add(requested_pressure)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact pressure overflow"))?
            .clamp(pressure_cap.saturating_neg(), pressure_cap);
        let average_impact = old_pressure
            .abs()
            .checked_add(next_pressure.abs())
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact average overflow"))?
            / 2;
        let temporary_impact = RateBps::from_minor_units(average_impact)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        let next_impact_version = quote
            .impact_state_version()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact version overflow"))?;
        let next_impact = ImpactState::new(
            quote.schema_version(),
            quote.canonical_encoding_version(),
            quote.instrument_id().to_owned(),
            quote.permanent_impact(),
            quote.permanent_impact_cap_bps(),
            RateBps::from_minor_units(next_pressure).map_err(|error| {
                child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?,
            quote.inventory_pressure_cap_bps(),
            Some(quote.participant_liquidity_input_hash().to_owned()),
            Some(fill_id.to_owned()),
            self.tick,
            fill_sequence,
            MARKET_MATH_ALGORITHM_VERSION.to_owned(),
            next_impact_version,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
        let consumed = quote
            .daily_player_consumed()
            .units()
            .checked_add(quantity.units())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "daily consumption overflow"))?;
        let next_snapshot_version = quote
            .state_version()
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "snapshot version overflow"))?;
        let next_quote = LiquiditySnapshot::new(
            quote.schema_version(),
            quote.canonical_encoding_version(),
            quote.instrument_id().to_owned(),
            quote.tick(),
            quote.day_id(),
            quote.generation_id().to_owned(),
            quote.clean_mark(),
            quote.bid(),
            quote.ask(),
            quote.spread_bps(),
            quote.effective_spread_bps(),
            quote.lot_size_units(),
            quote.base_volume_at_open(),
            quote.tick_budget(),
            quote.daily_player_budget(),
            Quantity::from_units(consumed)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            next_impact.permanent_impact(),
            quote.temporary_impact_cap_bps(),
            next_impact.permanent_impact_cap_bps(),
            next_impact.inventory_pressure_bps(),
            next_impact.inventory_pressure_cap_bps(),
            next_impact.state_version(),
            next_impact.impact_state_hash().to_owned(),
            quote.liquidity_policy_version(),
            quote.liquidity_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            quote.participant_open_input_id().to_owned(),
            quote.participant_open_input_hash().to_owned(),
            quote.participant_liquidity_input_id().to_owned(),
            quote.participant_liquidity_input_hash().to_owned(),
            next_snapshot_version,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        Ok(PlayerImpactPlanV1 {
            next_quote,
            temporary_impact,
        })
    }

    fn apply_player_impact(
        &mut self,
        instrument_id: &str,
        plan: PlayerImpactPlanV1,
    ) -> Result<(), LiveRuntimeError> {
        if self
            .quotes
            .insert(instrument_id.to_owned(), plan.next_quote)
            .is_none()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "filled instrument disappeared from runtime quotes",
            ));
        }
        Ok(())
    }

    fn try_fill_order(&mut self, order: &OrderV2) -> Result<Option<String>, LiveRuntimeError> {
        let auto_batch = order.fill_policy() == OrderFillPolicy::RemainingActive;
        if auto_batch {
            let local_tick = self
                .tick
                .checked_rem(u64::from(self.ticks_per_day))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "auto-batch tick calendar has zero ticks per day",
                    )
                })?;
            if local_tick != 0 {
                return Ok(None);
            }
        }
        let quote = self.require_current_instrument(order.instrument_id())?;
        let reservation = self.reservation_for_order(order);
        let opens_new_risk = reservation.as_ref().is_some_and(|reservation| {
            matches!(
                reservation.kind(),
                ReservationKind::OpenCashBuy
                    | ReservationKind::OpenMarginLong
                    | ReservationKind::OpenShort
            )
        });
        if opens_new_risk
            && self
                .risk_confirmation_states
                .get(order.account_id())
                .is_some_and(LiquidationConfirmationStateV1::is_confirmed)
        {
            return Ok(None);
        }
        if opens_new_risk {
            let risk = self.stock_risk_result(order.account_id())?;
            match risk {
                StockRiskResultV1::Available(snapshot) if !snapshot.can_open_risk() => {
                    return Ok(None);
                }
                StockRiskResultV1::Available(_) => {}
                StockRiskResultV1::Unavailable(_) => return Ok(None),
            }
        }
        if self.is_liquidation_order(order)
            && !self.risk_price_valid_for_account(order.account_id())?
        {
            return Ok(None);
        }
        if opens_new_risk {
            let access = self.current_circuit_breaker_access(order.instrument_id())?;
            let allowed = match order.order_type() {
                OrderType::Market | OrderType::BasicStop => access.allow_market_open,
                OrderType::Limit => access.allow_limit_open,
            };
            if !allowed {
                return Ok(None);
            }
        }
        if self
            .reservation_for_order(order)
            .is_some_and(|reservation| reservation.kind().is_short_open())
        {
            let mut candidate = self.clone();
            let result = candidate.try_fill_short_open(order)?;
            *self = candidate;
            return Ok(result);
        }
        if self
            .reservation_for_order(order)
            .is_some_and(|reservation| reservation.kind().is_short_close())
        {
            let mut candidate = self.clone();
            let result = candidate.try_fill_short_cover(order)?;
            *self = candidate;
            return Ok(result);
        }
        if !matches!(
            order.order_type(),
            OrderType::Market | OrderType::Limit | OrderType::BasicStop
        ) {
            return Ok(None);
        }
        let base_fill_price = match order.order_type() {
            OrderType::Market | OrderType::BasicStop => quote_side_price(quote, order.side()),
            OrderType::Limit => match (order.side(), order.limit_price()) {
                (OrderSide::Buy, Some(limit)) if quote.ask() <= limit => quote.ask(),
                (OrderSide::Sell, Some(limit)) if quote.bid() >= limit => quote.bid(),
                _ => return Ok(None),
            },
        };
        let tick_consumed = self
            .tick_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let day_consumed = self
            .day_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let mut quantity = order
            .remaining_quantity()
            .units()
            .min(tick_remaining)
            .min(day_remaining);
        if auto_batch {
            let base_volume =
                u128::try_from(quote.base_volume_at_open().units()).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "auto-batch base volume is negative",
                    )
                })?;
            let participation_cap = base_volume
                .checked_mul(u128::from(AUTO_BATCH_MAX_PARTICIPATION_BPS))
                .and_then(|value| value.checked_div(10_000))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "auto-batch participation cap overflowed",
                    )
                })?;
            let participation_cap = i64::try_from(participation_cap).map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "auto-batch participation cap exceeds i64",
                )
            })?;
            quantity = quantity.min(participation_cap);
        }
        if order.side() == OrderSide::Sell {
            quantity = quantity.min(self.available_position(
                order.account_id(),
                order.instrument_id(),
                Some(order.order_id()),
            )?);
        }
        quantity = align_down(quantity, quote.lot_size_units().units())?;
        if quantity <= 0 {
            return Ok(None);
        }
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active order is missing its reservation",
            )
        })?;
        let release_cash_reservation = !self
            .accounts
            .orders()
            .snapshot()
            .fills()
            .iter()
            .any(|fill| fill.command().order_id() == order.order_id());
        let mut quantity_value = Quantity::from_units(quantity)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut impact_plan = self.plan_player_impact(
            quote,
            order.side(),
            quantity_value,
            &fill_id,
            global_sequence,
        )?;
        let mut fill_price =
            apply_impact_to_price(base_fill_price, order.side(), impact_plan.temporary_impact)?;
        if order.side() == OrderSide::Buy && reservation.kind() != ReservationKind::OpenMarginLong {
            let affordable = affordable_units(
                quantity,
                fill_price,
                reservation
                    .total_cash_reservation()
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                &self.reservation_policy,
            )?;
            if affordable < quantity {
                quantity = align_down(affordable, quote.lot_size_units().units())?;
                if quantity <= 0 {
                    return Ok(None);
                }
                quantity_value = Quantity::from_units(quantity)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                impact_plan = self.plan_player_impact(
                    quote,
                    order.side(),
                    quantity_value,
                    &fill_id,
                    global_sequence,
                )?;
                fill_price = apply_impact_to_price(
                    base_fill_price,
                    order.side(),
                    impact_plan.temporary_impact,
                )?;
            }
        }
        if order.order_type() == OrderType::Limit {
            match (order.side(), order.limit_price()) {
                (OrderSide::Buy, Some(limit)) if fill_price > limit => return Ok(None),
                (OrderSide::Sell, Some(limit)) if fill_price < limit => return Ok(None),
                _ => {}
            }
        }
        let notional = checked_notional(fill_price, quantity_value)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if order.side() == OrderSide::Sell && fee > notional {
            return Ok(None);
        }
        let final_tick = u64::from(self.ticks_per_day)
            .checked_sub(1)
            .zip(self.tick.checked_rem(u64::from(self.ticks_per_day)))
            .is_some_and(|(last, current)| last == current);
        let partial = quantity < order.remaining_quantity().units();
        let expire_remainder = partial
            && order.fill_policy() != OrderFillPolicy::RemainingActive
            && final_tick
            && order.time_in_force() == TimeInForce::Day;
        let remain_active =
            partial && fill_policy_keeps_remainder_active(order.fill_policy(), expire_remainder);
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let proposal_id = format!("proposal-{global_sequence}");
        let remainder_id = partial.then(|| format!("remainder-{global_sequence}"));
        let sell_allocations = if order.side() == OrderSide::Sell {
            Some(fifo_lot_allocations(
                self.accounts.positions().lots(order.account_id()),
                order.instrument_id(),
                quantity,
            )?)
        } else {
            None
        };
        let margin_long_repayment = sell_allocations.as_ref().map_or_else(
            || Ok(Money::zero()),
            |allocations| {
                self.margin_long_repayment_for_allocations(
                    order.account_id(),
                    order.instrument_id(),
                    allocations,
                )
            },
        )?;
        let proposal = FillProposalV1::new(
            proposal_id,
            order.order_id().to_owned(),
            self.generation_id,
            self.tick,
            quantity_value,
            quote.clean_mark(),
            fill_price,
            impact_plan.temporary_impact,
            RateBps::default(),
            RateBps::default(),
            remainder_id.clone(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let remainder = if let Some(remainder_id) = remainder_id.as_ref() {
            let remaining = Quantity::from_units(
                order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "remaining fill quantity underflow",
                        )
                    })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let (action, reason) = if remain_active {
                (
                    RemainderAction::RemainActive,
                    ExecutionProjectionReasonCode::RemainderActive,
                )
            } else if expire_remainder {
                (
                    RemainderAction::Expire,
                    ExecutionProjectionReasonCode::DayExpired,
                )
            } else {
                (
                    RemainderAction::CancelRemainder,
                    ExecutionProjectionReasonCode::RemainderCancelled,
                )
            };
            Some(
                RemainderInstructionV1::new(
                    remainder_id.clone(),
                    order.order_id().to_owned(),
                    remaining,
                    action,
                    reason,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            )
        } else {
            None
        };
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let transaction = fill_transaction(
            order,
            &reservation,
            release_cash_reservation,
            quantity_value,
            notional,
            fee,
            self.tick,
            &transaction_id,
            &transaction_idempotency_key,
            &fill_id,
            self.accounts.positions().lots(order.account_id()),
            margin_long_repayment,
        )?;
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = resulting_lots(
            self.accounts.positions().lots(order.account_id()),
            order,
            fill_price,
            quantity_value.units(),
            self.tick,
            &fill_id,
        )?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            self.tick,
            transaction_id.clone(),
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            expire_remainder,
            remainder,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            self.day_id,
            self.tick,
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            transaction_id,
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let mut margin_candidate = self.margin_capacity.clone();
        if reservation.kind() == ReservationKind::OpenMarginLong {
            if remain_active {
                let requested = order.requested_quantity().units();
                let remaining_after = order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "auto-batch remaining quantity underflow",
                        )
                    })?;
                let held_after_minor = mul_div_ceiling(
                    reservation.margin_capacity_amount().minor_units(),
                    remaining_after,
                    requested,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                let held_after = Money::from_minor_units(held_after_minor);
                let cumulative_released = reservation
                    .margin_capacity_amount()
                    .checked_sub(held_after)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                margin_candidate
                    .release_held_capacity(
                        order.account_id(),
                        reservation.reservation_id(),
                        cumulative_released,
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            } else {
                // 自动分批终态或普通订单成交只结算一次；此前部分切片已释放的容量
                // 由总预占额减去 releasedAmount 后的剩余 Held 部分承担。
                let consumed_margin = if order.fill_policy() == OrderFillPolicy::RemainingActive {
                    reservation.margin_capacity_amount()
                } else {
                    self.margin_long_initial_margin(notional, reservation.margin_leverage())?
                };
                let settle = SettleCommandV1::new(
                    reservation.reservation_id().to_owned(),
                    consumed_margin,
                    i64::try_from(self.tick).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    format!("margin-fill-settle-{fill_id}"),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .settle(order.account_id(), &settle)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
        }
        self.accounts
            .apply_fill(
                &command,
                Some(tick_command),
                transaction,
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("cross-owner fill failed: {error}"),
                )
            })?;
        self.margin_capacity = margin_candidate;
        self.apply_player_impact(order.instrument_id(), impact_plan)?;
        self.tick_consumed.insert(
            order.instrument_id().to_owned(),
            tick_consumed
                .checked_add(u64::try_from(quantity).map_err(|_| {
                    failure(LiveRuntimeErrorCode::Overflow, "fill quantity exceeds u64")
                })?)
                .ok_or_else(|| {
                    failure(LiveRuntimeErrorCode::Overflow, "tick consumption overflow")
                })?,
        );
        self.day_consumed.insert(
            order.instrument_id().to_owned(),
            day_consumed
                .checked_add(u64::try_from(quantity).map_err(|_| {
                    failure(LiveRuntimeErrorCode::Overflow, "fill quantity exceeds u64")
                })?)
                .ok_or_else(|| {
                    failure(LiveRuntimeErrorCode::Overflow, "day consumption overflow")
                })?,
        );
        Ok(Some(fill_id))
    }

    fn try_fill_short_open(&mut self, order: &OrderV2) -> Result<Option<String>, LiveRuntimeError> {
        if order.side() != OrderSide::Sell
            || !matches!(
                order.order_type(),
                OrderType::Market | OrderType::Limit | OrderType::BasicStop
            )
            || order.status() != OrderStatus::Active
        {
            return Ok(None);
        }
        let quote = self.require_current_instrument(order.instrument_id())?;
        let base_fill_price = match order.order_type() {
            OrderType::Market | OrderType::BasicStop => quote.bid(),
            OrderType::Limit => match order.limit_price() {
                Some(limit) if quote.bid() >= limit => quote.bid(),
                _ => return Ok(None),
            },
        };
        let tick_consumed = self
            .tick_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let day_consumed = self
            .day_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let requested = order.remaining_quantity().units();
        let executable = requested.min(tick_remaining).min(day_remaining);
        let executable = align_down(executable, quote.lot_size_units().units())?;
        if executable != requested {
            return Ok(None);
        }
        let quantity = Quantity::from_units(requested)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let impact_plan =
            self.plan_player_impact(quote, order.side(), quantity, &fill_id, global_sequence)?;
        let fill_price =
            apply_impact_to_price(base_fill_price, order.side(), impact_plan.temporary_impact)?;
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| fill_price < limit)
        {
            return Ok(None);
        }
        let notional = checked_notional(fill_price, quantity)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active short order is missing its reservation",
            )
        })?;
        if !reservation.kind().is_short_open()
            || reservation.state() != ReservationState::Held
            || reservation.reserved_quantity() != quantity
        {
            return Ok(None);
        }
        let reserved_cash = reservation
            .total_cash_reservation()
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if fee > reserved_cash {
            return Err(failure(
                LiveRuntimeErrorCode::InsufficientCash,
                "short fill fee exceeds its order reservation",
            ));
        }
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-short-open-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let borrow_id = stable_id("borrow", &[order.account_id(), &fill_id]);
        let lot_id = stable_id("short-lot", &[&fill_id]);
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| pool.instrument_id() == order.instrument_id())
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short fill borrow pool disappeared",
                )
            })?;
        let mut borrow_candidate = self.stock_borrow_pools.clone();
        let contract = borrow_candidate
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short fill borrow pool is unavailable",
                )
            })?
            .commit(
                reservation.reservation_id().to_owned(),
                borrow_id,
                order.account_id().to_owned(),
                tick,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
            .contract()
            .clone();
        let input = ShortOpenFillInputV1::new(
            transaction_id.clone(),
            transaction_idempotency_key.clone(),
            order.account_id().to_owned(),
            order.instrument_id().to_owned(),
            contract.borrow_id().to_owned(),
            fill_id.clone(),
            lot_id,
            self.tick,
            quantity,
            fill_price,
            fee,
            fee,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
        .with_order_reservation(reserved_cash);
        let plan = ShortOpenFillPlanV1::create(input, &contract)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut short_book = if let Some(book) = self.short_position_books.get(order.account_id()) {
            book.clone()
        } else {
            ShortPositionBookV1::new(order.account_id().to_owned())
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
        };
        short_book
            .apply_open(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut margin_candidate = self.margin_capacity.clone();
        margin_candidate
            .settle(
                order.account_id(),
                &SettleCommandV1::new(
                    reservation.reservation_id().to_owned(),
                    reservation.margin_capacity_amount(),
                    tick,
                    format!("short-margin-settle-{fill_id}"),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = self.accounts.positions().lots(order.account_id()).to_vec();
        let proposal = FillProposalV1::new(
            format!("proposal-{global_sequence}"),
            order.order_id().to_owned(),
            self.generation_id,
            self.tick,
            quantity,
            quote.clean_mark(),
            fill_price,
            impact_plan.temporary_impact,
            RateBps::default(),
            RateBps::default(),
            None,
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            self.tick,
            transaction_id,
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            false,
            None,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let final_tick = u64::from(self.ticks_per_day)
            .checked_sub(1)
            .zip(self.tick.checked_rem(u64::from(self.ticks_per_day)))
            .is_some_and(|(last, current)| last == current);
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            self.day_id,
            self.tick,
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            command.transaction_id().to_owned(),
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let mut accounts_candidate = self.accounts.clone();
        accounts_candidate
            .apply_fill(
                &command,
                Some(tick_command),
                plan.transaction().clone(),
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("short fill cross-owner publication failed: {error}"),
                )
            })?;
        let next_tick_consumed = tick_consumed
            .checked_add(
                u64::try_from(requested)
                    .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "short fill quantity"))?,
            )
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "tick consumption overflow"))?;
        let next_day_consumed = day_consumed
            .checked_add(
                u64::try_from(requested)
                    .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "short fill quantity"))?,
            )
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "day consumption overflow"))?;
        self.accounts = accounts_candidate;
        self.margin_capacity = margin_candidate;
        self.stock_borrow_pools = borrow_candidate;
        self.short_position_books
            .insert(order.account_id().to_owned(), short_book);
        self.apply_player_impact(order.instrument_id(), impact_plan)?;
        self.tick_consumed
            .insert(order.instrument_id().to_owned(), next_tick_consumed);
        self.day_consumed
            .insert(order.instrument_id().to_owned(), next_day_consumed);
        Ok(Some(fill_id))
    }

    fn try_fill_short_cover(
        &mut self,
        order: &OrderV2,
    ) -> Result<Option<String>, LiveRuntimeError> {
        if order.side() != OrderSide::Buy
            || !matches!(
                order.order_type(),
                OrderType::Market | OrderType::Limit | OrderType::BasicStop
            )
            || order.status() != OrderStatus::Active
        {
            return Ok(None);
        }
        let quote = self.require_current_instrument(order.instrument_id())?;
        let base_fill_price = match order.order_type() {
            OrderType::Market | OrderType::BasicStop => quote.ask(),
            OrderType::Limit => match order.limit_price() {
                Some(limit) if quote.ask() <= limit => quote.ask(),
                _ => return Ok(None),
            },
        };
        let tick_consumed = self
            .tick_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let day_consumed = self
            .day_consumed
            .get(order.instrument_id())
            .copied()
            .unwrap_or(0);
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let requested = order.remaining_quantity().units();
        let executable = requested.min(tick_remaining).min(day_remaining);
        let executable = align_down(executable, quote.lot_size_units().units())?;
        if executable != requested {
            return Ok(None);
        }
        let lot = self
            .short_position_books
            .get(order.account_id())
            .and_then(|book| {
                book.lots()
                    .values()
                    .filter(|lot| {
                        lot.instrument_id() == order.instrument_id()
                            && lot.quantity().units() >= requested
                    })
                    .min_by(|left, right| {
                        left.opened_tick()
                            .cmp(&right.opened_tick())
                            .then_with(|| left.lot_id().cmp(right.lot_id()))
                    })
            })
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientPosition,
                    "short-cover order has no coverable lot",
                )
            })?;
        let quantity = Quantity::from_units(requested)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let impact_plan =
            self.plan_player_impact(quote, order.side(), quantity, &fill_id, global_sequence)?;
        let fill_price =
            apply_impact_to_price(base_fill_price, order.side(), impact_plan.temporary_impact)?;
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| fill_price > limit)
        {
            return Ok(None);
        }
        let notional = checked_notional(fill_price, quantity)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active short-cover order is missing its reservation",
            )
        })?;
        if reservation.kind() != ReservationKind::CloseShort
            || reservation.state() != ReservationState::Held
        {
            return Ok(None);
        }
        let reserved_cash = reservation
            .total_cash_reservation()
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-short-cover-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let input = ShortCoverFillInputV1::new(
            transaction_id.clone(),
            transaction_idempotency_key.clone(),
            fill_id.clone(),
            self.tick,
            quantity,
            fill_price,
            fee,
            self.cash_balance(order.account_id())?,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
        .with_order_reservation(reserved_cash);
        let plan = ShortCoverFillPlanV1::create(input, &lot)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut short_book = self
            .short_position_books
            .get(order.account_id())
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "short-cover order has no short position book",
                )
            })?;
        short_book
            .apply_cover(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut borrow_candidate = self.stock_borrow_pools.clone();
        let pool_id = borrow_candidate
            .values()
            .find(|pool| pool.instrument_id() == order.instrument_id())
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short-cover borrow pool disappeared",
                )
            })?;
        borrow_candidate
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short-cover borrow pool is unavailable",
                )
            })?
            .close_borrowed(
                lot.borrow_id().to_owned(),
                format!("short-cover-close-{fill_id}"),
                quantity,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = self.accounts.positions().lots(order.account_id()).to_vec();
        let proposal = FillProposalV1::new(
            format!("proposal-{global_sequence}"),
            order.order_id().to_owned(),
            self.generation_id,
            self.tick,
            quantity,
            quote.clean_mark(),
            fill_price,
            impact_plan.temporary_impact,
            RateBps::default(),
            RateBps::default(),
            None,
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            self.tick,
            transaction_id,
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            false,
            None,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let final_tick = u64::from(self.ticks_per_day)
            .checked_sub(1)
            .zip(self.tick.checked_rem(u64::from(self.ticks_per_day)))
            .is_some_and(|(last, current)| last == current);
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            self.day_id,
            self.tick,
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            command.transaction_id().to_owned(),
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let mut accounts_candidate = self.accounts.clone();
        accounts_candidate
            .apply_fill(
                &command,
                Some(tick_command),
                plan.transaction().clone(),
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("short-cover cross-owner fill failed: {error}"),
                )
            })?;
        let next_tick_consumed = tick_consumed
            .checked_add(
                u64::try_from(requested)
                    .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "short cover quantity"))?,
            )
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "tick consumption overflow"))?;
        let next_day_consumed = day_consumed
            .checked_add(
                u64::try_from(requested)
                    .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "short cover quantity"))?,
            )
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "day consumption overflow"))?;
        self.accounts = accounts_candidate;
        self.stock_borrow_pools = borrow_candidate;
        self.short_position_books
            .insert(order.account_id().to_owned(), short_book);
        self.apply_player_impact(order.instrument_id(), impact_plan)?;
        self.tick_consumed
            .insert(order.instrument_id().to_owned(), next_tick_consumed);
        self.day_consumed
            .insert(order.instrument_id().to_owned(), next_day_consumed);
        Ok(Some(fill_id))
    }

    fn expire_day_orders(&mut self) -> Result<Vec<String>, LiveRuntimeError> {
        let mut orders: Vec<(String, String, u64)> = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.time_in_force() == TimeInForce::Day && !order.status().is_terminal()
            })
            .map(|order| {
                (
                    order.account_id().to_owned(),
                    order.order_id().to_owned(),
                    order.version(),
                )
            })
            .collect();
        orders.sort();
        let mut expired = Vec::new();
        for (account_id, order_id, version) in orders {
            let idempotency = stable_token(
                "live-day-expiry",
                &[&account_id, &order_id, &self.day_id.to_string()],
            );
            let command = OrderCancelCommandV1::new(
                account_id,
                order_id.clone(),
                version,
                OrderStatus::Expired,
                OrderReasonCode::DayExpired,
                self.tick,
                self.generation_id,
                idempotency,
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let result = self.cancel(&command)?;
            if result.status() == OrderCommandStatus::Expired {
                expired.push(order_id);
            }
        }
        expired.sort();
        Ok(expired)
    }

    fn mutation_candidate_without_tick_receipts(&self) -> Self {
        Self {
            generation_id: self.generation_id,
            day_id: self.day_id,
            tick: self.tick,
            ticks_per_day: self.ticks_per_day,
            max_active_orders: self.max_active_orders,
            reservation_policy: self.reservation_policy.clone(),
            quotes: self.quotes.clone(),
            account_ids: self.account_ids.clone(),
            accounts: self.accounts.clone(),
            margin_capacity: self.margin_capacity.clone(),
            stock_borrow_pools: self.stock_borrow_pools.clone(),
            short_position_books: self.short_position_books.clone(),
            risk_confirmation_states: self.risk_confirmation_states.clone(),
            circuit_breaker_states: self.circuit_breaker_states.clone(),
            liquidation_plans: self.liquidation_plans.clone(),
            commodity_contract_policy: self.commodity_contract_policy.clone(),
            commodity_margin_policy: self.commodity_margin_policy.clone(),
            commodity_contract_book: self.commodity_contract_book.clone(),
            official_close_history: self.official_close_history.clone(),
            tick_consumed: self.tick_consumed.clone(),
            day_consumed: self.day_consumed.clone(),
            tick_receipts: BTreeMap::new(),
            termination_receipts: self.termination_receipts.clone(),
        }
    }

    fn observe_official_close_quotes(&mut self) -> Result<(), LiveRuntimeError> {
        let mut candidate = self.official_close_history.clone();
        candidate
            .observe_committed_quotes(self.quotes.values())
            .map_err(official_close_failure)?;
        self.official_close_history = candidate;
        Ok(())
    }

    fn validate_state(&self) -> Result<(), LiveRuntimeError> {
        self.validate_quote_state(true)?;
        self.validate_owner_state()?;
        self.validate_margin_capacity()?;
        self.validate_stock_borrow_pools()?;
        self.validate_short_position_books()?;
        self.validate_risk_confirmation_states()?;
        self.validate_circuit_breaker_states()?;
        self.validate_liquidation_plans()?;
        self.validate_commodity_contract_state()?;
        self.validate_official_close_history()?;
        self.validate_tick_receipts()
    }

    fn validate_state_after_advance(
        &self,
        receipt: &LiveTickReceiptV1,
    ) -> Result<(), LiveRuntimeError> {
        self.validate_quote_state(false)?;
        self.validate_owner_state()?;
        self.validate_margin_capacity()?;
        self.validate_stock_borrow_pools()?;
        self.validate_short_position_books()?;
        self.validate_risk_confirmation_states()?;
        self.validate_circuit_breaker_states()?;
        self.validate_liquidation_plans()?;
        self.validate_commodity_contract_state()?;
        self.validate_official_close_history()?;
        self.validate_latest_tick_receipt(receipt)
    }

    fn validate_official_close_history(&self) -> Result<(), LiveRuntimeError> {
        self.official_close_history
            .validate_against_runtime(self.day_id, self.local_tick(), self.ticks_per_day)
            .map_err(official_close_failure)?;
        if !self
            .official_close_history
            .instrument_ids()
            .iter()
            .all(|instrument_id| self.quotes.contains_key(instrument_id))
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "official close history references an unknown quote instrument",
            ));
        }
        Ok(())
    }

    fn validate_circuit_breaker_states(&self) -> Result<(), LiveRuntimeError> {
        let policy = CircuitBreakerPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        if self.circuit_breaker_states.len() != self.quotes.len() {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "circuit breaker state set does not match quotes",
            ));
        }
        for (instrument_id, state) in &self.circuit_breaker_states {
            if !self.quotes.contains_key(instrument_id)
                || state.instrument_id() != instrument_id
                || state.policy() != policy
                || state.last_tick().is_some_and(|value| value > tick)
                || state.last_day().is_some_and(|value| value > self.day_id)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("circuit breaker state {instrument_id} is outside the runtime"),
                ));
            }
            encode_circuit_breaker_state(state)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        }
        Ok(())
    }

    fn validate_liquidation_plans(&self) -> Result<(), LiveRuntimeError> {
        let expected_policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        let current_tick = i64::try_from(self.tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        for (account_id, plan) in &self.liquidation_plans {
            LiquidationPlanSnapshotV1::new(plan.clone()).map_err(|error| {
                child(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("liquidation plan {account_id} is invalid: {error}"),
                )
            })?;
            if account_id != plan.account_id()
                || !self.account_ids.contains(account_id)
                || plan.risk_policy_id() != expected_policy_id
                || plan.last_risk_evidence().state_generation() != self.generation_id
                || plan.last_risk_evidence().as_of_tick() > current_tick
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("liquidation plan {account_id} is outside the runtime"),
                ));
            }
            if let Some(batch) = plan.pending_batch() {
                if !self.quotes.contains_key(batch.instrument_id()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "liquidation plan {account_id} references unknown instrument {}",
                            batch.instrument_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }

    fn validate_commodity_contract_state(&self) -> Result<(), LiveRuntimeError> {
        let decoded = validate_commodity_contract_owner(
            &self.account_ids,
            self.day_id,
            &self.commodity_contract_policy,
            &self.commodity_margin_policy,
            &self.commodity_contract_book,
        )?;
        if decoded != self.commodity_contract_book {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "commodity contract book is not canonical",
            ));
        }
        Ok(())
    }

    fn validate_margin_capacity(&self) -> Result<(), LiveRuntimeError> {
        if self.margin_capacity.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "margin-capacity registry generation differs from the runtime",
            ));
        }
        let expected_policy = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if self.margin_capacity.policy() != &expected_policy {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "margin-capacity registry uses another risk policy",
            ));
        }
        for account_id in self.margin_capacity.journals().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("margin-capacity account {account_id} is outside the runtime registry"),
                ));
            }
        }
        Ok(())
    }

    fn validate_stock_borrow_pools(&self) -> Result<(), LiveRuntimeError> {
        let policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let mut instruments = BTreeSet::new();
        for (pool_id, pool) in &self.stock_borrow_pools {
            if pool_id != pool.pool_id()
                || !instruments.insert(pool.instrument_id().to_owned())
                || !is_equity_instrument(pool.instrument_id())
                || !self.quotes.contains_key(pool.instrument_id())
                || pool.daily_fee_rate() != policy.daily_fee_rate()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("stock borrow pool {pool_id} is outside the runtime"),
                ));
            }
            for contract in pool.contracts() {
                if contract.lender_pool_id() != pool.pool_id()
                    || contract.instrument_id() != pool.instrument_id()
                    || !self.account_ids.contains(contract.account_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "stock borrow contract {} is outside pool {pool_id}",
                            contract.borrow_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }

    fn validate_borrow_fee_closure(&self, ledger: &LedgerSnapshot) -> Result<(), LiveRuntimeError> {
        let mut expected = BTreeMap::<String, Money>::new();
        for contract in self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
        {
            let current = expected
                .get(contract.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                contract.account_id().to_owned(),
                current
                    .checked_add(contract.total_accrued_fee())
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
            );
        }

        let mut expense = BTreeMap::<String, Money>::new();
        let mut payable = BTreeMap::<String, Money>::new();
        for (account_id, transactions) in ledger.transactions_by_account() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "borrow-fee ledger account is outside the runtime registry",
                ));
            }
            for transaction in transactions
                .iter()
                .filter(|transaction| transaction.kind() == LedgerTransactionKind::BorrowFeeAccrual)
            {
                let mut transaction_expense = Money::zero();
                let mut transaction_payable = Money::zero();
                for posting in transaction.postings() {
                    if posting.account_code() == AccountCode::BorrowFeeExpense {
                        transaction_expense = transaction_expense
                            .checked_add(posting.debit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                    if posting.account_code() == AccountCode::BorrowFeePayable {
                        transaction_payable = transaction_payable
                            .checked_add(posting.credit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                }
                if transaction_expense != transaction_payable {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "borrow-fee transaction does not close expense and payable",
                    ));
                }
                let current_expense = expense.get(account_id).copied().unwrap_or_else(Money::zero);
                expense.insert(
                    account_id.clone(),
                    current_expense
                        .checked_add(transaction_expense)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                );
                let current_payable = payable.get(account_id).copied().unwrap_or_else(Money::zero);
                payable.insert(
                    account_id.clone(),
                    current_payable
                        .checked_add(transaction_payable)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                );
            }
        }

        for account_id in &self.account_ids {
            let expected = expected
                .get(account_id)
                .copied()
                .unwrap_or_else(Money::zero);
            let expense = expense.get(account_id).copied().unwrap_or_else(Money::zero);
            let payable = payable.get(account_id).copied().unwrap_or_else(Money::zero);
            if expense != expected || payable != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("borrow-fee ledger closure differs for account {account_id}"),
                ));
            }
        }
        Ok(())
    }

    fn validate_short_position_books(&self) -> Result<(), LiveRuntimeError> {
        let mut global_lot_ids = BTreeSet::new();
        for (account_id, book) in &self.short_position_books {
            if book.account_id() != account_id || !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("short position book {account_id} is outside the runtime registry"),
                ));
            }
            encode_short_position_book_snapshot(book).map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("short position book {account_id} is not closed: {error}"),
                )
            })?;
            for lot in book.lots().values() {
                if !global_lot_ids.insert(lot.lot_id().to_owned())
                    || lot.account_id() != account_id
                    || !self.quotes.contains_key(lot.instrument_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "short lot {} is outside its account or market",
                            lot.lot_id()
                        ),
                    ));
                }
                let contract = self
                    .stock_borrow_pools
                    .values()
                    .flat_map(StockBorrowPoolV1::contracts)
                    .find(|contract| contract.borrow_id() == lot.borrow_id());
                if !contract.is_some_and(|contract| {
                    contract.account_id() == account_id
                        && contract.instrument_id() == lot.instrument_id()
                        && matches!(
                            contract.status(),
                            StockBorrowContractStatusV1::Active
                                | StockBorrowContractStatusV1::Recalled
                                | StockBorrowContractStatusV1::BuyInRequired
                        )
                        && contract.remaining_quantity() == lot.quantity()
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "short lot {} does not close over its active borrow contract",
                            lot.lot_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }

    fn validate_risk_confirmation_states(&self) -> Result<(), LiveRuntimeError> {
        let policy = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let policy_id = policy.policy_id();
        for (account_id, state) in &self.risk_confirmation_states {
            if !self.account_ids.contains(account_id)
                || state.account_id() != account_id
                || state.risk_policy_id() != policy_id
                || state.last_evidence().is_some_and(|evidence| {
                    evidence.as_of_tick() < 0
                        || u64::try_from(evidence.as_of_tick()).unwrap_or(u64::MAX) > self.tick
                })
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("risk confirmation state {account_id} is outside the runtime"),
                ));
            }
        }
        Ok(())
    }

    fn validate_quote_state(&self, recompute_hashes: bool) -> Result<(), LiveRuntimeError> {
        for (instrument_id, quote) in &self.quotes {
            if quote.instrument_id() != instrument_id {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "quote map key differs from its instrument",
                ));
            }
            if quote.generation_id() != self.generation_id.to_string() {
                return Err(failure(
                    LiveRuntimeErrorCode::GenerationMismatch,
                    "quote generation differs from the runtime",
                ));
            }
            if (quote.day_id(), quote.tick()) > (self.day_id, self.local_tick()) {
                return Err(failure(
                    LiveRuntimeErrorCode::GenerationMismatch,
                    format!(
                        "quote is newer than the runtime day/tick: quote={}/{} runtime={}/{}",
                        quote.day_id(),
                        quote.tick(),
                        self.day_id,
                        self.local_tick()
                    ),
                ));
            }
            if recompute_hashes {
                let recomputed = quote
                    .recompute_hash()
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
                if recomputed != quote.snapshot_hash() {
                    return Err(failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        "quote hash does not re-derive",
                    ));
                }
            }
            if self.tick_consumed.get(instrument_id).copied().unwrap_or(0)
                > u64::try_from(quote.tick_budget().units()).unwrap_or(0)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "tick consumption exceeds the quote tick budget",
                ));
            }
            if self.day_consumed.get(instrument_id).copied().unwrap_or(0)
                > u64::try_from(quote.daily_player_budget().units()).unwrap_or(0)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "day consumption exceeds the quote daily budget",
                ));
            }
        }
        for instrument_id in self.tick_consumed.keys().chain(self.day_consumed.keys()) {
            if !self.quotes.contains_key(instrument_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    instrument_id,
                ));
            }
        }
        Ok(())
    }

    fn validate_owner_state(&self) -> Result<(), LiveRuntimeError> {
        let ledger_snapshot = self
            .accounts
            .ledger()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let position_snapshot = self
            .accounts
            .positions()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
        self.validate_owner_accounts(&ledger_snapshot, &position_snapshot)?;
        self.validate_order_closure()?;
        self.validate_cash_reservation_closure()?;
        self.validate_position_reservation_closure()?;
        self.validate_short_reservation_closure()?;
        self.validate_borrow_fee_closure(&ledger_snapshot)?;
        self.validate_position_ledger_closure(&ledger_snapshot, &position_snapshot)?;
        self.termination_receipts
            .validate_against_ledger(self.accounts.ledger())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("termination receipt closure failed: {error}"),
                )
            })?;
        for record in self.termination_receipts.records() {
            let settlement = record.command().settlement();
            if settlement.expected_generation_id() != self.generation_id
                || !self.account_ids.contains(settlement.account_id())
                || !self.quotes.contains_key(settlement.instrument_id())
                || self
                    .accounts
                    .positions()
                    .committed_version(settlement.account_id())
                    < record.after_position_version()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "termination receipt is outside the runtime registry or position history",
                ));
            }
        }
        Ok(())
    }

    fn validate_latest_tick_receipt(
        &self,
        receipt: &LiveTickReceiptV1,
    ) -> Result<(), LiveRuntimeError> {
        if (receipt.to_day_id, receipt.to_tick) != (self.day_id, self.tick) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "latest tick receipt does not reach the runtime tick",
            ));
        }
        if receipt.fill_ids.windows(2).any(|pair| pair[0] >= pair[1])
            || receipt
                .expired_order_ids
                .windows(2)
                .any(|pair| pair[0] >= pair[1])
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "latest tick receipt evidence is not strictly ordered",
            ));
        }
        for fill_id in &receipt.fill_ids {
            let fill = self.accounts.orders().fill_by_id(fill_id).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} is not committed"),
                )
            })?;
            let tick_command = fill.tick_command().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} is missing its tick command"),
                )
            })?;
            if tick_command.day_id() != receipt.from_day_id
                || tick_command.tick() != receipt.from_tick
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} belongs to another tick"),
                ));
            }
        }
        let order_snapshot = self.accounts.orders().snapshot();
        for order_id in &receipt.expired_order_ids {
            let mut matching = order_snapshot
                .orders()
                .iter()
                .filter(|order| order.order_id() == order_id);
            let order = matching.next().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} is missing"),
                )
            })?;
            if matching.next().is_some() || order.status() != OrderStatus::Expired {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} is not uniquely expired"),
                ));
            }
            let event = self
                .accounts
                .orders()
                .events(order.account_id(), order.order_id())
                .last()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("tick receipt expired order {order_id} has no event"),
                    )
                })?;
            // 跨日 GTD 到期在新区日的第一个 tick 执行；普通 DAY 到期仍绑定本次推进的源 tick，
            // 因此回执校验必须同时接受这两个合法事件 tick。
            if event.to_status() != OrderStatus::Expired
                || (event.tick() != receipt.from_tick && event.tick() != receipt.to_tick)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} belongs to another tick"),
                ));
            }
        }
        Ok(())
    }

    fn validate_tick_receipts(&self) -> Result<(), LiveRuntimeError> {
        let mut receipts = self.tick_receipts.values().collect::<Vec<_>>();
        receipts.sort_by_key(|receipt| {
            (
                receipt.from_day_id,
                receipt.from_tick,
                receipt.request_id.as_str(),
            )
        });
        let mut previous_to = None;
        let mut fill_ids = BTreeSet::<&str>::new();
        let mut expired_order_ids = BTreeSet::<&str>::new();
        for receipt in &receipts {
            let next_tick = receipt.from_tick.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "tick receipt source tick overflow",
                )
            })?;
            let rollover = next_tick
                .checked_rem(u64::from(self.ticks_per_day))
                .is_some_and(|value| value == 0);
            let expected_day = if rollover {
                receipt.from_day_id.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "tick receipt source day overflow",
                    )
                })?
            } else {
                receipt.from_day_id
            };
            if receipt.to_tick != next_tick
                || receipt.to_day_id != expected_day
                || (receipt.to_day_id, receipt.to_tick) > (self.day_id, self.tick)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipt time range is not contiguous",
                ));
            }
            let from = (receipt.from_day_id, receipt.from_tick);
            if previous_to.is_some_and(|previous| previous != from) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipts contain a gap or overlap",
                ));
            }
            previous_to = Some((receipt.to_day_id, receipt.to_tick));
            if receipt.fill_ids.windows(2).any(|pair| pair[0] >= pair[1])
                || receipt
                    .expired_order_ids
                    .windows(2)
                    .any(|pair| pair[0] >= pair[1])
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipt evidence is not strictly ordered",
                ));
            }
            for fill_id in &receipt.fill_ids {
                if !fill_ids.insert(fill_id.as_str()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipts contain a duplicate fill identity",
                    ));
                }
            }
            for order_id in &receipt.expired_order_ids {
                if !expired_order_ids.insert(order_id.as_str()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipts contain a duplicate expired order identity",
                    ));
                }
            }
        }
        if let Some(last) = previous_to {
            if last != (self.day_id, self.tick) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "latest tick receipt does not reach the runtime tick",
                ));
            }
        }
        let order_snapshot = self.accounts.orders().snapshot();
        let committed_fill_ids = order_snapshot
            .fills()
            .iter()
            .map(|fill| fill.command().fill_id())
            .collect::<BTreeSet<_>>();
        if fill_ids != committed_fill_ids {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "tick receipt fill identities differ from committed fills",
            ));
        }
        let fill_expired_order_ids = order_snapshot
            .fills()
            .iter()
            .filter(|fill| fill.command().expire_remainder())
            .map(|fill| fill.command().order_id())
            .collect::<BTreeSet<_>>();
        if expired_order_ids
            .intersection(&fill_expired_order_ids)
            .next()
            .is_some()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "expired order evidence appears in both receipt and fill remainder",
            ));
        }
        let accounted_expired_order_ids = expired_order_ids
            .iter()
            .copied()
            .chain(fill_expired_order_ids.iter().copied())
            .collect::<BTreeSet<_>>();
        let committed_expired_order_ids = order_snapshot
            .orders()
            .iter()
            .filter(|order| order.status() == OrderStatus::Expired)
            .map(|order| order.order_id())
            .collect::<BTreeSet<_>>();
        if accounted_expired_order_ids != committed_expired_order_ids {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "tick receipt expired identities differ from committed expirations",
            ));
        }
        for receipt in receipts {
            for order_id in &receipt.expired_order_ids {
                if !order_snapshot.orders().iter().any(|order| {
                    order.order_id() == order_id && order.status() == OrderStatus::Expired
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipt references a non-expired order",
                    ));
                }
            }
        }
        Ok(())
    }

    fn validate_owner_accounts(
        &self,
        ledger: &LedgerSnapshot,
        positions: &RuntimePositionSnapshotV1,
    ) -> Result<(), LiveRuntimeError> {
        for account_id in ledger.transactions_by_account().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("ledger account {account_id} is outside the runtime registry"),
                ));
            }
        }
        for account_id in positions.accounts().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("position account {account_id} is outside the runtime registry"),
                ));
            }
        }
        for order in self.accounts.orders().snapshot().orders() {
            if !self.account_ids.contains(order.account_id()) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "order account is outside the runtime registry",
                ));
            }
            if order.generation_id() != self.generation_id {
                return Err(failure(
                    LiveRuntimeErrorCode::GenerationMismatch,
                    "order generation differs from the runtime",
                ));
            }
            if !self.quotes.contains_key(order.instrument_id()) {
                return Err(failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    order.instrument_id(),
                ));
            }
        }
        Ok(())
    }

    fn validate_order_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut active = BTreeMap::<String, u64>::new();
        for order in self.accounts.orders().snapshot().orders() {
            let reservation = order.reservation_id().map(|reservation_id| {
                self.accounts
                    .orders()
                    .reservation(reservation_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "order reservation reference is missing",
                        )
                    })
            });
            let reservation = match reservation {
                Some(reservation) => Some(reservation?),
                None => None,
            };
            if !order.status().is_terminal() {
                let count = active.entry(order.account_id().to_owned()).or_insert(0);
                *count = count.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "active order count overflow",
                    )
                })?;
            }
            if let Some(reservation) = reservation {
                if reservation.account_id() != order.account_id()
                    || reservation.order_id() != order.order_id()
                    || reservation.instrument_id() != order.instrument_id()
                    || reservation.generation_id() != self.generation_id
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "order and reservation identity disagree",
                    ));
                }
                let expected_state = match order.status() {
                    OrderStatus::Completed => ReservationState::Consumed,
                    OrderStatus::Cancelled
                    | OrderStatus::PartiallyFilledCancelled
                    | OrderStatus::Expired => ReservationState::Released,
                    OrderStatus::PendingTrigger
                    | OrderStatus::Active
                    | OrderStatus::PartiallyFilled
                    | OrderStatus::PendingProtection
                    | OrderStatus::Suspended => ReservationState::Held,
                    OrderStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "rejected order must not retain a reservation",
                        ));
                    }
                };
                if reservation.state() != expected_state {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "order status and reservation state disagree",
                    ));
                }
            } else if !order.status().is_terminal() || order.status() == OrderStatus::Completed {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "nonterminal or completed order is missing its reservation",
                ));
            }
        }
        if active.values().any(|count| *count > self.max_active_orders) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "active order count exceeds the configured limit",
            ));
        }
        Ok(())
    }

    fn validate_cash_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut expected = BTreeMap::<String, Money>::new();
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.state() != ReservationState::Held {
                continue;
            }
            let reservation_already_released = self
                .accounts
                .orders()
                .order(reservation.account_id(), reservation.order_id())
                .is_some_and(|order| {
                    fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                })
                && self
                    .accounts
                    .orders()
                    .snapshot()
                    .fills()
                    .iter()
                    .any(|fill| fill.command().order_id() == reservation.order_id());
            if reservation_already_released {
                continue;
            }
            let total = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if total.minor_units() <= 0 {
                continue;
            }
            let current = expected
                .get(reservation.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                reservation.account_id().to_owned(),
                money_add(current, total)?,
            );
        }
        for position in self.commodity_contract_book.positions().values() {
            let current = expected
                .get(position.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                position.account_id().to_owned(),
                money_add(current, position.initial_margin())?,
            );
        }
        for account_id in &self.account_ids {
            let ledger = self
                .accounts
                .ledger()
                .account_projection(account_id)
                .balance_of(AccountCode::CashReservedOrder)
                .net_debit()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            let expected = expected
                .get(account_id)
                .copied()
                .unwrap_or_else(Money::zero);
            if ledger != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "reserved cash ledger/order closure differs for {account_id}: ledger={} expected={}",
                        ledger.minor_units(),
                        expected.minor_units()
                    ),
                ));
            }
        }
        Ok(())
    }

    fn validate_position_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal() || order.side() != OrderSide::Sell {
                continue;
            }
            let reserved = self
                .reservation_for_order(order)
                .filter(|reservation| {
                    reservation.state() == ReservationState::Held
                        && reservation.kind() == ReservationKind::CloseLong
                })
                .map_or(0, |reservation| {
                    let quantity =
                        if fill_policy_uses_shared_remainder_reservation(order.fill_policy()) {
                            order.remaining_quantity().units()
                        } else {
                            reservation.reserved_quantity().units()
                        };
                    u64::try_from(quantity).unwrap_or(0)
                });
            if reserved == 0 {
                continue;
            }
            let available = self.available_position(
                order.account_id(),
                order.instrument_id(),
                Some(order.order_id()),
            )?;
            let available = u64::try_from(available).map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "available sell quantity is negative",
                )
            })?;
            if reserved > available {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held sell reservation exceeds long-position quantity",
                ));
            }
        }
        Ok(())
    }

    fn validate_short_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut held_short = BTreeMap::new();
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.kind() == ReservationKind::OpenShort
                && reservation.state() == ReservationState::Held
            {
                held_short.insert(reservation.reservation_id(), reservation);
            }
        }
        for reservation in held_short.values() {
            let pool = self
                .stock_borrow_pools
                .values()
                .find(|pool| pool.instrument_id() == reservation.instrument_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "held short reservation is missing its borrow pool",
                    )
                })?;
            if pool.active_reservation_quantity(reservation.reservation_id())
                != Some(reservation.reserved_quantity())
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held short reservation differs from borrow pool quantity",
                ));
            }
            let margin_ok = self
                .margin_capacity
                .journal(reservation.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()))
                .is_some_and(|entry| {
                    entry.is_held()
                        && entry.amount() == reservation.margin_capacity_amount()
                        && entry.order_id() == reservation.order_id()
                });
            if !margin_ok {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held short reservation is missing its margin capacity",
                ));
            }
        }
        for pool in self.stock_borrow_pools.values() {
            for request_id in pool.active_reservation_ids() {
                if !held_short
                    .get(request_id.as_str())
                    .is_some_and(|reservation| reservation.instrument_id() == pool.instrument_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "borrow pool reservation is missing its held short order",
                    ));
                }
            }
        }
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.kind() != ReservationKind::CloseShort
                || reservation.state() != ReservationState::Held
            {
                continue;
            }
            let order = self
                .accounts
                .orders()
                .order(reservation.account_id(), reservation.order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "held short-cover reservation is missing its order",
                    )
                })?;
            if order.status().is_terminal() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "terminal order retains a held short-cover reservation",
                ));
            }
            let available = self.available_short_quantity(
                reservation.account_id(),
                reservation.instrument_id(),
                Some(reservation.order_id()),
            )?;
            if available < reservation.reserved_quantity().units() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "held short-cover reservation {} exceeds available short quantity {}",
                        reservation.reserved_quantity().units(),
                        available
                    ),
                ));
            }
        }
        Ok(())
    }

    fn validate_position_ledger_closure(
        &self,
        ledger: &LedgerSnapshot,
        positions: &RuntimePositionSnapshotV1,
    ) -> Result<(), LiveRuntimeError> {
        let mut ledger_carrying = BTreeMap::<(String, String), Money>::new();
        let mut ledger_quantity = BTreeMap::<(String, String), i64>::new();
        for (account_id, transactions) in ledger.transactions_by_account() {
            for transaction in transactions {
                for posting in transaction.postings() {
                    if posting.account_code() != AccountCode::LongPosition {
                        continue;
                    }
                    let instrument_id = posting.instrument_id().ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "long-position posting is missing its instrument",
                        )
                    })?;
                    let quantity = posting.quantity().ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "long-position posting is missing its quantity",
                        )
                    })?;
                    let net = posting
                        .debit_amount()
                        .checked_sub(posting.credit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
                    let key = (account_id.clone(), instrument_id.to_owned());
                    let current = ledger_carrying
                        .get(&key)
                        .copied()
                        .unwrap_or_else(Money::zero);
                    ledger_carrying.insert(key.clone(), money_add(current, net)?);
                    let signed_quantity = if posting.debit_amount().minor_units() > 0 {
                        quantity
                    } else {
                        quantity.checked_neg().ok_or_else(|| {
                            failure(
                                LiveRuntimeErrorCode::Overflow,
                                "long-position posting quantity overflow",
                            )
                        })?
                    };
                    let current_quantity = ledger_quantity.get(&key).copied().unwrap_or(0_i64);
                    ledger_quantity.insert(
                        key,
                        current_quantity
                            .checked_add(signed_quantity)
                            .ok_or_else(|| {
                                failure(
                                    LiveRuntimeErrorCode::Overflow,
                                    "long-position posting quantity aggregation overflow",
                                )
                            })?,
                    );
                }
            }
        }
        let mut expected_carrying = BTreeMap::<(String, String), Money>::new();
        let mut expected_quantity = BTreeMap::<(String, String), i64>::new();
        for account in positions.accounts().values() {
            for lot in account.lots() {
                let key = (
                    account.account_id().to_owned(),
                    lot.instrument_id().to_owned(),
                );
                let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "position lot quantity exceeds i64",
                    )
                })?;
                let cost = checked_money_product(lot.cost_per_unit(), quantity)?;
                let current_carrying = expected_carrying
                    .get(&key)
                    .copied()
                    .unwrap_or_else(Money::zero);
                expected_carrying.insert(key.clone(), money_add(current_carrying, cost)?);
                let current_quantity = expected_quantity.get(&key).copied().unwrap_or(0_i64);
                expected_quantity.insert(
                    key,
                    current_quantity.checked_add(quantity).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "position quantity aggregation overflow",
                        )
                    })?,
                );
            }
        }
        ledger_carrying.retain(|_, value| value.minor_units() != 0);
        expected_carrying.retain(|_, value| value.minor_units() != 0);
        ledger_quantity.retain(|_, value| *value != 0);
        expected_quantity.retain(|_, value| *value != 0);
        if ledger_carrying != expected_carrying {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "per-instrument long-position ledger carrying amount is not closed",
            ));
        }
        if ledger_quantity != expected_quantity {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "per-instrument long-position ledger quantity is not closed",
            ));
        }
        Ok(())
    }

    fn reservation_for_order(&self, order: &OrderV2) -> Option<ReservationV1> {
        order
            .reservation_id()
            .and_then(|reservation_id| self.accounts.orders().reservation(reservation_id))
            .cloned()
    }

    fn available_position(
        &self,
        account_id: &str,
        instrument_id: &str,
        excluded_order_id: Option<&str>,
    ) -> Result<i64, LiveRuntimeError> {
        let total =
            total_position_units(self.accounts.positions().lots(account_id), instrument_id)?;
        let total = i64::try_from(total).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "position quantity exceeds i64",
            )
        })?;
        let mut reserved = 0_i64;
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal()
                || order.side() != OrderSide::Sell
                || order.account_id() != account_id
                || order.instrument_id() != instrument_id
                || excluded_order_id == Some(order.order_id())
            {
                continue;
            }
            let Some(reservation) = self.reservation_for_order(order) else {
                continue;
            };
            if reservation.state() != ReservationState::Held {
                continue;
            }
            if reservation.kind() != ReservationKind::CloseLong {
                continue;
            }
            reserved = reserved
                .checked_add(reservation.reserved_quantity().units())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "reserved position quantity overflow",
                    )
                })?;
        }
        total.checked_sub(reserved).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "reserved sell quantity exceeds total position",
            )
        })
    }

    fn available_short_quantity(
        &self,
        account_id: &str,
        instrument_id: &str,
        excluded_order_id: Option<&str>,
    ) -> Result<i64, LiveRuntimeError> {
        let total = self
            .short_position_books
            .get(account_id)
            .map_or(0_i64, |book| {
                book.lots()
                    .values()
                    .filter(|lot| lot.instrument_id() == instrument_id)
                    .try_fold(0_i64, |sum, lot| sum.checked_add(lot.quantity().units()))
                    .unwrap_or(i64::MAX)
            });
        if total == i64::MAX {
            return Err(failure(
                LiveRuntimeErrorCode::Overflow,
                "short quantity exceeds i64",
            ));
        }
        let max_single_lot = self
            .short_position_books
            .get(account_id)
            .and_then(|book| {
                book.lots()
                    .values()
                    .filter(|lot| lot.instrument_id() == instrument_id)
                    .map(|lot| lot.quantity().units())
                    .max()
            })
            .unwrap_or(0);
        let mut reserved = 0_i64;
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal()
                || order.side() != OrderSide::Buy
                || order.account_id() != account_id
                || order.instrument_id() != instrument_id
                || excluded_order_id == Some(order.order_id())
            {
                continue;
            }
            let Some(reservation) = self.reservation_for_order(order) else {
                continue;
            };
            if reservation.kind() != ReservationKind::CloseShort
                || reservation.state() != ReservationState::Held
            {
                continue;
            }
            reserved = reserved
                .checked_add(reservation.reserved_quantity().units())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "reserved short quantity overflow",
                    )
                })?;
        }
        let unreserved = total.checked_sub(reserved).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "reserved cover quantity exceeds short position",
            )
        })?;
        Ok(unreserved.min(max_single_lot))
    }

    fn require_account(&self, account_id: &str) -> Result<(), LiveRuntimeError> {
        if self.account_ids.contains(account_id) {
            Ok(())
        } else {
            Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("unknown account {account_id}"),
            ))
        }
    }

    fn require_instrument(
        &self,
        instrument_id: &str,
    ) -> Result<&LiquiditySnapshot, LiveRuntimeError> {
        self.quotes
            .get(instrument_id)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, instrument_id))
    }

    fn require_current_instrument(
        &self,
        instrument_id: &str,
    ) -> Result<&LiquiditySnapshot, LiveRuntimeError> {
        let quote = self.require_instrument(instrument_id)?;
        validate_quote_time_fence(
            quote,
            self.generation_id,
            self.day_id,
            self.local_tick(),
            LiveRuntimeErrorCode::QuoteNotAdvanced,
        )?;
        Ok(quote)
    }

    fn ensure_quotes_current(&self) -> Result<(), LiveRuntimeError> {
        for (instrument_id, quote) in &self.quotes {
            validate_current_quote_shape(
                quote,
                self.generation_id,
                self.day_id,
                self.local_tick(),
                self.day_consumed.get(instrument_id).copied().unwrap_or(0),
            )
            .map_err(|error| {
                if error.code() == LiveRuntimeErrorCode::QuoteNotAdvanced {
                    error
                } else {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("quote {instrument_id} is invalid: {error}"),
                    )
                }
            })?;
        }
        Ok(())
    }
}

struct SubmissionPlanV1 {
    order_id: String,
    reservation: ReservationV1,
    preview: LiveOrderPreviewV1,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum ReservationIntentV1 {
    Cash,
    MarginLong,
    Short,
    CloseShort,
}

impl ReservationIntentV1 {
    const fn expected_kind(self, side: OrderSide) -> ReservationKind {
        match self {
            Self::Cash if matches!(side, OrderSide::Buy) => ReservationKind::OpenCashBuy,
            Self::Cash => ReservationKind::CloseLong,
            Self::MarginLong => ReservationKind::OpenMarginLong,
            Self::Short => ReservationKind::OpenShort,
            Self::CloseShort => ReservationKind::CloseShort,
        }
    }
}

fn opening_balance_transaction(
    account: &LiveAccountBootstrapV1,
    tick: u64,
) -> Result<Option<LedgerTransaction>, LiveRuntimeError> {
    let mut carrying_by_instrument = BTreeMap::<String, (i64, Money)>::new();
    for lot in &account.positions {
        let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "bootstrap lot quantity exceeds i64",
            )
        })?;
        let carrying = checked_money_product(lot.cost_per_unit(), quantity)?;
        let entry = carrying_by_instrument
            .entry(lot.instrument_id().to_owned())
            .or_insert((0, Money::zero()));
        entry.0 = entry.0.checked_add(quantity).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "bootstrap instrument quantity overflow",
            )
        })?;
        entry.1 = money_add(entry.1, carrying)?;
    }
    let mut postings = Vec::new();
    let mut total = account.cash;
    if account.cash.minor_units() > 0 {
        postings.push(
            LedgerPosting::debit_posting(AccountCode::CashFree, account.cash)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
    }
    for (instrument_id, (quantity, carrying)) in carrying_by_instrument {
        if quantity <= 0 || carrying.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "bootstrap position carrying amount must be positive",
            ));
        }
        total = money_add(total, carrying)?;
        postings.push(
            LedgerPosting::new(
                AccountCode::LongPosition,
                carrying,
                Money::zero(),
                Some(instrument_id),
                Some(quantity),
                None,
                None,
                Some("opening-position".to_owned()),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
    }
    if total.minor_units() == 0 {
        return Ok(None);
    }
    postings.push(
        LedgerPosting::credit_posting(AccountCode::ExternalFleet, total)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
    );
    LedgerTransaction::new(
        format!("open-{}", account.account_id),
        account.account_id.clone(),
        format!("open/{}", account.account_id),
        tick,
        LedgerTransactionKind::OpeningBalance,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        postings,
    )
    .map(Some)
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}

fn reservation_transaction(
    command: &OrderSubmissionCommandV1,
    reservation: &ReservationV1,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let amount = reservation
        .total_cash_reservation()
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
    if amount.minor_units() <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "order reservation cash must be positive",
        ));
    }
    let transaction_id = stable_id(
        "reserve",
        &[command.account_id(), command.idempotency_key()],
    );
    let idempotency_key = stable_token(
        "live-order-reservation",
        &[command.account_id(), command.idempotency_key()],
    );
    LedgerTransaction::new(
        transaction_id,
        command.account_id().to_owned(),
        idempotency_key,
        command.created_moment(),
        LedgerTransactionKind::OrderReservation,
        LedgerStatus::Committed,
        Some(command.idempotency_key().to_owned()),
        Some(stable_token(
            "live-order-reservation-source",
            &[command.account_id(), command.idempotency_key()],
        )),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashReservedOrder, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            LedgerPosting::credit_posting(AccountCode::CashFree, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        ],
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}

fn release_transaction(
    command: &OrderCancelCommandV1,
    reservation: &ReservationV1,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let amount = reservation
        .total_cash_reservation()
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
    if amount.minor_units() <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "order reservation release cash must be positive",
        ));
    }
    let transaction_id = stable_id(
        "release",
        &[
            command.account_id(),
            command.order_id(),
            command.idempotency_key(),
        ],
    );
    let idempotency_key = stable_token(
        "live-order-release",
        &[
            command.account_id(),
            command.order_id(),
            command.idempotency_key(),
        ],
    );
    LedgerTransaction::new(
        transaction_id,
        command.account_id().to_owned(),
        idempotency_key,
        command.tick(),
        LedgerTransactionKind::OrderReservation,
        LedgerStatus::Committed,
        Some(command.idempotency_key().to_owned()),
        Some(stable_token(
            "live-order-release-source",
            &[
                command.account_id(),
                command.order_id(),
                command.idempotency_key(),
            ],
        )),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            LedgerPosting::credit_posting(AccountCode::CashReservedOrder, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        ],
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}

fn fill_policy_keeps_remainder_active(
    fill_policy: OrderFillPolicy,
    expire_remainder: bool,
) -> bool {
    match fill_policy {
        OrderFillPolicy::PartialCancel => false,
        OrderFillPolicy::RemainingActive => true,
        OrderFillPolicy::Day => !expire_remainder,
    }
}

fn fill_policy_uses_shared_remainder_reservation(fill_policy: OrderFillPolicy) -> bool {
    matches!(
        fill_policy,
        OrderFillPolicy::RemainingActive | OrderFillPolicy::Day
    )
}

#[allow(clippy::too_many_arguments)]
fn fill_transaction(
    order: &OrderV2,
    reservation: &ReservationV1,
    release_cash_reservation: bool,
    quantity: Quantity,
    notional: Money,
    fee: Money,
    tick: u64,
    transaction_id: &str,
    idempotency_key: &str,
    fill_id: &str,
    current_lots: &[PositionLotV1],
    margin_long_repayment: Money,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let mut postings = Vec::new();
    match order.side() {
        OrderSide::Buy => {
            let reserved = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let actual = money_add(notional, fee)?;
            postings.push(
                LedgerPosting::new(
                    AccountCode::LongPosition,
                    notional,
                    Money::zero(),
                    Some(order.instrument_id().to_owned()),
                    Some(quantity.units()),
                    None,
                    None,
                    Some("cash-buy".to_owned()),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            if reservation.kind() == ReservationKind::OpenMarginLong {
                postings.push(
                    LedgerPosting::credit_posting(AccountCode::MarginLoan, notional)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
                if release_cash_reservation {
                    if fee > reserved {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            "margin-long fee exceeds reserved cash",
                        ));
                    }
                    let returned = reserved
                        .checked_sub(fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    if returned.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::debit_posting(AccountCode::CashFree, returned).map_err(
                                |error| child(LiveRuntimeErrorCode::LedgerRejected, error),
                            )?,
                        );
                    }
                    if reserved.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::credit_posting(AccountCode::CashReservedOrder, reserved)
                                .map_err(|error| {
                                    child(LiveRuntimeErrorCode::LedgerRejected, error)
                                })?,
                        );
                    }
                } else if fee.minor_units() > 0 {
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashFree, fee)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                }
            } else {
                if release_cash_reservation {
                    if actual > reserved {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            "fill cost exceeds the order cash reservation",
                        ));
                    }
                    let returned = reserved
                        .checked_sub(actual)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    if returned.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::debit_posting(AccountCode::CashFree, returned).map_err(
                                |error| child(LiveRuntimeErrorCode::LedgerRejected, error),
                            )?,
                        );
                    }
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashReservedOrder, reserved)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                } else {
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashFree, actual)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                }
            }
            if fee.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::FeeExpense, fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
        }
        OrderSide::Sell => {
            if fee > notional {
                return Err(failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    "sell fee exceeds notional",
                ));
            }
            let proceeds = notional
                .checked_sub(fee)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let loan_repayment = if margin_long_repayment < proceeds {
                margin_long_repayment
            } else {
                proceeds
            };
            let cash_increase = proceeds
                .checked_sub(loan_repayment)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            if loan_repayment.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::MarginLoan, loan_repayment)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            if cash_increase.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::CashFree, cash_increase)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            if fee.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::FeeExpense, fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            let carrying =
                carrying_of_consumed_lots(current_lots, order.instrument_id(), quantity.units())?;
            postings.push(
                LedgerPosting::new(
                    AccountCode::LongPosition,
                    Money::zero(),
                    carrying,
                    Some(order.instrument_id().to_owned()),
                    Some(quantity.units()),
                    None,
                    None,
                    Some("cash-sell".to_owned()),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            if notional > carrying {
                let gain = notional
                    .checked_sub(carrying)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                postings.push(
                    LedgerPosting::credit_posting(AccountCode::RealizedPnl, gain)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            } else if carrying > notional {
                let loss = carrying
                    .checked_sub(notional)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::RealizedPnl, loss)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
        }
    }
    LedgerTransaction::new(
        transaction_id.to_owned(),
        order.account_id().to_owned(),
        idempotency_key.to_owned(),
        tick,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(fill_id.to_owned()),
        Some(format!("sector_bourse.fill/{fill_id}")),
        None,
        None,
        postings,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}

fn resulting_lots(
    current: &[PositionLotV1],
    order: &OrderV2,
    fill_price: Price,
    quantity: i64,
    tick: u64,
    fill_id: &str,
) -> Result<Vec<PositionLotV1>, LiveRuntimeError> {
    let mut lots = current.to_vec();
    match order.side() {
        OrderSide::Buy => {
            lots.push(
                PositionLotV1::new(
                    stable_id("lot", &[fill_id]),
                    order.instrument_id().to_owned(),
                    u64::try_from(quantity).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "buy quantity exceeds u64")
                    })?,
                    tick,
                    Money::from_minor_units(fill_price.raw()),
                    fill_id.to_owned(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            );
        }
        OrderSide::Sell => {
            lots = consume_fifo_lots(&lots, order.instrument_id(), quantity)?;
        }
    }
    lots.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    Ok(lots)
}

fn consume_fifo_lots(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Vec<PositionLotV1>, LiveRuntimeError> {
    let allocations = fifo_lot_allocations(current, instrument_id, quantity)?;
    let allocation_by_id = allocations
        .iter()
        .map(|allocation| (allocation.lot_id.as_str(), allocation.taken))
        .collect::<BTreeMap<_, _>>();
    let mut result = Vec::with_capacity(current.len());
    for lot in current {
        let Some(taken) = allocation_by_id.get(lot.lot_id()).copied() else {
            result.push(lot.clone());
            continue;
        };
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        if taken == lot_quantity {
            continue;
        }
        result.push(
            PositionLotV1::new(
                lot.lot_id().to_owned(),
                lot.instrument_id().to_owned(),
                u64::try_from(lot_quantity.checked_sub(taken).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "remaining lot quantity underflow",
                    )
                })?)
                .map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "remaining lot quantity exceeds u64",
                    )
                })?,
                lot.opened_tick(),
                lot.cost_per_unit(),
                lot.source_fill_id().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
        );
    }
    Ok(result)
}

struct LotAllocationV1 {
    lot_id: String,
    taken: i64,
}

fn fifo_lot_allocations(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Vec<LotAllocationV1>, LiveRuntimeError> {
    if quantity <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "sell quantity must be positive",
        ));
    }
    let mut ordered = current
        .iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .cloned()
        .collect::<Vec<_>>();
    ordered.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    let available = ordered.iter().try_fold(0_u64, |total, lot| {
        total
            .checked_add(lot.signed_quantity())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position quantity overflow"))
    })?;
    if available < u64::try_from(quantity).unwrap_or(u64::MAX) {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "sell quantity exceeds committed lots",
        ));
    }
    let mut remaining = quantity;
    let mut allocations = Vec::new();
    for lot in &ordered {
        if remaining == 0 {
            break;
        }
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        let taken = remaining.min(lot_quantity);
        remaining = remaining.checked_sub(taken).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "consumed lot quantity underflow",
            )
        })?;
        allocations.push(LotAllocationV1 {
            lot_id: lot.lot_id().to_owned(),
            taken,
        });
    }
    if remaining != 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "sell quantity was not fully allocated",
        ));
    }
    Ok(allocations)
}

fn carrying_of_consumed_lots(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Money, LiveRuntimeError> {
    let mut ordered = current
        .iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .cloned()
        .collect::<Vec<_>>();
    ordered.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    let mut remaining = quantity;
    let mut carrying = Money::zero();
    for lot in ordered {
        if remaining <= 0 {
            break;
        }
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        let taken = remaining.min(lot_quantity);
        carrying = money_add(carrying, checked_money_product(lot.cost_per_unit(), taken)?)?;
        remaining = remaining.checked_sub(taken).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "carrying quantity underflow",
            )
        })?;
    }
    if remaining != 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "carrying quantity exceeds committed lots",
        ));
    }
    Ok(carrying)
}

fn validate_current_quote(
    quote: &LiquiditySnapshot,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    expected_daily_consumed: u64,
) -> Result<(), LiveRuntimeError> {
    validate_quote_fence(
        quote,
        generation_id,
        day_id,
        tick,
        LiveRuntimeErrorCode::QuoteNotAdvanced,
    )?;
    let consumed = u64::try_from(quote.daily_player_consumed().units()).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "quote daily consumption is negative",
        )
    })?;
    if consumed != expected_daily_consumed {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!(
                "quote daily consumption {} differs from runtime consumption {}",
                consumed, expected_daily_consumed
            ),
        ));
    }
    Ok(())
}

fn validate_current_quote_shape(
    quote: &LiquiditySnapshot,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    expected_daily_consumed: u64,
) -> Result<(), LiveRuntimeError> {
    validate_quote_time_fence(
        quote,
        generation_id,
        day_id,
        tick,
        LiveRuntimeErrorCode::QuoteNotAdvanced,
    )?;
    let consumed = u64::try_from(quote.daily_player_consumed().units()).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "quote daily consumption is negative",
        )
    })?;
    if consumed != expected_daily_consumed {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "quote daily consumption differs from runtime consumption",
        ));
    }
    Ok(())
}

fn validate_quote_fence(
    quote: &LiquiditySnapshot,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    mismatch_code: LiveRuntimeErrorCode,
) -> Result<(), LiveRuntimeError> {
    validate_quote_time_fence(quote, generation_id, day_id, tick, mismatch_code)?;
    let recomputed = quote
        .recompute_hash()
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
    if recomputed != quote.snapshot_hash() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            "market quote hash does not re-derive",
        ));
    }
    Ok(())
}

fn validate_quote_time_fence(
    quote: &LiquiditySnapshot,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    mismatch_code: LiveRuntimeErrorCode,
) -> Result<(), LiveRuntimeError> {
    if quote.generation_id() != generation_id.to_string()
        || quote.day_id() != day_id
        || quote.tick() != tick
    {
        return Err(failure(
            mismatch_code,
            format!(
                "quote {} is not fenced to generation {} day {} tick {}",
                quote.instrument_id(),
                generation_id,
                day_id,
                tick
            ),
        ));
    }
    Ok(())
}

fn quote_side_price(quote: &LiquiditySnapshot, side: OrderSide) -> Price {
    match side {
        OrderSide::Buy => quote.ask(),
        OrderSide::Sell => quote.bid(),
    }
}

fn liquidity_pressure_delta(
    amplitude_bps: i64,
    signed_quantity: i64,
    base_volume: i64,
    current_pressure_bps: i64,
) -> Result<i64, LiveRuntimeError> {
    if signed_quantity == 0 || base_volume <= 0 {
        return Ok(0);
    }
    let amplitude = amplitude_bps.max(1);
    let maximum_pressure = amplitude
        .checked_sub(1)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "pressure bound overflow"))?;
    let minimum_pressure = maximum_pressure
        .checked_neg()
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "pressure bound overflow"))?;
    let bounded_current = current_pressure_bps.clamp(minimum_pressure, maximum_pressure);
    let pressure_denominator = amplitude
        .checked_sub(bounded_current.abs())
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "pressure ratio overflow"))?;
    let current_ratio_ppm = i128::from(bounded_current)
        .checked_mul(i128::from(RATE_PPM_UNIT_DENOMINATOR))
        .and_then(|value| value.checked_div(i128::from(pressure_denominator)))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact ratio overflow"))?;
    let fill_ratio_ppm = i128::from(signed_quantity)
        .checked_mul(i128::from(RATE_PPM_UNIT_DENOMINATOR))
        .and_then(|value| value.checked_div(i128::from(base_volume)))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "fill ratio overflow"))?;
    let next_ratio_ppm = current_ratio_ppm
        .checked_add(fill_ratio_ppm)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact ratio overflow"))?;
    let denominator = i128::from(RATE_PPM_UNIT_DENOMINATOR)
        .checked_add(next_ratio_ppm.abs())
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "impact denominator overflow",
            )
        })?;
    let half_denominator = denominator.checked_div(2).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "impact denominator overflow",
        )
    })?;
    let rounded_numerator = i128::from(amplitude)
        .checked_mul(next_ratio_ppm.abs())
        .and_then(|value| value.checked_add(half_denominator))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact numerator overflow"))?;
    let magnitude = rounded_numerator
        .checked_div(denominator)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact division overflow"))?;
    let next_pressure = if next_ratio_ppm < 0 {
        i64::try_from(magnitude)
            .map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "impact pressure exceeds i64",
                )
            })?
            .checked_neg()
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact pressure overflow"))?
    } else {
        i64::try_from(magnitude).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "impact pressure exceeds i64",
            )
        })?
    };
    next_pressure
        .checked_sub(current_pressure_bps)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact delta overflow"))
}

fn execution_impact_bps(
    quote: &LiquiditySnapshot,
    quantity: i64,
    side: OrderSide,
) -> Result<RateBps, LiveRuntimeError> {
    if quantity <= 0 || quote.base_volume_at_open().units() <= 0 {
        return Ok(RateBps::default());
    }
    let signed_quantity = match side {
        OrderSide::Buy => quantity,
        OrderSide::Sell => quantity
            .checked_neg()
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact quantity overflow"))?,
    };
    let current = quote.inventory_pressure_bps().minor_units();
    let amplitude = quote.inventory_pressure_cap_bps().minor_units();
    let delta = liquidity_pressure_delta(
        amplitude,
        signed_quantity,
        quote.base_volume_at_open().units(),
        current,
    )?;
    let next = current
        .checked_add(delta)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact pressure overflow"))?;
    let average = current
        .abs()
        .checked_add(next.abs())
        .and_then(|value| value.checked_add(1))
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impact average overflow"))?
        / 2;
    RateBps::from_minor_units(average)
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
}

fn apply_impact_to_price(
    price: Price,
    side: OrderSide,
    impact: RateBps,
) -> Result<Price, LiveRuntimeError> {
    let delta = mul_div_ceiling(
        price.raw(),
        impact.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let moved = match side {
        OrderSide::Buy => price.raw().checked_add(delta),
        OrderSide::Sell => price.raw().checked_sub(delta),
    }
    .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impacted price overflow"))?;
    Price::from_raw(moved.max(1))
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
}

/// 买入预占的冲击缓冲按实际成交价的逐单位向上取整差额乘以数量，避免总本金取整不足。
fn buy_impact_buffer(
    base_price: Price,
    quantity: Quantity,
    impact_bps: RateBps,
) -> Result<Money, LiveRuntimeError> {
    if quantity.units() <= 0 || impact_bps.minor_units() <= 0 {
        return Ok(Money::zero());
    }
    let impacted = apply_impact_to_price(base_price, OrderSide::Buy, impact_bps)?;
    let delta_raw = impacted
        .raw()
        .checked_sub(base_price.raw())
        .unwrap_or(0)
        .max(0);
    if delta_raw == 0 {
        return Ok(Money::zero());
    }
    let unit_delta = Price::from_raw(delta_raw)
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
    checked_notional(unit_delta, quantity)
}

fn buffered_buy_price(price: Price, buffer: RateBps) -> Result<Price, LiveRuntimeError> {
    if buffer.minor_units() < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "price buffer must be non-negative",
        ));
    }
    let multiplier = RATE_BPS_RATIO_DENOMINATOR
        .checked_add(buffer.minor_units())
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "buffered price multiplier overflow",
            )
        })?;
    let raw = mul_div_ceiling(price.raw(), multiplier, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Price::from_raw(raw).map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))
}

fn apply_bps_ceiling(amount: Money, rate: RateBps, label: &str) -> Result<Money, LiveRuntimeError> {
    if rate.minor_units() < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            format!("{label} rate must be non-negative"),
        ));
    }
    let raw = mul_div_ceiling(
        amount.minor_units(),
        rate.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}

fn rate_amount_bps(amount: Money, rate_bps: i64) -> Result<Money, LiveRuntimeError> {
    if amount.is_negative() || rate_bps < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "borrow rate amount inputs must be non-negative",
        ));
    }
    let raw = mul_div_ceiling(amount.minor_units(), rate_bps, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}

fn rate_amount_ppm(amount: Money, rate_ppm: i64) -> Result<Money, LiveRuntimeError> {
    if amount.is_negative() || rate_ppm < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "margin rate amount inputs must be non-negative",
        ));
    }
    let raw = mul_div_ceiling(amount.minor_units(), rate_ppm, RATE_PPM_UNIT_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}

fn affordable_units(
    maximum: i64,
    price: Price,
    budget: Money,
    policy: &OrderReservationPolicyV1,
) -> Result<i64, LiveRuntimeError> {
    let mut low = 0_i64;
    let mut high = maximum;
    while low < high {
        let delta = high.checked_sub(low).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "affordability range overflow",
            )
        })?;
        let midpoint = low
            .checked_add(
                delta.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "affordability midpoint overflow",
                    )
                })? / 2,
            )
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "affordability midpoint overflow",
                )
            })?;
        let quantity = Quantity::from_units(midpoint)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let notional = checked_notional(price, quantity)?;
        let fee = policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if money_add(notional, fee)? <= budget {
            low = midpoint;
        } else {
            high = midpoint.checked_sub(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "affordability decrement failed",
                )
            })?;
        }
    }
    Ok(low)
}

fn liquidation_target_units(
    snapshot: &sxb_risk::StockRiskSnapshotV1,
    instrument_id: &str,
    maximum_units: i64,
    lot_size: i64,
) -> Result<i64, LiveRuntimeError> {
    let position = snapshot
        .positions()
        .iter()
        .find(|position| position.instrument_id() == instrument_id)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "liquidation target instrument is missing",
            )
        })?;
    let equity = snapshot.margin_equity().minor_units();
    let target_rate = snapshot.policy().liquidation_target_margin_rate().ppm();
    if equity <= 0 || target_rate <= 0 {
        let position_units = i64::try_from(position.signed_units().unsigned_abs())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
        return align_down(maximum_units.min(position_units), lot_size);
    }
    // 目标是权益相对总敞口恢复到强平目标率；初始保证金还需乘策略的初始保证金率，
    // 不能把“权益 / 目标率”直接当作初始保证金，否则会低估应减仓规模。
    let initial_margin_rate = snapshot.policy().initial_margin_rate().ppm();
    let desired_initial_margin = mul_div_ceiling(equity, initial_margin_rate, target_rate)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let current_initial_margin = snapshot.initial_margin().minor_units();
    if current_initial_margin <= desired_initial_margin {
        return align_down(maximum_units, lot_size);
    }
    let initial_margin_reduction = current_initial_margin
        .checked_sub(desired_initial_margin)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "liquidation margin gap"))?;
    let buffered_reduction = mul_div_ceiling(initial_margin_reduction, 11_000, 10_000)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let position_units = i64::try_from(position.signed_units().unsigned_abs())
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
    if position_units <= 0 || position.initial_margin().minor_units() <= 0 {
        return Ok(0);
    }
    let initial_margin_per_unit =
        mul_div_ceiling(position.initial_margin().minor_units(), 1, position_units)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let required_units = mul_div_ceiling(buffered_reduction, 1, initial_margin_per_unit)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let bounded = required_units
        .min(maximum_units)
        .min(position_units)
        .max(lot_size);
    align_down(bounded, lot_size)
}

fn align_down(quantity: i64, lot_size: i64) -> Result<i64, LiveRuntimeError> {
    if quantity <= 0 || lot_size <= 0 {
        return Ok(0);
    }
    let remainder = quantity.checked_rem(lot_size).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "lot alignment remainder overflow",
        )
    })?;
    quantity.checked_sub(remainder).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "lot alignment subtraction overflow",
        )
    })
}

fn checked_notional(price: Price, quantity: Quantity) -> Result<Money, LiveRuntimeError> {
    checked_multiply(price.raw(), quantity.units())
        .map(Money::from_minor_units)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("notional multiplication failed: {error}"),
            )
        })
}

fn checked_money_product(value: Money, quantity: i64) -> Result<Money, LiveRuntimeError> {
    if value.minor_units() < 0 || quantity < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "carrying amount and quantity must be non-negative",
        ));
    }
    checked_multiply(value.minor_units(), quantity)
        .map(Money::from_minor_units)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("money multiplication failed: {error}"),
            )
        })
}

fn money_add(left: Money, right: Money) -> Result<Money, LiveRuntimeError> {
    left.checked_add(right).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("money addition failed: {error}"),
        )
    })
}

fn total_position_units(
    lots: &[PositionLotV1],
    instrument_id: &str,
) -> Result<u64, LiveRuntimeError> {
    lots.iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .try_fold(0_u64, |total, lot| {
            total.checked_add(lot.signed_quantity()).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "position quantity overflow")
            })
        })
}

fn quantity_remaining(budget: i64, consumed: u64, label: &str) -> Result<i64, LiveRuntimeError> {
    let budget = u64::try_from(budget).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!("{label} is negative"),
        )
    })?;
    let remaining = budget.checked_sub(consumed).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!("{label} consumption exceeds its budget"),
        )
    })?;
    i64::try_from(remaining).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("{label} exceeds i64"),
        )
    })
}

fn initial_circuit_breaker_states(
    quotes: &[LiquiditySnapshot],
    tick: u64,
    day_id: u64,
) -> Result<Vec<CircuitBreakerStateV1>, LiveRuntimeError> {
    let policy = CircuitBreakerPolicyV1::current_default()
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
    let tick = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    let mut states = Vec::with_capacity(quotes.len());
    for quote in quotes {
        let mut state = CircuitBreakerStateV1::new(quote.instrument_id().to_owned(), policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        state
            .observe_market_quote(tick, day_id, quote.clean_mark(), quote.bid(), quote.ask())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        states.push(state);
    }
    Ok(states)
}

fn restore_circuit_breaker_states(
    quotes: &BTreeMap<String, LiquiditySnapshot>,
    mut states: BTreeMap<String, CircuitBreakerStateV1>,
    tick: u64,
    day_id: u64,
) -> Result<BTreeMap<String, CircuitBreakerStateV1>, LiveRuntimeError> {
    let policy = CircuitBreakerPolicyV1::current_default()
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
    let tick_i64 = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    for (instrument_id, quote) in quotes {
        match states.get(instrument_id) {
            Some(state) => {
                if state.policy() != policy
                    || state.last_tick().is_some_and(|value| value > tick_i64)
                    || state.last_day().is_some_and(|value| value > day_id)
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("circuit breaker state {instrument_id} is outside the runtime"),
                    ));
                }
            }
            None => {
                let mut state = CircuitBreakerStateV1::new(instrument_id.clone(), policy)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
                state
                    .observe_market_quote(
                        tick_i64,
                        day_id,
                        quote.clean_mark(),
                        quote.bid(),
                        quote.ask(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
                states.insert(instrument_id.clone(), state);
            }
        }
    }
    states.retain(|instrument_id, _| quotes.contains_key(instrument_id));
    Ok(states)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct CircuitBreakerAccessV1 {
    allow_market_open: bool,
    allow_limit_open: bool,
    allow_risk_reduction: bool,
}

fn circuit_breaker_access(
    state: &CircuitBreakerStateV1,
    tick: u64,
    day_id: u64,
) -> Result<CircuitBreakerAccessV1, LiveRuntimeError> {
    let tick_i64 = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    if state
        .paused_until_tick()
        .is_some_and(|until| tick_i64 < until)
    {
        return Ok(CircuitBreakerAccessV1 {
            allow_market_open: false,
            allow_limit_open: false,
            allow_risk_reduction: true,
        });
    }
    if state.daily_limit_day() == Some(day_id)
        || state
            .cooldown_until_day()
            .is_some_and(|until| day_id < until)
    {
        return Ok(CircuitBreakerAccessV1 {
            allow_market_open: false,
            allow_limit_open: true,
            allow_risk_reduction: true,
        });
    }
    Ok(CircuitBreakerAccessV1 {
        allow_market_open: true,
        allow_limit_open: true,
        allow_risk_reduction: true,
    })
}

fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, LiveRuntimeError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("{label} must be visible ASCII without spaces"),
        ));
    }
    Ok(value)
}

fn require_commodity_long(side: CommodityPositionSideV1) -> Result<(), LiveRuntimeError> {
    if side != CommodityPositionSideV1::Long {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "commodity cash trading currently supports LONG only",
        ));
    }
    Ok(())
}

fn stable_id(prefix: &str, parts: &[&str]) -> String {
    let token = stable_token(prefix, parts);
    format!("{prefix}-{}", &token[..40])
}

fn liquidation_order_key(plan_id: &str, batch_sequence: u64) -> String {
    stable_id("liquidation-order", &[plan_id, &batch_sequence.to_string()])
}

fn stock_borrow_pool_id(instrument_id: &str) -> String {
    stable_id("borrow-pool", &[instrument_id])
}

fn remap_consumption(
    source: &BTreeMap<String, u64>,
    rekey: &CompanyCatalogRustRekeyV1,
) -> Result<BTreeMap<String, u64>, LiveRuntimeError> {
    let mut mapped = BTreeMap::new();
    for (legacy_instrument, consumed) in source {
        let instrument = rekey.rekey_instrument_id(legacy_instrument)?;
        if mapped.insert(instrument.clone(), *consumed).is_some() {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!("company migration collides consumption instrument {instrument}"),
            ));
        }
    }
    Ok(mapped)
}

fn automatic_buy_in_evidence(borrow_id: &str, deadline_tick: i64) -> String {
    stable_token("auto-buy-in", &[borrow_id, &deadline_tick.to_string()])
}

fn is_equity_instrument(instrument_id: &str) -> bool {
    instrument_id.starts_with("equity:") || instrument_id.starts_with("eq.")
}

fn stable_token(prefix: &str, parts: &[&str]) -> String {
    let mut digest = Sha256::new();
    for part in std::iter::once(&prefix).chain(parts.iter()) {
        digest.update(u64::try_from(part.len()).unwrap_or(u64::MAX).to_be_bytes());
        digest.update(part.as_bytes());
    }
    let bytes = digest.finalize();
    let mut output = String::with_capacity(64);
    for byte in bytes {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

fn child(code: LiveRuntimeErrorCode, error: impl Display) -> LiveRuntimeError {
    failure(code, error.to_string())
}

fn official_close_failure(error: OfficialCloseErrorV1) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
}

fn local_tick_for(tick: u64, ticks_per_day: u32) -> u64 {
    tick.checked_rem(u64::from(ticks_per_day)).unwrap_or(0)
}

/// tick 回执的证据集合使用稳定字典序；fill-10 与 fill-9 不能按生成顺序直接写入。
fn sorted_evidence_ids(mut values: Vec<String>) -> Vec<String> {
    values.sort();
    values
}

fn sorted_unique_evidence_ids(mut values: Vec<String>) -> Vec<String> {
    values.sort();
    values.dedup();
    values
}

fn validate_commodity_contract_owner(
    account_ids: &BTreeSet<String>,
    day_id: u64,
    contract_policy: &CommodityContractPolicyV1,
    margin_policy: &CommodityMarginPolicyV1,
    book: &CommodityContractBookV1,
) -> Result<CommodityContractBookV1, LiveRuntimeError> {
    if contract_policy.margin_policy_id() != margin_policy.policy_id() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "commodity contract policy and margin policy identities disagree",
        ));
    }
    let encoded =
        encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book.clone()))
            .map_err(|error| {
                child(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("commodity contract book is not canonical: {error}"),
                )
            })?;
    let decoded = decode_commodity_contract_book(&encoded)
        .map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("commodity contract book cannot be restored: {error}"),
            )
        })?
        .into_book();
    if decoded.current_game_day() > day_id {
        return Err(failure(
            LiveRuntimeErrorCode::SnapshotMismatch,
            "commodity contract book game day exceeds the live runtime day",
        ));
    }
    for position in decoded.positions().values() {
        if !account_ids.contains(position.account_id())
            || position.margin_policy_id() != margin_policy.policy_id()
            || position.margin_policy_hash() != margin_policy.policy_hash()
            || position.contract().margin_policy_id() != margin_policy.policy_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity position {} is outside the runtime account or policy",
                    position.position_id()
                ),
            ));
        }
    }
    for intent in decoded.intents().values() {
        if !account_ids.contains(intent.account_id())
            || intent.margin_policy_id() != margin_policy.policy_id()
            || intent.margin_policy_hash() != margin_policy.policy_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity intent {} is outside the runtime account or policy",
                    intent.intent_id()
                ),
            ));
        }
    }
    for expiry in decoded.expiries().values() {
        if !account_ids.contains(expiry.account_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity expiry {} is outside the runtime account registry",
                    expiry.account_id()
                ),
            ));
        }
    }
    Ok(decoded)
}

fn short_trade_failure(error: ShortTradeError) -> LiveRuntimeError {
    let code = match error.code() {
        ShortTradeErrorCode::InsufficientCash => LiveRuntimeErrorCode::InsufficientCash,
        _ => LiveRuntimeErrorCode::InvalidCommand,
    };
    failure(code, error.to_string())
}

fn failure(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}

#[cfg(test)]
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
