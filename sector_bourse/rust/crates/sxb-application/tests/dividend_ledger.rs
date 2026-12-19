//! NPC 分红 claim 到账本交易的借贷方向、现金和债务拆分测试。
//!
//! 最近修改：2026-12-08 14:14:36 +08:00

use sxb_application::{dividend_accrual_transaction, dividend_payment_transaction};
use sxb_corporate::{DividendActionV1, DividendClaimStatusV1, DividendRegistryV1};
use sxb_ledger::AccountCode;
use sxb_types::Money;

fn claim(
    account_id: &str,
    signed_units: i64,
) -> Result<sxb_corporate::DividendClaimV1, Box<dyn std::error::Error>> {
    let action = DividendActionV1::new(
        "dividend-ledger-2026".to_owned(),
        "company-core".to_owned(),
        "equity:core".to_owned(),
        10,
        12,
        13,
        15,
        Money::from_minor_units(10),
    )?;
    let mut registry = DividendRegistryV1::empty();
    registry.announce(action)?;
    let (claim, status) = registry
        .record_claim(
            "dividend-ledger-2026",
            account_id,
            "equity:core",
            signed_units,
            12,
        )?
        .ok_or("dividend claim was not created")?;
    assert_eq!(status, DividendClaimStatusV1::Applied);
    Ok(claim)
}

#[test]
fn long_dividend_accrual_and_payment_are_balanced() -> Result<(), Box<dyn std::error::Error>> {
    let claim = claim("acct-long", 100)?;
    let accrual = dividend_accrual_transaction(&claim, 12)?;
    assert_eq!(
        accrual.kind(),
        sxb_ledger::LedgerTransactionKind::DividendAccrual
    );
    assert!(accrual
        .postings()
        .iter()
        .any(
            |posting| posting.account_code() == AccountCode::DividendReceivable
                && posting.debit_amount() == Money::from_minor_units(1_000)
        ));
    assert!(accrual
        .postings()
        .iter()
        .any(
            |posting| posting.account_code() == AccountCode::DividendIncome
                && posting.credit_amount() == Money::from_minor_units(1_000)
        ));

    let payment = dividend_payment_transaction(&claim, Money::zero(), 15)?;
    assert_eq!(payment.cash_paid(), Money::from_minor_units(1_000));
    assert_eq!(payment.debt_financed(), Money::zero());
    assert!(payment.transaction().postings().iter().any(|posting| {
        posting.account_code() == AccountCode::CashFree
            && posting.debit_amount() == Money::from_minor_units(1_000)
    }));
    Ok(())
}

#[test]
fn short_dividend_payment_uses_cash_then_debt_for_the_remainder(
) -> Result<(), Box<dyn std::error::Error>> {
    let claim = claim("acct-short", -40)?;
    let accrual = dividend_accrual_transaction(&claim, 12)?;
    assert!(accrual
        .postings()
        .iter()
        .any(
            |posting| posting.account_code() == AccountCode::DividendExpense
                && posting.debit_amount() == Money::from_minor_units(400)
        ));
    assert!(accrual
        .postings()
        .iter()
        .any(
            |posting| posting.account_code() == AccountCode::DividendPayable
                && posting.credit_amount() == Money::from_minor_units(400)
        ));

    let payment = dividend_payment_transaction(&claim, Money::from_minor_units(150), 15)?;
    assert_eq!(payment.cash_paid(), Money::from_minor_units(150));
    assert_eq!(payment.debt_financed(), Money::from_minor_units(250));
    assert!(payment.transaction().postings().iter().any(|posting| {
        posting.account_code() == AccountCode::CashFree
            && posting.credit_amount() == Money::from_minor_units(150)
    }));
    assert!(payment.transaction().postings().iter().any(|posting| {
        posting.account_code() == AccountCode::Debt
            && posting.credit_amount() == Money::from_minor_units(250)
    }));
    Ok(())
}

#[test]
fn short_dividend_with_no_cash_finances_the_full_obligation_with_debt(
) -> Result<(), Box<dyn std::error::Error>> {
    let claim = claim("acct-short-no-cash", -40)?;
    let payment = dividend_payment_transaction(&claim, Money::zero(), 15)?;
    assert_eq!(payment.cash_paid(), Money::zero());
    assert_eq!(payment.debt_financed(), Money::from_minor_units(400));
    Ok(())
}
