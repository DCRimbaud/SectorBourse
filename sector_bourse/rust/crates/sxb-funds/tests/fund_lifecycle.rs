//! 基金领域正常生命周期、排队、费用、终止和严格编解码测试。
//!
//! 测试只使用纯 Rust 夹具，不访问游戏、存档、文件、UI 或账本。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use sxb_funds::{
    decode_fund_book, encode_fund_book, FundBookV1, FundCalendarPolicyV1, FundDefinitionV1,
    FundErrorCodeV1, FundFeePolicyV1, FundKindV1, FundMutationOutcomeV1, FundNavSourceV1,
    FundOrderRequestV1, FundOrderStatusV1, FundQuotaPolicyV1, FundTerminationStatusV1,
    FundUnderlyingV1,
};
use sxb_types::{Money, Price, Quantity};

const INDEX_ID: &str = "index-composite-v1";
const MONEY_MARKET_POLICY_ID: &str = "money-market-policy-v1";

#[test]
fn normal_lifecycle_roundtrips_after_confirmation_and_settles_once(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(10, 10_000, 5_000)?, quota(1_000, 1_000)?)?;
    let nav = publish_index_nav(&mut book, 10, 11, 10_000, "close-1")?;
    assert_eq!(nav.nav().raw(), 10_000);

    let submitted = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-buy-1".to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: whole(100)?,
        },
        1,
    )?;
    assert_eq!(submitted.outcome(), FundMutationOutcomeV1::Applied);
    assert_eq!(
        submitted.order().status(),
        FundOrderStatusV1::WindowAccepted
    );
    assert_eq!(submitted.order().nav_cutoff_tick(), 10);
    let order_id = submitted.order().order_id().to_owned();

    let confirmation = book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    assert_eq!(
        confirmation.confirmed_order_ids(),
        std::slice::from_ref(&order_id)
    );
    let confirmed = book.order(&order_id).ok_or("confirmed order is missing")?;
    assert_eq!(confirmed.status(), FundOrderStatusV1::Confirmed);
    assert_eq!(confirmed.confirmed_units().map(Quantity::units), Some(99));
    assert_eq!(
        confirmed.subscription_fee().map(Money::minor_units),
        Some(10_000)
    );
    assert_eq!(
        confirmed.gross_cashflow().map(Money::minor_units),
        Some(1_000_000)
    );
    assert_eq!(
        confirmed.net_cashflow().map(Money::minor_units),
        Some(990_000)
    );

    let encoded = encode_fund_book(&book)?;
    let mut restored = decode_fund_book(&encoded)?;
    assert_eq!(restored, book);

    let settlement = restored.prepare_settlement(&order_id, 14)?;
    assert_eq!(settlement.outcome(), FundMutationOutcomeV1::Applied);
    assert_eq!(settlement.intent().cash_delta()?.minor_units(), -1_000_000);
    assert_eq!(settlement.intent().unit_delta()?, 99);
    let record_count = restored.records().len();

    let replay = restored.prepare_settlement(&order_id, 14)?;
    assert_eq!(replay.outcome(), FundMutationOutcomeV1::Replayed);
    assert_eq!(restored.records().len(), record_count);

    let settled = restored.mark_order_settled(&order_id, "ledger-fund-order-1".to_owned(), 14)?;
    assert_eq!(settled.outcome(), FundMutationOutcomeV1::Applied);
    assert_eq!(settled.order().status(), FundOrderStatusV1::Settled);
    let settled_record_count = restored.records().len();
    let settled_replay =
        restored.mark_order_settled(&order_id, "ledger-fund-order-1".to_owned(), 14)?;
    assert_eq!(settled_replay.outcome(), FundMutationOutcomeV1::Replayed);
    assert_eq!(restored.records().len(), settled_record_count);
    Ok(())
}

#[test]
fn duplicate_requests_and_nav_are_idempotent_but_conflicts_reject(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(1_000, 1_000)?)?;
    let first_nav = publish_index_nav(&mut book, 10, 11, 10_000, "close-1")?;
    let record_count = book.records().len();
    let second_nav = book.publish_nav(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "close-1".to_owned(),
        },
        "fixture-v1".to_owned(),
    )?;
    assert_eq!(second_nav.outcome(), FundMutationOutcomeV1::Replayed);
    assert_eq!(book.records().len(), record_count);
    assert_eq!(&first_nav, second_nav.value());

    let request = FundOrderRequestV1::Subscribe { amount: whole(10)? };
    let first = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-replay-1".to_owned(),
        request,
        1,
    )?;
    let records_after_first = book.records().len();
    let replay = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-replay-1".to_owned(),
        request,
        1,
    )?;
    assert_eq!(replay.outcome(), FundMutationOutcomeV1::Replayed);
    assert_eq!(replay.order().order_id(), first.order().order_id());
    assert_eq!(book.records().len(), records_after_first);

    let conflict = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-replay-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(11)? },
        1,
    );
    assert_eq!(
        conflict.map_err(|error| error.code()),
        Err(FundErrorCodeV1::Conflict)
    );
    Ok(())
}

#[test]
fn quota_shortage_queues_then_carries_to_next_window() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(100, 100)?)?;
    publish_index_nav(&mut book, 10, 11, 10_000, "close-1")?;
    let first = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-quota-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(80)? },
        1,
    )?;
    let second = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-quota-2".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(30)? },
        2,
    )?;
    assert_eq!(first.order().status(), FundOrderStatusV1::WindowAccepted);
    assert_eq!(second.order().status(), FundOrderStatusV1::Queued);
    assert_eq!(second.order().queue_position(), Some(1));
    let second_id = second.order().order_id().to_owned();

    let first_window = book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    assert_eq!(
        first_window.carried_order_ids(),
        std::slice::from_ref(&second_id)
    );
    let carried = book.order(&second_id).ok_or("queued order is missing")?;
    assert_eq!(carried.status(), FundOrderStatusV1::Queued);
    assert_eq!(carried.nav_cutoff_tick(), 24);

    publish_index_nav(&mut book, 24, 25, 10_000, "close-2")?;
    let second_window = book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 24, 26)?;
    assert_eq!(
        second_window.confirmed_order_ids(),
        std::slice::from_ref(&second_id)
    );
    assert_eq!(
        book.order(&second_id)
            .ok_or("confirmed order is missing")?
            .status(),
        FundOrderStatusV1::Confirmed
    );
    Ok(())
}

#[test]
fn submission_after_cutoff_uses_next_window_and_nav() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(1_000, 1_000)?)?;
    let old_nav = publish_index_nav(&mut book, 10, 11, 10_000, "close-1")?;
    let order = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-after-cutoff".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        11,
    )?;
    assert_eq!(order.order().nav_cutoff_tick(), 24);
    let order_id = order.order().order_id().to_owned();

    let first = book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    assert!(first.confirmed_order_ids().is_empty());
    assert_eq!(
        book.order(&order_id).ok_or("order is missing")?.status(),
        FundOrderStatusV1::WindowAccepted
    );

    let next_nav = publish_index_nav(&mut book, 24, 25, 12_000, "close-2")?;
    assert_ne!(old_nav, next_nav);
    let second = book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 24, 26)?;
    assert_eq!(
        second.confirmed_order_ids(),
        std::slice::from_ref(&order_id)
    );
    assert_eq!(
        book.order(&order_id)
            .and_then(|value| value.confirmed_nav()),
        Some(Price::from_raw(12_000)?)
    );
    Ok(())
}

#[test]
fn missing_nav_marks_pending_without_mutating_assets() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(1_000, 1_000)?)?;
    let order = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-pending-nav".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        1,
    )?;
    let order_id = order.order().order_id().to_owned();
    let outcome = book.mark_window_nav_pending(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    assert_eq!(outcome, FundMutationOutcomeV1::Applied);
    let pending = book.order(&order_id).ok_or("order is missing")?;
    assert_eq!(pending.status(), FundOrderStatusV1::NavPending);
    assert!(pending.confirmed_nav().is_none());
    assert!(pending.confirmed_units().is_none());

    publish_index_nav(&mut book, 10, 13, 10_000, "late-close")?;
    book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 13)?;
    assert_eq!(
        book.order(&order_id).ok_or("order is missing")?.status(),
        FundOrderStatusV1::Confirmed
    );
    Ok(())
}

#[test]
fn subscription_and_redemption_fees_round_up_to_minor_units(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 3_333, 3_333)?, quota(1_000, 1_000)?)?;
    publish_index_nav(&mut book, 10, 11, 10_000, "close-rounding")?;
    let subscribe = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-round-subscribe".to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: Money::from_minor_units(1_000_001),
        },
        1,
    )?;
    let redeem = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-round-redeem".to_owned(),
        FundOrderRequestV1::Redeem {
            units: Quantity::from_units(101)?,
        },
        2,
    )?;
    let subscribe_id = subscribe.order().order_id().to_owned();
    let redeem_id = redeem.order().order_id().to_owned();
    book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    let subscribed = book.order(&subscribe_id).ok_or("subscription is missing")?;
    assert_eq!(
        subscribed.subscription_fee().map(Money::minor_units),
        Some(3_334)
    );
    assert_eq!(subscribed.confirmed_units().map(Quantity::units), Some(99));
    let redeemed = book.order(&redeem_id).ok_or("redemption is missing")?;
    assert_eq!(
        redeemed.redemption_fee().map(Money::minor_units),
        Some(3_367)
    );
    assert_eq!(
        redeemed.net_cashflow().map(Money::minor_units),
        Some(1_006_633)
    );
    Ok(())
}

#[test]
fn termination_cancels_queued_subscriptions_and_waits_for_in_flight_orders(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(10, 10)?)?;
    publish_index_nav(&mut book, 10, 11, 10_000, "close-1")?;
    let accepted = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-termination-accepted".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        1,
    )?;
    let queued = book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-termination-queued".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        2,
    )?;
    let accepted_id = accepted.order().order_id().to_owned();
    let queued_id = queued.order().order_id().to_owned();
    let started = book.begin_termination(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "termination-index-1".to_owned(),
        3,
    )?;
    assert_eq!(started.outcome(), FundMutationOutcomeV1::Applied);
    assert_eq!(
        book.order(&queued_id)
            .ok_or("queued order is missing")?
            .status(),
        FundOrderStatusV1::Cancelled
    );
    assert_eq!(
        book.order(&accepted_id)
            .ok_or("accepted order is missing")?
            .status(),
        FundOrderStatusV1::WindowAccepted
    );
    assert_eq!(
        book.complete_termination(
            sxb_funds::COMPOSITE_INDEX_FUND_ID,
            "termination-index-1",
            "missing",
            4,
        )
        .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );

    book.confirm_window(sxb_funds::COMPOSITE_INDEX_FUND_ID, 10, 12)?;
    book.prepare_settlement(&accepted_id, 14)?;
    book.mark_order_settled(&accepted_id, "ledger-termination-1".to_owned(), 14)?;

    let final_snapshot = book.publish_nav(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(10_000)?,
        FundNavSourceV1::TerminationMedian {
            termination_id: "termination-index-1".to_owned(),
            record_series_id: "termination-series-index-1".to_owned(),
            record_version: 1,
        },
        "termination-fixture-v1".to_owned(),
    )?;
    let completed = book.complete_termination(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "termination-index-1",
        final_snapshot.value().snapshot_id(),
        26,
    )?;
    assert_eq!(completed.outcome(), FundMutationOutcomeV1::Applied);
    let runtime = book
        .runtime(sxb_funds::COMPOSITE_INDEX_FUND_ID)
        .ok_or("fund runtime is missing")?;
    assert_eq!(runtime.status(), FundTerminationStatusV1::Terminated);
    assert_eq!(runtime.final_nav(), Some(Price::from_raw(10_000)?));
    assert_eq!(
        book.submit_order(
            "account-player-1".to_owned(),
            sxb_funds::COMPOSITE_INDEX_FUND_ID,
            "client-after-termination".to_owned(),
            FundOrderRequestV1::Subscribe { amount: whole(1)? },
            16,
        )
        .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );
    let replay = book.complete_termination(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "termination-index-1",
        final_snapshot.value().snapshot_id(),
        26,
    )?;
    assert_eq!(replay.outcome(), FundMutationOutcomeV1::Replayed);
    Ok(())
}

#[test]
fn stage5_allows_one_product_instance_for_each_fund_kind() -> Result<(), Box<dyn std::error::Error>>
{
    let mut book = FundBookV1::empty()?;
    let index = FundDefinitionV1::stage5_composite_index(
        INDEX_ID.to_owned(),
        fee_policy(0, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        quota(100, 100)?,
    )?;
    let money = FundDefinitionV1::stage5_money_market(
        MONEY_MARKET_POLICY_ID.to_owned(),
        fee_policy(0, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        quota(100, 100)?,
    )?;
    book.register_fund(index.clone())?;
    assert_eq!(
        book.register_fund(index)?.outcome(),
        FundMutationOutcomeV1::Replayed
    );
    book.register_fund(money.clone())?;

    let duplicate_kind = FundDefinitionV1::new(
        "fund-second-money-market".to_owned(),
        FundKindV1::MoneyMarket,
        FundUnderlyingV1::MoneyMarket {
            policy_id: MONEY_MARKET_POLICY_ID.to_owned(),
        },
        "fund.money-market.second".to_owned(),
        "CR".to_owned(),
        "money-market-nav-v2".to_owned(),
        "money-market-subscription-v2".to_owned(),
        "money-market-redemption-v2".to_owned(),
        "fund-termination-v2".to_owned(),
        fee_policy(0, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        quota(100, 100)?,
    )?;
    assert_eq!(
        book.register_fund(duplicate_kind)
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::Conflict)
    );
    Ok(())
}

#[test]
fn money_market_nav_requires_valuation_source_and_keeps_management_fee_metadata(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = FundBookV1::empty()?;
    let definition = FundDefinitionV1::stage5_money_market(
        MONEY_MARKET_POLICY_ID.to_owned(),
        fee_policy(100, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        quota(100, 100)?,
    )?;
    book.register_fund(definition)?;
    assert_eq!(
        book.definition(sxb_funds::MONEY_MARKET_FUND_ID)
            .ok_or("money market definition is missing")?
            .fee_policy()
            .management_fee_ppm_per_day(),
        100
    );
    let nav = book.publish_nav(
        sxb_funds::MONEY_MARKET_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::MoneyMarketValuation {
            policy_id: MONEY_MARKET_POLICY_ID.to_owned(),
            valuation_id: "money-market-valuation-1".to_owned(),
        },
        "money-market-fixture-v1".to_owned(),
    )?;
    assert_eq!(nav.value().nav(), Price::from_raw(10_000)?);
    let order = book.submit_order(
        "account-player-2".to_owned(),
        sxb_funds::MONEY_MARKET_FUND_ID,
        "money-market-order-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        1,
    )?;
    book.confirm_window(sxb_funds::MONEY_MARKET_FUND_ID, 10, 12)?;
    assert_eq!(
        book.order(order.order().order_id())
            .ok_or("money market order is missing")?
            .subscription_fee()
            .map(Money::minor_units),
        Some(0)
    );
    let mismatch = book.publish_nav(
        sxb_funds::MONEY_MARKET_FUND_ID,
        24,
        25,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "wrong-source".to_owned(),
        },
        "money-market-fixture-v1".to_owned(),
    );
    assert_eq!(
        mismatch.map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidNav)
    );
    Ok(())
}

#[test]
fn canonical_json_rejects_hash_tampering_unknown_fields_and_whitespace(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(1_000, 1_000)?)?;
    publish_index_nav(&mut book, 10, 11, 10_000, "close-json")?;
    let encoded = encode_fund_book(&book)?;
    let decoded = decode_fund_book(&encoded)?;
    assert_eq!(decoded, book);

    let hash = book.state_hash();
    let tampered = encoded.replacen(hash, &"0".repeat(64), 1);
    assert_eq!(
        decode_fund_book(&tampered).map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );

    let unknown = encoded.replacen('}', ",\"unexpected\":1}", 1);
    assert_eq!(
        decode_fund_book(&unknown).map_err(|error| error.code()),
        Err(FundErrorCodeV1::NonCanonicalJson)
    );

    let whitespace = encoded.replacen('{', "{ ", 1);
    assert_eq!(
        decode_fund_book(&whitespace).map_err(|error| error.code()),
        Err(FundErrorCodeV1::NonCanonicalJson)
    );
    Ok(())
}

#[test]
fn corrupted_order_status_is_rejected_during_roundtrip() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book_with_index(fee_policy(0, 0, 0)?, quota(1_000, 1_000)?)?;
    publish_index_nav(&mut book, 10, 11, 10_000, "close-corrupt")?;
    book.submit_order(
        "account-player-1".to_owned(),
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        "client-corrupt".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
        1,
    )?;
    let encoded = encode_fund_book(&book)?;
    let corrupted = encoded.replacen("\"status\":\"WINDOW_ACCEPTED\"", "\"status\":\"QUEUED\"", 1);
    assert!(decode_fund_book(&corrupted).is_err());
    Ok(())
}

fn book_with_index(
    fee_policy: FundFeePolicyV1,
    quota: FundQuotaPolicyV1,
) -> Result<FundBookV1, Box<dyn std::error::Error>> {
    let mut book = FundBookV1::empty()?;
    let definition = FundDefinitionV1::stage5_composite_index(
        INDEX_ID.to_owned(),
        fee_policy,
        FundCalendarPolicyV1::stage5_default()?,
        quota,
    )?;
    book.register_fund(definition)?;
    Ok(book)
}

fn publish_index_nav(
    book: &mut FundBookV1,
    cutoff_tick: i64,
    published_tick: i64,
    nav_raw: i64,
    source_id: &str,
) -> Result<sxb_funds::OfficialNavSnapshotV1, Box<dyn std::error::Error>> {
    let mutation = book.publish_nav(
        sxb_funds::COMPOSITE_INDEX_FUND_ID,
        cutoff_tick,
        published_tick,
        Price::from_raw(nav_raw)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: source_id.to_owned(),
        },
        "fixture-v1".to_owned(),
    )?;
    Ok(mutation.value().clone())
}

fn fee_policy(
    management_fee_ppm_per_day: i64,
    subscription_fee_ppm: i64,
    redemption_fee_ppm: i64,
) -> Result<FundFeePolicyV1, sxb_funds::FundError> {
    FundFeePolicyV1::new(
        management_fee_ppm_per_day,
        subscription_fee_ppm,
        redemption_fee_ppm,
    )
}

fn quota(
    subscription_credits: i64,
    redemption_units: i64,
) -> Result<FundQuotaPolicyV1, sxb_funds::FundError> {
    let amount = Money::from_whole_credits(subscription_credits)?;
    FundQuotaPolicyV1::new(amount, redemption_units)
}

fn whole(credits: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(credits)?)
}
