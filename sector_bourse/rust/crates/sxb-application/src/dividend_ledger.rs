//! NPC 分红 claim 到复式账本交易的确定性映射。
//! 本模块不读取账本余额、不提交交易，也不推进 tick；调用方负责把计划纳入 runtime 候选状态和恢复事务。
//! 长期权生成应收/收入与现金/应收；空头生成费用/应付与应付/现金/债务，所有分录必须借贷平衡。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_corporate::DividendPaymentItemV1;
use sxb_corporate::{DividendClaimV1, DividendEntitlementDirectionV1};
use sxb_ledger::{
    AccountCode, LedgerError, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::Money;

/// 分红账本计划失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum DividendLedgerErrorCodeV1 {
    /// claim 身份或金额无效。
    InvalidClaim,
    /// 支付批次项身份、累计金额或剩余金额无效。
    InvalidItem,
    /// 账本分录构造失败。
    LedgerRejected,
    /// 支付现金拆分超出有符号 64 位整数范围。
    Overflow,
}

/// 分红账本计划的结构化失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendLedgerErrorV1 {
    code: DividendLedgerErrorCodeV1,
    diagnostic: String,
}

impl DividendLedgerErrorV1 {
    fn new(code: DividendLedgerErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> DividendLedgerErrorCodeV1 {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl std::fmt::Display for DividendLedgerErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for DividendLedgerErrorV1 {}

/// 空头分红支付后的现金和债务拆分。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendPaymentPlanV1 {
    transaction: LedgerTransaction,
    cash_paid: Money,
    debt_financed: Money,
}

impl DividendPaymentPlanV1 {
    /// 返回支付账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回使用自由现金支付的金额。
    #[must_use]
    pub const fn cash_paid(&self) -> Money {
        self.cash_paid
    }

    /// 返回转入债务的差额。
    #[must_use]
    pub const fn debt_financed(&self) -> Money {
        self.debt_financed
    }
}

/// 生成记录日分红应计交易。
pub fn dividend_accrual_transaction(
    claim: &DividendClaimV1,
    tick: u64,
) -> Result<LedgerTransaction, DividendLedgerErrorV1> {
    validate_claim(claim)?;
    let amount = claim.amount();
    let instrument_id = Some(claim.instrument_id().to_owned());
    let quantity = Some(claim.quantity_units());
    let postings = match claim.direction() {
        DividendEntitlementDirectionV1::Receivable => vec![
            posting(
                AccountCode::DividendReceivable,
                amount,
                Money::zero(),
                instrument_id.clone(),
                quantity,
            )?,
            posting(
                AccountCode::DividendIncome,
                Money::zero(),
                amount,
                instrument_id,
                quantity,
            )?,
        ],
        DividendEntitlementDirectionV1::Payable => vec![
            posting(
                AccountCode::DividendExpense,
                amount,
                Money::zero(),
                instrument_id.clone(),
                quantity,
            )?,
            posting(
                AccountCode::DividendPayable,
                Money::zero(),
                amount,
                instrument_id,
                quantity,
            )?,
        ],
    };
    let transaction_id = format!("dividend-accrual-{}", claim.claim_id());
    let idempotency_key = format!("dividend-accrual/{}", claim.claim_id());
    LedgerTransaction::new(
        transaction_id,
        claim.account_id().to_owned(),
        idempotency_key,
        tick,
        LedgerTransactionKind::DividendAccrual,
        LedgerStatus::Committed,
        Some(claim.claim_id().to_owned()),
        Some(format!(
            "sector_bourse.dividend-accrual/{}",
            claim.claim_id()
        )),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)
}

/// 生成支付日分红结算交易。
///
/// 多头收到现金；空头先使用调用方给出的可用现金，剩余金额形成 `DEBT`，不使用隐含负现金。
pub fn dividend_payment_transaction(
    claim: &DividendClaimV1,
    available_cash: Money,
    tick: u64,
) -> Result<DividendPaymentPlanV1, DividendLedgerErrorV1> {
    validate_claim(claim)?;
    if available_cash.is_negative() {
        return Err(DividendLedgerErrorV1::new(
            DividendLedgerErrorCodeV1::InvalidClaim,
            "available cash must be non-negative",
        ));
    }
    let amount = claim.amount();
    let instrument_id = Some(claim.instrument_id().to_owned());
    let quantity = Some(claim.quantity_units());
    let (cash_paid, debt_financed, postings) = match claim.direction() {
        DividendEntitlementDirectionV1::Receivable => (
            amount,
            Money::zero(),
            vec![
                posting(AccountCode::CashFree, amount, Money::zero(), None, None)?,
                posting(
                    AccountCode::DividendReceivable,
                    Money::zero(),
                    amount,
                    instrument_id,
                    quantity,
                )?,
            ],
        ),
        DividendEntitlementDirectionV1::Payable => {
            let cash_paid = if available_cash > amount {
                amount
            } else {
                available_cash
            };
            let debt_financed = amount.checked_sub(cash_paid).map_err(domain_error)?;
            let mut postings = vec![posting(
                AccountCode::DividendPayable,
                amount,
                Money::zero(),
                instrument_id.clone(),
                quantity,
            )?];
            if cash_paid.minor_units() > 0 {
                postings.push(posting(
                    AccountCode::CashFree,
                    Money::zero(),
                    cash_paid,
                    None,
                    None,
                )?);
            }
            if debt_financed.minor_units() > 0 {
                postings.push(posting(
                    AccountCode::Debt,
                    Money::zero(),
                    debt_financed,
                    instrument_id,
                    quantity,
                )?);
            }
            (cash_paid, debt_financed, postings)
        }
    };
    let transaction_id = format!("dividend-payment-{}", claim.claim_id());
    let idempotency_key = format!("dividend-payment/{}", claim.claim_id());
    let transaction = LedgerTransaction::new(
        transaction_id,
        claim.account_id().to_owned(),
        idempotency_key,
        tick,
        LedgerTransactionKind::DividendPayment,
        LedgerStatus::Committed,
        Some(claim.claim_id().to_owned()),
        Some(format!(
            "sector_bourse.dividend-payment/{}",
            claim.claim_id()
        )),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)?;
    Ok(DividendPaymentPlanV1 {
        transaction,
        cash_paid,
        debt_financed,
    })
}

/// 生成一个分红支付批次项的账本计划。
///
/// 唯一允许支付的金额是 `item.remainingAmount()`；原始 claim amount 不能重新进入本函数。
/// `available_cash` 只决定空头现金与债务的分割，不改变批次项的应付总额。
pub fn dividend_payment_item_transaction(
    item: &DividendPaymentItemV1,
    available_cash: Money,
    tick: u64,
) -> Result<DividendPaymentPlanV1, DividendLedgerErrorV1> {
    validate_payment_item(item)?;
    if available_cash.is_negative() {
        return Err(DividendLedgerErrorV1::new(
            DividendLedgerErrorCodeV1::InvalidItem,
            "available cash must be non-negative",
        ));
    }
    let amount = item.remaining_amount();
    let identity = payment_item_identity(item)?;
    let ledger_source = format!("sector_bourse.dividend-payment-item/{identity}");
    let instrument_id = Some(item.instrument_id().to_owned());
    let (cash_paid, debt_financed, postings) = match item.direction() {
        DividendEntitlementDirectionV1::Receivable => (
            amount,
            Money::zero(),
            vec![
                posting(AccountCode::CashFree, amount, Money::zero(), None, None)?,
                posting(
                    AccountCode::DividendReceivable,
                    Money::zero(),
                    amount,
                    instrument_id,
                    None,
                )?,
            ],
        ),
        DividendEntitlementDirectionV1::Payable => {
            let cash_paid = if available_cash > amount {
                amount
            } else {
                available_cash
            };
            let debt_financed = amount.checked_sub(cash_paid).map_err(domain_error)?;
            let mut postings = vec![posting(
                AccountCode::DividendPayable,
                amount,
                Money::zero(),
                instrument_id.clone(),
                None,
            )?];
            if cash_paid.minor_units() > 0 {
                postings.push(posting(
                    AccountCode::CashFree,
                    Money::zero(),
                    cash_paid,
                    None,
                    None,
                )?);
            }
            if debt_financed.minor_units() > 0 {
                postings.push(posting(
                    AccountCode::Debt,
                    Money::zero(),
                    debt_financed,
                    instrument_id,
                    None,
                )?);
            }
            (cash_paid, debt_financed, postings)
        }
    };
    let transaction = LedgerTransaction::new(
        format!("dividend-payment-item-{identity}"),
        item.account_id().to_owned(),
        format!("dividend-payment-item/{identity}"),
        tick,
        LedgerTransactionKind::DividendPayment,
        LedgerStatus::Committed,
        Some(identity.clone()),
        Some(ledger_source),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)?;
    Ok(DividendPaymentPlanV1 {
        transaction,
        cash_paid,
        debt_financed,
    })
}

fn validate_claim(claim: &DividendClaimV1) -> Result<(), DividendLedgerErrorV1> {
    if claim.amount().minor_units() <= 0 || claim.quantity_units() <= 0 {
        return Err(DividendLedgerErrorV1::new(
            DividendLedgerErrorCodeV1::InvalidClaim,
            "dividend claim amount and quantity must be positive",
        ));
    }
    Ok(())
}

fn validate_payment_item(item: &DividendPaymentItemV1) -> Result<(), DividendLedgerErrorV1> {
    if item.claim_amount().minor_units() <= 0
        || item.cumulative_paid_amount().is_negative()
        || item.remaining_amount().minor_units() <= 0
        || item
            .cumulative_paid_amount()
            .checked_add(item.remaining_amount())
            .map_err(domain_error)?
            != item.claim_amount()
        || item.ledger_source().is_empty()
        || item.claim_hash().len() != 64
    {
        return Err(DividendLedgerErrorV1::new(
            DividendLedgerErrorCodeV1::InvalidItem,
            "dividend payment item amount, identity or remaining amount is invalid",
        ));
    }
    Ok(())
}

fn payment_item_identity(item: &DividendPaymentItemV1) -> Result<String, DividendLedgerErrorV1> {
    item.identity_hash().map_err(|error| {
        DividendLedgerErrorV1::new(DividendLedgerErrorCodeV1::InvalidItem, error.to_string())
    })
}

fn posting(
    account_code: AccountCode,
    debit: Money,
    credit: Money,
    instrument_id: Option<String>,
    quantity: Option<i64>,
) -> Result<LedgerPosting, DividendLedgerErrorV1> {
    LedgerPosting::new(
        account_code,
        debit,
        credit,
        instrument_id,
        quantity,
        None,
        None,
        Some("dividend-claim".to_owned()),
    )
    .map_err(ledger_error)
}

fn ledger_error(error: LedgerError) -> DividendLedgerErrorV1 {
    DividendLedgerErrorV1::new(DividendLedgerErrorCodeV1::LedgerRejected, error.to_string())
}

fn domain_error(error: sxb_types::DomainError) -> DividendLedgerErrorV1 {
    DividendLedgerErrorV1::new(DividendLedgerErrorCodeV1::Overflow, error.to_string())
}
