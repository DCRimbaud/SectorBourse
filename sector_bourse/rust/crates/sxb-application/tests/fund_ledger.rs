//! 已确认基金结算意图到平衡账本交易和 runtime 受控提交的回归测试。
//!
//! 测试使用纯 Rust 基金状态书和现金 runtime 夹具，不访问游戏、文件、UI、ABI 或正式存档。

// 旧基金账本测试依赖已删除的 runtime 市场初始化；同一原子发布路径由 ABI 五域测试覆盖。
#![cfg(any())]

use sxb_application::{fund_settlement_transaction, LiveCashStockRuntimeV1, LiveRuntimeErrorCode};
use sxb_funds::{
    FundBookV1, FundCalendarPolicyV1, FundDefinitionV1, FundError, FundFeePolicyV1,
    FundNavSourceV1, FundOrderRequestV1, FundOrderStatusV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
    COMPOSITE_INDEX_FUND_ID,
};
use sxb_ledger::AccountCode;
use sxb_types::{Money, Price, Quantity};

const INDEX_ID: &str = "index-composite-fund-ledger-v1";
const MONEY_MARKET_POLICY_ID: &str = "money-market-fund-ledger-v1";

#[test]
fn subscription_and_redemption_plans_are_balanced_and_committable(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut subscription_book = fund_book()?;
    let subscription = settlement(&mut subscription_book, "client-subscribe", None, 100)?;
    let subscription_plan = fund_settlement_transaction(&subscription)?;
    assert_eq!(subscription_plan.unit_delta(), 99);
    assert_eq!(subscription_plan.cash_delta().minor_units(), -1_000_000);
    assert_eq!(subscription_plan.fee().minor_units(), 10_000);
    assert!(subscription_plan
        .transaction()
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::FundUnits
            && posting.debit_amount() == Money::from_minor_units(990_000)));
    assert!(subscription_plan
        .transaction()
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::CashFree
            && posting.credit_amount() == Money::from_minor_units(1_000_000)));

    let mut redemption_book = fund_book()?;
    let redemption = settlement(
        &mut redemption_book,
        "client-redeem",
        Some(Quantity::from_units(99)?),
        0,
    )?;
    let redemption_plan = fund_settlement_transaction(&redemption)?;
    assert_eq!(redemption_plan.unit_delta(), -99);
    assert_eq!(redemption_plan.cash_delta().minor_units(), 980_100);
    assert!(redemption_plan
        .transaction()
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::FundUnits
            && posting.credit_amount() == Money::from_minor_units(990_000)));
    assert!(redemption_plan
        .transaction()
        .postings()
        .iter()
        .any(|posting| posting.account_code() == AccountCode::CashFree
            && posting.debit_amount() == Money::from_minor_units(980_100)));
    Ok(())
}

#[test]
fn fund_settlement_publishes_runtime_and_fund_order_atomically(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut funds = fund_runtime()?;
    let intent = runtime_settlement_intent(&mut funds, "client-runtime-fund")?;
    let plan = fund_settlement_transaction(&intent)?;
    let mut runtime = runtime()?;
    assert_eq!(
        runtime.settle_fund_order(&mut funds, &intent)?,
        sxb_ledger::CommitResult::Committed
    );
    assert_eq!(
        runtime.settle_fund_order(&mut funds, &intent)?,
        sxb_ledger::CommitResult::Replayed
    );
    assert_eq!(
        funds
            .book()
            .order(intent.order_id())
            .ok_or("settled fund order is missing")?
            .status(),
        FundOrderStatusV1::Settled
    );
    let projection = runtime.ledger().account_projection("acct-alpha");
    assert_eq!(
        projection
            .balance_of(AccountCode::FundUnits)
            .net_debit()?
            .minor_units(),
        990_000
    );
    assert_eq!(
        projection
            .balance_of(AccountCode::FeeExpense)
            .net_debit()?
            .minor_units(),
        10_000
    );

    let mut wrong_funds = fund_runtime()?;
    let before = runtime.capture_snapshot()?;
    let wrong_before = wrong_funds.state_hash().to_owned();
    assert_eq!(
        runtime
            .settle_fund_order(&mut wrong_funds, &intent)
            .map_err(|error| error.code()),
        Err(LiveRuntimeErrorCode::RecoveryRequired)
    );
    assert_eq!(runtime.capture_snapshot()?, before);
    assert_eq!(wrong_funds.state_hash(), wrong_before);
    assert_eq!(
        plan.transaction().postings().len(),
        3,
        "subscription must contain units, cash, and fee postings"
    );
    Ok(())
}

fn settlement(
    book: &mut FundBookV1,
    client_request_id: &str,
    units: Option<Quantity>,
    amount_credits: i64,
) -> Result<sxb_funds::FundSettlementIntentV1, Box<dyn std::error::Error>> {
    book.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: format!("close-{client_request_id}"),
        },
        "fund-ledger-fixture-v1".to_owned(),
    )?;
    let request = match units {
        Some(units) => FundOrderRequestV1::Redeem { units },
        None => FundOrderRequestV1::Subscribe {
            amount: Money::from_whole_credits(amount_credits)?,
        },
    };
    let order = book.submit_order(
        "acct-alpha".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        client_request_id.to_owned(),
        request,
        1,
    )?;
    let order_id = order.order().order_id().to_owned();
    book.confirm_window(COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    Ok(book.prepare_settlement(&order_id, 14)?.intent().clone())
}

fn fund_book() -> Result<FundBookV1, Box<dyn std::error::Error>> {
    let mut book = FundBookV1::empty()?;
    book.register_fund(FundDefinitionV1::stage5_composite_index(
        INDEX_ID.to_owned(),
        FundFeePolicyV1::new(0, 10_000, 10_000)?,
        FundCalendarPolicyV1::stage5_default()?,
        FundQuotaPolicyV1::new(Money::from_whole_credits(1_000)?, 1_000)?,
    )?)?;
    book.register_fund(FundDefinitionV1::stage5_money_market(
        MONEY_MARKET_POLICY_ID.to_owned(),
        FundFeePolicyV1::new(0, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        FundQuotaPolicyV1::new(Money::from_whole_credits(1_000)?, 1_000)?,
    )?)?;
    Ok(book)
}

fn fund_runtime() -> Result<FundRuntimeOwnerV1, Box<dyn std::error::Error>> {
    Ok(FundRuntimeOwnerV1::new(
        "fund-ledger-runtime".to_owned(),
        FundDefinitionV1::stage5_composite_index(
            INDEX_ID.to_owned(),
            fee_policy()?,
            FundCalendarPolicyV1::stage5_default()?,
            quota()?,
        )?,
        FundDefinitionV1::stage5_money_market(
            MONEY_MARKET_POLICY_ID.to_owned(),
            FundFeePolicyV1::new(0, 0, 0)?,
            FundCalendarPolicyV1::stage5_default()?,
            quota()?,
        )?,
    )?)
}

fn runtime_settlement_intent(
    funds: &mut FundRuntimeOwnerV1,
    client_request_id: &str,
) -> Result<sxb_funds::FundSettlementIntentV1, Box<dyn std::error::Error>> {
    funds.advance_to(1, 0)?;
    let order = funds.submit_order(
        "acct-alpha".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        client_request_id.to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: Money::from_whole_credits(100)?,
        },
    )?;
    funds.advance_to(12, 6)?;
    funds.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: format!("close-{client_request_id}"),
        },
        "fund-ledger-fixture-v1".to_owned(),
    )?;
    funds.advance_to(12, 6)?;
    funds.advance_to(14, 7)?;
    Ok(funds
        .prepare_settlement(order.order().order_id())?
        .intent()
        .clone())
}

fn fee_policy() -> Result<FundFeePolicyV1, FundError> {
    FundFeePolicyV1::new(0, 10_000, 10_000)
}

fn quota() -> Result<FundQuotaPolicyV1, FundError> {
    FundQuotaPolicyV1::new(Money::from_whole_credits(1_000)?, 1_000)
}

fn runtime() -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    Ok(sxb_application::decode_live_cash_stock_initialize_json(
        include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json"),
    )?)
}
