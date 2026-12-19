//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/fill_ledger_economics.rs
//! Crate：sxb-application
//!
//! 职责：
//!   只读校验现金成交的账本来源身份、名义金额、费用、买卖方向分录和阶段 3 结算结构。
//!
//! 边界与不变量：
//!   不修改账本、不暂存交易，也不发布记录。
//!
//! 已知风险：
//!   预期分录必须与冻结的现金数学和成交经济向量字节级一致。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::{ApplicationError, ApplicationErrorCode, FillStagedCommitRecordV1};
use sxb_ledger::{AccountCode, LedgerPosting, LedgerStatus, LedgerTransactionKind};
use sxb_math::checked_multiply;
use sxb_orders::OrderSide;
use sxb_types::Money;

/// 校验精确账本分录经济闭包和阶段 3 结算结构。
pub(crate) fn validate(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    let quantity = record.proposal().executable_quantity();
    if quantity.units() <= 0 {
        return Err(failure("fill quantity must be positive"));
    }
    if record.fee().minor_units() < 0 {
        return Err(failure("fill fee must be non-negative"));
    }
    let transaction = record.ledger_transaction();
    let source_business_key = format!("sector_bourse.fill/{}", record.fill_id());
    if transaction.account_id() != record.account_id()
        || transaction.kind() != LedgerTransactionKind::TradeSettlement
        || transaction.status() != LedgerStatus::Committed
        || transaction.tick() != record.attribution_record().tick()
        || transaction.source_event_id() != Some(record.fill_id())
        || transaction.source_business_key() != Some(source_business_key.as_str())
    {
        return Err(failure("ledger fill identity is not closed"));
    }
    let notional = Money::from_minor_units(checked_product(
        record.proposal().fill_price().raw(),
        quantity.units(),
    )?);
    if record.fee().minor_units() > notional.minor_units() {
        return Err(failure("fill fee must not exceed notional"));
    }
    let mut expected = expected_simple_postings(
        record.intent().side(),
        quantity.units(),
        notional,
        record.fee(),
    )?;
    expected.sort();
    if transaction.postings() == expected.as_slice() {
        return match record.stage3_evidence() {
            Some(evidence) => validate_stage3_postings(
                record,
                notional,
                evidence.instrument_id(),
                evidence.carrying_amount(),
            ),
            None => Ok(()),
        };
    }
    if record.stage3_evidence().is_none() {
        return Err(failure(
            "ledger postings do not match the realized fill economics",
        ));
    }
    validate_stage3_postings(
        record,
        notional,
        record
            .stage3_evidence()
            .map_or("", |evidence| evidence.instrument_id()),
        record
            .stage3_evidence()
            .map_or(Money::zero(), |evidence| evidence.carrying_amount()),
    )
}

fn expected_simple_postings(
    side: OrderSide,
    quantity: i64,
    notional: Money,
    fee: Money,
) -> Result<Vec<LedgerPosting>, ApplicationError> {
    let mut result = Vec::with_capacity(3);
    match side {
        OrderSide::Buy => {
            result.push(debit_posting(AccountCode::LongPosition, notional)?);
            if fee.minor_units() > 0 {
                result.push(debit_posting(AccountCode::FeeExpense, fee)?);
            }
            result.push(credit_posting(
                AccountCode::CashFree,
                money_add(notional, fee)?,
            )?);
        }
        OrderSide::Sell => {
            if quantity <= 0 {
                return Err(failure("sell quantity must be positive"));
            }
            let cash_debit = money_sub(notional, fee)?;
            if cash_debit.minor_units() > 0 {
                result.push(debit_posting(AccountCode::CashFree, cash_debit)?);
            }
            if fee.minor_units() > 0 {
                result.push(debit_posting(AccountCode::FeeExpense, fee)?);
            }
            result.push(credit_posting(AccountCode::LongPosition, notional)?);
        }
    }
    Ok(result)
}

fn validate_stage3_postings(
    record: &FillStagedCommitRecordV1,
    notional: Money,
    instrument_id: &str,
    carrying_amount: Money,
) -> Result<(), ApplicationError> {
    let mut fee_debit = Money::zero();
    let mut cash_free_debit = Money::zero();
    let mut cash_free_credit = Money::zero();
    let mut cash_reserved_credit = Money::zero();
    let mut position_debit = Money::zero();
    let mut position_credit = Money::zero();
    let mut realized_pnl_debit = Money::zero();
    let mut realized_pnl_credit = Money::zero();
    for posting in record.ledger_transaction().postings() {
        match posting.account_code() {
            AccountCode::LongPosition => {
                if posting.instrument_id() != Some(instrument_id)
                    || posting.quantity() != Some(record.proposal().executable_quantity().units())
                {
                    return Err(failure(
                        "position posting instrument or quantity is invalid",
                    ));
                }
                position_debit = money_add(position_debit, posting.debit_amount())?;
                position_credit = money_add(position_credit, posting.credit_amount())?;
            }
            AccountCode::FeeExpense => {
                if posting.credit_amount().minor_units() > 0 {
                    return Err(failure("fee posting must be a debit"));
                }
                fee_debit = money_add(fee_debit, posting.debit_amount())?;
            }
            AccountCode::CashFree => {
                cash_free_debit = money_add(cash_free_debit, posting.debit_amount())?;
                cash_free_credit = money_add(cash_free_credit, posting.credit_amount())?;
            }
            AccountCode::CashReservedOrder => {
                if posting.debit_amount().minor_units() > 0 {
                    return Err(failure("reserved cash posting must be a credit"));
                }
                cash_reserved_credit = money_add(cash_reserved_credit, posting.credit_amount())?;
            }
            AccountCode::RealizedPnl => {
                realized_pnl_debit = money_add(realized_pnl_debit, posting.debit_amount())?;
                realized_pnl_credit = money_add(realized_pnl_credit, posting.credit_amount())?;
            }
            _ => return Err(failure("unexpected Stage 3 settlement posting")),
        }
    }
    if fee_debit != record.fee() || cash_free_credit.minor_units() != 0 {
        return Err(failure("Stage 3 fee or cash credit is inconsistent"));
    }
    match record.intent().side() {
        OrderSide::Buy => {
            let expected_cash = money_sub(cash_reserved_credit, cash_free_debit)?;
            if position_debit != notional
                || position_credit.minor_units() != 0
                || cash_reserved_credit.minor_units() <= 0
                || realized_pnl_debit.minor_units() != 0
                || realized_pnl_credit.minor_units() != 0
                || expected_cash != money_add(notional, record.fee())?
            {
                return Err(failure("Stage 3 buy postings are inconsistent"));
            }
        }
        OrderSide::Sell => {
            let expected_pnl_debit = if carrying_amount > notional {
                money_sub(carrying_amount, notional)?
            } else {
                Money::zero()
            };
            let expected_pnl_credit = if notional > carrying_amount {
                money_sub(notional, carrying_amount)?
            } else {
                Money::zero()
            };
            if position_debit.minor_units() != 0
                || position_credit != carrying_amount
                || cash_free_debit != money_sub(notional, record.fee())?
                || cash_reserved_credit.minor_units() != 0
                || realized_pnl_debit != expected_pnl_debit
                || realized_pnl_credit != expected_pnl_credit
            {
                return Err(failure("Stage 3 sell postings are inconsistent"));
            }
        }
    }
    Ok(())
}

fn money_add(left: Money, right: Money) -> Result<Money, ApplicationError> {
    left.checked_add(right)
        .map_err(|error| failure(format!("ledger money addition failed: {error}")))
}

fn money_sub(left: Money, right: Money) -> Result<Money, ApplicationError> {
    left.checked_sub(right)
        .map_err(|error| failure(format!("ledger money subtraction failed: {error}")))
}

fn checked_product(left: i64, right: i64) -> Result<i64, ApplicationError> {
    checked_multiply(left, right)
        .map_err(|error| failure(format!("ledger notional multiplication failed: {error}")))
}

fn debit_posting(
    account_code: AccountCode,
    amount: Money,
) -> Result<LedgerPosting, ApplicationError> {
    LedgerPosting::debit_posting(account_code, amount)
        .map_err(|error| failure(format!("ledger debit posting failed: {error}")))
}

fn credit_posting(
    account_code: AccountCode,
    amount: Money,
) -> Result<LedgerPosting, ApplicationError> {
    LedgerPosting::credit_posting(account_code, amount)
        .map_err(|error| failure(format!("ledger credit posting failed: {error}")))
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
