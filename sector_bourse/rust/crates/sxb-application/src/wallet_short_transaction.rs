//! 钱包 owner 线程短事务：规划、一次性宿主动作、原子账本提交、显式补偿与恢复锁。
//!
//! 该模块不持久化中间 intent；每次准备只在 live handle 内存中保留一条有界事务。Rust 负责
//! 金额、优先级、操作/尝试身份、幂等 token、校验和账本候选。未知结果只进入 fail-closed
//! 恢复态；宿主已应用而 Rust 最终拒绝时最多发出一次显式反向补偿，补偿后仍保留恢复锁。
//! 普通存入和显式还款在入账后优先冲抵无担保欠款与已确认应付，再决定保留现金或偿还融资借款。

use super::live_runtime::{LiveCashStockRuntimeV1, LiveRuntimeError, LiveRuntimeErrorCode};
use super::wallet_effect_spine::{
    WalletEffectCallbackDispositionV1, WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1,
    WalletEffectCandidateV1, WalletEffectCommitErrorV1, WalletEffectCompensationDispatchV1,
    WalletEffectDirectionV1, WalletEffectErrorV1, WalletEffectKindV1, WalletEffectRequestV1,
    WalletEffectSpineV1, WalletEffectStateV1,
};
use super::LiveMarketViewV1;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    AccountCode, LedgerError, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_risk::StockRiskResultV1;
use sxb_types::{GenerationId, Money};

const MAX_IDENTIFIER_BYTES: usize = 128;
const MAX_DIAGNOSTIC_BYTES: usize = 96;
const REQUEST_FINGERPRINT_DOMAIN: &str = "SECTOR_BOURSE_WALLET_SHORT_TRANSACTION_REQUEST_V1";
const OPERATION_BUSINESS_KEY_DOMAIN: &str =
    "SECTOR_BOURSE_WALLET_SHORT_TRANSACTION_OPERATION_KEY_V1";
const TRANSACTION_ID_DOMAIN: &str = "SECTOR_BOURSE_WALLET_SHORT_TRANSACTION_ID_V1";
const EVENT_ID_DOMAIN: &str = "SECTOR_BOURSE_WALLET_SHORT_TRANSACTION_EVENT_V1";

/// 钱包短事务模式。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletShortTransactionModeV1 {
    /// 外部玩家钱包转入交易所现金。
    Deposit,
    /// 交易所自由现金转入外部玩家钱包。
    Withdrawal,
    /// 外部玩家钱包偿还交易所负债。
    Repayment,
}

impl WalletShortTransactionModeV1 {
    /// 返回稳定的 wire/持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Deposit => "DEPOSIT",
            Self::Withdrawal => "WITHDRAWAL",
            Self::Repayment => "REPAYMENT",
        }
    }
}

/// 钱包短事务稳定结果分类。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletShortTransactionOutcomeV1 {
    /// 请求金额已全部提交。
    Completed,
    /// 按可用金额或强制义务约束提交少于请求的金额。
    PartiallyApplied,
    /// 账户没有 DEBT 或 MARGIN_LOAN。
    NothingToRepay,
    /// 未来现金仍不足以覆盖强制义务。
    DeferredByPriorityObligation,
    /// 自由现金扣除强制义务后没有可取金额。
    InsufficientWithdrawableCash,
    /// 宿主动作明确未应用，账本未修改。
    FailedNoSideEffect,
    /// 结果未知或 Rust 最终提交拒绝，必须 fail closed。
    RecoveryRequired,
    /// 同 owner handle 已有未完成或恢复锁事务。
    AccountSagaPending,
    /// 同一操作身份被不同载荷复用。
    IntentConflict,
    /// 规划所需的钱包、账本或风险事实无法可靠读取。
    ObservationFailed,
}

impl WalletShortTransactionOutcomeV1 {
    /// 返回稳定的结果名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Completed => "COMPLETED",
            Self::PartiallyApplied => "PARTIALLY_APPLIED",
            Self::NothingToRepay => "NOTHING_TO_REPAY",
            Self::DeferredByPriorityObligation => "DEFERRED_BY_PRIORITY_OBLIGATION",
            Self::InsufficientWithdrawableCash => "INSUFFICIENT_WITHDRAWABLE_CASH",
            Self::FailedNoSideEffect => "FAILED_NO_SIDE_EFFECT",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
            Self::AccountSagaPending => "ACCOUNT_SAGA_PENDING",
            Self::IntentConflict => "INTENT_CONFLICT",
            Self::ObservationFailed => "OBSERVATION_FAILED",
        }
    }
}

/// 钱包短事务规划、身份与提交错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionErrorV1 {
    code: &'static str,
    diagnostic: String,
}

impl WalletShortTransactionErrorV1 {
    fn new(code: &'static str, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定机器可读错误码。
    #[must_use]
    pub const fn code(&self) -> &'static str {
        self.code
    }

    /// 返回有界诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for WalletShortTransactionErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.code, self.diagnostic)
    }
}

impl Error for WalletShortTransactionErrorV1 {}

/// 规划绑定的 live committed observation fence。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionFenceV1 {
    generation: String,
    sequence: u64,
    day_id: u64,
    tick: u64,
    ledger_tick: u64,
    state_hash: String,
}

impl WalletShortTransactionFenceV1 {
    /// 从当前 owner observation 创建严格 fence。
    pub fn new(
        generation: String,
        sequence: u64,
        day_id: u64,
        tick: u64,
        ledger_tick: u64,
        state_hash: String,
    ) -> Result<Self, WalletShortTransactionErrorV1> {
        GenerationId::parse(&generation).map_err(|_| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-FENCE",
                "generation must be a valid canonical generation id",
            )
        })?;
        if !is_lower_sha256(&state_hash) {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-FENCE",
                "stateHash must be 64 lowercase hexadecimal characters",
            ));
        }
        Ok(Self {
            generation,
            sequence,
            day_id,
            tick,
            ledger_tick,
            state_hash,
        })
    }

    /// 返回 generation 身份。
    #[must_use]
    pub fn generation(&self) -> &str {
        &self.generation
    }

    /// 返回 sequence fence。
    #[must_use]
    pub const fn sequence(&self) -> u64 {
        self.sequence
    }

    /// 返回 committed game day。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回 committed local tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回 committed ledger tick。
    #[must_use]
    pub const fn ledger_tick(&self) -> u64 {
        self.ledger_tick
    }

    /// 返回 committed state hash。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 一次存款、取款或还款请求的冻结逻辑输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionRequestV1 {
    request_id: String,
    account_id: String,
    mode: WalletShortTransactionModeV1,
    requested_amount: Money,
    observed_wallet_balance: Money,
}

impl WalletShortTransactionRequestV1 {
    /// 校验请求标识、账户、金额和外部钱包观察。
    pub fn new(
        request_id: String,
        account_id: String,
        mode: WalletShortTransactionModeV1,
        requested_amount: Money,
        observed_wallet_balance: Money,
    ) -> Result<Self, WalletShortTransactionErrorV1> {
        require_visible_ascii(
            &request_id,
            MAX_IDENTIFIER_BYTES,
            "SXB-WALLET-INVALID-REQUEST",
            "requestId must be 1..128 visible ASCII bytes without spaces",
        )?;
        require_visible_ascii(
            &account_id,
            MAX_IDENTIFIER_BYTES,
            "SXB-WALLET-INVALID-REQUEST",
            "accountId must be 1..128 visible ASCII bytes without spaces",
        )?;
        if requested_amount.minor_units() <= 0 {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-REQUEST",
                "requested amount must be strictly positive",
            ));
        }
        if observed_wallet_balance.is_negative() {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-REQUEST",
                "observed wallet balance must be non-negative",
            ));
        }
        Ok(Self {
            request_id,
            account_id,
            mode,
            requested_amount,
            observed_wallet_balance,
        })
    }

    /// 返回调用方稳定请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回钱包短事务模式。
    #[must_use]
    pub const fn mode(&self) -> WalletShortTransactionModeV1 {
        self.mode
    }

    /// 返回请求金额。
    #[must_use]
    pub const fn requested_amount(&self) -> Money {
        self.requested_amount
    }

    /// 返回宿主导入的外部钱包观察余额。
    #[must_use]
    pub const fn observed_wallet_balance(&self) -> Money {
        self.observed_wallet_balance
    }
}

/// 规划读取的同一账户已提交现金和负债余额。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct WalletShortTransactionLedgerViewV1 {
    cash_free: Money,
    debt: Money,
    margin_loan: Money,
    interest_payable: Money,
    financing_fee_payable: Money,
    borrow_fee_payable: Money,
    dividend_payable: Money,
}

impl WalletShortTransactionLedgerViewV1 {
    pub(crate) const fn new(cash_free: Money, debt: Money, margin_loan: Money) -> Self {
        Self {
            cash_free,
            debt,
            margin_loan,
            interest_payable: Money::zero(),
            financing_fee_payable: Money::zero(),
            borrow_fee_payable: Money::zero(),
            dividend_payable: Money::zero(),
        }
    }
    pub(crate) const fn with_payables(
        mut self,
        interest_payable: Money,
        financing_fee_payable: Money,
        borrow_fee_payable: Money,
        dividend_payable: Money,
    ) -> Self {
        self.interest_payable = interest_payable;
        self.financing_fee_payable = financing_fee_payable;
        self.borrow_fee_payable = borrow_fee_payable;
        self.dividend_payable = dividend_payable;
        self
    }
    fn total_payables(&self) -> Result<Money, WalletShortTransactionErrorV1> {
        self.interest_payable
            .checked_add(self.financing_fee_payable)
            .and_then(|value| value.checked_add(self.borrow_fee_payable))
            .and_then(|value| value.checked_add(self.dividend_payable))
            .map_err(|_| {
                WalletShortTransactionErrorV1::new(
                    "SXB-WALLET-OVERFLOW",
                    "wallet payable total overflow",
                )
            })
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct WalletObligationPaymentV1 {
    interest_payable: Money,
    financing_fee_payable: Money,
    borrow_fee_payable: Money,
    dividend_payable: Money,
}

impl WalletObligationPaymentV1 {
    const fn zero() -> Self {
        Self {
            interest_payable: Money::zero(),
            financing_fee_payable: Money::zero(),
            borrow_fee_payable: Money::zero(),
            dividend_payable: Money::zero(),
        }
    }

    fn total(&self) -> Result<Money, WalletShortTransactionErrorV1> {
        self.interest_payable
            .checked_add(self.financing_fee_payable)
            .and_then(|value| value.checked_add(self.borrow_fee_payable))
            .and_then(|value| value.checked_add(self.dividend_payable))
            .map_err(|_| {
                WalletShortTransactionErrorV1::new(
                    "SXB-WALLET-OVERFLOW",
                    "wallet obligation payment total overflow",
                )
            })
    }
}

/// 可执行钱包短事务计划；只由 owner 在 prepare 阶段返回一次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionPlanViewV1 {
    base_fence: WalletShortTransactionFenceV1,
    request_id: String,
    account_id: String,
    mode: WalletShortTransactionModeV1,
    requested_amount: Money,
    planned_transfer: Money,
    wallet_delta: Money,
    observed_wallet_balance: Money,
    expected_wallet_balance_after: Money,
    mandatory_obligation: Money,
    debt_repaid: Money,
    margin_loan_repaid: Money,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
}

impl WalletShortTransactionPlanViewV1 {
    /// 返回准备时绑定的 committed fence。
    #[must_use]
    pub const fn base_fence(&self) -> &WalletShortTransactionFenceV1 {
        &self.base_fence
    }

    /// 返回请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回模式。
    #[must_use]
    pub const fn mode(&self) -> WalletShortTransactionModeV1 {
        self.mode
    }

    /// 返回请求金额。
    #[must_use]
    pub const fn requested_amount(&self) -> Money {
        self.requested_amount
    }

    /// 返回 Rust 规划的实际钱包转移金额。
    #[must_use]
    pub const fn planned_transfer(&self) -> Money {
        self.planned_transfer
    }

    /// 返回宿主应执行的有符号钱包变动。
    #[must_use]
    pub const fn wallet_delta(&self) -> Money {
        self.wallet_delta
    }

    /// 返回宿主导入的前置钱包观察。
    #[must_use]
    pub const fn observed_wallet_balance(&self) -> Money {
        self.observed_wallet_balance
    }

    /// 返回 Rust 计算的预期后置钱包余额。
    #[must_use]
    pub const fn expected_wallet_balance_after(&self) -> Money {
        self.expected_wallet_balance_after
    }

    /// 返回规划时冻结的未履行强制义务。
    #[must_use]
    pub const fn mandatory_obligation(&self) -> Money {
        self.mandatory_obligation
    }

    /// 返回计划中的 DEBT 偿还额。
    #[must_use]
    pub const fn debt_repaid(&self) -> Money {
        self.debt_repaid
    }

    /// 返回计划中的 MARGIN_LOAN 偿还额。
    #[must_use]
    pub const fn margin_loan_repaid(&self) -> Money {
        self.margin_loan_repaid
    }

    /// 返回稳定 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回单次 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回跨 attempt 稳定幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回宿主动作载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }
}

/// 面向调用方的钱包短事务终态或恢复结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionResultV1 {
    outcome: WalletShortTransactionOutcomeV1,
    request_id: String,
    account_id: String,
    mode: WalletShortTransactionModeV1,
    requested_amount: Money,
    planned_transfer: Money,
    wallet_delta: Money,
    observed_wallet_balance: Money,
    expected_wallet_balance_after: Money,
    ledger_applied_amount: Money,
    mandatory_obligation: Money,
    debt_repaid: Money,
    margin_loan_repaid: Money,
    cash_free_after: Money,
    debt_after: Money,
    margin_loan_after: Money,
    operation_id: Option<String>,
    attempt_id: Option<String>,
    idempotency_token: Option<String>,
    request_fingerprint: Option<String>,
    replayed: bool,
    recovery_required: bool,
    compensation_allowed: bool,
    compensation_applied: bool,
    diagnostic_code: Option<String>,
}

impl WalletShortTransactionResultV1 {
    /// 返回稳定结果分类。
    #[must_use]
    pub const fn outcome(&self) -> WalletShortTransactionOutcomeV1 {
        self.outcome
    }

    /// 返回请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回模式。
    #[must_use]
    pub const fn mode(&self) -> WalletShortTransactionModeV1 {
        self.mode
    }

    /// 返回请求金额。
    #[must_use]
    pub const fn requested_amount(&self) -> Money {
        self.requested_amount
    }

    /// 返回 Rust 规划金额。
    #[must_use]
    pub const fn planned_transfer(&self) -> Money {
        self.planned_transfer
    }

    /// 返回有符号钱包变动。
    #[must_use]
    pub const fn wallet_delta(&self) -> Money {
        self.wallet_delta
    }

    /// 返回宿主导入的钱包前置观察。
    #[must_use]
    pub const fn observed_wallet_balance(&self) -> Money {
        self.observed_wallet_balance
    }

    /// 返回预期钱包后置余额。
    #[must_use]
    pub const fn expected_wallet_balance_after(&self) -> Money {
        self.expected_wallet_balance_after
    }

    /// 返回已提交账本实际应用金额；未提交或恢复态保持零。
    #[must_use]
    pub const fn ledger_applied_amount(&self) -> Money {
        self.ledger_applied_amount
    }

    /// 返回强制义务金额。
    #[must_use]
    pub const fn mandatory_obligation(&self) -> Money {
        self.mandatory_obligation
    }

    /// 返回已提交 DEBT 偿还额。
    #[must_use]
    pub const fn debt_repaid(&self) -> Money {
        self.debt_repaid
    }

    /// 返回已提交 MARGIN_LOAN 偿还额。
    #[must_use]
    pub const fn margin_loan_repaid(&self) -> Money {
        self.margin_loan_repaid
    }

    /// 返回提交后的 CASH_FREE。
    #[must_use]
    pub const fn cash_free_after(&self) -> Money {
        self.cash_free_after
    }

    /// 返回提交后的 DEBT。
    #[must_use]
    pub const fn debt_after(&self) -> Money {
        self.debt_after
    }

    /// 返回提交后的 MARGIN_LOAN。
    #[must_use]
    pub const fn margin_loan_after(&self) -> Money {
        self.margin_loan_after
    }

    /// 返回可选稳定 operationId。
    #[must_use]
    pub fn operation_id(&self) -> Option<&str> {
        self.operation_id.as_deref()
    }

    /// 返回可选 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> Option<&str> {
        self.attempt_id.as_deref()
    }

    /// 返回可选稳定幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> Option<&str> {
        self.idempotency_token.as_deref()
    }

    /// 返回可选载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> Option<&str> {
        self.request_fingerprint.as_deref()
    }

    /// 返回是否为已提交账本的幂等重放。
    #[must_use]
    pub const fn replayed(&self) -> bool {
        self.replayed
    }

    /// 返回是否必须 fail closed 并等待重新载入。
    #[must_use]
    pub const fn recovery_required(&self) -> bool {
        self.recovery_required
    }

    /// 返回是否允许对已确认宿主动作发起一次显式反向补偿。
    #[must_use]
    pub const fn compensation_allowed(&self) -> bool {
        self.compensation_allowed
    }

    /// 返回反向补偿是否已由宿主明确确认。
    #[must_use]
    pub const fn compensation_applied(&self) -> bool {
        self.compensation_applied
    }

    /// 返回可选稳定诊断码。
    #[must_use]
    pub fn diagnostic_code(&self) -> Option<&str> {
        self.diagnostic_code.as_deref()
    }
}

/// prepare 的确定性输出：可执行计划或无需宿主动作的结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WalletShortTransactionPreparationV1 {
    /// 宿主动作必须且只能按该计划执行一次。
    Plan(WalletShortTransactionPlanViewV1),
    /// 无需调用外部钱包；可能为拒绝、重放或恢复锁结果。
    Result(WalletShortTransactionResultV1),
}

/// complete effect 的所有权输出。
#[derive(Debug)]
pub enum WalletShortTransactionCompleteOutcomeV1<T> {
    /// 宿主确认且 Rust 候选已完成原子提交准备。
    Applied(T),
    /// 同一回调对应的账本交易已经提交。
    Replayed(WalletShortTransactionResultV1),
    /// 宿主明确未应用，账本未修改。
    FailedNoSideEffect(WalletShortTransactionResultV1),
    /// 结果未知或 Rust 提交拒绝，已进入恢复锁。
    RecoveryRequired(WalletShortTransactionResultV1),
}

/// 显式反向补偿计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionCompensationV1 {
    account_id: String,
    reverse_wallet_delta: Money,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    compensation_id: String,
    compensation_token: String,
}

impl WalletShortTransactionCompensationV1 {
    /// 返回补偿账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回必须由宿主一次性执行的反向钱包变动。
    #[must_use]
    pub const fn reverse_wallet_delta(&self) -> Money {
        self.reverse_wallet_delta
    }

    /// 返回原 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回原 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回原幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回原载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回稳定补偿身份。
    #[must_use]
    pub fn compensation_id(&self) -> &str {
        &self.compensation_id
    }

    /// 返回稳定补偿幂等 token。
    #[must_use]
    pub fn compensation_token(&self) -> &str {
        &self.compensation_token
    }
}

/// compensation request 输出。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WalletShortTransactionCompensationOutcomeV1 {
    /// 必须显式执行一次的反向补偿。
    Dispatch(WalletShortTransactionCompensationV1),
    /// 当前恢复记录不可补偿或补偿已完成；仍保持 recovery-required。
    RecoveryRequired(WalletShortTransactionResultV1),
}

/// 恢复状态是否已有宿主动作在途或已锁死。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum WalletShortTransactionStatusKindV1 {
    /// prepare 已返回计划，但显式结果尚未回报；必须禁止新的钱包写入。
    HostEffectPending,
    /// 未知结果或提交拒绝后的恢复锁。
    RecoveryRequired,
}

impl WalletShortTransactionStatusKindV1 {
    /// 返回稳定状态名。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::HostEffectPending => "HOST_EFFECT_PENDING",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }
}

/// 单个待确认/恢复钱包事务的只读状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionStatusV1 {
    kind: WalletShortTransactionStatusKindV1,
    request_id: String,
    account_id: String,
    mode: WalletShortTransactionModeV1,
    requested_amount: Money,
    planned_transfer: Money,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    diagnostic_code: String,
    compensation_allowed: bool,
    compensation_applied: bool,
}

impl WalletShortTransactionStatusV1 {
    /// 返回 pending/recovery 分类。
    #[must_use]
    pub const fn kind(&self) -> WalletShortTransactionStatusKindV1 {
        self.kind
    }

    /// 返回请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回模式。
    #[must_use]
    pub const fn mode(&self) -> WalletShortTransactionModeV1 {
        self.mode
    }

    /// 返回请求金额。
    #[must_use]
    pub const fn requested_amount(&self) -> Money {
        self.requested_amount
    }

    /// 返回冻结的规划金额。
    #[must_use]
    pub const fn planned_transfer(&self) -> Money {
        self.planned_transfer
    }

    /// 返回 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回稳定幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回诊断码。
    #[must_use]
    pub fn diagnostic_code(&self) -> &str {
        &self.diagnostic_code
    }

    /// 是否仍允许一次显式补偿。
    #[must_use]
    pub const fn compensation_allowed(&self) -> bool {
        self.compensation_allowed
    }

    /// 是否已经收到宿主补偿确认。
    #[must_use]
    pub const fn compensation_applied(&self) -> bool {
        self.compensation_applied
    }
}

/// `complete_effect` 的原子准备回调错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionCommitErrorV1 {
    code: &'static str,
    diagnostic: String,
}

impl WalletShortTransactionCommitErrorV1 {
    /// 创建一个稳定候选准备错误。
    pub fn new(code: &'static str, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误码。
    #[must_use]
    pub const fn code(&self) -> &'static str {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct WalletTransactionIdentifiersV1 {
    anchor_transaction_id: String,
    debt_transaction_id: String,
    obligation_transaction_id: String,
    loan_transaction_id: String,
    anchor_idempotency_key: String,
    debt_idempotency_key: String,
    obligation_idempotency_key: String,
    loan_idempotency_key: String,
}

impl WalletTransactionIdentifiersV1 {
    fn for_request(
        request: &WalletShortTransactionRequestV1,
    ) -> Result<Self, WalletShortTransactionErrorV1> {
        let identity_digest = stable_digest(
            TRANSACTION_ID_DOMAIN,
            &[
                ("accountId", request.account_id()),
                ("requestId", request.request_id()),
            ],
        )?;
        let request_fingerprint = logical_request_fingerprint(request)?;
        Ok(Self {
            anchor_transaction_id: format!("sxb-wx-{identity_digest}"),
            debt_transaction_id: format!("sxb-wx-d-{identity_digest}"),
            obligation_transaction_id: format!("sxb-wx-p-{identity_digest}"),
            loan_transaction_id: format!("sxb-wx-l-{identity_digest}"),
            anchor_idempotency_key: format!("sxb-wx-k-{request_fingerprint}"),
            debt_idempotency_key: format!("sxb-wx-dk-{request_fingerprint}"),
            obligation_idempotency_key: format!("sxb-wx-pk-{request_fingerprint}"),
            loan_idempotency_key: format!("sxb-wx-lk-{request_fingerprint}"),
        })
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
enum WalletTransferDecisionV1 {
    NoEffect {
        outcome: WalletShortTransactionOutcomeV1,
        diagnostic: &'static str,
        mandatory_obligation: Money,
    },
    Action {
        planned_transfer: Money,
        wallet_delta: Money,
        expected_wallet_balance_after: Money,
        mandatory_obligation: Money,
        debt_repaid: Money,
        obligations_paid: WalletObligationPaymentV1,
        margin_loan_repaid: Money,
    },
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct WalletShortTransactionDataV1 {
    request: WalletShortTransactionRequestV1,
    base_fence: WalletShortTransactionFenceV1,
    planned_transfer: Money,
    wallet_delta: Money,
    expected_wallet_balance_after: Money,
    mandatory_obligation: Money,
    debt_repaid: Money,
    margin_loan_repaid: Money,
    transactions: Vec<LedgerTransaction>,
}

/// 已冻结并交给调用方闭包一次性提交的钱包候选。
///
/// 该类型只能由 owner 的 `prepare` 创建；字段保持私有，调用方只能读取金额与交易列表。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletShortTransactionCandidateV1 {
    data: WalletShortTransactionDataV1,
    identifiers: WalletTransactionIdentifiersV1,
}

impl WalletShortTransactionCandidateV1 {
    /// 返回冻结请求。
    #[must_use]
    pub const fn request(&self) -> &WalletShortTransactionRequestV1 {
        &self.data.request
    }

    /// 返回候选绑定的 observation fence。
    #[must_use]
    pub const fn base_fence(&self) -> &WalletShortTransactionFenceV1 {
        &self.data.base_fence
    }

    /// 返回 Rust 规划金额。
    #[must_use]
    pub const fn planned_transfer(&self) -> Money {
        self.data.planned_transfer
    }

    /// 返回待提交账本交易。
    #[must_use]
    pub fn transactions(&self) -> &[LedgerTransaction] {
        &self.data.transactions
    }

    /// 在宿主确认且候选实际提交后构造终态结果。
    pub fn applied_result(
        &self,
        effect: &WalletEffectCandidateV1,
        runtime: &LiveCashStockRuntimeV1,
    ) -> Result<WalletShortTransactionResultV1, WalletShortTransactionErrorV1> {
        let balances = runtime
            .wallet_short_transaction_ledger_view(&self.data.request.account_id)
            .map_err(runtime_error)?;
        let outcome = if self.data.planned_transfer == self.data.request.requested_amount {
            WalletShortTransactionOutcomeV1::Completed
        } else {
            WalletShortTransactionOutcomeV1::PartiallyApplied
        };
        Ok(WalletShortTransactionResultV1 {
            outcome,
            request_id: self.data.request.request_id.clone(),
            account_id: self.data.request.account_id.clone(),
            mode: self.data.request.mode,
            requested_amount: self.data.request.requested_amount,
            planned_transfer: self.data.planned_transfer,
            wallet_delta: self.data.wallet_delta,
            observed_wallet_balance: self.data.request.observed_wallet_balance,
            expected_wallet_balance_after: self.data.expected_wallet_balance_after,
            ledger_applied_amount: self.data.planned_transfer,
            mandatory_obligation: self.data.mandatory_obligation,
            debt_repaid: self.data.debt_repaid,
            margin_loan_repaid: self.data.margin_loan_repaid,
            cash_free_after: balances.cash_free,
            debt_after: balances.debt,
            margin_loan_after: balances.margin_loan,
            operation_id: Some(effect.operation_id().to_owned()),
            attempt_id: Some(effect.attempt_id().to_owned()),
            idempotency_token: Some(effect.idempotency_token().to_owned()),
            request_fingerprint: Some(effect.request_fingerprint().to_owned()),
            replayed: false,
            recovery_required: false,
            compensation_allowed: false,
            compensation_applied: false,
            diagnostic_code: None,
        })
    }
}

#[derive(Clone, Debug)]
struct WalletShortTransactionRecoveryV1 {
    data: WalletShortTransactionDataV1,
    spine: WalletEffectSpineV1<WalletShortTransactionCandidateV1>,
    host_confirmed: bool,
    compensation_dispatch: Option<WalletEffectCompensationDispatchV1>,
    compensation_applied: bool,
    diagnostic_code: String,
}

/// 单个 owner handle 的钱包短事务协调器。
///
/// 至多保存一个 pending 或 recovery 记录；不包含集合、持久日志、文件或线程。
#[derive(Clone, Debug)]
pub struct WalletShortTransactionOwnerV1 {
    pending: Option<WalletEffectSpineV1<WalletShortTransactionCandidateV1>>,
    recovery: Option<WalletShortTransactionRecoveryV1>,
    next_attempt_number: u64,
}

impl Default for WalletShortTransactionOwnerV1 {
    fn default() -> Self {
        Self {
            pending: None,
            recovery: None,
            next_attempt_number: 1,
        }
    }
}

impl WalletShortTransactionOwnerV1 {
    /// 在 owner 线程上规划一次钱包短事务；不修改已提交账本、sequence 或 generation。
    pub fn prepare(
        &mut self,
        runtime: &LiveCashStockRuntimeV1,
        market: LiveMarketViewV1<'_>,
        request: WalletShortTransactionRequestV1,
        base_fence: WalletShortTransactionFenceV1,
    ) -> Result<WalletShortTransactionPreparationV1, WalletShortTransactionErrorV1> {
        let balances = runtime
            .wallet_short_transaction_ledger_view(request.account_id())
            .map_err(runtime_error)?;
        if let Some(recovery) = self.recovery.as_ref() {
            return Ok(WalletShortTransactionPreparationV1::Result(
                recovery_result(recovery, runtime),
            ));
        }
        if self.pending.is_some() {
            if let Some(candidate) = self
                .pending
                .as_ref()
                .and_then(WalletEffectSpineV1::frozen_candidate)
            {
                let pending_request = candidate.request();
                if pending_request.request_id() == request.request_id()
                    && pending_request.account_id() == request.account_id()
                    && pending_request != &request
                {
                    return Ok(WalletShortTransactionPreparationV1::Result(
                        no_effect_result(
                            &request,
                            balances,
                            WalletShortTransactionOutcomeV1::IntentConflict,
                            Some("wallet-intent-conflict"),
                        ),
                    ));
                }
            }
            return Ok(WalletShortTransactionPreparationV1::Result(
                no_effect_result(
                    &request,
                    balances,
                    WalletShortTransactionOutcomeV1::AccountSagaPending,
                    Some("wallet-short-transaction-pending"),
                ),
            ));
        }
        if balances.cash_free.is_negative()
            || balances.debt.is_negative()
            || balances.margin_loan.is_negative()
        {
            return Ok(WalletShortTransactionPreparationV1::Result(
                no_effect_result(
                    &request,
                    balances,
                    WalletShortTransactionOutcomeV1::ObservationFailed,
                    Some("wallet-negative-ledger-balance"),
                ),
            ));
        }

        let identifiers = WalletTransactionIdentifiersV1::for_request(&request)?;
        match lookup_committed(runtime, &request, &identifiers) {
            Ok(Some(replay)) => {
                return Ok(WalletShortTransactionPreparationV1::Result(
                    replay.result(&request, balances),
                ));
            }
            Ok(None) => {}
            Err(error) if error.code() == "SXB-WALLET-IDEMPOTENCY-CONFLICT" => {
                return Ok(WalletShortTransactionPreparationV1::Result(
                    no_effect_result(
                        &request,
                        balances,
                        WalletShortTransactionOutcomeV1::IntentConflict,
                        Some("wallet-intent-conflict"),
                    ),
                ));
            }
            Err(error) => return Err(error),
        }

        let total_payables = balances.total_payables()?;
        let has_repayment_liabilities = balances.debt.minor_units() > 0
            || balances.margin_loan.minor_units() > 0
            || total_payables.minor_units() > 0;
        let mandatory_obligation = match request.mode() {
            WalletShortTransactionModeV1::Deposit => Money::zero(),
            WalletShortTransactionModeV1::Repayment if !has_repayment_liabilities => Money::zero(),
            WalletShortTransactionModeV1::Withdrawal | WalletShortTransactionModeV1::Repayment => {
                match mandatory_obligation(runtime, market, &request, balances) {
                    Ok(value) => value,
                    Err(diagnostic) => {
                        return Ok(WalletShortTransactionPreparationV1::Result(
                            no_effect_result(
                                &request,
                                balances,
                                WalletShortTransactionOutcomeV1::ObservationFailed,
                                Some(diagnostic),
                            ),
                        ));
                    }
                }
            }
        };
        let decision = decide_transfer(
            request.mode(),
            request.requested_amount(),
            request.observed_wallet_balance(),
            balances,
            mandatory_obligation,
        )?;
        let (
            planned_transfer,
            wallet_delta,
            expected_after,
            debt_repaid,
            obligations_paid,
            loan_repaid,
        ) = match decision {
            WalletTransferDecisionV1::NoEffect {
                outcome,
                diagnostic,
                mandatory_obligation,
            } => {
                return Ok(WalletShortTransactionPreparationV1::Result(
                    no_effect_result_with_mandatory(
                        &request,
                        balances,
                        outcome,
                        Some(diagnostic),
                        mandatory_obligation,
                    ),
                ));
            }
            WalletTransferDecisionV1::Action {
                planned_transfer,
                wallet_delta,
                expected_wallet_balance_after,
                debt_repaid,
                obligations_paid,
                margin_loan_repaid,
                ..
            } => (
                planned_transfer,
                wallet_delta,
                expected_wallet_balance_after,
                debt_repaid,
                obligations_paid,
                margin_loan_repaid,
            ),
        };

        if self.next_attempt_number > u64::from(u32::MAX) {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-ATTEMPT-EXHAUSTED",
                "wallet attempt sequence is exhausted",
            ));
        }
        let attempt_number = u32::try_from(self.next_attempt_number).map_err(|_| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-ATTEMPT-EXHAUSTED",
                "wallet attempt sequence is exhausted",
            )
        })?;
        let (kind, direction) = match request.mode() {
            WalletShortTransactionModeV1::Deposit => (
                WalletEffectKindV1::Deposit,
                WalletEffectDirectionV1::DebitWallet,
            ),
            WalletShortTransactionModeV1::Withdrawal => (
                WalletEffectKindV1::Withdrawal,
                WalletEffectDirectionV1::CreditWallet,
            ),
            WalletShortTransactionModeV1::Repayment => (
                WalletEffectKindV1::Repayment,
                WalletEffectDirectionV1::DebitWallet,
            ),
        };
        let effect_request = WalletEffectRequestV1::new(
            operation_business_key(&request)?,
            kind,
            direction,
            attempt_number,
            request.account_id.clone(),
            planned_transfer,
        )
        .map_err(effect_error)?;
        let frozen_effect = effect_request.clone().freeze().map_err(effect_error)?;
        let transactions = build_transactions(
            &request,
            &identifiers,
            market.ledger_tick(),
            frozen_effect.request_fingerprint(),
            frozen_effect.attempt_id(),
            planned_transfer,
            debt_repaid,
            obligations_paid,
            loan_repaid,
        )?;
        let data = WalletShortTransactionDataV1 {
            request: request.clone(),
            base_fence: base_fence.clone(),
            planned_transfer,
            wallet_delta,
            expected_wallet_balance_after: expected_after,
            mandatory_obligation,
            debt_repaid,
            margin_loan_repaid: loan_repaid,
            transactions,
        };
        let candidate = WalletShortTransactionCandidateV1 {
            data: data.clone(),
            identifiers,
        };
        let mut spine =
            WalletEffectSpineV1::prepare(effect_request, candidate).map_err(effect_error)?;
        let _dispatch = spine.begin_host_effect_once().map_err(effect_error)?;
        let plan = plan_view_from_effect(&data, spine.effect());
        let next_attempt = self.next_attempt_number.checked_add(1).ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-ATTEMPT-EXHAUSTED",
                "wallet attempt sequence is exhausted",
            )
        })?;
        self.next_attempt_number = next_attempt;
        self.pending = Some(spine);
        Ok(WalletShortTransactionPreparationV1::Plan(plan))
    }

    /// 处理一次显式宿主结果；宿主确认后通过闭包准备可无失败发布的候选。
    #[allow(clippy::too_many_arguments)]
    pub fn complete_effect<T>(
        &mut self,
        runtime: &LiveCashStockRuntimeV1,
        request: &WalletShortTransactionRequestV1,
        current_fence: &WalletShortTransactionFenceV1,
        callback: &WalletEffectCallbackV1,
        host_diagnostic_code: Option<&str>,
        commit: impl FnOnce(
            &WalletEffectCandidateV1,
            WalletShortTransactionCandidateV1,
        ) -> Result<T, WalletShortTransactionCommitErrorV1>,
    ) -> Result<WalletShortTransactionCompleteOutcomeV1<T>, WalletShortTransactionErrorV1> {
        validate_optional_diagnostic(host_diagnostic_code)?;
        if callback.outcome() == WalletEffectCallbackOutcomeV1::Compensated {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-TRANSITION",
                "compensated outcome is only valid for explicit compensation completion",
            ));
        }

        if let Some(recovery) = self.recovery.as_mut() {
            if recovery.data.request != *request
                || !identity_matches(recovery.spine.effect(), callback)
            {
                return Err(callback_mismatch());
            }
            if callback.outcome() == WalletEffectCallbackOutcomeV1::Confirmed {
                recovery.host_confirmed = true;
            }
            return Ok(WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(
                recovery_result(recovery, runtime),
            ));
        }

        let Some(mut spine) = self.pending.take() else {
            if callback.outcome() != WalletEffectCallbackOutcomeV1::Confirmed {
                return Err(WalletShortTransactionErrorV1::new(
                    "SXB-WALLET-TRANSACTION-NOT-FOUND",
                    "wallet short transaction callback has no active transaction",
                ));
            }
            return replay_callback_result(runtime, request, callback)
                .map(WalletShortTransactionCompleteOutcomeV1::Replayed);
        };
        let candidate = spine.frozen_candidate().cloned().ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-CANDIDATE-MISSING",
                "pending wallet short transaction has no frozen candidate",
            )
        })?;
        if candidate.request() != request {
            self.pending = Some(spine);
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-REQUEST-MISMATCH",
                "completion request does not match the frozen plan",
            ));
        }
        if !identity_matches(spine.effect(), callback) {
            self.pending = Some(spine);
            return Err(callback_mismatch());
        }
        if let Err(error) = spine.observe_callback(callback) {
            self.pending = Some(spine);
            return Err(effect_error(error));
        }

        match callback.outcome() {
            WalletEffectCallbackOutcomeV1::Failed => {
                let balances = runtime
                    .wallet_short_transaction_ledger_view(request.account_id())
                    .map_err(runtime_error)?;
                let result = no_effect_result_with_plan(
                    &candidate.data,
                    spine.effect(),
                    balances,
                    WalletShortTransactionOutcomeV1::FailedNoSideEffect,
                    Some(host_diagnostic_code.unwrap_or("wallet-host-rejected")),
                );
                Ok(WalletShortTransactionCompleteOutcomeV1::FailedNoSideEffect(
                    result,
                ))
            }
            WalletEffectCallbackOutcomeV1::Unknown => {
                let diagnostic = host_diagnostic_code
                    .unwrap_or("wallet-host-result-unknown")
                    .to_owned();
                let recovery = WalletShortTransactionRecoveryV1 {
                    data: candidate.data,
                    spine,
                    host_confirmed: false,
                    compensation_dispatch: None,
                    compensation_applied: false,
                    diagnostic_code: diagnostic,
                };
                let result = recovery_result(&recovery, runtime);
                self.recovery = Some(recovery);
                Ok(WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(
                    result,
                ))
            }
            WalletEffectCallbackOutcomeV1::Confirmed => {
                let retained = candidate.clone();
                let commit_result = spine.commit_confirmed_capacity(|effect, fresh| {
                    if fresh.base_fence() != current_fence {
                        return Err(WalletShortTransactionCommitErrorV1::new(
                            "SXB-WALLET-STALE-PLAN",
                            "wallet plan fence differs from the current committed observation",
                        ));
                    }
                    if fresh.request() != request {
                        return Err(WalletShortTransactionCommitErrorV1::new(
                            "SXB-WALLET-REQUEST-MISMATCH",
                            "wallet candidate request changed before completion",
                        ));
                    }
                    commit(effect, fresh)
                });
                match commit_result {
                    Ok(value) => Ok(WalletShortTransactionCompleteOutcomeV1::Applied(value)),
                    Err(error) => {
                        let (code, _diagnostic) = commit_failure(error);
                        let recovery = WalletShortTransactionRecoveryV1 {
                            data: retained.data,
                            spine,
                            host_confirmed: true,
                            compensation_dispatch: None,
                            compensation_applied: false,
                            diagnostic_code: code.to_owned(),
                        };
                        let result = recovery_result(&recovery, runtime);
                        self.recovery = Some(recovery);
                        Ok(WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(
                            result,
                        ))
                    }
                }
            }
            WalletEffectCallbackOutcomeV1::Compensated => unreachable!("handled before dispatch"),
        }
    }

    /// 为已确认宿主动作但 Rust 最终拒绝的事务请求一次显式反向补偿。
    pub fn request_compensation(
        &mut self,
        runtime: &LiveCashStockRuntimeV1,
        operation_id: &str,
        attempt_id: &str,
        idempotency_token: &str,
        request_fingerprint: &str,
    ) -> Result<WalletShortTransactionCompensationOutcomeV1, WalletShortTransactionErrorV1> {
        let recovery = self.recovery.as_mut().ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-TRANSITION",
                "wallet compensation requires an active recovery record",
            )
        })?;
        if !identity_fields_match(
            recovery.spine.effect(),
            operation_id,
            attempt_id,
            idempotency_token,
            request_fingerprint,
        ) {
            return Err(callback_mismatch());
        }
        if !recovery.host_confirmed
            || recovery.compensation_applied
            || recovery.compensation_dispatch.is_some()
            || recovery.spine.capacity_committed()
        {
            return Ok(
                WalletShortTransactionCompensationOutcomeV1::RecoveryRequired(recovery_result(
                    recovery, runtime,
                )),
            );
        }
        let dispatch = recovery
            .spine
            .begin_compensation_once()
            .map_err(effect_error)?;
        recovery.compensation_dispatch = Some(dispatch.clone());
        Ok(WalletShortTransactionCompensationOutcomeV1::Dispatch(
            compensation_view(recovery, &dispatch)?,
        ))
    }

    /// 记录唯一一次显式补偿的宿主结果；无论补偿成功与否都保留恢复锁。
    #[allow(clippy::too_many_arguments)]
    pub fn complete_compensation(
        &mut self,
        runtime: &LiveCashStockRuntimeV1,
        operation_id: &str,
        attempt_id: &str,
        idempotency_token: &str,
        request_fingerprint: &str,
        compensation_id: &str,
        compensation_token: &str,
        callback: &WalletEffectCallbackV1,
        diagnostic_code: Option<&str>,
    ) -> Result<WalletShortTransactionResultV1, WalletShortTransactionErrorV1> {
        validate_optional_diagnostic(diagnostic_code)?;
        if callback.outcome() == WalletEffectCallbackOutcomeV1::Confirmed {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-TRANSITION",
                "compensation completion cannot report original CONFIRMED outcome",
            ));
        }
        let recovery = self.recovery.as_mut().ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-TRANSITION",
                "wallet compensation completion requires a recovery record",
            )
        })?;
        if !identity_fields_match(
            recovery.spine.effect(),
            operation_id,
            attempt_id,
            idempotency_token,
            request_fingerprint,
        ) || !identity_matches(recovery.spine.effect(), callback)
        {
            return Err(callback_mismatch());
        }
        let dispatch = recovery.compensation_dispatch.as_ref().ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-INVALID-TRANSITION",
                "wallet compensation was not explicitly requested",
            )
        })?;
        if dispatch.compensation_id() != compensation_id
            || dispatch.compensation_token() != compensation_token
        {
            return Err(WalletShortTransactionErrorV1::new(
                "SXB-WALLET-COMPENSATION-MISMATCH",
                "wallet compensation identity does not match the issued dispatch",
            ));
        }
        let disposition = recovery
            .spine
            .observe_callback(callback)
            .map_err(effect_error)?;
        if callback.outcome() == WalletEffectCallbackOutcomeV1::Compensated
            && recovery.spine.state() == WalletEffectStateV1::Compensated
        {
            recovery.compensation_applied = true;
        } else if disposition == WalletEffectCallbackDispositionV1::Applied
            && callback.outcome() != WalletEffectCallbackOutcomeV1::Compensated
        {
            recovery.compensation_applied = false;
            if let Some(diagnostic) = diagnostic_code {
                recovery.diagnostic_code = diagnostic.to_owned();
            }
        }
        Ok(recovery_result(recovery, runtime))
    }

    /// 返回当前唯一 pending/recovery 状态；没有未完成事务时为空。
    #[must_use]
    pub fn status(&self) -> Option<WalletShortTransactionStatusV1> {
        if let Some(recovery) = self.recovery.as_ref() {
            let effect = recovery.spine.effect();
            return Some(WalletShortTransactionStatusV1 {
                kind: WalletShortTransactionStatusKindV1::RecoveryRequired,
                request_id: recovery.data.request.request_id.clone(),
                account_id: recovery.data.request.account_id.clone(),
                mode: recovery.data.request.mode,
                requested_amount: recovery.data.request.requested_amount,
                planned_transfer: recovery.data.planned_transfer,
                operation_id: effect.operation_id().to_owned(),
                attempt_id: effect.attempt_id().to_owned(),
                idempotency_token: effect.idempotency_token().to_owned(),
                request_fingerprint: effect.request_fingerprint().to_owned(),
                diagnostic_code: recovery.diagnostic_code.clone(),
                compensation_allowed: recovery.host_confirmed
                    && !recovery.compensation_applied
                    && recovery.compensation_dispatch.is_none()
                    && !recovery.spine.capacity_committed(),
                compensation_applied: recovery.compensation_applied,
            });
        }
        let pending = self.pending.as_ref()?;
        let candidate = pending.frozen_candidate()?;
        let effect = pending.effect();
        Some(WalletShortTransactionStatusV1 {
            kind: WalletShortTransactionStatusKindV1::HostEffectPending,
            request_id: candidate.data.request.request_id.clone(),
            account_id: candidate.data.request.account_id.clone(),
            mode: candidate.data.request.mode,
            requested_amount: candidate.data.request.requested_amount,
            planned_transfer: candidate.data.planned_transfer,
            operation_id: effect.operation_id().to_owned(),
            attempt_id: effect.attempt_id().to_owned(),
            idempotency_token: effect.idempotency_token().to_owned(),
            request_fingerprint: effect.request_fingerprint().to_owned(),
            diagnostic_code: "wallet-host-effect-pending".to_owned(),
            compensation_allowed: false,
            compensation_applied: false,
        })
    }
}

fn mandatory_obligation(
    runtime: &LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    request: &WalletShortTransactionRequestV1,
    balances: WalletShortTransactionLedgerViewV1,
) -> Result<Money, &'static str> {
    let risk = runtime
        .stock_risk_result(request.account_id(), market)
        .map_err(|_| "wallet-risk-evaluation-failed")?;
    let StockRiskResultV1::Available(snapshot) = risk else {
        return Err("wallet-risk-unavailable");
    };
    let available_margin = snapshot.available_margin().minor_units().max(0_i64);
    let withdrawable = if available_margin <= 0_i64 {
        0_i64
    } else {
        balances.cash_free.minor_units().min(available_margin)
    };
    let mandatory = balances
        .cash_free
        .minor_units()
        .checked_sub(withdrawable)
        .ok_or("wallet-mandatory-obligation-overflow")?;
    Ok(Money::from_minor_units(mandatory))
}

fn decide_transfer(
    mode: WalletShortTransactionModeV1,
    requested: Money,
    observed_wallet: Money,
    balances: WalletShortTransactionLedgerViewV1,
    mandatory_obligation: Money,
) -> Result<WalletTransferDecisionV1, WalletShortTransactionErrorV1> {
    if mandatory_obligation.is_negative() {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-OBSERVATION",
            "mandatory obligation must be non-negative",
        ));
    }
    match mode {
        WalletShortTransactionModeV1::Deposit => {
            let planned = minimum(requested, observed_wallet);
            if planned.minor_units() <= 0 {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::FailedNoSideEffect,
                    diagnostic: "wallet-zero-available-deposit",
                    mandatory_obligation: Money::zero(),
                });
            }
            let delta = negate_money(planned)?;
            let after = checked_add(observed_wallet, delta)?;
            let debt_paid = minimum(planned, balances.debt);
            let after_debt = checked_sub(planned, debt_paid)?;
            let (obligations_paid, _) = allocate_obligation_payments(after_debt, balances)?;
            Ok(WalletTransferDecisionV1::Action {
                planned_transfer: planned,
                wallet_delta: delta,
                expected_wallet_balance_after: after,
                mandatory_obligation: Money::zero(),
                debt_repaid: debt_paid,
                obligations_paid,
                margin_loan_repaid: Money::zero(),
            })
        }
        WalletShortTransactionModeV1::Withdrawal => {
            let withdrawable = if balances.cash_free > mandatory_obligation {
                checked_sub(balances.cash_free, mandatory_obligation)?
            } else {
                Money::zero()
            };
            let planned = minimum(requested, withdrawable);
            if planned.minor_units() <= 0 {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::InsufficientWithdrawableCash,
                    diagnostic: "wallet-zero-withdrawable-cash",
                    mandatory_obligation,
                });
            }
            let after = checked_add(observed_wallet, planned)?;
            Ok(WalletTransferDecisionV1::Action {
                planned_transfer: planned,
                wallet_delta: planned,
                expected_wallet_balance_after: after,
                mandatory_obligation,
                debt_repaid: Money::zero(),
                obligations_paid: WalletObligationPaymentV1::zero(),
                margin_loan_repaid: Money::zero(),
            })
        }
        WalletShortTransactionModeV1::Repayment => {
            if balances.debt.minor_units() == 0
                && balances.margin_loan.minor_units() == 0
                && balances.total_payables()?.minor_units() == 0
            {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::NothingToRepay,
                    diagnostic: "wallet-no-liabilities",
                    mandatory_obligation,
                });
            }
            let initially_planned = minimum(requested, observed_wallet);
            if initially_planned.minor_units() <= 0 {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::FailedNoSideEffect,
                    diagnostic: "wallet-zero-available-debit",
                    mandatory_obligation,
                });
            }
            let projected_cash = checked_add(balances.cash_free, initially_planned)?;
            if mandatory_obligation >= projected_cash {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::DeferredByPriorityObligation,
                    diagnostic: "wallet-priority-obligation",
                    mandatory_obligation,
                });
            }
            let planned = minimum(
                initially_planned,
                checked_sub(projected_cash, mandatory_obligation)?,
            );
            if planned.minor_units() <= 0 {
                return Ok(WalletTransferDecisionV1::NoEffect {
                    outcome: WalletShortTransactionOutcomeV1::FailedNoSideEffect,
                    diagnostic: "wallet-zero-available-debit",
                    mandatory_obligation,
                });
            }
            let post_deposit_cash = checked_add(balances.cash_free, planned)?;
            let voluntary_cash = if post_deposit_cash > mandatory_obligation {
                checked_sub(post_deposit_cash, mandatory_obligation)?
            } else {
                Money::zero()
            };
            let capacity = minimum(planned, voluntary_cash);
            let debt_paid = minimum(capacity, balances.debt);
            let after_debt = checked_sub(capacity, debt_paid)?;
            let (obligations_paid, after_obligations) =
                allocate_obligation_payments(after_debt, balances)?;
            let loan_paid = minimum(after_obligations, balances.margin_loan);
            let obligation_total = obligations_paid.total()?;
            let allocated = checked_add(checked_add(debt_paid, obligation_total)?, loan_paid)?;
            if allocated > capacity {
                return Err(WalletShortTransactionErrorV1::new(
                    "SXB-WALLET-OVERFLOW",
                    "repayment allocation exceeds its capacity",
                ));
            }
            let delta = negate_money(planned)?;
            let after = checked_add(observed_wallet, delta)?;
            Ok(WalletTransferDecisionV1::Action {
                planned_transfer: planned,
                wallet_delta: delta,
                expected_wallet_balance_after: after,
                mandatory_obligation,
                debt_repaid: debt_paid,
                obligations_paid,
                margin_loan_repaid: loan_paid,
            })
        }
    }
}

fn allocate_obligation_payments(
    capacity: Money,
    balances: WalletShortTransactionLedgerViewV1,
) -> Result<(WalletObligationPaymentV1, Money), WalletShortTransactionErrorV1> {
    let mut remaining = capacity;
    let interest_payable = minimum(remaining, balances.interest_payable);
    remaining = checked_sub(remaining, interest_payable)?;
    let financing_fee_payable = minimum(remaining, balances.financing_fee_payable);
    remaining = checked_sub(remaining, financing_fee_payable)?;
    let borrow_fee_payable = minimum(remaining, balances.borrow_fee_payable);
    remaining = checked_sub(remaining, borrow_fee_payable)?;
    let dividend_payable = minimum(remaining, balances.dividend_payable);
    remaining = checked_sub(remaining, dividend_payable)?;
    Ok((
        WalletObligationPaymentV1 {
            interest_payable,
            financing_fee_payable,
            borrow_fee_payable,
            dividend_payable,
        },
        remaining,
    ))
}

#[allow(clippy::too_many_arguments)]
fn build_transactions(
    request: &WalletShortTransactionRequestV1,
    identifiers: &WalletTransactionIdentifiersV1,
    tick: u64,
    request_fingerprint: &str,
    attempt_id: &str,
    planned_transfer: Money,
    debt_repaid: Money,
    obligations_paid: WalletObligationPaymentV1,
    loan_repaid: Money,
) -> Result<Vec<LedgerTransaction>, WalletShortTransactionErrorV1> {
    let mut transactions = Vec::with_capacity(4);
    match request.mode() {
        WalletShortTransactionModeV1::Deposit => {
            transactions.push(build_transaction(
                &identifiers.anchor_transaction_id,
                &identifiers.anchor_idempotency_key,
                request,
                tick,
                LedgerTransactionKind::Deposit,
                AccountCode::CashFree,
                AccountCode::ExternalFleet,
                planned_transfer,
                request_fingerprint,
                attempt_id,
                "deposit",
            )?);
            if debt_repaid.minor_units() > 0 {
                transactions.push(build_transaction(
                    &identifiers.debt_transaction_id,
                    &identifiers.debt_idempotency_key,
                    request,
                    tick,
                    LedgerTransactionKind::DebtRepayment,
                    AccountCode::Debt,
                    AccountCode::CashFree,
                    debt_repaid,
                    request_fingerprint,
                    attempt_id,
                    "debt-repayment",
                )?);
            }
            if obligations_paid.total()?.minor_units() > 0 {
                transactions.push(build_obligation_payment_transaction(
                    identifiers,
                    request,
                    tick,
                    request_fingerprint,
                    obligations_paid,
                )?);
            }
        }
        WalletShortTransactionModeV1::Withdrawal => transactions.push(build_transaction(
            &identifiers.anchor_transaction_id,
            &identifiers.anchor_idempotency_key,
            request,
            tick,
            LedgerTransactionKind::Withdrawal,
            AccountCode::ExternalFleet,
            AccountCode::CashFree,
            planned_transfer,
            request_fingerprint,
            attempt_id,
            "withdrawal",
        )?),
        WalletShortTransactionModeV1::Repayment => {
            transactions.push(build_transaction(
                &identifiers.anchor_transaction_id,
                &identifiers.anchor_idempotency_key,
                request,
                tick,
                LedgerTransactionKind::Deposit,
                AccountCode::CashFree,
                AccountCode::ExternalFleet,
                planned_transfer,
                request_fingerprint,
                attempt_id,
                "repayment-incoming",
            )?);
            if debt_repaid.minor_units() > 0 {
                transactions.push(build_transaction(
                    &identifiers.debt_transaction_id,
                    &identifiers.debt_idempotency_key,
                    request,
                    tick,
                    LedgerTransactionKind::DebtRepayment,
                    AccountCode::Debt,
                    AccountCode::CashFree,
                    debt_repaid,
                    request_fingerprint,
                    attempt_id,
                    "debt-repayment",
                )?);
            }
            if obligations_paid.total()?.minor_units() > 0 {
                transactions.push(build_obligation_payment_transaction(
                    identifiers,
                    request,
                    tick,
                    request_fingerprint,
                    obligations_paid,
                )?);
            }
            if loan_repaid.minor_units() > 0 {
                transactions.push(build_transaction(
                    &identifiers.loan_transaction_id,
                    &identifiers.loan_idempotency_key,
                    request,
                    tick,
                    LedgerTransactionKind::LoanRepayment,
                    AccountCode::MarginLoan,
                    AccountCode::CashFree,
                    loan_repaid,
                    request_fingerprint,
                    attempt_id,
                    "loan-repayment",
                )?);
            }
        }
    }
    Ok(transactions)
}

fn build_obligation_payment_transaction(
    identifiers: &WalletTransactionIdentifiersV1,
    request: &WalletShortTransactionRequestV1,
    tick: u64,
    request_fingerprint: &str,
    obligations_paid: WalletObligationPaymentV1,
) -> Result<LedgerTransaction, WalletShortTransactionErrorV1> {
    let mut postings = Vec::with_capacity(5);
    for (account_code, amount) in [
        (
            AccountCode::InterestPayable,
            obligations_paid.interest_payable,
        ),
        (
            AccountCode::FinancingFeePayable,
            obligations_paid.financing_fee_payable,
        ),
        (
            AccountCode::BorrowFeePayable,
            obligations_paid.borrow_fee_payable,
        ),
        (
            AccountCode::DividendPayable,
            obligations_paid.dividend_payable,
        ),
    ] {
        if amount.minor_units() > 0 {
            postings
                .push(LedgerPosting::debit_posting(account_code, amount).map_err(ledger_error)?);
        }
    }
    let total = obligations_paid.total()?;
    if postings.is_empty() || total.minor_units() <= 0 {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER",
            "obligation payment requires at least one positive posting",
        ));
    }
    postings
        .push(LedgerPosting::credit_posting(AccountCode::CashFree, total).map_err(ledger_error)?);
    let event_digest = stable_digest(
        EVENT_ID_DOMAIN,
        &[
            (
                "transactionId",
                identifiers.obligation_transaction_id.as_str(),
            ),
            ("role", "obligation-payment"),
            ("requestFingerprint", request_fingerprint),
        ],
    )?;
    LedgerTransaction::new(
        identifiers.obligation_transaction_id.clone(),
        request.account_id.clone(),
        identifiers.obligation_idempotency_key.clone(),
        tick,
        LedgerTransactionKind::ObligationPayment,
        LedgerStatus::Committed,
        Some(format!("sxb-wx-e-{event_digest}")),
        Some(request_fingerprint.to_owned()),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)
}

#[allow(clippy::too_many_arguments)]
fn build_transaction(
    transaction_id: &str,
    idempotency_key: &str,
    request: &WalletShortTransactionRequestV1,
    tick: u64,
    kind: LedgerTransactionKind,
    debit_account: AccountCode,
    credit_account: AccountCode,
    amount: Money,
    request_fingerprint: &str,
    attempt_id: &str,
    role: &str,
) -> Result<LedgerTransaction, WalletShortTransactionErrorV1> {
    let debit = LedgerPosting::debit_posting(debit_account, amount).map_err(ledger_error)?;
    let credit = LedgerPosting::credit_posting(credit_account, amount).map_err(ledger_error)?;
    let source_event_id = if matches!(role, "deposit" | "withdrawal" | "repayment-incoming") {
        attempt_id.to_owned()
    } else {
        let event_digest = stable_digest(
            EVENT_ID_DOMAIN,
            &[
                ("transactionId", transaction_id),
                ("role", role),
                ("requestFingerprint", request_fingerprint),
            ],
        )?;
        format!("sxb-wx-e-{event_digest}")
    };
    LedgerTransaction::new(
        transaction_id.to_owned(),
        request.account_id.clone(),
        idempotency_key.to_owned(),
        tick,
        kind,
        LedgerStatus::Committed,
        Some(source_event_id),
        Some(request_fingerprint.to_owned()),
        None,
        None,
        vec![debit, credit],
    )
    .map_err(ledger_error)
}

fn plan_view_from_effect(
    data: &WalletShortTransactionDataV1,
    effect: &WalletEffectCandidateV1,
) -> WalletShortTransactionPlanViewV1 {
    WalletShortTransactionPlanViewV1 {
        base_fence: data.base_fence.clone(),
        request_id: data.request.request_id.clone(),
        account_id: data.request.account_id.clone(),
        mode: data.request.mode,
        requested_amount: data.request.requested_amount,
        planned_transfer: data.planned_transfer,
        wallet_delta: data.wallet_delta,
        observed_wallet_balance: data.request.observed_wallet_balance,
        expected_wallet_balance_after: data.expected_wallet_balance_after,
        mandatory_obligation: data.mandatory_obligation,
        debt_repaid: data.debt_repaid,
        margin_loan_repaid: data.margin_loan_repaid,
        operation_id: effect.operation_id().to_owned(),
        attempt_id: effect.attempt_id().to_owned(),
        idempotency_token: effect.idempotency_token().to_owned(),
        request_fingerprint: effect.request_fingerprint().to_owned(),
    }
}

fn no_effect_result(
    request: &WalletShortTransactionRequestV1,
    balances: WalletShortTransactionLedgerViewV1,
    outcome: WalletShortTransactionOutcomeV1,
    diagnostic_code: Option<&str>,
) -> WalletShortTransactionResultV1 {
    no_effect_result_with_mandatory(request, balances, outcome, diagnostic_code, Money::zero())
}

fn no_effect_result_with_mandatory(
    request: &WalletShortTransactionRequestV1,
    balances: WalletShortTransactionLedgerViewV1,
    outcome: WalletShortTransactionOutcomeV1,
    diagnostic_code: Option<&str>,
    mandatory_obligation: Money,
) -> WalletShortTransactionResultV1 {
    WalletShortTransactionResultV1 {
        outcome,
        request_id: request.request_id.clone(),
        account_id: request.account_id.clone(),
        mode: request.mode,
        requested_amount: request.requested_amount,
        planned_transfer: Money::zero(),
        wallet_delta: Money::zero(),
        observed_wallet_balance: request.observed_wallet_balance,
        expected_wallet_balance_after: request.observed_wallet_balance,
        ledger_applied_amount: Money::zero(),
        mandatory_obligation,
        debt_repaid: Money::zero(),
        margin_loan_repaid: Money::zero(),
        cash_free_after: balances.cash_free,
        debt_after: balances.debt,
        margin_loan_after: balances.margin_loan,
        operation_id: None,
        attempt_id: None,
        idempotency_token: None,
        request_fingerprint: None,
        replayed: false,
        recovery_required: false,
        compensation_allowed: false,
        compensation_applied: false,
        diagnostic_code: diagnostic_code.map(str::to_owned),
    }
}

fn no_effect_result_with_plan(
    data: &WalletShortTransactionDataV1,
    effect: &WalletEffectCandidateV1,
    balances: WalletShortTransactionLedgerViewV1,
    outcome: WalletShortTransactionOutcomeV1,
    diagnostic_code: Option<&str>,
) -> WalletShortTransactionResultV1 {
    WalletShortTransactionResultV1 {
        outcome,
        request_id: data.request.request_id.clone(),
        account_id: data.request.account_id.clone(),
        mode: data.request.mode,
        requested_amount: data.request.requested_amount,
        planned_transfer: data.planned_transfer,
        wallet_delta: data.wallet_delta,
        observed_wallet_balance: data.request.observed_wallet_balance,
        expected_wallet_balance_after: data.expected_wallet_balance_after,
        ledger_applied_amount: Money::zero(),
        mandatory_obligation: data.mandatory_obligation,
        debt_repaid: Money::zero(),
        margin_loan_repaid: Money::zero(),
        cash_free_after: balances.cash_free,
        debt_after: balances.debt,
        margin_loan_after: balances.margin_loan,
        operation_id: Some(effect.operation_id().to_owned()),
        attempt_id: Some(effect.attempt_id().to_owned()),
        idempotency_token: Some(effect.idempotency_token().to_owned()),
        request_fingerprint: Some(effect.request_fingerprint().to_owned()),
        replayed: false,
        recovery_required: false,
        compensation_allowed: false,
        compensation_applied: false,
        diagnostic_code: diagnostic_code.map(str::to_owned),
    }
}

fn recovery_result(
    recovery: &WalletShortTransactionRecoveryV1,
    runtime: &LiveCashStockRuntimeV1,
) -> WalletShortTransactionResultV1 {
    let balances = runtime
        .wallet_short_transaction_ledger_view(&recovery.data.request.account_id)
        .unwrap_or_else(|_| {
            WalletShortTransactionLedgerViewV1::new(Money::zero(), Money::zero(), Money::zero())
        });
    let effect = recovery.spine.effect();
    let compensation_allowed = recovery.host_confirmed
        && !recovery.compensation_applied
        && recovery.compensation_dispatch.is_none()
        && !recovery.spine.capacity_committed();
    WalletShortTransactionResultV1 {
        outcome: WalletShortTransactionOutcomeV1::RecoveryRequired,
        request_id: recovery.data.request.request_id.clone(),
        account_id: recovery.data.request.account_id.clone(),
        mode: recovery.data.request.mode,
        requested_amount: recovery.data.request.requested_amount,
        planned_transfer: recovery.data.planned_transfer,
        wallet_delta: recovery.data.wallet_delta,
        observed_wallet_balance: recovery.data.request.observed_wallet_balance,
        expected_wallet_balance_after: recovery.data.expected_wallet_balance_after,
        ledger_applied_amount: Money::zero(),
        mandatory_obligation: recovery.data.mandatory_obligation,
        debt_repaid: Money::zero(),
        margin_loan_repaid: Money::zero(),
        cash_free_after: balances.cash_free,
        debt_after: balances.debt,
        margin_loan_after: balances.margin_loan,
        operation_id: Some(effect.operation_id().to_owned()),
        attempt_id: Some(effect.attempt_id().to_owned()),
        idempotency_token: Some(effect.idempotency_token().to_owned()),
        request_fingerprint: Some(effect.request_fingerprint().to_owned()),
        replayed: false,
        recovery_required: true,
        compensation_allowed,
        compensation_applied: recovery.compensation_applied,
        diagnostic_code: Some(recovery.diagnostic_code.clone()),
    }
}

fn compensation_view(
    recovery: &WalletShortTransactionRecoveryV1,
    dispatch: &WalletEffectCompensationDispatchV1,
) -> Result<WalletShortTransactionCompensationV1, WalletShortTransactionErrorV1> {
    Ok(WalletShortTransactionCompensationV1 {
        account_id: recovery.data.request.account_id.clone(),
        reverse_wallet_delta: negate_money(recovery.data.wallet_delta)?,
        operation_id: dispatch.operation_id().to_owned(),
        attempt_id: dispatch.attempt_id().to_owned(),
        idempotency_token: dispatch.idempotency_token().to_owned(),
        request_fingerprint: dispatch.request_fingerprint().to_owned(),
        compensation_id: dispatch.compensation_id().to_owned(),
        compensation_token: dispatch.compensation_token().to_owned(),
    })
}

#[derive(Clone, Debug)]
struct CommittedReplayV1 {
    anchor_transaction: LedgerTransaction,
    effect: WalletEffectCandidateV1,
    applied: Money,
    debt_paid: Money,
    loan_paid: Money,
}

impl CommittedReplayV1 {
    fn result(
        &self,
        request: &WalletShortTransactionRequestV1,
        balances: WalletShortTransactionLedgerViewV1,
    ) -> WalletShortTransactionResultV1 {
        let expected_after = match request.mode() {
            WalletShortTransactionModeV1::Deposit => {
                checked_sub_allow_error(request.observed_wallet_balance, self.applied)
            }
            WalletShortTransactionModeV1::Withdrawal => {
                checked_add_allow_error(request.observed_wallet_balance, self.applied)
            }
            WalletShortTransactionModeV1::Repayment => {
                checked_sub_allow_error(request.observed_wallet_balance, self.applied)
            }
        }
        .unwrap_or(request.observed_wallet_balance);
        let wallet_delta = match request.mode() {
            WalletShortTransactionModeV1::Deposit | WalletShortTransactionModeV1::Repayment => {
                negate_money_allow(self.applied).unwrap_or(Money::zero())
            }
            WalletShortTransactionModeV1::Withdrawal => self.applied,
        };
        let outcome = if self.applied == request.requested_amount {
            WalletShortTransactionOutcomeV1::Completed
        } else {
            WalletShortTransactionOutcomeV1::PartiallyApplied
        };
        WalletShortTransactionResultV1 {
            outcome,
            request_id: request.request_id.clone(),
            account_id: request.account_id.clone(),
            mode: request.mode,
            requested_amount: request.requested_amount,
            planned_transfer: self.applied,
            wallet_delta,
            observed_wallet_balance: request.observed_wallet_balance,
            expected_wallet_balance_after: expected_after,
            ledger_applied_amount: self.applied,
            mandatory_obligation: Money::zero(),
            debt_repaid: self.debt_paid,
            margin_loan_repaid: self.loan_paid,
            cash_free_after: balances.cash_free,
            debt_after: balances.debt,
            margin_loan_after: balances.margin_loan,
            operation_id: Some(self.effect.operation_id().to_owned()),
            attempt_id: self.anchor_transaction.source_event_id().map(str::to_owned),
            idempotency_token: Some(self.effect.idempotency_token().to_owned()),
            request_fingerprint: Some(self.effect.request_fingerprint().to_owned()),
            replayed: true,
            recovery_required: false,
            compensation_allowed: false,
            compensation_applied: false,
            diagnostic_code: None,
        }
    }
}

fn lookup_committed(
    runtime: &LiveCashStockRuntimeV1,
    request: &WalletShortTransactionRequestV1,
    identifiers: &WalletTransactionIdentifiersV1,
) -> Result<Option<CommittedReplayV1>, WalletShortTransactionErrorV1> {
    let anchor = runtime
        .wallet_short_transaction_committed_transaction(
            request.account_id(),
            &identifiers.anchor_transaction_id,
        )
        .map_err(runtime_error)?;
    let tracks_auxiliary = request.mode() != WalletShortTransactionModeV1::Withdrawal;
    let debt = if tracks_auxiliary {
        runtime
            .wallet_short_transaction_committed_transaction(
                request.account_id(),
                &identifiers.debt_transaction_id,
            )
            .map_err(runtime_error)?
    } else {
        None
    };
    let obligation = if tracks_auxiliary {
        runtime
            .wallet_short_transaction_committed_transaction(
                request.account_id(),
                &identifiers.obligation_transaction_id,
            )
            .map_err(runtime_error)?
    } else {
        None
    };
    let loan = if request.mode() == WalletShortTransactionModeV1::Repayment {
        runtime
            .wallet_short_transaction_committed_transaction(
                request.account_id(),
                &identifiers.loan_transaction_id,
            )
            .map_err(runtime_error)?
    } else {
        None
    };
    if anchor.is_none() && (debt.is_some() || obligation.is_some() || loan.is_some()) {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "wallet auxiliary transactions exist without their commitment anchor",
        ));
    }
    let Some(anchor) = anchor else {
        return Ok(None);
    };
    let expected_kind = match request.mode() {
        WalletShortTransactionModeV1::Deposit => LedgerTransactionKind::Deposit,
        WalletShortTransactionModeV1::Withdrawal => LedgerTransactionKind::Withdrawal,
        WalletShortTransactionModeV1::Repayment => LedgerTransactionKind::Deposit,
    };
    if request.mode() == WalletShortTransactionModeV1::Withdrawal
        && (debt.is_some() || obligation.is_some() || loan.is_some())
    {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "withdrawal cannot carry liability repayment transactions",
        ));
    }
    if request.mode() == WalletShortTransactionModeV1::Deposit && loan.is_some() {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "ordinary deposit cannot repay margin loan",
        ));
    }
    if anchor.kind() != expected_kind
        || anchor.idempotency_key() != identifiers.anchor_idempotency_key
        || anchor.source_business_key().is_none()
    {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-IDEMPOTENCY-CONFLICT",
            "wallet request identity already committed with a different payload",
        ));
    }
    let applied = posting_amount(
        &anchor,
        AccountCode::CashFree,
        request.mode() != WalletShortTransactionModeV1::Withdrawal,
    )?;
    let expected_effect = effect_for_transfer(request, applied, 1)?;
    if anchor.source_business_key() != Some(expected_effect.request_fingerprint())
        || anchor.source_event_id().is_none()
    {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "committed wallet anchor does not carry the expected effect identity",
        ));
    }
    let debt_paid = if let Some(transaction) = debt {
        validate_auxiliary_transaction(
            &transaction,
            LedgerTransactionKind::DebtRepayment,
            &identifiers.debt_idempotency_key,
            anchor.source_business_key(),
        )?;
        posting_amount(&transaction, AccountCode::Debt, true)?
    } else {
        Money::zero()
    };
    let loan_paid = if let Some(transaction) = loan {
        validate_auxiliary_transaction(
            &transaction,
            LedgerTransactionKind::LoanRepayment,
            &identifiers.loan_idempotency_key,
            anchor.source_business_key(),
        )?;
        posting_amount(&transaction, AccountCode::MarginLoan, true)?
    } else {
        Money::zero()
    };
    if let Some(transaction) = obligation {
        validate_auxiliary_transaction(
            &transaction,
            LedgerTransactionKind::ObligationPayment,
            &identifiers.obligation_idempotency_key,
            anchor.source_business_key(),
        )?;
        validate_obligation_payment_shape(&transaction)?;
    }
    Ok(Some(CommittedReplayV1 {
        anchor_transaction: anchor,
        effect: expected_effect,
        applied,
        debt_paid,
        loan_paid,
    }))
}

fn validate_auxiliary_transaction(
    transaction: &LedgerTransaction,
    expected_kind: LedgerTransactionKind,
    expected_key: &str,
    expected_source_business_key: Option<&str>,
) -> Result<(), WalletShortTransactionErrorV1> {
    if transaction.kind() != expected_kind
        || transaction.idempotency_key() != expected_key
        || transaction.source_business_key() != expected_source_business_key
    {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "wallet auxiliary transaction does not close with its anchor",
        ));
    }
    Ok(())
}

fn posting_amount(
    transaction: &LedgerTransaction,
    account_code: AccountCode,
    debit: bool,
) -> Result<Money, WalletShortTransactionErrorV1> {
    let mut total = 0_i64;
    for posting in transaction.postings() {
        if posting.account_code() == account_code {
            let amount = if debit {
                posting.debit_amount().minor_units()
            } else {
                posting.credit_amount().minor_units()
            };
            if amount > 0 {
                total = total.checked_add(amount).ok_or_else(|| {
                    WalletShortTransactionErrorV1::new(
                        "SXB-WALLET-OVERFLOW",
                        "committed wallet transaction amount overflow",
                    )
                })?;
            }
        }
    }
    if total <= 0 {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "committed wallet transaction is missing its expected posting",
        ));
    }
    Ok(Money::from_minor_units(total))
}

fn replay_callback_result(
    runtime: &LiveCashStockRuntimeV1,
    request: &WalletShortTransactionRequestV1,
    callback: &WalletEffectCallbackV1,
) -> Result<WalletShortTransactionResultV1, WalletShortTransactionErrorV1> {
    let identifiers = WalletTransactionIdentifiersV1::for_request(request)?;
    let replay = lookup_committed(runtime, request, &identifiers)?.ok_or_else(|| {
        WalletShortTransactionErrorV1::new(
            "SXB-WALLET-TRANSACTION-NOT-FOUND",
            "wallet short transaction callback has no committed transaction",
        )
    })?;
    if replay.anchor_transaction.source_event_id() != Some(callback.attempt_id())
        || callback.operation_id() != replay.effect.operation_id()
        || callback.idempotency_token() != replay.effect.idempotency_token()
        || callback.request_fingerprint() != replay.effect.request_fingerprint()
    {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-IDEMPOTENCY-CONFLICT",
            "wallet callback identity differs from the committed transaction",
        ));
    }
    let balances = runtime
        .wallet_short_transaction_ledger_view(request.account_id())
        .map_err(runtime_error)?;
    let result = replay.result(request, balances);
    Ok(result)
}

fn effect_for_transfer(
    request: &WalletShortTransactionRequestV1,
    amount: Money,
    attempt_number: u32,
) -> Result<WalletEffectCandidateV1, WalletShortTransactionErrorV1> {
    let (kind, direction) = match request.mode() {
        WalletShortTransactionModeV1::Deposit => (
            WalletEffectKindV1::Deposit,
            WalletEffectDirectionV1::DebitWallet,
        ),
        WalletShortTransactionModeV1::Withdrawal => (
            WalletEffectKindV1::Withdrawal,
            WalletEffectDirectionV1::CreditWallet,
        ),
        WalletShortTransactionModeV1::Repayment => (
            WalletEffectKindV1::Repayment,
            WalletEffectDirectionV1::DebitWallet,
        ),
    };
    WalletEffectRequestV1::new(
        operation_business_key(request)?,
        kind,
        direction,
        attempt_number,
        request.account_id.clone(),
        amount,
    )
    .and_then(|value| value.freeze())
    .map_err(effect_error)
}

fn operation_business_key(
    request: &WalletShortTransactionRequestV1,
) -> Result<String, WalletShortTransactionErrorV1> {
    stable_digest(
        OPERATION_BUSINESS_KEY_DOMAIN,
        &[
            ("accountId", request.account_id()),
            ("requestId", request.request_id()),
        ],
    )
}

fn identity_matches(effect: &WalletEffectCandidateV1, callback: &WalletEffectCallbackV1) -> bool {
    identity_fields_match(
        effect,
        callback.operation_id(),
        callback.attempt_id(),
        callback.idempotency_token(),
        callback.request_fingerprint(),
    )
}

fn identity_fields_match(
    effect: &WalletEffectCandidateV1,
    operation_id: &str,
    attempt_id: &str,
    idempotency_token: &str,
    request_fingerprint: &str,
) -> bool {
    effect.operation_id() == operation_id
        && effect.attempt_id() == attempt_id
        && effect.idempotency_token() == idempotency_token
        && effect.request_fingerprint() == request_fingerprint
}

fn callback_mismatch() -> WalletShortTransactionErrorV1 {
    WalletShortTransactionErrorV1::new(
        "SXB-WALLET-CALLBACK-MISMATCH",
        "wallet callback identity does not match the frozen transaction",
    )
}

fn commit_failure(
    error: WalletEffectCommitErrorV1<WalletShortTransactionCommitErrorV1>,
) -> (&'static str, String) {
    match error {
        WalletEffectCommitErrorV1::CapacityCommitRejected(error) => {
            ("SXB-WALLET-COMMIT-REJECTED", error.diagnostic().to_owned())
        }
        WalletEffectCommitErrorV1::CapacityCommitFailed(error) => {
            (error.code(), error.diagnostic().to_owned())
        }
        WalletEffectCommitErrorV1::CapacityCommitPanicked => (
            "SXB-WALLET-COMMIT-PANIC",
            "wallet candidate commit panicked".to_owned(),
        ),
    }
}

fn logical_request_fingerprint(
    request: &WalletShortTransactionRequestV1,
) -> Result<String, WalletShortTransactionErrorV1> {
    let mut writer = CanonicalWriter::new(REQUEST_FINGERPRINT_DOMAIN).map_err(canonical_error)?;
    writer.text("mode").map_err(canonical_error)?;
    writer
        .text(request.mode.persisted_name())
        .map_err(canonical_error)?;
    writer.text("accountId").map_err(canonical_error)?;
    writer.text(&request.account_id).map_err(canonical_error)?;
    writer.text("requestId").map_err(canonical_error)?;
    writer.text(&request.request_id).map_err(canonical_error)?;
    writer
        .signed_long(
            "requestedAmountMinorUnits",
            request.requested_amount.minor_units(),
        )
        .map_err(canonical_error)?;
    Ok(writer.finish_hex())
}

fn stable_digest(
    domain: &str,
    fields: &[(&str, &str)],
) -> Result<String, WalletShortTransactionErrorV1> {
    let mut writer = CanonicalWriter::new(domain).map_err(canonical_error)?;
    for (key, value) in fields {
        writer.text(key).map_err(canonical_error)?;
        writer.text(value).map_err(canonical_error)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_error(error: impl Display) -> WalletShortTransactionErrorV1 {
    WalletShortTransactionErrorV1::new(
        "SXB-WALLET-CANONICAL",
        format!("wallet canonical encoding failed: {error}"),
    )
}

fn ledger_error(error: LedgerError) -> WalletShortTransactionErrorV1 {
    WalletShortTransactionErrorV1::new("SXB-WALLET-LEDGER-REJECTED", error.to_string())
}

fn runtime_error(error: LiveRuntimeError) -> WalletShortTransactionErrorV1 {
    let code = match error.code() {
        LiveRuntimeErrorCode::Overflow => "SXB-WALLET-OVERFLOW",
        LiveRuntimeErrorCode::InvalidCommand => "SXB-WALLET-INVALID-REQUEST",
        LiveRuntimeErrorCode::RecoveryRequired => "SXB-WALLET-RECOVERY",
        _ => "SXB-WALLET-OBSERVATION",
    };
    WalletShortTransactionErrorV1::new(
        code,
        error
            .diagnostic()
            .unwrap_or("wallet runtime observation failed")
            .to_owned(),
    )
}

fn effect_error(error: WalletEffectErrorV1) -> WalletShortTransactionErrorV1 {
    let code = match error.code() {
        super::wallet_effect_spine::WalletEffectErrorCodeV1::CallbackIdentityMismatch => {
            "SXB-WALLET-CALLBACK-MISMATCH"
        }
        super::wallet_effect_spine::WalletEffectErrorCodeV1::ContradictoryCallback => {
            "SXB-WALLET-CONTRADICTORY-CALLBACK"
        }
        super::wallet_effect_spine::WalletEffectErrorCodeV1::InvalidTransition
        | super::wallet_effect_spine::WalletEffectErrorCodeV1::CompensationNotAllowed
        | super::wallet_effect_spine::WalletEffectErrorCodeV1::CompensationAlreadyRequested => {
            "SXB-WALLET-INVALID-TRANSITION"
        }
        _ => "SXB-WALLET-INVALID-REQUEST",
    };
    WalletShortTransactionErrorV1::new(code, error.diagnostic())
}

fn require_visible_ascii(
    value: &str,
    maximum: usize,
    code: &'static str,
    diagnostic: &'static str,
) -> Result<(), WalletShortTransactionErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(WalletShortTransactionErrorV1::new(code, diagnostic));
    }
    Ok(())
}

fn validate_optional_diagnostic(
    diagnostic: Option<&str>,
) -> Result<(), WalletShortTransactionErrorV1> {
    if let Some(value) = diagnostic {
        require_visible_ascii(
            value,
            MAX_DIAGNOSTIC_BYTES,
            "SXB-WALLET-INVALID-DIAGNOSTIC",
            "diagnostic code must be 1..96 visible ASCII bytes without spaces",
        )?;
    }
    Ok(())
}

fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn minimum(left: Money, right: Money) -> Money {
    if left <= right {
        left
    } else {
        right
    }
}

fn checked_add(left: Money, right: Money) -> Result<Money, WalletShortTransactionErrorV1> {
    left.checked_add(right).map_err(|_| {
        WalletShortTransactionErrorV1::new("SXB-WALLET-OVERFLOW", "wallet amount addition overflow")
    })
}

fn validate_obligation_payment_shape(
    transaction: &LedgerTransaction,
) -> Result<Money, WalletShortTransactionErrorV1> {
    let mut debits = Money::zero();
    let mut credits = Money::zero();
    for posting in transaction.postings() {
        match posting.account_code() {
            AccountCode::InterestPayable
            | AccountCode::FinancingFeePayable
            | AccountCode::BorrowFeePayable
            | AccountCode::DividendPayable => {
                if posting.debit_amount().minor_units() <= 0
                    || posting.credit_amount().minor_units() != 0
                {
                    return Err(WalletShortTransactionErrorV1::new(
                        "SXB-WALLET-LEDGER-CORRUPT",
                        "obligation payment contains an invalid debit posting",
                    ));
                }
                debits = debits.checked_add(posting.debit_amount()).map_err(|_| {
                    WalletShortTransactionErrorV1::new(
                        "SXB-WALLET-OVERFLOW",
                        "obligation payment debit overflow",
                    )
                })?;
            }
            AccountCode::CashFree => {
                if posting.credit_amount().minor_units() <= 0
                    || posting.debit_amount().minor_units() != 0
                {
                    return Err(WalletShortTransactionErrorV1::new(
                        "SXB-WALLET-LEDGER-CORRUPT",
                        "obligation payment contains an invalid cash credit",
                    ));
                }
                credits = credits.checked_add(posting.credit_amount()).map_err(|_| {
                    WalletShortTransactionErrorV1::new(
                        "SXB-WALLET-OVERFLOW",
                        "obligation payment credit overflow",
                    )
                })?;
            }
            _ => {
                return Err(WalletShortTransactionErrorV1::new(
                    "SXB-WALLET-LEDGER-CORRUPT",
                    "obligation payment contains an unsupported account",
                ));
            }
        }
    }
    if debits != credits || debits.minor_units() <= 0 {
        return Err(WalletShortTransactionErrorV1::new(
            "SXB-WALLET-LEDGER-CORRUPT",
            "obligation payment postings do not balance",
        ));
    }
    Ok(debits)
}

fn checked_add_allow_error(left: Money, right: Money) -> Option<Money> {
    left.checked_add(right).ok()
}

fn checked_sub(left: Money, right: Money) -> Result<Money, WalletShortTransactionErrorV1> {
    left.checked_sub(right).map_err(|_| {
        WalletShortTransactionErrorV1::new(
            "SXB-WALLET-OVERFLOW",
            "wallet amount subtraction overflow",
        )
    })
}

fn checked_sub_allow_error(left: Money, right: Money) -> Option<Money> {
    left.checked_sub(right).ok()
}

fn negate_money(value: Money) -> Result<Money, WalletShortTransactionErrorV1> {
    value
        .minor_units()
        .checked_neg()
        .map(Money::from_minor_units)
        .ok_or_else(|| {
            WalletShortTransactionErrorV1::new(
                "SXB-WALLET-OVERFLOW",
                "wallet amount negation overflow",
            )
        })
}

fn negate_money_allow(value: Money) -> Option<Money> {
    value
        .minor_units()
        .checked_neg()
        .map(Money::from_minor_units)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn deposit_is_capped_by_observed_external_wallet_balance(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(500_000),
            Money::zero(),
            Money::zero(),
        );
        let WalletTransferDecisionV1::Action {
            planned_transfer,
            wallet_delta,
            expected_wallet_balance_after,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Deposit,
            Money::from_minor_units(100_000),
            Money::from_minor_units(40_000),
            balances,
            Money::zero(),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "deposit should produce an action",
            ));
        };
        assert_eq!(planned_transfer, Money::from_minor_units(40_000));
        assert_eq!(wallet_delta, Money::from_minor_units(-40_000));
        assert_eq!(expected_wallet_balance_after, Money::zero());
        Ok(())
    }

    #[test]
    fn withdrawal_is_capped_by_cash_free_after_mandatory_obligation(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(100_000),
            Money::zero(),
            Money::zero(),
        );
        let WalletTransferDecisionV1::Action {
            planned_transfer, ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Withdrawal,
            Money::from_minor_units(80_000),
            Money::from_minor_units(10_000),
            balances,
            Money::from_minor_units(30_000),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "withdrawal should produce an action",
            ));
        };
        assert_eq!(planned_transfer, Money::from_minor_units(70_000));
        Ok(())
    }

    #[test]
    fn repayment_pays_debt_before_margin_loan_and_only_clears_loan_after_debt_zero(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(100_000),
            Money::from_minor_units(30_000),
            Money::from_minor_units(40_000),
        );
        let WalletTransferDecisionV1::Action {
            debt_repaid,
            margin_loan_repaid,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Repayment,
            Money::from_minor_units(100_000),
            Money::from_minor_units(100_000),
            balances,
            Money::zero(),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "repayment should produce an action",
            ));
        };
        assert_eq!(debt_repaid, Money::from_minor_units(30_000));
        assert_eq!(margin_loan_repaid, Money::from_minor_units(40_000));

        let partial_balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(100_000),
            Money::from_minor_units(100_000),
            Money::from_minor_units(50_000),
        );
        let WalletTransferDecisionV1::Action {
            debt_repaid,
            margin_loan_repaid,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Repayment,
            Money::from_minor_units(50_000),
            Money::from_minor_units(50_000),
            partial_balances,
            Money::zero(),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "partial repayment should produce an action",
            ));
        };
        assert_eq!(debt_repaid, Money::from_minor_units(50_000));
        assert_eq!(margin_loan_repaid, Money::zero());
        Ok(())
    }

    #[test]
    fn repayment_defers_when_obligation_consumes_all_prospective_cash(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(100_000),
            Money::from_minor_units(100_000),
            Money::zero(),
        );
        let WalletTransferDecisionV1::NoEffect {
            outcome,
            diagnostic,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Repayment,
            Money::from_minor_units(50_000),
            Money::from_minor_units(50_000),
            balances,
            Money::from_minor_units(150_000),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "priority obligation should defer repayment",
            ));
        };
        assert_eq!(
            outcome,
            WalletShortTransactionOutcomeV1::DeferredByPriorityObligation
        );
        assert_eq!(diagnostic, "wallet-priority-obligation");
        Ok(())
    }

    #[test]
    fn overflow_and_non_positive_requests_are_rejected() -> Result<(), WalletShortTransactionErrorV1>
    {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(i64::MAX - 1),
            Money::zero(),
            Money::zero(),
        );
        let overflow = decide_transfer(
            WalletShortTransactionModeV1::Withdrawal,
            Money::from_minor_units(20),
            Money::from_minor_units(i64::MAX - 10),
            balances,
            Money::zero(),
        );
        assert_eq!(
            overflow.map_err(|error| error.code()),
            Err("SXB-WALLET-OVERFLOW")
        );
        assert_eq!(
            WalletShortTransactionRequestV1::new(
                "req".to_owned(),
                "acct".to_owned(),
                WalletShortTransactionModeV1::Deposit,
                Money::zero(),
                Money::zero(),
            )
            .map_err(|error| error.code()),
            Err("SXB-WALLET-INVALID-REQUEST")
        );
        Ok(())
    }

    #[test]
    fn repayment_builds_incoming_debt_then_loan_ledger_order(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let request = WalletShortTransactionRequestV1::new(
            "wallet-repay-order".to_owned(),
            "acct-order".to_owned(),
            WalletShortTransactionModeV1::Repayment,
            Money::from_minor_units(100_000),
            Money::from_minor_units(100_000),
        )?;
        let identifiers = WalletTransactionIdentifiersV1::for_request(&request)?;
        let transactions = build_transactions(
            &request,
            &identifiers,
            9,
            "wallet-request-v1-test",
            "wallet-attempt-v1-test",
            Money::from_minor_units(100_000),
            Money::from_minor_units(30_000),
            WalletObligationPaymentV1::zero(),
            Money::from_minor_units(40_000),
        )?;
        assert_eq!(transactions.len(), 3);
        assert_eq!(transactions[0].kind(), LedgerTransactionKind::Deposit);
        assert_eq!(transactions[1].kind(), LedgerTransactionKind::DebtRepayment);
        assert_eq!(transactions[2].kind(), LedgerTransactionKind::LoanRepayment);
        assert!(transactions.iter().all(|value| value.tick() == 9));
        Ok(())
    }

    #[test]
    fn operation_identity_is_scoped_to_account_and_request_id(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let first = WalletShortTransactionRequestV1::new(
            "wallet-shared-request".to_owned(),
            "acct-one".to_owned(),
            WalletShortTransactionModeV1::Deposit,
            Money::from_minor_units(50_000),
            Money::from_minor_units(100_000),
        )?;
        let second = WalletShortTransactionRequestV1::new(
            "wallet-shared-request".to_owned(),
            "acct-two".to_owned(),
            WalletShortTransactionModeV1::Deposit,
            Money::from_minor_units(50_000),
            Money::from_minor_units(100_000),
        )?;
        let first_effect = effect_for_transfer(&first, Money::from_minor_units(50_000), 1)?;
        let second_effect = effect_for_transfer(&second, Money::from_minor_units(50_000), 1)?;
        assert_ne!(first_effect.operation_id(), second_effect.operation_id());
        assert_ne!(
            first_effect.idempotency_token(),
            second_effect.idempotency_token()
        );
        Ok(())
    }

    #[test]
    fn repayment_with_obligation_reserves_topup_before_allocating_debt(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(80_000),
            Money::from_minor_units(100_000),
            Money::from_minor_units(50_000),
        );
        let WalletTransferDecisionV1::Action {
            planned_transfer,
            wallet_delta,
            expected_wallet_balance_after,
            debt_repaid,
            margin_loan_repaid,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Repayment,
            Money::from_minor_units(100_000),
            Money::from_minor_units(100_000),
            balances,
            Money::from_minor_units(100_000),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "repayment should reserve obligation before debt",
            ));
        };
        assert_eq!(planned_transfer, Money::from_minor_units(80_000));
        assert_eq!(wallet_delta, Money::from_minor_units(-80_000));
        assert_eq!(
            expected_wallet_balance_after,
            Money::from_minor_units(20_000)
        );
        assert_eq!(debt_repaid, Money::from_minor_units(60_000));
        assert_eq!(margin_loan_repaid, Money::zero());
        Ok(())
    }

    #[test]
    fn deposit_automatically_pays_debt_and_payables_before_keeping_cash(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let balances = WalletShortTransactionLedgerViewV1::new(
            Money::from_minor_units(10_000),
            Money::from_minor_units(30_000),
            Money::from_minor_units(40_000),
        )
        .with_payables(
            Money::from_minor_units(10_000),
            Money::from_minor_units(5_000),
            Money::from_minor_units(2_000),
            Money::from_minor_units(1_000),
        );
        let WalletTransferDecisionV1::Action {
            planned_transfer,
            debt_repaid,
            obligations_paid,
            margin_loan_repaid,
            ..
        } = decide_transfer(
            WalletShortTransactionModeV1::Deposit,
            Money::from_minor_units(40_000),
            Money::from_minor_units(100_000),
            balances,
            Money::zero(),
        )?
        else {
            return Err(WalletShortTransactionErrorV1::new(
                "TEST",
                "deposit should produce an action",
            ));
        };
        assert_eq!(planned_transfer, Money::from_minor_units(40_000));
        assert_eq!(debt_repaid, Money::from_minor_units(30_000));
        assert_eq!(
            obligations_paid.interest_payable,
            Money::from_minor_units(10_000)
        );
        assert_eq!(obligations_paid.total()?, Money::from_minor_units(10_000));
        assert_eq!(margin_loan_repaid, Money::zero());
        Ok(())
    }

    #[test]
    fn deposit_builds_obligation_payment_after_debt_repayment(
    ) -> Result<(), WalletShortTransactionErrorV1> {
        let request = WalletShortTransactionRequestV1::new(
            "wallet-deposit-offset-order".to_owned(),
            "acct-order".to_owned(),
            WalletShortTransactionModeV1::Deposit,
            Money::from_minor_units(20_000),
            Money::from_minor_units(100_000),
        )?;
        let identifiers = WalletTransactionIdentifiersV1::for_request(&request)?;
        let obligations = WalletObligationPaymentV1 {
            interest_payable: Money::from_minor_units(5_000),
            financing_fee_payable: Money::from_minor_units(2_000),
            borrow_fee_payable: Money::from_minor_units(1_000),
            dividend_payable: Money::zero(),
        };
        let transactions = build_transactions(
            &request,
            &identifiers,
            11,
            "wallet-deposit-offset-fingerprint",
            "wallet-deposit-offset-attempt",
            Money::from_minor_units(20_000),
            Money::from_minor_units(12_000),
            obligations,
            Money::zero(),
        )?;
        assert_eq!(transactions.len(), 3);
        assert_eq!(transactions[0].kind(), LedgerTransactionKind::Deposit);
        assert_eq!(transactions[1].kind(), LedgerTransactionKind::DebtRepayment);
        assert_eq!(
            transactions[2].kind(),
            LedgerTransactionKind::ObligationPayment
        );
        assert_eq!(transactions[2].postings().len(), 4);
        validate_obligation_payment_shape(&transactions[2])?;
        Ok(())
    }
}
