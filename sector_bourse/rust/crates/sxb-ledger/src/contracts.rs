//! 账本账户代码、状态、交易类别和稳定错误码。
//! 边界：只提供持久化名称与状态/错误语义，不执行提交、投影或 I/O。
//! 风险：枚举名称和状态约束必须与冻结持久化合同一致。

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 完整持久化账户-代码 vocabulary。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(u8)]
pub enum AccountCode {
    /// 外部 fleet wallet counterparty。
    ExternalFleet,
    /// 公司 escrow assets。
    CompanyEscrow,
    /// 派生的 cash-control 边界账户，绝不可直接记账。
    CashControl,
    /// Immediately spendable 交易现金。
    CashFree,
    /// 现金预占由 订单。
    CashReservedOrder,
    /// 现金 collateral 受限到短持仓。
    CashRestrictedShort,
    /// 现金 held 用于结算。
    CashSettlementHoldback,
    /// 现金预占用于应付 obligations。
    CashPayableReserve,
    /// 已认证保证金-借款负债。
    MarginLoan,
    /// 无担保债务。
    Debt,
    /// 多头权益或 fund asset。
    LongPosition,
    /// 空头-持仓负债。
    ShortPosition,
    /// Borrowed-标的负债。
    BorrowLiability,
    /// 分红 receivable。
    DividendReceivable,
    /// 分红应付。
    DividendPayable,
    /// Audit 应付。
    AuditPayable,
    /// Forced-refund 应付。
    ForcedRefundPayable,
    /// External-loss 应付。
    ExternalLossPayable,
    /// Interest 应付。
    InterestPayable,
    /// Stock-borrow-fee 应付。
    BorrowFeePayable,
    /// Financing-fee 应付。
    FinancingFeePayable,
    /// 结算应付。
    SettlementPayable,
    /// Generic 费用应付。
    FeePayable,
    /// Generic 费用费用。
    FeeExpense,
    /// 利息费用。
    InterestExpense,
    /// 借券费用。
    BorrowFeeExpense,
    /// 融资费用。
    FinancingFeeExpense,
    /// 分红收入。
    DividendIncome,
    /// 分红费用。
    DividendExpense,
    /// 已实现损益。
    RealizedPnl,
    /// 基金份额对应的资产或负债边界。
    FundUnits,
    /// 应收基金申购款。
    FundSubscriptionReceivable,
    /// 应付基金赎回款。
    FundRedemptionPayable,
    /// 显式记录的定点舍入差额。
    Rounding,
}

impl AccountCode {
    /// 按稳定持久化枚举顺序排列的全部账户代码。
    pub const ALL: [Self; 34] = [
        Self::ExternalFleet,
        Self::CompanyEscrow,
        Self::CashControl,
        Self::CashFree,
        Self::CashReservedOrder,
        Self::CashRestrictedShort,
        Self::CashSettlementHoldback,
        Self::CashPayableReserve,
        Self::MarginLoan,
        Self::Debt,
        Self::LongPosition,
        Self::ShortPosition,
        Self::BorrowLiability,
        Self::DividendReceivable,
        Self::DividendPayable,
        Self::AuditPayable,
        Self::ForcedRefundPayable,
        Self::ExternalLossPayable,
        Self::InterestPayable,
        Self::BorrowFeePayable,
        Self::FinancingFeePayable,
        Self::SettlementPayable,
        Self::FeePayable,
        Self::FeeExpense,
        Self::InterestExpense,
        Self::BorrowFeeExpense,
        Self::FinancingFeeExpense,
        Self::DividendIncome,
        Self::DividendExpense,
        Self::RealizedPnl,
        Self::FundUnits,
        Self::FundSubscriptionReceivable,
        Self::FundRedemptionPayable,
        Self::Rounding,
    ];

    /// 判断此账户 participates 在 five-账户现金总计。
    #[must_use]
    pub const fn is_cash_subaccount(self) -> bool {
        matches!(
            self,
            Self::CashFree
                | Self::CashReservedOrder
                | Self::CashRestrictedShort
                | Self::CashSettlementHoldback
                | Self::CashPayableReserve
        )
    }

    /// 判断此账户是否为派生且不可直接记账的 cash-control 账户。
    #[must_use]
    pub const fn is_control_account(self) -> bool {
        matches!(self, Self::CashControl)
    }

    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::ExternalFleet => "EXTERNAL_FLEET",
            Self::CompanyEscrow => "COMPANY_ESCROW",
            Self::CashControl => "CASH_CONTROL",
            Self::CashFree => "CASH_FREE",
            Self::CashReservedOrder => "CASH_RESERVED_ORDER",
            Self::CashRestrictedShort => "CASH_RESTRICTED_SHORT",
            Self::CashSettlementHoldback => "CASH_SETTLEMENT_HOLDBACK",
            Self::CashPayableReserve => "CASH_PAYABLE_RESERVE",
            Self::MarginLoan => "MARGIN_LOAN",
            Self::Debt => "DEBT",
            Self::LongPosition => "LONG_POSITION",
            Self::ShortPosition => "SHORT_POSITION",
            Self::BorrowLiability => "BORROW_LIABILITY",
            Self::DividendReceivable => "DIVIDEND_RECEIVABLE",
            Self::DividendPayable => "DIVIDEND_PAYABLE",
            Self::AuditPayable => "AUDIT_PAYABLE",
            Self::ForcedRefundPayable => "FORCED_REFUND_PAYABLE",
            Self::ExternalLossPayable => "EXTERNAL_LOSS_PAYABLE",
            Self::InterestPayable => "INTEREST_PAYABLE",
            Self::BorrowFeePayable => "BORROW_FEE_PAYABLE",
            Self::FinancingFeePayable => "FINANCING_FEE_PAYABLE",
            Self::SettlementPayable => "SETTLEMENT_PAYABLE",
            Self::FeePayable => "FEE_PAYABLE",
            Self::FeeExpense => "FEE_EXPENSE",
            Self::InterestExpense => "INTEREST_EXPENSE",
            Self::BorrowFeeExpense => "BORROW_FEE_EXPENSE",
            Self::FinancingFeeExpense => "FINANCING_FEE_EXPENSE",
            Self::DividendIncome => "DIVIDEND_INCOME",
            Self::DividendExpense => "DIVIDEND_EXPENSE",
            Self::RealizedPnl => "REALIZED_PNL",
            Self::FundUnits => "FUND_UNITS",
            Self::FundSubscriptionReceivable => "FUND_SUBSCRIPTION_RECEIVABLE",
            Self::FundRedemptionPayable => "FUND_REDEMPTION_PAYABLE",
            Self::Rounding => "ROUNDING",
        }
    }

    /// 解析一个精确持久化账户名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "EXTERNAL_FLEET" => Some(Self::ExternalFleet),
            "COMPANY_ESCROW" => Some(Self::CompanyEscrow),
            "CASH_CONTROL" => Some(Self::CashControl),
            "CASH_FREE" => Some(Self::CashFree),
            "CASH_RESERVED_ORDER" => Some(Self::CashReservedOrder),
            "CASH_RESTRICTED_SHORT" => Some(Self::CashRestrictedShort),
            "CASH_SETTLEMENT_HOLDBACK" => Some(Self::CashSettlementHoldback),
            "CASH_PAYABLE_RESERVE" => Some(Self::CashPayableReserve),
            "MARGIN_LOAN" => Some(Self::MarginLoan),
            "DEBT" => Some(Self::Debt),
            "LONG_POSITION" => Some(Self::LongPosition),
            "SHORT_POSITION" => Some(Self::ShortPosition),
            "BORROW_LIABILITY" => Some(Self::BorrowLiability),
            "DIVIDEND_RECEIVABLE" => Some(Self::DividendReceivable),
            "DIVIDEND_PAYABLE" => Some(Self::DividendPayable),
            "AUDIT_PAYABLE" => Some(Self::AuditPayable),
            "FORCED_REFUND_PAYABLE" => Some(Self::ForcedRefundPayable),
            "EXTERNAL_LOSS_PAYABLE" => Some(Self::ExternalLossPayable),
            "INTEREST_PAYABLE" => Some(Self::InterestPayable),
            "BORROW_FEE_PAYABLE" => Some(Self::BorrowFeePayable),
            "FINANCING_FEE_PAYABLE" => Some(Self::FinancingFeePayable),
            "SETTLEMENT_PAYABLE" => Some(Self::SettlementPayable),
            "FEE_PAYABLE" => Some(Self::FeePayable),
            "FEE_EXPENSE" => Some(Self::FeeExpense),
            "INTEREST_EXPENSE" => Some(Self::InterestExpense),
            "BORROW_FEE_EXPENSE" => Some(Self::BorrowFeeExpense),
            "FINANCING_FEE_EXPENSE" => Some(Self::FinancingFeeExpense),
            "DIVIDEND_INCOME" => Some(Self::DividendIncome),
            "DIVIDEND_EXPENSE" => Some(Self::DividendExpense),
            "REALIZED_PNL" => Some(Self::RealizedPnl),
            "FUND_UNITS" => Some(Self::FundUnits),
            "FUND_SUBSCRIPTION_RECEIVABLE" => Some(Self::FundSubscriptionReceivable),
            "FUND_REDEMPTION_PAYABLE" => Some(Self::FundRedemptionPayable),
            "ROUNDING" => Some(Self::Rounding),
            _ => None,
        }
    }
}

/// 持久化交易生命周期状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum LedgerStatus {
    /// 持久化且不得改变余额的意图。
    Prepared,
    /// 已接受交易该 contributes 到 projections。
    Committed,
    /// Reversed 由 later correction。
    Reversed,
}

impl LedgerStatus {
    /// 全部 statuses 在稳定持久化订单。
    pub const ALL: [Self; 3] = [Self::Prepared, Self::Committed, Self::Reversed];

    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Prepared => "PREPARED",
            Self::Committed => "COMMITTED",
            Self::Reversed => "REVERSED",
        }
    }

    /// 解析一个精确持久化状态名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "PREPARED" => Some(Self::Prepared),
            "COMMITTED" => Some(Self::Committed),
            "REVERSED" => Some(Self::Reversed),
            _ => None,
        }
    }
}

/// 稳定业务原因用于账本交易。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum LedgerTransactionKind {
    /// 期初余额。
    OpeningBalance,
    /// 外部 wallet deposit。
    Deposit,
    /// 外部 wallet withdrawal。
    Withdrawal,
    /// Neutral 现金 reclassification。
    CashReclassification,
    /// 订单预占或 release。
    OrderReservation,
    /// 成交结算。
    TradeSettlement,
    /// 费用应计或 payment。
    Fee,
    /// Interest 应计。
    InterestAccrual,
    /// Borrow-fee 应计。
    BorrowFeeAccrual,
    /// Financing-fee 应计。
    FinancingFeeAccrual,
    /// 分红应计。
    DividendAccrual,
    /// 分红 payment。
    DividendPayment,
    /// 债务偿还。
    DebtRepayment,
    /// 借款偿还。
    LoanRepayment,
    /// Obligation payment.
    ObligationPayment,
    /// 强平。
    Liquidation,
    /// 终止结算。
    TerminationSettlement,
    /// Rounding correction.
    RoundingAdjustment,
    /// Reversal.
    Reversal,
    /// 旧版 migration。
    LegacyMigration,
    /// Gap 结算。
    GapSettlement,
}

impl LedgerTransactionKind {
    /// 全部交易 kinds 在稳定持久化订单。
    pub const ALL: [Self; 21] = [
        Self::OpeningBalance,
        Self::Deposit,
        Self::Withdrawal,
        Self::CashReclassification,
        Self::OrderReservation,
        Self::TradeSettlement,
        Self::Fee,
        Self::InterestAccrual,
        Self::BorrowFeeAccrual,
        Self::FinancingFeeAccrual,
        Self::DividendAccrual,
        Self::DividendPayment,
        Self::DebtRepayment,
        Self::LoanRepayment,
        Self::ObligationPayment,
        Self::Liquidation,
        Self::TerminationSettlement,
        Self::RoundingAdjustment,
        Self::Reversal,
        Self::LegacyMigration,
        Self::GapSettlement,
    ];

    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::OpeningBalance => "OPENING_BALANCE",
            Self::Deposit => "DEPOSIT",
            Self::Withdrawal => "WITHDRAWAL",
            Self::CashReclassification => "CASH_RECLASSIFICATION",
            Self::OrderReservation => "ORDER_RESERVATION",
            Self::TradeSettlement => "TRADE_SETTLEMENT",
            Self::Fee => "FEE",
            Self::InterestAccrual => "INTEREST_ACCRUAL",
            Self::BorrowFeeAccrual => "BORROW_FEE_ACCRUAL",
            Self::FinancingFeeAccrual => "FINANCING_FEE_ACCRUAL",
            Self::DividendAccrual => "DIVIDEND_ACCRUAL",
            Self::DividendPayment => "DIVIDEND_PAYMENT",
            Self::DebtRepayment => "DEBT_REPAYMENT",
            Self::LoanRepayment => "LOAN_REPAYMENT",
            Self::ObligationPayment => "OBLIGATION_PAYMENT",
            Self::Liquidation => "LIQUIDATION",
            Self::TerminationSettlement => "TERMINATION_SETTLEMENT",
            Self::RoundingAdjustment => "ROUNDING_ADJUSTMENT",
            Self::Reversal => "REVERSAL",
            Self::LegacyMigration => "LEGACY_MIGRATION",
            Self::GapSettlement => "GAP_SETTLEMENT",
        }
    }

    /// 解析一个精确持久化 transaction-kind 名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "OPENING_BALANCE" => Some(Self::OpeningBalance),
            "DEPOSIT" => Some(Self::Deposit),
            "WITHDRAWAL" => Some(Self::Withdrawal),
            "CASH_RECLASSIFICATION" => Some(Self::CashReclassification),
            "ORDER_RESERVATION" => Some(Self::OrderReservation),
            "TRADE_SETTLEMENT" => Some(Self::TradeSettlement),
            "FEE" => Some(Self::Fee),
            "INTEREST_ACCRUAL" => Some(Self::InterestAccrual),
            "BORROW_FEE_ACCRUAL" => Some(Self::BorrowFeeAccrual),
            "FINANCING_FEE_ACCRUAL" => Some(Self::FinancingFeeAccrual),
            "DIVIDEND_ACCRUAL" => Some(Self::DividendAccrual),
            "DIVIDEND_PAYMENT" => Some(Self::DividendPayment),
            "DEBT_REPAYMENT" => Some(Self::DebtRepayment),
            "LOAN_REPAYMENT" => Some(Self::LoanRepayment),
            "OBLIGATION_PAYMENT" => Some(Self::ObligationPayment),
            "LIQUIDATION" => Some(Self::Liquidation),
            "TERMINATION_SETTLEMENT" => Some(Self::TerminationSettlement),
            "ROUNDING_ADJUSTMENT" => Some(Self::RoundingAdjustment),
            "REVERSAL" => Some(Self::Reversal),
            "LEGACY_MIGRATION" => Some(Self::LegacyMigration),
            "GAP_SETTLEMENT" => Some(Self::GapSettlement),
            _ => None,
        }
    }
}

/// 稳定 machine-readable 账本失败代码。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum LedgerErrorCode {
    /// 只有已提交交易才能进入账本。
    InvalidTransactionStatus,
    /// 交易身份与另一载荷冲突。
    TransactionIdConflict,
    /// 幂等键与另一交易冲突。
    IdempotencyKeyConflict,
    /// 账户 tick 会倒退。
    NonMonotonicTick,
    /// 借方与贷方合计不相等。
    UnbalancedTransaction,
    /// 分录金额、方向、数量或可选字段无效。
    InvalidPosting,
    /// 交易包含完全重复的分录。
    DuplicatePosting,
    /// 分录中出现了派生的 cash-control 账户。
    CashControlPostingForbidden,
    /// 终止审计栅栏不完整或彼此不一致。
    InvalidAuditFence,
    /// 现金子账户会变为负数。
    NegativeCashSubaccount,
    /// 定点聚合溢出。
    AccountingOverflow,
    /// 暂存请求指向不同的保存 generation。
    StagingGenerationMismatch,
    /// 暂存请求指向不同的账户分区版本。
    StagingVersionMismatch,
    /// 已准备候选在发布前过期。
    StagingStale,
    /// 已准备候选在提交前被丢弃。
    StagingDiscarded,
    /// 跨 owner 发布失败并已回滚。
    AtomicPublicationRejected,
    /// 跨 owner 发布无法证明完整回滚。
    AtomicRecoveryRequired,
    /// 内部原子发布期间曾尝试修改账本。
    AtomicReentrantOperation,
    /// null 暂存 token 曾提供。
    NullStagingToken,
    /// 暂存 token 是未知到 owner。
    UnknownStagingToken,
}

/// 结构化账本拒绝。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LedgerError {
    code: LedgerErrorCode,
    diagnostic: Option<String>,
}

impl LedgerError {
    /// 创建一个结构化拒绝。
    #[must_use]
    pub fn new(code: LedgerErrorCode, diagnostic: Option<String>) -> Self {
        Self { code, diagnostic }
    }

    /// 返回稳定错误代码。
    #[must_use]
    pub const fn code(&self) -> LedgerErrorCode {
        self.code
    }

    /// 返回可选 human-readable diagnostics。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for LedgerError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}", self.code)?;
        if let Some(value) = &self.diagnostic {
            write!(formatter, ": {value}")?;
        }
        Ok(())
    }
}

impl Error for LedgerError {}

#[cfg(test)]
mod tests {
    use super::{AccountCode, LedgerStatus, LedgerTransactionKind};

    #[test]
    fn persisted_names_round_trip_in_stable_order() {
        for account in AccountCode::ALL {
            assert_eq!(
                AccountCode::from_persisted_name(account.persisted_name()),
                Some(account)
            );
        }
        for status in LedgerStatus::ALL {
            assert_eq!(
                LedgerStatus::from_persisted_name(status.persisted_name()),
                Some(status)
            );
        }
        for kind in LedgerTransactionKind::ALL {
            assert_eq!(
                LedgerTransactionKind::from_persisted_name(kind.persisted_name()),
                Some(kind)
            );
        }
    }
}
