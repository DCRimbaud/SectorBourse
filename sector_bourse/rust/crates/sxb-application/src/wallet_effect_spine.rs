//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/wallet_effect_spine.rs
//! Crate：sxb-application
//!
//! 职责：
//!   为钱包、月报分红、分红、费用、还款和终止清偿候选生成唯一入账域内的稳定 operationId、
//!   跨 attempt 不变的幂等 token、单次 attemptId 与载荷指纹，并在 owner 线程内驱动一次宿主
//!   副作用从待执行到确认、失败、显式补偿请求、恢复或补偿终态的短事务。
//!
//! 边界与不变量：
//!   一个状态机只承载一次尝试，不建立余额、账本、持久化 saga、回调历史或可增长集合；候选在准备
//!   时冻结，所有候选共享唯一入账域；幂等 token 只由入账域与业务键派生，重试换 attemptId 不得换
//!   token，载荷变化必须通过 requestFingerprint 暴露为同 token 冲突。宿主动作只能请求一次，只有
//!   CONFIRMED 可以提交候选且最多提交一次，补偿请求也必须显式且最多请求一次。
//!   FAILED 只表示宿主明确确认未应用，不伪造回滚或补偿；未知结果进入 RECOVERY_REQUIRED 并关闭
//!   重试与提交，直到收到明确对账结果；COMPENSATED 只能由宿主明确补偿回执进入。
//!
//! 失败语义：
//!   已确认后的候选提交失败会进入 RECOVERY_REQUIRED，且不会恢复成可再次提交的状态。状态机不
//!   自动重放宿主动作，也不在进程外保存中间状态。
//!
//! 生命周期与线程：
//!   状态机由调用方独占并应在同一 owner 线程内串行使用；无内部锁、全局状态、文件或 ABI 依赖。
//!
//! 已知风险：
//!   SXB-LIMITATION：当前尚未接入 ABI 或真实 wallets API；Java 侧仅有薄入口与离线契约测试。
//!
//! 最近修改：2026-12-20 02:57:02 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};
use std::panic::{catch_unwind, AssertUnwindSafe};
use sxb_canonical::CanonicalWriter;
use sxb_types::Money;

const MAX_BUSINESS_KEY_BYTES: usize = 256;
const MAX_ACCOUNT_ID_BYTES: usize = 128;
const MAX_STABLE_ID_BYTES: usize = 128;
const MAX_SOURCE_COMPONENT_BYTES: usize = 256;
/// 所有钱包效应候选共享的唯一主账入账域；不得为宿主动作另建第二套会计身份域。
pub const WALLET_EFFECT_POSTING_DOMAIN_V1: &str = "SECTOR_BOURSE_PRIMARY_LEDGER_POSTING_V1";
const OPERATION_DOMAIN: &str = "SXB_WALLET_EFFECT_OPERATION_V1";
const ATTEMPT_DOMAIN: &str = "SXB_WALLET_EFFECT_ATTEMPT_V1";
const IDEMPOTENCY_DOMAIN: &str = "SXB_WALLET_EFFECT_IDEMPOTENCY_V1";
const REQUEST_FINGERPRINT_DOMAIN: &str = "SXB_WALLET_EFFECT_REQUEST_FINGERPRINT_V1";
const COMPENSATION_DOMAIN: &str = "SXB_WALLET_EFFECT_COMPENSATION_V1";
const COMPENSATION_IDEMPOTENCY_DOMAIN: &str = "SXB_WALLET_EFFECT_COMPENSATION_IDEMPOTENCY_V1";
const BUSINESS_KEY_DOMAIN: &str = "SXB_WALLET_EFFECT_BUSINESS_KEY_V1";

/// 外部钱包副作用的业务类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectKindV1 {
    /// 玩家钱包向交易所转入。
    Deposit,
    /// 交易所向玩家钱包转出。
    Withdrawal,
    /// 外部钱包偿还交易所负债。
    Repayment,
    /// 原版月报中的模拟月度分红收入或支出。
    MonthlyReportDividend,
    /// 外部钱包承担一次费用。
    Fee,
    /// 外部钱包接收一次分红。
    Dividend,
    /// 外部钱包接收终止清偿。
    TerminationSettlement,
}

impl WalletEffectKindV1 {
    /// 返回稳定身份计算使用的持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Deposit => "DEPOSIT",
            Self::Withdrawal => "WITHDRAWAL",
            Self::Repayment => "REPAYMENT",
            Self::MonthlyReportDividend => "MONTHLY_REPORT_DIVIDEND",
            Self::Fee => "FEE",
            Self::Dividend => "DIVIDEND",
            Self::TerminationSettlement => "TERMINATION_SETTLEMENT",
        }
    }
}

/// 宿主动作对玩家外部钱包的资金方向。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectDirectionV1 {
    /// 从玩家外部钱包扣除。
    DebitWallet,
    /// 向玩家外部钱包增加。
    CreditWallet,
}

impl WalletEffectDirectionV1 {
    /// 返回稳定身份计算使用的持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::DebitWallet => "DEBIT_WALLET",
            Self::CreditWallet => "CREDIT_WALLET",
        }
    }
}

/// 宿主动作回调所报告的精确结果。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectCallbackOutcomeV1 {
    /// 宿主明确确认副作用已经应用。
    Confirmed,
    /// 宿主明确确认副作用未应用。
    Failed,
    /// 当前无法证明副作用是否已应用。
    Unknown,
    /// 宿主明确确认已应用副作用并完成对应补偿。
    Compensated,
}

/// 外部钱包短事务的当前执行状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectStateV1 {
    /// 候选已冻结，宿主动作尚未请求。
    Pending,
    /// 宿主动作已请求一次，正在等待明确结果。
    Requested,
    /// 宿主已确认副作用，允许提交冻结候选。
    Confirmed,
    /// 宿主明确确认副作用未应用。
    Failed,
    /// 宿主已请求补偿一次，等待明确补偿或对账结果。
    CompensationRequested,
    /// 结果未知或状态冲突，已关闭重试和提交。
    RecoveryRequired,
    /// 宿主明确确认副作用已补偿。
    Compensated,
}

impl WalletEffectStateV1 {
    /// 返回稳定状态名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Pending => "PENDING",
            Self::Requested => "REQUESTED",
            Self::Confirmed => "CONFIRMED",
            Self::Failed => "FAILED",
            Self::CompensationRequested => "COMPENSATION_REQUESTED",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
            Self::Compensated => "COMPENSATED",
        }
    }
}

/// 重复回调的确定性处理结果。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectCallbackDispositionV1 {
    /// 回调推进或锁定了状态机。
    Applied,
    /// 回调未改变已经记录的状态机结果。
    DuplicateIgnored,
}

/// 钱包副作用身份、回调或状态迁移错误的稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletEffectErrorCodeV1 {
    /// 请求字段不满足格式或金额约束。
    InvalidRequest,
    /// 回调字段不满足格式约束。
    InvalidCallback,
    /// 当前状态不允许执行该迁移。
    InvalidTransition,
    /// 回调身份不属于当前短事务。
    CallbackIdentityMismatch,
    /// 宿主一次性动作已经请求，禁止再次请求。
    HostEffectAlreadyRequested,
    /// 尚无宿主成功确认，禁止提交候选。
    CapacityCommitNotConfirmed,
    /// 冻结候选已经成功提交。
    CapacityAlreadyCommitted,
    /// 状态要求提交但冻结候选已经不可用。
    CandidateUnavailable,
    /// 已补偿终态收到了相互矛盾或乱序的回调结果。
    ContradictoryCallback,
    /// 当前状态或已提交候选不允许再发起宿主补偿。
    CompensationNotAllowed,
    /// 当前尝试已经请求过补偿，禁止再次发起。
    CompensationAlreadyRequested,
}

/// 钱包副作用短事务的结构化错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WalletEffectErrorV1 {
    code: WalletEffectErrorCodeV1,
    diagnostic: &'static str,
}

impl WalletEffectErrorV1 {
    const fn new(code: WalletEffectErrorCodeV1, diagnostic: &'static str) -> Self {
        Self { code, diagnostic }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(self) -> WalletEffectErrorCodeV1 {
        self.code
    }

    /// 返回固定诊断文本。
    #[must_use]
    pub const fn diagnostic(self) -> &'static str {
        self.diagnostic
    }
}

impl Display for WalletEffectErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic)
    }
}

impl Error for WalletEffectErrorV1 {}

/// 统一入账域内的可生成副作用候选来源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WalletEffectCandidateSourceV1 {
    /// 钱包向交易所转入。
    WalletDeposit {
        /// 稳定钱包意图身份。
        wallet_intent_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// 交易所向钱包转出。
    WalletWithdrawal {
        /// 稳定钱包意图身份。
        wallet_intent_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// 外部钱包偿还交易所负债。
    WalletRepayment {
        /// 稳定钱包意图身份。
        wallet_intent_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// 月报中的模拟分红收入或支出行。
    MonthlyReportDividend {
        /// 稳定月报周期键。
        period_key: String,
        /// 持仓标的。
        instrument_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 收入为贷记钱包、空头应付为借记钱包。
        direction: WalletEffectDirectionV1,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// NPC 分红支付项。
    DividendPayment {
        /// 稳定分红 claim 身份。
        claim_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 收入为贷记钱包、空头支付为借记钱包。
        direction: WalletEffectDirectionV1,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// 费用计提或扣收。
    FeeCharge {
        /// 稳定费用业务身份。
        fee_id: String,
        /// 外部钱包账户。
        account_id: String,
        /// 宿主资金方向。
        direction: WalletEffectDirectionV1,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
    /// 终止清偿。
    TerminationSettlement {
        /// 终止清偿的稳定幂等键。
        idempotency_key: String,
        /// 外部钱包账户。
        account_id: String,
        /// 宿主资金方向。
        direction: WalletEffectDirectionV1,
        /// 严格正金额。
        amount: Money,
        /// 从 1 开始的尝试序号。
        attempt_number: u32,
    },
}

impl WalletEffectCandidateSourceV1 {
    /// 把具体候选来源规范化为统一请求；同一业务身份跨 attempt 共享 operation 与幂等 token。
    pub fn into_request(self) -> Result<WalletEffectRequestV1, WalletEffectErrorV1> {
        match self {
            Self::WalletDeposit {
                wallet_intent_id,
                account_id,
                amount,
                attempt_number,
            } => request_from_source(
                "wallet-intent-v1",
                &[wallet_intent_id],
                WalletEffectKindV1::Deposit,
                WalletEffectDirectionV1::DebitWallet,
                account_id,
                amount,
                attempt_number,
            ),
            Self::WalletWithdrawal {
                wallet_intent_id,
                account_id,
                amount,
                attempt_number,
            } => request_from_source(
                "wallet-intent-v1",
                &[wallet_intent_id],
                WalletEffectKindV1::Withdrawal,
                WalletEffectDirectionV1::CreditWallet,
                account_id,
                amount,
                attempt_number,
            ),
            Self::WalletRepayment {
                wallet_intent_id,
                account_id,
                amount,
                attempt_number,
            } => request_from_source(
                "wallet-intent-v1",
                &[wallet_intent_id],
                WalletEffectKindV1::Repayment,
                WalletEffectDirectionV1::DebitWallet,
                account_id,
                amount,
                attempt_number,
            ),
            Self::MonthlyReportDividend {
                period_key,
                instrument_id,
                account_id,
                direction,
                amount,
                attempt_number,
            } => request_from_source(
                "monthly-report-dividend-v1",
                &[account_id.clone(), period_key, instrument_id],
                WalletEffectKindV1::MonthlyReportDividend,
                direction,
                account_id,
                amount,
                attempt_number,
            ),
            Self::DividendPayment {
                claim_id,
                account_id,
                direction,
                amount,
                attempt_number,
            } => request_from_source(
                "dividend-payment-v1",
                &[claim_id],
                WalletEffectKindV1::Dividend,
                direction,
                account_id,
                amount,
                attempt_number,
            ),
            Self::FeeCharge {
                fee_id,
                account_id,
                direction,
                amount,
                attempt_number,
            } => request_from_source(
                "fee-charge-v1",
                &[account_id.clone(), fee_id],
                WalletEffectKindV1::Fee,
                direction,
                account_id,
                amount,
                attempt_number,
            ),
            Self::TerminationSettlement {
                idempotency_key,
                account_id,
                direction,
                amount,
                attempt_number,
            } => request_from_source(
                "termination-settlement-v1",
                &[idempotency_key],
                WalletEffectKindV1::TerminationSettlement,
                direction,
                account_id,
                amount,
                attempt_number,
            ),
        }
    }
}

/// 一次外部钱包副作用的冻结输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectRequestV1 {
    business_key: String,
    kind: WalletEffectKindV1,
    direction: WalletEffectDirectionV1,
    attempt_number: u32,
    account_id: String,
    amount: Money,
}

impl WalletEffectRequestV1 {
    /// 校验一次副作用输入；金额必须严格为正，尝试序号必须从 1 开始。
    pub fn new(
        business_key: String,
        kind: WalletEffectKindV1,
        direction: WalletEffectDirectionV1,
        attempt_number: u32,
        account_id: String,
        amount: Money,
    ) -> Result<Self, WalletEffectErrorV1> {
        require_visible_ascii(
            &business_key,
            MAX_BUSINESS_KEY_BYTES,
            WalletEffectErrorCodeV1::InvalidRequest,
            "businessKey must be 1..256 visible ASCII bytes without spaces",
        )?;
        require_visible_ascii(
            &account_id,
            MAX_ACCOUNT_ID_BYTES,
            WalletEffectErrorCodeV1::InvalidRequest,
            "accountId must be 1..128 visible ASCII bytes without spaces",
        )?;
        if attempt_number == 0 {
            return Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidRequest,
                "attemptNumber must be strictly positive",
            ));
        }
        if amount.minor_units() <= 0 {
            return Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidRequest,
                "amount must be strictly positive",
            ));
        }
        Ok(Self {
            business_key,
            kind,
            direction,
            attempt_number,
            account_id,
            amount,
        })
    }

    /// 返回调用方提供的稳定业务键。
    #[must_use]
    pub fn business_key(&self) -> &str {
        &self.business_key
    }

    /// 返回副作用类别。
    #[must_use]
    pub const fn kind(&self) -> WalletEffectKindV1 {
        self.kind
    }

    /// 返回外部钱包资金方向。
    #[must_use]
    pub const fn direction(&self) -> WalletEffectDirectionV1 {
        self.direction
    }

    /// 返回从 1 开始的尝试序号。
    #[must_use]
    pub const fn attempt_number(&self) -> u32 {
        self.attempt_number
    }

    /// 返回外部钱包账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回严格正金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 冻结输入并派生 operationId、跨 attempt 稳定 token、单次 attemptId 与载荷指纹。
    pub fn freeze(self) -> Result<WalletEffectCandidateV1, WalletEffectErrorV1> {
        let operation_hex = operation_digest(&self)?;
        let operation_id = format!("wallet-op-v1-{operation_hex}");
        let idempotency_hex = idempotency_digest(&operation_id)?;
        let idempotency_token = format!("wallet-idem-v1-{idempotency_hex}");
        let attempt_hex = attempt_digest(&operation_id, self.attempt_number)?;
        let attempt_id = format!("wallet-attempt-v1-{attempt_hex}");
        let fingerprint_hex = request_fingerprint_digest(&operation_id, &self)?;
        let request_fingerprint = format!("wallet-request-v1-{fingerprint_hex}");
        Ok(WalletEffectCandidateV1 {
            operation_id,
            attempt_id,
            idempotency_token,
            request_fingerprint,
            business_key: self.business_key,
            kind: self.kind,
            direction: self.direction,
            attempt_number: self.attempt_number,
            account_id: self.account_id,
            amount: self.amount,
        })
    }
}

/// 已冻结且不可变的外部钱包副作用候选。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectCandidateV1 {
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    business_key: String,
    kind: WalletEffectKindV1,
    direction: WalletEffectDirectionV1,
    attempt_number: u32,
    account_id: String,
    amount: Money,
}

impl WalletEffectCandidateV1 {
    /// 返回所有候选共享的唯一主账入账域。
    #[must_use]
    pub const fn posting_domain(&self) -> &'static str {
        WALLET_EFFECT_POSTING_DOMAIN_V1
    }

    /// 返回稳定 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回稳定 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回宿主用于去重的稳定幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回绑定账户、方向、金额与类别的载荷指纹，用于在同 token 改载荷时 fail-closed。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回冻结时的业务键。
    #[must_use]
    pub fn business_key(&self) -> &str {
        &self.business_key
    }

    /// 返回冻结的副作用类别。
    #[must_use]
    pub const fn kind(&self) -> WalletEffectKindV1 {
        self.kind
    }

    /// 返回冻结的资金方向。
    #[must_use]
    pub const fn direction(&self) -> WalletEffectDirectionV1 {
        self.direction
    }

    /// 返回冻结的尝试序号。
    #[must_use]
    pub const fn attempt_number(&self) -> u32 {
        self.attempt_number
    }

    /// 返回冻结的外部钱包账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 为当前候选构造携带精确身份与载荷指纹的回调。
    #[must_use]
    pub fn callback(&self, outcome: WalletEffectCallbackOutcomeV1) -> WalletEffectCallbackV1 {
        WalletEffectCallbackV1 {
            operation_id: self.operation_id.clone(),
            attempt_id: self.attempt_id.clone(),
            idempotency_token: self.idempotency_token.clone(),
            request_fingerprint: self.request_fingerprint.clone(),
            outcome,
        }
    }

    fn dispatch(&self) -> WalletEffectDispatchV1 {
        WalletEffectDispatchV1 {
            operation_id: self.operation_id.clone(),
            attempt_id: self.attempt_id.clone(),
            idempotency_token: self.idempotency_token.clone(),
            request_fingerprint: self.request_fingerprint.clone(),
            kind: self.kind,
            direction: self.direction,
            account_id: self.account_id.clone(),
            amount: self.amount,
        }
    }

    fn compensation_dispatch(
        &self,
    ) -> Result<WalletEffectCompensationDispatchV1, WalletEffectErrorV1> {
        let compensation_hex = compensation_digest(&self.operation_id, &self.attempt_id)?;
        let compensation_id = format!("wallet-comp-v1-{compensation_hex}");
        let token_hex = compensation_idempotency_digest(&compensation_id)?;
        let compensation_token = format!("wallet-comp-idem-v1-{token_hex}");
        Ok(WalletEffectCompensationDispatchV1 {
            operation_id: self.operation_id.clone(),
            attempt_id: self.attempt_id.clone(),
            idempotency_token: self.idempotency_token.clone(),
            request_fingerprint: self.request_fingerprint.clone(),
            compensation_id,
            compensation_token,
        })
    }

    fn matches_callback(&self, callback: &WalletEffectCallbackV1) -> bool {
        self.operation_id == callback.operation_id
            && self.attempt_id == callback.attempt_id
            && self.idempotency_token == callback.idempotency_token
            && self.request_fingerprint == callback.request_fingerprint
    }
}

/// 交给宿主执行一次的不可变钱包动作。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectDispatchV1 {
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    kind: WalletEffectKindV1,
    direction: WalletEffectDirectionV1,
    account_id: String,
    amount: Money,
}

impl WalletEffectDispatchV1 {
    /// 返回所有候选共享的唯一主账入账域。
    #[must_use]
    pub const fn posting_domain(&self) -> &'static str {
        WALLET_EFFECT_POSTING_DOMAIN_V1
    }

    /// 返回稳定 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回稳定 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回宿主幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回绑定本次载荷的指纹；同 token 不同指纹必须由宿主拒绝。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回副作用类别。
    #[must_use]
    pub const fn kind(&self) -> WalletEffectKindV1 {
        self.kind
    }

    /// 返回外部钱包资金方向。
    #[must_use]
    pub const fn direction(&self) -> WalletEffectDirectionV1 {
        self.direction
    }

    /// 返回外部钱包账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回精确金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }
}

/// 交给宿主执行一次的显式补偿动作。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectCompensationDispatchV1 {
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    compensation_id: String,
    compensation_token: String,
}

impl WalletEffectCompensationDispatchV1 {
    /// 返回所有候选共享的唯一主账入账域。
    #[must_use]
    pub const fn posting_domain(&self) -> &'static str {
        WALLET_EFFECT_POSTING_DOMAIN_V1
    }

    /// 返回原 effect 的稳定 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回原 effect 的单次 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回原 effect 的稳定幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回原 effect 的载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回单次补偿动作的稳定身份。
    #[must_use]
    pub fn compensation_id(&self) -> &str {
        &self.compensation_id
    }

    /// 返回宿主补偿去重令牌。
    #[must_use]
    pub fn compensation_token(&self) -> &str {
        &self.compensation_token
    }
}

/// 宿主回传的副作用结果及精确身份与载荷指纹。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectCallbackV1 {
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    outcome: WalletEffectCallbackOutcomeV1,
}

impl WalletEffectCallbackV1 {
    /// 从宿主传输字段构造回调；身份必须保持可见 ASCII 且有界。
    pub fn new(
        operation_id: String,
        attempt_id: String,
        idempotency_token: String,
        request_fingerprint: String,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<Self, WalletEffectErrorV1> {
        require_visible_ascii(
            &operation_id,
            MAX_STABLE_ID_BYTES,
            WalletEffectErrorCodeV1::InvalidCallback,
            "operationId must be 1..128 visible ASCII bytes without spaces",
        )?;
        require_visible_ascii(
            &attempt_id,
            MAX_STABLE_ID_BYTES,
            WalletEffectErrorCodeV1::InvalidCallback,
            "attemptId must be 1..128 visible ASCII bytes without spaces",
        )?;
        require_visible_ascii(
            &idempotency_token,
            MAX_STABLE_ID_BYTES,
            WalletEffectErrorCodeV1::InvalidCallback,
            "idempotencyToken must be 1..128 visible ASCII bytes without spaces",
        )?;
        require_visible_ascii(
            &request_fingerprint,
            MAX_STABLE_ID_BYTES,
            WalletEffectErrorCodeV1::InvalidCallback,
            "requestFingerprint must be 1..128 visible ASCII bytes without spaces",
        )?;
        Ok(Self {
            operation_id,
            attempt_id,
            idempotency_token,
            request_fingerprint,
            outcome,
        })
    }

    /// 返回回调携带的 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回回调携带的 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回回调携带的幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回回调携带的载荷指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回宿主报告的精确结果。
    #[must_use]
    pub const fn outcome(&self) -> WalletEffectCallbackOutcomeV1 {
        self.outcome
    }
}

/// 候选提交阶段的结构化失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WalletEffectCommitErrorV1<E> {
    /// 当前状态不满足容量提交前置条件，候选未被消费。
    CapacityCommitRejected(WalletEffectErrorV1),
    /// 宿主已确认，但候选提交回调失败；状态机已进入恢复锁。
    CapacityCommitFailed(E),
    /// 宿主已确认，但候选提交回调发生 panic；候选提交失败且状态机已进入恢复锁。
    CapacityCommitPanicked,
}

impl<E: Display> Display for WalletEffectCommitErrorV1<E> {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::CapacityCommitRejected(error) => error.fmt(formatter),
            Self::CapacityCommitFailed(error) => {
                write!(
                    formatter,
                    "capacity commit failed after confirmation: {error}"
                )
            }
            Self::CapacityCommitPanicked => {
                formatter.write_str("capacity commit panicked after confirmation")
            }
        }
    }
}

impl<E: Display + std::fmt::Debug> Error for WalletEffectCommitErrorV1<E> {}

/// 单次外部钱包副作用的固定容量状态机。
///
/// 实例不保存回调列表、成功后历史或多个操作槽；需要重试时必须由调用方以同一业务键和新的
/// attemptNumber 创建新的短事务，新 attempt 必须复用原 operationId 与幂等 token。
#[derive(Clone, Debug)]
pub struct WalletEffectSpineV1<C> {
    effect: WalletEffectCandidateV1,
    state: WalletEffectStateV1,
    candidate: Option<C>,
    capacity_commit_attempted: bool,
    capacity_committed: bool,
    compensation_requested: bool,
    compensation_evidence_seen: bool,
}

impl<C> WalletEffectSpineV1<C> {
    /// 冻结请求与待提交候选，初始状态为 PENDING。
    pub fn prepare(
        request: WalletEffectRequestV1,
        candidate: C,
    ) -> Result<Self, WalletEffectErrorV1> {
        let effect = request.freeze()?;
        Ok(Self {
            effect,
            state: WalletEffectStateV1::Pending,
            candidate: Some(candidate),
            capacity_commit_attempted: false,
            capacity_committed: false,
            compensation_requested: false,
            compensation_evidence_seen: false,
        })
    }

    /// 返回冻结后的稳定副作用身份与条款。
    #[must_use]
    pub const fn effect(&self) -> &WalletEffectCandidateV1 {
        &self.effect
    }

    /// 返回当前执行状态。
    #[must_use]
    pub const fn state(&self) -> WalletEffectStateV1 {
        self.state
    }

    /// 返回尚未提交或未清除的冻结候选。
    #[must_use]
    pub const fn frozen_candidate(&self) -> Option<&C> {
        self.candidate.as_ref()
    }

    /// 判断候选提交回调是否已经尝试过一次。
    #[must_use]
    pub const fn capacity_commit_attempted(&self) -> bool {
        self.capacity_commit_attempted
    }

    /// 判断冻结候选是否已经成功提交。
    #[must_use]
    pub const fn capacity_committed(&self) -> bool {
        self.capacity_committed
    }

    /// 判断当前 attempt 是否已经发出显式补偿请求。
    #[must_use]
    pub const fn compensation_requested(&self) -> bool {
        self.compensation_requested
    }

    /// 判断是否已经收到并应用过宿主的 Compensated 回调证据。
    ///
    /// 该证据只增不减；若尚未显式请求补偿，它会把 RecoveryRequired 锁到调用方发出补偿请求为止。
    #[must_use]
    pub const fn compensation_evidence_seen(&self) -> bool {
        self.compensation_evidence_seen
    }

    /// 从 PENDING 请求宿主动作一次；任何其他状态都禁止再次发出宿主动作。
    pub fn begin_host_effect_once(
        &mut self,
    ) -> Result<WalletEffectDispatchV1, WalletEffectErrorV1> {
        match self.state {
            WalletEffectStateV1::Pending => {
                self.state = WalletEffectStateV1::Requested;
                Ok(self.effect.dispatch())
            }
            WalletEffectStateV1::Requested => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::HostEffectAlreadyRequested,
                "host effect has already been requested for this attempt",
            )),
            _ => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidTransition,
                "host effect can only be requested from PENDING",
            )),
        }
    }

    /// 在确认或恢复状态下显式请求一次补偿；已提交候选不可经宿主补偿回滚。
    pub fn begin_compensation_once(
        &mut self,
    ) -> Result<WalletEffectCompensationDispatchV1, WalletEffectErrorV1> {
        if self.capacity_committed {
            return Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::CompensationNotAllowed,
                "committed candidate cannot be compensated through the host effect",
            ));
        }
        if self.compensation_requested {
            return Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::CompensationAlreadyRequested,
                "compensation has already been requested for this attempt",
            ));
        }
        match self.state {
            WalletEffectStateV1::Confirmed | WalletEffectStateV1::RecoveryRequired => {
                let dispatch = self.effect.compensation_dispatch()?;
                self.compensation_requested = true;
                self.state = WalletEffectStateV1::CompensationRequested;
                Ok(dispatch)
            }
            _ => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidTransition,
                "compensation can only be requested from CONFIRMED or RECOVERY_REQUIRED",
            )),
        }
    }

    /// 记录宿主调用未得到可判定结果，并 fail-closed 进入 RECOVERY_REQUIRED。
    pub fn mark_result_unknown(
        &mut self,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match self.state {
            WalletEffectStateV1::Pending => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidTransition,
                "unknown host result requires an already requested effect",
            )),
            WalletEffectStateV1::Requested
            | WalletEffectStateV1::Confirmed
            | WalletEffectStateV1::Failed
            | WalletEffectStateV1::CompensationRequested => {
                self.state = WalletEffectStateV1::RecoveryRequired;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
            WalletEffectStateV1::RecoveryRequired => {
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored)
            }
            WalletEffectStateV1::Compensated => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::ContradictoryCallback,
                "unknown result contradicts the compensated terminal state",
            )),
        }
    }

    /// 应用一次宿主回调；身份不匹配时不改变状态，重复回调不重复应用结果。
    pub fn observe_callback(
        &mut self,
        callback: &WalletEffectCallbackV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        if !self.effect.matches_callback(callback) {
            return Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::CallbackIdentityMismatch,
                "callback identity does not match the frozen wallet effect",
            ));
        }
        self.apply_callback_outcome(callback.outcome)
    }

    /// 仅在宿主明确 CONFIRMED 后提交冻结候选，且最多执行一次提交回调。
    pub fn commit_confirmed_capacity<R, E>(
        &mut self,
        commit: impl FnOnce(&WalletEffectCandidateV1, C) -> Result<R, E>,
    ) -> Result<R, WalletEffectCommitErrorV1<E>> {
        if self.state != WalletEffectStateV1::Confirmed {
            return Err(WalletEffectCommitErrorV1::CapacityCommitRejected(
                WalletEffectErrorV1::new(
                    WalletEffectErrorCodeV1::CapacityCommitNotConfirmed,
                    "capacity commit requires host confirmation",
                ),
            ));
        }
        if self.capacity_committed {
            return Err(WalletEffectCommitErrorV1::CapacityCommitRejected(
                WalletEffectErrorV1::new(
                    WalletEffectErrorCodeV1::CapacityAlreadyCommitted,
                    "capacity candidate has already been committed",
                ),
            ));
        }
        let Some(candidate) = self.candidate.take() else {
            return Err(WalletEffectCommitErrorV1::CapacityCommitRejected(
                WalletEffectErrorV1::new(
                    WalletEffectErrorCodeV1::CandidateUnavailable,
                    "confirmed state is missing its frozen candidate",
                ),
            ));
        };
        self.capacity_commit_attempted = true;
        match catch_unwind(AssertUnwindSafe(|| commit(&self.effect, candidate))) {
            Ok(Ok(result)) => {
                self.capacity_committed = true;
                Ok(result)
            }
            Ok(Err(error)) => {
                self.state = WalletEffectStateV1::RecoveryRequired;
                self.capacity_committed = false;
                Err(WalletEffectCommitErrorV1::CapacityCommitFailed(error))
            }
            Err(_) => {
                self.state = WalletEffectStateV1::RecoveryRequired;
                self.capacity_committed = false;
                Err(WalletEffectCommitErrorV1::CapacityCommitPanicked)
            }
        }
    }

    fn apply_callback_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match self.state {
            WalletEffectStateV1::Pending => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::InvalidTransition,
                "callback cannot be applied before the host effect is requested",
            )),
            WalletEffectStateV1::Compensated => self.apply_compensated_outcome(outcome),
            WalletEffectStateV1::Requested => self.apply_requested_outcome(outcome),
            WalletEffectStateV1::Confirmed => self.apply_confirmed_outcome(outcome),
            WalletEffectStateV1::Failed => self.apply_failed_outcome(outcome),
            WalletEffectStateV1::CompensationRequested => {
                self.apply_compensation_requested_outcome(outcome)
            }
            WalletEffectStateV1::RecoveryRequired => self.apply_recovery_outcome(outcome),
        }
    }

    fn apply_compensated_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match outcome {
            WalletEffectCallbackOutcomeV1::Compensated => {
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored)
            }
            WalletEffectCallbackOutcomeV1::Confirmed
            | WalletEffectCallbackOutcomeV1::Failed
            | WalletEffectCallbackOutcomeV1::Unknown => Err(WalletEffectErrorV1::new(
                WalletEffectErrorCodeV1::ContradictoryCallback,
                "callback outcome contradicts the compensated terminal state",
            )),
        }
    }

    fn apply_requested_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match outcome {
            WalletEffectCallbackOutcomeV1::Confirmed => {
                self.state = WalletEffectStateV1::Confirmed;
            }
            WalletEffectCallbackOutcomeV1::Failed => {
                self.state = WalletEffectStateV1::Failed;
            }
            WalletEffectCallbackOutcomeV1::Unknown => {
                self.state = WalletEffectStateV1::RecoveryRequired;
            }
            WalletEffectCallbackOutcomeV1::Compensated => {
                // 未显式请求补偿前，宿主直接回报 COMPENSATED 属于矛盾结果；只锁定恢复，
                // 保留候选并等待调用方通过 begin_compensation_once 发出唯一补偿请求。
                self.compensation_evidence_seen = true;
                self.state = WalletEffectStateV1::RecoveryRequired;
            }
        }
        Ok(WalletEffectCallbackDispositionV1::Applied)
    }

    fn apply_confirmed_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match outcome {
            WalletEffectCallbackOutcomeV1::Confirmed => {
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored)
            }
            WalletEffectCallbackOutcomeV1::Failed | WalletEffectCallbackOutcomeV1::Unknown => {
                self.state = WalletEffectStateV1::RecoveryRequired;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
            WalletEffectCallbackOutcomeV1::Compensated => {
                // 补偿必须由 begin_compensation_once 显式发起；收到未请求的终态只锁恢复。
                self.compensation_evidence_seen = true;
                self.state = WalletEffectStateV1::RecoveryRequired;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
        }
    }

    fn apply_compensation_requested_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match outcome {
            WalletEffectCallbackOutcomeV1::Compensated => {
                self.compensation_requested = true;
                self.compensation_evidence_seen = true;
                self.candidate = None;
                self.state = WalletEffectStateV1::Compensated;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
            WalletEffectCallbackOutcomeV1::Confirmed
            | WalletEffectCallbackOutcomeV1::Failed
            | WalletEffectCallbackOutcomeV1::Unknown => {
                self.state = WalletEffectStateV1::RecoveryRequired;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
        }
    }

    fn apply_failed_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        match outcome {
            WalletEffectCallbackOutcomeV1::Failed => {
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored)
            }
            WalletEffectCallbackOutcomeV1::Confirmed
            | WalletEffectCallbackOutcomeV1::Unknown
            | WalletEffectCallbackOutcomeV1::Compensated => {
                if outcome == WalletEffectCallbackOutcomeV1::Compensated {
                    self.compensation_evidence_seen = true;
                }
                self.state = WalletEffectStateV1::RecoveryRequired;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
        }
    }

    fn apply_recovery_outcome(
        &mut self,
        outcome: WalletEffectCallbackOutcomeV1,
    ) -> Result<WalletEffectCallbackDispositionV1, WalletEffectErrorV1> {
        if outcome == WalletEffectCallbackOutcomeV1::Compensated {
            if !self.compensation_requested {
                return Err(WalletEffectErrorV1::new(
                    WalletEffectErrorCodeV1::ContradictoryCallback,
                    "compensated callback requires an explicit compensation request",
                ));
            }
            self.compensation_evidence_seen = true;
            self.candidate = None;
            self.state = WalletEffectStateV1::Compensated;
            return Ok(WalletEffectCallbackDispositionV1::Applied);
        }
        if self.capacity_commit_attempted {
            return Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored);
        }
        if self.compensation_requested || self.compensation_evidence_seen {
            return Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored);
        }
        match outcome {
            WalletEffectCallbackOutcomeV1::Confirmed => {
                self.state = WalletEffectStateV1::Confirmed;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
            WalletEffectCallbackOutcomeV1::Failed => {
                self.state = WalletEffectStateV1::Failed;
                Ok(WalletEffectCallbackDispositionV1::Applied)
            }
            WalletEffectCallbackOutcomeV1::Unknown => {
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored)
            }
            WalletEffectCallbackOutcomeV1::Compensated => unreachable!("handled above"),
        }
    }
}

fn operation_digest(request: &WalletEffectRequestV1) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(OPERATION_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "businessKey")?;
    write_text(&mut writer, &request.business_key)?;
    Ok(writer.finish_hex())
}

fn idempotency_digest(operation_id: &str) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(IDEMPOTENCY_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "operationId")?;
    write_text(&mut writer, operation_id)?;
    Ok(writer.finish_hex())
}

fn attempt_digest(operation_id: &str, attempt_number: u32) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(ATTEMPT_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "operationId")?;
    write_text(&mut writer, operation_id)?;
    write_unsigned_int(&mut writer, "attemptNumber", attempt_number)?;
    Ok(writer.finish_hex())
}

fn request_fingerprint_digest(
    operation_id: &str,
    request: &WalletEffectRequestV1,
) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(REQUEST_FINGERPRINT_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "operationId")?;
    write_text(&mut writer, operation_id)?;
    write_text(&mut writer, "kind")?;
    write_text(&mut writer, request.kind.persisted_name())?;
    write_text(&mut writer, "direction")?;
    write_text(&mut writer, request.direction.persisted_name())?;
    write_text(&mut writer, "accountId")?;
    write_text(&mut writer, &request.account_id)?;
    write_signed_long(
        &mut writer,
        "amountMinorUnits",
        request.amount.minor_units(),
    )?;
    Ok(writer.finish_hex())
}

fn compensation_digest(
    operation_id: &str,
    attempt_id: &str,
) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(COMPENSATION_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "operationId")?;
    write_text(&mut writer, operation_id)?;
    write_text(&mut writer, "attemptId")?;
    write_text(&mut writer, attempt_id)?;
    Ok(writer.finish_hex())
}

fn compensation_idempotency_digest(compensation_id: &str) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(COMPENSATION_IDEMPOTENCY_DOMAIN)?;
    write_text(&mut writer, "postingDomain")?;
    write_text(&mut writer, WALLET_EFFECT_POSTING_DOMAIN_V1)?;
    write_text(&mut writer, "compensationId")?;
    write_text(&mut writer, compensation_id)?;
    Ok(writer.finish_hex())
}

fn request_from_source(
    prefix: &str,
    parts: &[String],
    kind: WalletEffectKindV1,
    direction: WalletEffectDirectionV1,
    account_id: String,
    amount: Money,
    attempt_number: u32,
) -> Result<WalletEffectRequestV1, WalletEffectErrorV1> {
    let business_key = scoped_business_key(prefix, parts)?;
    WalletEffectRequestV1::new(
        business_key,
        kind,
        direction,
        attempt_number,
        account_id,
        amount,
    )
}

fn scoped_business_key(prefix: &str, parts: &[String]) -> Result<String, WalletEffectErrorV1> {
    let mut writer = canonical_writer(BUSINESS_KEY_DOMAIN)?;
    write_text(&mut writer, "prefix")?;
    write_text(&mut writer, prefix)?;
    let part_count = u32::try_from(parts.len()).map_err(|_| {
        WalletEffectErrorV1::new(
            WalletEffectErrorCodeV1::InvalidRequest,
            "candidate source has too many identity components",
        )
    })?;
    write_unsigned_int(&mut writer, "partCount", part_count)?;
    for (index, part) in parts.iter().enumerate() {
        require_visible_ascii(
            part,
            MAX_SOURCE_COMPONENT_BYTES,
            WalletEffectErrorCodeV1::InvalidRequest,
            "candidate source identity must be 1..256 visible ASCII bytes without spaces",
        )?;
        write_text(&mut writer, &format!("part{index}"))?;
        write_text(&mut writer, part)?;
    }
    Ok(format!("{prefix}-{}", writer.finish_hex()))
}

fn canonical_writer(domain: &str) -> Result<CanonicalWriter, WalletEffectErrorV1> {
    CanonicalWriter::new(domain).map_err(|_| {
        WalletEffectErrorV1::new(
            WalletEffectErrorCodeV1::InvalidRequest,
            "wallet effect identity canonical encoding failed",
        )
    })
}

fn write_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), WalletEffectErrorV1> {
    writer.text(value).map_err(|_| {
        WalletEffectErrorV1::new(
            WalletEffectErrorCodeV1::InvalidRequest,
            "wallet effect identity text encoding failed",
        )
    })
}

fn write_unsigned_int(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: u32,
) -> Result<(), WalletEffectErrorV1> {
    writer.unsigned_int(tag, value).map_err(|_| {
        WalletEffectErrorV1::new(
            WalletEffectErrorCodeV1::InvalidRequest,
            "wallet effect identity integer encoding failed",
        )
    })
}

fn write_signed_long(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: i64,
) -> Result<(), WalletEffectErrorV1> {
    writer.signed_long(tag, value).map_err(|_| {
        WalletEffectErrorV1::new(
            WalletEffectErrorCodeV1::InvalidRequest,
            "wallet effect identity amount encoding failed",
        )
    })
}

fn require_visible_ascii(
    value: &str,
    maximum: usize,
    code: WalletEffectErrorCodeV1,
    diagnostic: &'static str,
) -> Result<(), WalletEffectErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(WalletEffectErrorV1::new(code, diagnostic));
    }
    Ok(())
}
