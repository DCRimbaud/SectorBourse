//! 商品合约现金流 intent 到账本交易的映射回归。

use sxb_application::{
    commodity_cashflow_transaction, validate_commodity_cashflow_transaction,
    CommodityCashflowLedgerErrorCodeV1,
};
use sxb_ledger::{
    AccountCode, CommitResult, InMemoryLedger, LedgerErrorCode, LedgerPosting, LedgerStatus,
    LedgerTransaction, LedgerTransactionKind,
};
use sxb_products::{
    CommodityCashflowIntentV1, CommodityCloseCommandV1, CommodityContractBookV1,
    CommodityContractPolicyV1, CommodityContractV1, CommodityExpireToCashCommandV1, CommodityKeyV1,
    CommodityMarginPolicyV1, CommodityOpenCommandV1, CommodityPositionSideV1,
    CommoditySettlementMarkV1,
};
use sxb_types::{Money, Price, Quantity};

const ACCOUNT: &str = "acct-commodity-ledger";
const SEED_CASH: i64 = 100_000_000;

fn commodity() -> Result<CommodityKeyV1, Box<dyn std::error::Error>> {
    Ok(CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?)
}

fn contract_policy() -> Result<CommodityContractPolicyV1, Box<dyn std::error::Error>> {
    Ok(CommodityContractPolicyV1::current_default()?)
}

fn contract() -> Result<CommodityContractV1, Box<dyn std::error::Error>> {
    Ok(contract_policy()?.current_contract(&commodity()?, 0)?)
}

fn margin_policy() -> Result<CommodityMarginPolicyV1, Box<dyn std::error::Error>> {
    Ok(CommodityMarginPolicyV1::current_default()?)
}

fn open(
    book: &mut CommodityContractBookV1,
    request: &str,
    side: CommodityPositionSideV1,
    quantity: i64,
    price: i64,
    fee: i64,
) -> Result<CommodityCashflowIntentV1, Box<dyn std::error::Error>> {
    let command = CommodityOpenCommandV1::new(
        request.to_owned(),
        ACCOUNT.to_owned(),
        contract()?,
        side,
        Quantity::from_units(quantity)?,
        Price::from_raw(price)?,
        1,
        Money::from_minor_units(fee),
        format!("margin-{request}"),
    )?;
    Ok(book
        .open(&command, &contract_policy()?, &margin_policy()?)?
        .intent()
        .clone())
}

fn close(
    book: &mut CommodityContractBookV1,
    request: &str,
    side: CommodityPositionSideV1,
    quantity: i64,
    price: i64,
    fee: i64,
) -> Result<CommodityCashflowIntentV1, Box<dyn std::error::Error>> {
    let command = CommodityCloseCommandV1::new(
        request.to_owned(),
        ACCOUNT.to_owned(),
        contract()?,
        side,
        Quantity::from_units(quantity)?,
        Price::from_raw(price)?,
        2,
        Money::from_minor_units(fee),
    )?;
    Ok(book.close(&command)?.intent().clone())
}

fn mark(
    contract: CommodityContractV1,
    day: u64,
    price: i64,
) -> Result<CommoditySettlementMarkV1, Box<dyn std::error::Error>> {
    Ok(CommoditySettlementMarkV1::new(
        format!("mark-{day}"),
        contract,
        day,
        Price::from_raw(price)?,
        day,
        day.saturating_add(10),
        format!("source-{day}"),
        "a".repeat(64),
    )?)
}

fn ledger_with_cash(account: &str) -> Result<InMemoryLedger, Box<dyn std::error::Error>> {
    let mut ledger = InMemoryLedger::new();
    let seed = LedgerTransaction::new(
        format!("seed-{account}"),
        account.to_owned(),
        format!("seed-{account}-key"),
        0,
        LedgerTransactionKind::Deposit,
        LedgerStatus::Committed,
        None,
        Some("sector_bourse.test-seed".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(
                AccountCode::CashFree,
                Money::from_minor_units(SEED_CASH),
            )?,
            LedgerPosting::credit_posting(
                AccountCode::ExternalFleet,
                Money::from_minor_units(SEED_CASH),
            )?,
        ],
    )?;
    assert_eq!(ledger.commit(seed)?, CommitResult::Committed);
    Ok(ledger)
}

fn assert_balanced(transaction: &LedgerTransaction) -> Result<(), Box<dyn std::error::Error>> {
    let mut debit = 0_i64;
    let mut credit = 0_i64;
    for posting in transaction.postings() {
        debit = debit
            .checked_add(posting.debit_amount().minor_units())
            .ok_or("debit total overflow")?;
        credit = credit
            .checked_add(posting.credit_amount().minor_units())
            .ok_or("credit total overflow")?;
    }
    assert_eq!(debit, credit);
    Ok(())
}

#[test]
fn long_and_short_open_reserve_margin_and_expense_fee() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = CommodityContractBookV1::empty()?;
    let long = open(
        &mut book,
        "open-long",
        CommodityPositionSideV1::Long,
        4,
        100_000,
        100,
    )?;
    let short = open(
        &mut book,
        "open-short",
        CommodityPositionSideV1::Short,
        3,
        120_000,
        50,
    )?;
    for intent in [&long, &short] {
        let plan = commodity_cashflow_transaction(intent)?;
        assert_balanced(plan.transaction())?;
        assert!(plan.margin_delta().minor_units() > 0);
        assert_eq!(
            plan.cash_delta(),
            Money::from_minor_units(-intent.fee().minor_units())
        );
        let reserved_debit = plan
            .transaction()
            .postings()
            .iter()
            .filter(|posting| posting.account_code() == AccountCode::CashReservedOrder)
            .map(|posting| posting.debit_amount().minor_units())
            .sum::<i64>();
        let cash_credit = plan
            .transaction()
            .postings()
            .iter()
            .filter(|posting| posting.account_code() == AccountCode::CashFree)
            .map(|posting| posting.credit_amount().minor_units())
            .sum::<i64>();
        assert_eq!(reserved_debit, plan.margin_delta().minor_units());
        assert_eq!(
            cash_credit,
            plan.margin_delta().minor_units() + intent.fee().minor_units()
        );
    }
    Ok(())
}

#[test]
fn partial_close_releases_margin_and_realizes_profit_and_fee(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = CommodityContractBookV1::empty()?;
    open(
        &mut book,
        "close-open",
        CommodityPositionSideV1::Long,
        10,
        100_000,
        0,
    )?;
    let intent = close(
        &mut book,
        "partial-close",
        CommodityPositionSideV1::Long,
        4,
        130_000,
        100,
    )?;
    let plan = commodity_cashflow_transaction(&intent)?;
    assert_balanced(plan.transaction())?;
    assert!(plan.margin_delta().is_negative());
    assert_eq!(
        plan.cash_delta(),
        plan.realized_pnl()
            .checked_sub(plan.fee())
            .map_err(|error| error.to_string())?
    );
    assert_eq!(plan.realized_pnl().minor_units(), 12_000_000);
    Ok(())
}

#[test]
fn long_and_short_expiry_settlement_releases_all_margin() -> Result<(), Box<dyn std::error::Error>>
{
    let contract = contract()?;
    let mut book = CommodityContractBookV1::empty()?;
    open(
        &mut book,
        "expiry-open-long",
        CommodityPositionSideV1::Long,
        2,
        100_000,
        0,
    )?;
    open(
        &mut book,
        "expiry-open-short",
        CommodityPositionSideV1::Short,
        3,
        120_000,
        0,
    )?;
    let expiry = book.expire_to_cash(&CommodityExpireToCashCommandV1::new(
        "expiry-settle".to_owned(),
        ACCOUNT.to_owned(),
        contract.clone(),
        30,
        30,
        mark(contract, 30, 110_000)?,
    )?)?;
    assert_eq!(expiry.settlement().intents().len(), 2);
    for intent in expiry.settlement().intents() {
        let plan = commodity_cashflow_transaction(intent)?;
        assert_balanced(plan.transaction())?;
        assert!(plan.margin_delta().is_negative());
    }
    Ok(())
}

#[test]
fn ledger_replays_same_intent_and_rejects_payload_conflict(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = CommodityContractBookV1::empty()?;
    let intent = open(
        &mut book,
        "replay-open",
        CommodityPositionSideV1::Long,
        2,
        100_000,
        10,
    )?;
    let plan = commodity_cashflow_transaction(&intent)?;
    let mut ledger = ledger_with_cash(ACCOUNT)?;
    assert_eq!(
        ledger.commit(plan.transaction().clone())?,
        CommitResult::Committed
    );
    assert_eq!(
        ledger.commit(plan.transaction().clone())?,
        CommitResult::Replayed
    );

    let conflict = LedgerTransaction::new(
        "commodity-cashflow-conflict".to_owned(),
        ACCOUNT.to_owned(),
        intent.ledger_business_key().to_owned(),
        1,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(intent.intent_id().to_owned()),
        Some(format!(
            "sector_bourse.commodity-cashflow/{}",
            "f".repeat(64)
        )),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(
                AccountCode::CashReservedOrder,
                Money::from_minor_units(1),
            )?,
            LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(1))?,
        ],
    )?;
    assert_eq!(
        ledger.commit(conflict).map_err(|error| error.code()),
        Err(LedgerErrorCode::IdempotencyKeyConflict)
    );
    Ok(())
}

#[test]
fn tampered_transaction_is_rejected_against_intent_binding(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = CommodityContractBookV1::empty()?;
    let intent = open(
        &mut book,
        "tamper-open",
        CommodityPositionSideV1::Long,
        1,
        100_000,
        0,
    )?;
    let plan = commodity_cashflow_transaction(&intent)?;
    let tampered = LedgerTransaction::new(
        plan.transaction().transaction_id().to_owned(),
        ACCOUNT.to_owned(),
        plan.transaction().idempotency_key().to_owned(),
        plan.transaction().tick(),
        plan.transaction().kind(),
        plan.transaction().status(),
        plan.transaction().source_event_id().map(str::to_owned),
        plan.transaction().source_business_key().map(str::to_owned),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(1))?,
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, Money::from_minor_units(1))?,
        ],
    )?;
    assert_eq!(
        validate_commodity_cashflow_transaction(&intent, &tampered).map_err(|error| error.code()),
        Err(CommodityCashflowLedgerErrorCodeV1::InvalidIntent)
    );
    Ok(())
}
