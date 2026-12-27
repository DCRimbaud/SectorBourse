//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/types.rs
//! Crate：sxb-application
//!
//! 职责：
//!   定义 live runtime 的公开配置、预览、快照、错误与稳定结果类型。
//!
//! 边界与不变量：
//!   类型字段、枚举顺序、构造校验和规范序列化保持公开 ABI 语义；类型不直接执行事务或宿主 I/O。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

pub(crate) const MAX_IDENTIFIER_BYTES: usize = 256;
pub(crate) const MARGIN_FINANCING_DAILY_INTEREST_BPS: i64 = 1;
pub(crate) const DEBT_DAILY_INTEREST_BPS: i64 = 5;
pub(crate) const COMMODITY_FULL_CASH_CONTRACT_POLICY_ID: &str = "commodity-contract-cash-1x-v1";
pub(crate) const COMMODITY_FULL_CASH_MARGIN_POLICY_ID: &str = "commodity-margin-cash-1x-v1";
pub(crate) const WORKFLOW_TERMINATION_BUSINESS_KEY_PREFIX: &str =
    "sector_bourse.termination-batch/";
pub(crate) const ABI6_LEGACY_TERMINATION_EVENT_PREFIX: &str = "term-event-";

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
    pub(super) status: DebtRepaymentStatusV1,
    pub(super) transaction_id: String,
    pub(super) amount: Money,
    pub(super) outstanding_debt: Money,
    pub(super) cash_free: Money,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct ObligationPaymentSplitV1 {
    pub(super) cash_paid: Money,
    pub(super) loan_drawn: Money,
    pub(super) debt_rolled: Money,
}

pub(crate) struct ResolvedCommodityOpenV1 {
    pub(super) contract_policy: CommodityContractPolicyV1,
    pub(super) margin_policy: CommodityMarginPolicyV1,
    pub(super) contract: CommodityContractV1,
    pub(super) quantity: Quantity,
    pub(super) price: Price,
    pub(super) fee: Money,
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
    pub(super) code: LiveRuntimeErrorCode,
    pub(super) diagnostic: Option<String>,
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
    pub(super) account_id: String,
    pub(super) cash: Money,
    pub(super) positions: Vec<PositionLotV1>,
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
    pub(super) generation_id: GenerationId,
    pub(super) max_active_orders: u64,
    pub(super) reservation_policy: OrderReservationPolicyV1,
    pub(super) accounts: Vec<LiveAccountBootstrapV1>,
}

impl LiveCashStockConfigV1 {
    /// 创建确定性的多标的初始化值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        generation_id: GenerationId,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        mut accounts: Vec<LiveAccountBootstrapV1>,
    ) -> Result<Self, LiveRuntimeError> {
        if max_active_orders == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "maxActiveOrders must be positive",
            ));
        }
        if accounts.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "at least one account is required",
            ));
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
            max_active_orders,
            reservation_policy,
            accounts,
        })
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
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

    /// 返回按账户身份确定性排序的账户引导值。
    #[must_use]
    pub fn accounts(&self) -> &[LiveAccountBootstrapV1] {
        &self.accounts
    }
}

/// 单个现金股票订单的纯预览结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveOrderPreviewV1 {
    pub(super) order_id: String,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) generation_id: GenerationId,
    pub(super) day_id: u64,
    pub(super) tick: u64,
    pub(super) side: OrderSide,
    pub(super) order_type: OrderType,
    pub(super) requested_quantity: Quantity,
    pub(super) limit_price: Option<Price>,
    pub(super) reference_price: Price,
    pub(super) expected_fill_price: Price,
    pub(super) bid_price: Price,
    pub(super) ask_price: Price,
    pub(super) estimated_impact_bps: RateBps,
    pub(super) worst_fill_price: Price,
    pub(super) estimated_notional: Money,
    pub(super) estimated_fee: Money,
    pub(super) reserved_cash: Money,
    pub(super) limit_satisfied: bool,
    pub(super) margin_long: Option<MarginLongPreviewEconomicsV1>,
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

    /// 返回当前 bid 价格。
    #[must_use]
    pub const fn bid_price(&self) -> Price {
        self.bid_price
    }

    /// 返回当前 ask 价格。
    #[must_use]
    pub const fn ask_price(&self) -> Price {
        self.ask_price
    }

    /// 返回预计成交冲击。
    #[must_use]
    pub const fn estimated_impact_bps(&self) -> RateBps {
        self.estimated_impact_bps
    }

    /// 返回玩家滑点预算对应的最差可接受成交价。
    #[must_use]
    pub const fn worst_fill_price(&self) -> Price {
        self.worst_fill_price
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
    pub(super) leverage: MarginLeverageV1,
    pub(super) estimated_initial_margin: Money,
    pub(super) estimated_maintenance_margin: Money,
    pub(super) max_buy_quantity: Quantity,
    pub(super) estimated_liquidation_price: Option<Price>,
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
    pub(super) order_id: String,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) generation_id: GenerationId,
    pub(super) day_id: u64,
    pub(super) tick: u64,
    pub(super) order_type: OrderType,
    pub(super) requested_quantity: Quantity,
    pub(super) limit_price: Option<Price>,
    pub(super) reference_price: Price,
    pub(super) expected_fill_price: Price,
    pub(super) limit_satisfied: bool,
    pub(super) gross_proceeds: Money,
    pub(super) estimated_order_fee: Money,
    pub(super) borrow_pool_id: Option<String>,
    pub(super) borrow_pool_state_hash: Option<String>,
    pub(super) borrow_daily_fee_rate_bps: Option<i64>,
    pub(super) estimated_daily_borrow_fee: Money,
    pub(super) available_borrow_units: i64,
    pub(super) cash_free: Money,
    pub(super) estimated_initial_margin: Money,
    pub(super) estimated_maintenance_margin: Money,
    pub(super) risk_policy_id: String,
    pub(super) risk_policy_hash: String,
    pub(super) risk_status: Option<&'static str>,
    pub(super) risk_reason_code: Option<&'static str>,
    pub(super) can_open: bool,
    pub(super) reason_code: Option<&'static str>,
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
    pub(super) request_id: String,
    pub(super) from_day_id: u64,
    pub(super) from_tick: u64,
    pub(super) to_day_id: u64,
    pub(super) to_tick: u64,
    pub(super) fill_ids: Vec<String>,
    pub(super) expired_order_ids: Vec<String>,
}

impl LiveTickReceiptV1 {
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
    pub(super) request_id: String,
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
    pub(super) receipt: LiveTickReceiptV1,
    pub(super) replayed: bool,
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
    pub(super) catalog: &'a ProductCatalogSnapshotV1,
    pub(super) quotes: &'a CommodityQuoteSnapshotV1,
    pub(super) expected_catalog_state_hash: &'a str,
    pub(super) expected_quote_state_hash: &'a str,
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
    pub(super) kind: CommodityCashflowKindV1,
    pub(super) account_id: String,
    pub(super) contract: CommodityContractV1,
    pub(super) side: CommodityPositionSideV1,
    pub(super) quantity: Quantity,
    pub(super) price: Price,
    pub(super) notional: Money,
    pub(super) fee: Money,
    pub(super) margin_delta: Money,
    pub(super) realized_pnl: Money,
    pub(super) cash_delta: Money,
    pub(super) available_cash: Money,
    pub(super) required_cash: Money,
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
    pub(super) status: CommodityMutationStatusV1,
    pub(super) settlements: Vec<CommodityExpirySettlementV1>,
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
    pub(super) schema_version: u32,
    pub(super) generation_id: GenerationId,
    pub(super) max_active_orders: u64,
    pub(super) reservation_policy: OrderReservationPolicyV1,
    pub(super) account_ids: BTreeSet<String>,
    pub(super) ledger: LedgerSnapshot,
    pub(super) positions: RuntimePositionSnapshotV1,
    pub(super) orders: RuntimeCashOrderSnapshotV1,
    pub(super) margin_capacity: MarginCapacityBookV1,
    pub(super) stock_borrow_pools: BTreeMap<String, StockBorrowPoolV1>,
    pub(super) short_position_books: BTreeMap<String, ShortPositionBookV1>,
    pub(super) risk_confirmation_states: BTreeMap<String, LiquidationConfirmationStateV1>,
    pub(super) circuit_breaker_states: BTreeMap<String, CircuitBreakerStateV1>,
    pub(super) liquidation_plans: BTreeMap<String, LiquidationPlanV1>,
    pub(super) commodity_contract_policy: CommodityContractPolicyV1,
    pub(super) commodity_margin_policy: CommodityMarginPolicyV1,
    pub(super) commodity_contract_book: CommodityContractBookV1,
    pub(super) termination_receipts: Vec<LiveTerminationSettlementRecordV1>,
    pub(super) state_hash: String,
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
        _day_id: u64,
        _tick: u64,
        _ticks_per_day: u32,
        max_active_orders: u64,
        reservation_policy: OrderReservationPolicyV1,
        _quotes: Vec<LiquiditySnapshot>,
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
        _official_close_history: OfficialCloseHistoryV1,
        _tick_consumed: BTreeMap<String, u64>,
        _day_consumed: BTreeMap<String, u64>,
        _tick_receipts: Vec<LiveTickReceiptV1>,
        termination_receipts: Vec<LiveTerminationSettlementRecordV1>,
    ) -> Result<Self, LiveRuntimeError> {
        if schema_version != SNAPSHOT_SCHEMA_VERSION {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot schema version mismatch",
            ));
        }
        if max_active_orders == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "live snapshot order limit is invalid",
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
            if state.policy() != expected_breaker_policy
                || circuit_breakers
                    .insert(instrument_id.clone(), state)
                    .is_some()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("circuit breaker instrument {instrument_id} is duplicated"),
                ));
            }
        }
        liquidation_plans.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        let expected_risk_policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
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
        let commodity_contract_book = validate_commodity_contract_owner(
            &checked_accounts,
            commodity_contract_book.current_game_day(),
            &commodity_contract_policy,
            &commodity_margin_policy,
            &commodity_contract_book,
        )?;
        let termination_store = LiveTerminationReceiptStoreV1::new(termination_receipts)?;
        let mut snapshot = Self {
            schema_version,
            generation_id,
            max_active_orders,
            reservation_policy,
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
            0,
            0,
            1,
            self.max_active_orders,
            self.reservation_policy.clone(),
            Vec::new(),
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
            OfficialCloseHistoryV1::empty()
                .map_err(|error| failure(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?,
            BTreeMap::new(),
            BTreeMap::new(),
            Vec::new(),
            termination_receipts,
        )
    }

    /// 返回按域分隔计算的规范快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}
