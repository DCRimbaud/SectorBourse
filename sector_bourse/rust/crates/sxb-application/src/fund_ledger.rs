//! 已确认基金结算意图到复式账本交易的确定性映射。
//!
//! 本模块只构造平衡交易，不提交现金、份额或基金订单状态。申购时基金份额按净额增加、费用进入
//! 费用科目、自由现金按申购总额减少；赎回时基金份额按总额减少、费用进入费用科目、自由现金按
//! 净额增加。调用方必须在同一 runtime 候选上提交交易并回报基金 owner，任一失败都不得留下半状态。

use sxb_funds::{FundOrderSideV1, FundSettlementIntentV1};
use sxb_ledger::{
    AccountCode, LedgerError, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::Money;

/// 基金结算账本计划失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum FundLedgerErrorCodeV1 {
    /// 结算意图金额、方向或身份不闭合。
    InvalidIntent,
    /// 账本交易或分录构造失败。
    LedgerRejected,
    /// 金额或份额计算溢出。
    Overflow,
}

/// 基金结算账本计划的结构化失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundLedgerErrorV1 {
    code: FundLedgerErrorCodeV1,
    diagnostic: String,
}

impl FundLedgerErrorV1 {
    fn new(code: FundLedgerErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> FundLedgerErrorCodeV1 {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl std::fmt::Display for FundLedgerErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for FundLedgerErrorV1 {}

/// 已构造且可提交的基金结算账本交易。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundSettlementLedgerPlanV1 {
    transaction: LedgerTransaction,
    cash_delta: Money,
    unit_delta: i64,
    fee: Money,
}

impl FundSettlementLedgerPlanV1 {
    /// 返回平衡账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回自由现金变化；申购为负，赎回为正。
    #[must_use]
    pub const fn cash_delta(&self) -> Money {
        self.cash_delta
    }

    /// 返回基金份额变化；申购为正，赎回为负。
    #[must_use]
    pub const fn unit_delta(&self) -> i64 {
        self.unit_delta
    }

    /// 返回申赎费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }
}

/// 把已确认基金结算意图转换为平衡账本交易。
pub fn fund_settlement_transaction(
    intent: &FundSettlementIntentV1,
) -> Result<FundSettlementLedgerPlanV1, FundLedgerErrorV1> {
    validate_intent(intent)?;
    let fee = intent.fee();
    let gross = intent.gross_cashflow();
    let net = intent.net_cashflow();
    let units = intent.units().units();
    let unit_delta = intent.unit_delta().map_err(|error| {
        FundLedgerErrorV1::new(FundLedgerErrorCodeV1::InvalidIntent, error.to_string())
    })?;
    let cash_delta = intent.cash_delta().map_err(|error| {
        FundLedgerErrorV1::new(FundLedgerErrorCodeV1::InvalidIntent, error.to_string())
    })?;

    let mut postings = Vec::with_capacity(3);
    match intent.side() {
        FundOrderSideV1::Subscribe => {
            postings.push(fund_units_posting(
                intent,
                net,
                Money::zero(),
                units,
                "fund-subscribe-units",
            )?);
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, gross)
                    .map_err(ledger_error)?,
            );
        }
        FundOrderSideV1::Redeem => {
            postings.push(fund_units_posting(
                intent,
                Money::zero(),
                gross,
                units,
                "fund-redeem-units",
            )?);
            if net.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::CashFree, net)
                        .map_err(ledger_error)?,
                );
            }
        }
    }
    if fee.minor_units() > 0 {
        postings.push(
            LedgerPosting::debit_posting(AccountCode::FeeExpense, fee).map_err(ledger_error)?,
        );
    }
    let transaction = LedgerTransaction::new(
        format!("fund-settlement-{}", &intent.intent_hash()[..32]),
        intent.account_id().to_owned(),
        intent.ledger_business_key().to_owned(),
        u64::try_from(intent.settlement_tick()).map_err(|_| {
            FundLedgerErrorV1::new(
                FundLedgerErrorCodeV1::InvalidIntent,
                "fund settlement tick must be non-negative",
            )
        })?,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(intent.intent_id().to_owned()),
        Some(format!(
            "sector_bourse.fund-settlement/{}",
            intent.order_id()
        )),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)?;
    Ok(FundSettlementLedgerPlanV1 {
        transaction,
        cash_delta,
        unit_delta,
        fee,
    })
}

fn validate_intent(intent: &FundSettlementIntentV1) -> Result<(), FundLedgerErrorV1> {
    if intent.account_id().is_empty()
        || intent.fund_id().is_empty()
        || intent.intent_hash().len() != 64
        || intent.units().units() <= 0
        || intent.gross_cashflow().minor_units() <= 0
        || intent.fee().minor_units() < 0
        || intent.net_cashflow().minor_units() < 0
    {
        return Err(invalid_intent(
            "fund settlement intent fields are not positive",
        ));
    }
    if intent
        .gross_cashflow()
        .checked_sub(intent.fee())
        .map_err(|error| {
            FundLedgerErrorV1::new(FundLedgerErrorCodeV1::Overflow, error.to_string())
        })?
        != intent.net_cashflow()
    {
        return Err(invalid_intent(
            "fund settlement gross cashflow must equal net cashflow plus fee",
        ));
    }
    let expected_units = match intent.side() {
        FundOrderSideV1::Subscribe => intent.units().units(),
        FundOrderSideV1::Redeem => intent.units().units().checked_neg().ok_or_else(|| {
            FundLedgerErrorV1::new(
                FundLedgerErrorCodeV1::Overflow,
                "redemption unit delta overflow",
            )
        })?,
    };
    if intent.unit_delta().map_err(|error| {
        FundLedgerErrorV1::new(FundLedgerErrorCodeV1::InvalidIntent, error.to_string())
    })? != expected_units
    {
        return Err(invalid_intent(
            "fund settlement unit delta differs from the declared side",
        ));
    }
    Ok(())
}

fn fund_units_posting(
    intent: &FundSettlementIntentV1,
    debit: Money,
    credit: Money,
    quantity: i64,
    memo: &'static str,
) -> Result<LedgerPosting, FundLedgerErrorV1> {
    LedgerPosting::new(
        AccountCode::FundUnits,
        debit,
        credit,
        Some(intent.fund_id().to_owned()),
        Some(quantity),
        None,
        None,
        Some(memo.to_owned()),
    )
    .map_err(ledger_error)
}

fn invalid_intent(diagnostic: impl Into<String>) -> FundLedgerErrorV1 {
    FundLedgerErrorV1::new(FundLedgerErrorCodeV1::InvalidIntent, diagnostic)
}

fn ledger_error(error: LedgerError) -> FundLedgerErrorV1 {
    FundLedgerErrorV1::new(FundLedgerErrorCodeV1::LedgerRejected, error.to_string())
}
