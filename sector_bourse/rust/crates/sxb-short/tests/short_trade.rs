//! 空头开仓与回补账本计划测试。
//!
//! 覆盖毛卖出所得进入受限现金、开仓费用从自由现金支付、盈利/亏损回补、部分回补批次、余额不足、
//! 强制回补债务融资、借券合同匹配和账本精确重放。测试不访问游戏、订单、借券池、存档或 UI。
//!
//! 最近修改：2026-12-08 05:55:06 +08:00

use sxb_ledger::{
    AccountCode, CommitResult, InMemoryLedger, LedgerPosting, LedgerStatus, LedgerTransaction,
    LedgerTransactionKind,
};
use sxb_risk::{StockBorrowContractStatusV1, StockBorrowContractV1};
use sxb_short::{
    ShortCoverFillInputV1, ShortCoverFillPlanV1, ShortOpenFillInputV1, ShortOpenFillPlanV1,
    ShortTradeErrorCode,
};
use sxb_types::{Money, Price, Quantity, RateBps, PRICE_SCALE};

const ACCOUNT: &str = "acct-short";
const INSTRUMENT: &str = "eq.short";
const POOL: &str = "pool-main";
const BORROW: &str = "borrow-1";

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn price(value: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = value
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn credits(value: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(value)?)
}

fn borrow(
    units: i64,
    status: StockBorrowContractStatusV1,
) -> Result<StockBorrowContractV1, Box<dyn std::error::Error>> {
    let mut contract = StockBorrowContractV1::new(
        BORROW.to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        POOL.to_owned(),
        quantity(units)?,
        RateBps::from_minor_units(100_000)?,
        0,
        1,
    )?;
    if status == StockBorrowContractStatusV1::Recalled {
        contract.recall(1, 5)?;
    }
    Ok(contract)
}

fn open_input(
    transaction_id: &str,
    fill_id: &str,
    units: i64,
    fill_price: i64,
    fee: i64,
    available_cash: i64,
) -> Result<ShortOpenFillInputV1, Box<dyn std::error::Error>> {
    open_input_at_tick(
        transaction_id,
        fill_id,
        0,
        units,
        fill_price,
        fee,
        available_cash,
    )
}

#[allow(clippy::too_many_arguments)]
fn open_input_at_tick(
    transaction_id: &str,
    fill_id: &str,
    tick: u64,
    units: i64,
    fill_price: i64,
    fee: i64,
    available_cash: i64,
) -> Result<ShortOpenFillInputV1, Box<dyn std::error::Error>> {
    Ok(ShortOpenFillInputV1::new(
        transaction_id.to_owned(),
        format!("idem-{transaction_id}"),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        BORROW.to_owned(),
        fill_id.to_owned(),
        format!("short-lot-{fill_id}"),
        tick,
        quantity(units)?,
        price(fill_price)?,
        credits(fee)?,
        credits(available_cash)?,
    )?)
}

fn cover_input(
    transaction_id: &str,
    fill_id: &str,
    tick: u64,
    units: i64,
    fill_price: i64,
    fee: i64,
    available_cash: i64,
) -> Result<ShortCoverFillInputV1, Box<dyn std::error::Error>> {
    Ok(ShortCoverFillInputV1::new(
        transaction_id.to_owned(),
        format!("idem-{transaction_id}"),
        fill_id.to_owned(),
        tick,
        quantity(units)?,
        price(fill_price)?,
        credits(fee)?,
        credits(available_cash)?,
    )?)
}

fn fund_cash_free(
    ledger: &mut InMemoryLedger,
    amount: i64,
) -> Result<(), Box<dyn std::error::Error>> {
    let transaction = LedgerTransaction::new(
        "tx-fund".to_owned(),
        ACCOUNT.to_owned(),
        "idem-fund".to_owned(),
        0,
        LedgerTransactionKind::OpeningBalance,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, credits(amount)?)?,
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, credits(amount)?)?,
        ],
    )?;
    ledger.commit(transaction)?;
    Ok(())
}

#[test]
fn open_short_keeps_gross_proceeds_restricted_and_charges_fee_from_cash_free(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let plan = ShortOpenFillPlanV1::create(
        open_input("tx-open", "fill-open", 100, 10, 10, 100)?,
        &borrow,
    )?;
    let mut ledger = InMemoryLedger::new();
    fund_cash_free(&mut ledger, 100)?;
    assert_eq!(
        ledger.commit(plan.transaction().clone())?,
        CommitResult::Committed
    );
    assert_eq!(
        ledger.commit(plan.transaction().clone())?,
        CommitResult::Replayed
    );
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection
            .balance_of(AccountCode::CashRestrictedShort)
            .net_debit()?,
        credits(1_000)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        credits(90)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::ShortPosition).credit(),
        credits(1_000)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::FeeExpense).debit(),
        credits(10)?
    );
    assert_eq!(plan.lot().quantity().units(), 100);
    assert_eq!(plan.lot().collateral(), credits(1_000)?);
    Ok(())
}

#[test]
fn reserved_open_uses_free_cash_for_fee_shortfall_and_rejects_insufficient_top_up(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(10, StockBorrowContractStatusV1::Active)?;
    let input = open_input("tx-open-topup", "fill-open-topup", 10, 10, 10, 1)?
        .with_order_reservation(credits(9)?);
    let plan = ShortOpenFillPlanV1::create(input, &borrow)?;
    let mut ledger = InMemoryLedger::new();
    fund_cash_free(&mut ledger, 10)?;
    ledger.commit(LedgerTransaction::new(
        "tx-reserve".to_owned(),
        ACCOUNT.to_owned(),
        "idem-reserve".to_owned(),
        0,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashReservedOrder, credits(9)?)?,
            LedgerPosting::credit_posting(AccountCode::CashFree, credits(9)?)?,
        ],
    )?)?;
    assert_eq!(
        ledger.commit(plan.transaction().clone())?,
        CommitResult::Committed
    );
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection
            .balance_of(AccountCode::CashReservedOrder)
            .net_debit()?,
        Money::zero()
    );
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        Money::zero()
    );
    assert_eq!(
        projection
            .balance_of(AccountCode::CashRestrictedShort)
            .net_debit()?,
        credits(100)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::FeeExpense).debit(),
        credits(10)?
    );

    let insufficient = open_input("tx-open-topup-fail", "fill-open-topup-fail", 10, 10, 10, 0)?
        .with_order_reservation(credits(9)?);
    let error = match ShortOpenFillPlanV1::create(insufficient, &borrow) {
        Ok(_) => return Err("fee shortfall without free cash must be rejected".into()),
        Err(error) => error,
    };
    assert_eq!(error.code(), ShortTradeErrorCode::InsufficientCash);
    Ok(())
}

#[test]
fn reserved_cover_plan_accepts_loss_with_released_order_cash(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(10, StockBorrowContractStatusV1::Active)?;
    let open = ShortOpenFillPlanV1::create(
        open_input(
            "tx-open-reserved-cover",
            "fill-open-reserved-cover",
            10,
            10,
            0,
            0,
        )?,
        &borrow,
    )?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover-reserved", "fill-cover-reserved", 1, 10, 10, 0, 90)?
            .with_order_reservation(credits(100)?),
        open.lot(),
    )?;
    assert_eq!(cover.realized_pnl(), Money::zero());
    assert_eq!(cover.cash_reservation_release(), credits(100)?);
    Ok(())
}

#[test]
fn reserved_cover_plan_balances_a_realized_loss() -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(10, StockBorrowContractStatusV1::Active)?;
    let open = ShortOpenFillPlanV1::create(
        open_input(
            "tx-open-loss-reserved",
            "fill-open-loss-reserved",
            10,
            10,
            0,
            0,
        )?,
        &borrow,
    )?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input(
            "tx-cover-loss-reserved",
            "fill-cover-loss-reserved",
            1,
            10,
            11,
            0,
            890,
        )?
        .with_order_reservation(credits(110)?),
        open.lot(),
    )?;
    assert_eq!(cover.realized_pnl(), credits(-10)?);
    assert_eq!(cover.cash_reservation_release(), credits(110)?);
    Ok(())
}

#[test]
fn open_requires_matching_active_borrow_and_fee_cash() -> Result<(), Box<dyn std::error::Error>> {
    let recalled = borrow(100, StockBorrowContractStatusV1::Recalled)?;
    assert_eq!(
        ShortOpenFillPlanV1::create(
            open_input("tx-open", "fill-open", 100, 10, 0, 0)?,
            &recalled,
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::BorrowContractMismatch)
    );
    let active = borrow(100, StockBorrowContractStatusV1::Active)?;
    assert_eq!(
        ShortOpenFillPlanV1::create(
            open_input("tx-open", "fill-open", 100, 10, 11, 10)?,
            &active,
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::InsufficientCash)
    );
    assert_eq!(
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 99, 10, 0, 0)?, &active,)
            .err()
            .map(|error| error.code()),
        Some(ShortTradeErrorCode::BorrowContractMismatch)
    );
    Ok(())
}

#[test]
fn profitable_cover_releases_collateral_and_records_fee_and_pnl(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 100, 10, 0, 0)?, &borrow)?;
    let mut ledger = InMemoryLedger::new();
    ledger.commit(open.transaction().clone())?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover", "fill-cover", 1, 100, 8, 10, 0)?,
        open.lot(),
    )?;
    ledger.commit(cover.transaction().clone())?;
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection
            .balance_of(AccountCode::CashRestrictedShort)
            .net_debit()?,
        Money::zero()
    );
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        credits(190)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::RealizedPnl).credit(),
        credits(200)?
    );
    assert_eq!(cover.remaining_lot(), None);
    Ok(())
}

#[test]
fn losing_cover_uses_cash_free_and_can_fail_for_insufficient_balance(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 100, 10, 0, 0)?, &borrow)?;
    assert_eq!(
        ShortCoverFillPlanV1::create(
            cover_input("tx-cover-fail", "fill-cover", 1, 100, 12, 10, 209)?,
            open.lot(),
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::InsufficientCash)
    );
    let mut ledger = InMemoryLedger::new();
    fund_cash_free(&mut ledger, 1_000)?;
    ledger.commit(open.transaction().clone())?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover", "fill-cover", 1, 100, 12, 10, 1_000)?,
        open.lot(),
    )?;
    ledger.commit(cover.transaction().clone())?;
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        credits(790)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::RealizedPnl).debit(),
        credits(200)?
    );
    Ok(())
}

#[test]
fn forced_cover_finances_cash_shortfall_with_debt() -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 100, 10, 0, 0)?, &borrow)?;
    let mut ledger = InMemoryLedger::new();
    fund_cash_free(&mut ledger, 209)?;
    ledger.commit(open.transaction().clone())?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover-debt", "fill-cover-debt", 1, 100, 12, 10, 209)?
            .with_debt_financing(credits(1)?),
        open.lot(),
    )?;
    assert_eq!(cover.debt_financed(), credits(1)?);
    ledger.commit(cover.transaction().clone())?;
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        Money::zero()
    );
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        credits(1)?
    );
    assert_eq!(
        projection
            .balance_of(AccountCode::CashRestrictedShort)
            .net_debit()?,
        Money::zero()
    );
    Ok(())
}

#[test]
fn forced_cover_prefers_certified_loan_before_debt() -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 100, 10, 0, 0)?, &borrow)?;
    let mut ledger = InMemoryLedger::new();
    fund_cash_free(&mut ledger, 209)?;
    ledger.commit(open.transaction().clone())?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover-loan", "fill-cover-loan", 1, 100, 12, 10, 209)?
            .with_loan_financing(credits(1)?)
            .with_debt_financing(credits(1)?),
        open.lot(),
    )?;
    assert_eq!(cover.loan_financed(), credits(1)?);
    assert_eq!(cover.debt_financed(), Money::zero());
    ledger.commit(cover.transaction().clone())?;
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection.balance_of(AccountCode::MarginLoan).credit(),
        credits(1)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::Debt).credit(),
        Money::zero()
    );
    Ok(())
}

#[test]
fn partial_cover_releases_proportional_collateral_and_keeps_remaining_lot(
) -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(100, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 100, 10, 0, 0)?, &borrow)?;
    let mut ledger = InMemoryLedger::new();
    ledger.commit(open.transaction().clone())?;
    let cover = ShortCoverFillPlanV1::create(
        cover_input("tx-cover", "fill-cover", 1, 40, 8, 0, 0)?,
        open.lot(),
    )?;
    ledger.commit(cover.transaction().clone())?;
    let remaining = cover.remaining_lot().ok_or("missing remaining lot")?;
    assert_eq!(remaining.quantity().units(), 60);
    assert_eq!(remaining.collateral(), credits(600)?);
    let projection = ledger.account_projection(ACCOUNT);
    assert_eq!(
        projection
            .balance_of(AccountCode::CashRestrictedShort)
            .net_debit()?,
        credits(600)?
    );
    let short_balance = projection.balance_of(AccountCode::ShortPosition);
    assert_eq!(
        short_balance.credit().checked_sub(short_balance.debit())?,
        credits(600)?
    );
    assert_eq!(
        projection.balance_of(AccountCode::CashFree).net_debit()?,
        credits(80)?
    );
    Ok(())
}

#[test]
fn cover_quantity_cannot_exceed_position() -> Result<(), Box<dyn std::error::Error>> {
    let borrow = borrow(10, StockBorrowContractStatusV1::Active)?;
    let open =
        ShortOpenFillPlanV1::create(open_input("tx-open", "fill-open", 10, 10, 0, 0)?, &borrow)?;
    assert_eq!(
        ShortCoverFillPlanV1::create(
            cover_input("tx-cover", "fill-cover", 1, 11, 8, 0, 0)?,
            open.lot(),
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::InsufficientShortQuantity)
    );
    Ok(())
}

#[test]
fn fills_cannot_precede_borrow_or_short_lot_opening() -> Result<(), Box<dyn std::error::Error>> {
    let borrow = StockBorrowContractV1::new(
        BORROW.to_owned(),
        ACCOUNT.to_owned(),
        INSTRUMENT.to_owned(),
        POOL.to_owned(),
        quantity(10)?,
        RateBps::from_minor_units(100_000)?,
        10,
        10,
    )?;
    assert_eq!(
        ShortOpenFillPlanV1::create(
            open_input_at_tick("tx-open-early", "fill-open-early", 9, 10, 10, 0, 0)?,
            &borrow,
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::BorrowContractMismatch)
    );
    let open = ShortOpenFillPlanV1::create(
        open_input_at_tick("tx-open", "fill-open", 10, 10, 10, 0, 0)?,
        &borrow,
    )?;
    assert_eq!(
        ShortCoverFillPlanV1::create(
            cover_input("tx-cover-early", "fill-cover-early", 9, 10, 8, 0, 0)?,
            open.lot(),
        )
        .err()
        .map(|error| error.code()),
        Some(ShortTradeErrorCode::InvalidInput)
    );
    ShortCoverFillPlanV1::create(
        cover_input("tx-cover", "fill-cover", 10, 10, 8, 0, 0)?,
        open.lot(),
    )?;
    Ok(())
}
