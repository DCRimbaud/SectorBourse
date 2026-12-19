//! Stage 5 基金运行时 owner、服务推进和规范快照测试。
//!
//! 夹具只依赖纯 Rust 基金领域，不访问游戏、文件、UI、ABI 或外部账本。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use sxb_funds::{
    decode_fund_runtime_snapshot, encode_fund_runtime_snapshot, FundCalendarPolicyV1,
    FundDefinitionV1, FundError, FundErrorCodeV1, FundFeePolicyV1, FundKindV1, FundNavSourceV1,
    FundOrderRequestV1, FundOrderStatusV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
    FundTerminationStatusV1, FundUnderlyingV1, COMPOSITE_INDEX_FUND_ID,
};
use sxb_types::{Money, Price};

const RUNTIME_ID: &str = "sector-bourse-stage5-runtime-v1";
const INDEX_ID: &str = "index-composite-runtime-v1";
const MONEY_MARKET_POLICY_ID: &str = "money-market-runtime-policy-v1";

#[test]
fn runtime_advances_missing_nav_confirmation_settlement_and_external_ack(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1_000, 1_000)?;
    owner.advance_to(1, 0)?;
    let order = owner.submit_order(
        "account-runtime-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-buy-1".to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: whole(100)?,
        },
    )?;
    let order_id = order.order().order_id().to_owned();

    let waiting = owner.advance_to(12, 6)?;
    assert_eq!(waiting.waiting_nav(), std::slice::from_ref(&order_id));
    assert_eq!(
        owner
            .book()
            .order(&order_id)
            .ok_or("runtime order is missing")?
            .status(),
        FundOrderStatusV1::NavPending
    );
    assert!(waiting.confirmed().is_empty());

    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-close-1".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let confirmed = owner.advance_to(12, 6)?;
    assert_eq!(confirmed.newly_confirmed(), std::slice::from_ref(&order_id));
    assert_eq!(confirmed.confirmed(), std::slice::from_ref(&order_id));
    assert_eq!(
        owner
            .book()
            .order(&order_id)
            .ok_or("runtime order is missing")?
            .status(),
        FundOrderStatusV1::Confirmed
    );

    let encoded = encode_fund_runtime_snapshot(&owner)?;
    let mut restored = decode_fund_runtime_snapshot(&encoded)?;
    assert_eq!(restored, owner);

    let pending = restored.advance_to(14, 7)?;
    assert_eq!(
        pending.newly_pending_settlement(),
        std::slice::from_ref(&order_id)
    );
    assert_eq!(
        pending.pending_settlement(),
        std::slice::from_ref(&order_id)
    );
    let intent = restored.prepare_settlement(&order_id)?;
    assert_eq!(intent.intent().unit_delta()?, 99);
    assert_eq!(intent.intent().cash_delta()?.minor_units(), -1_000_000);
    assert_eq!(intent.outcome(), sxb_funds::FundMutationOutcomeV1::Replayed);

    let settled =
        restored.acknowledge_settlement(&order_id, "external-ledger-runtime-1".to_owned())?;
    assert_eq!(settled.order().status(), FundOrderStatusV1::Settled);
    let after_ack = restored.advance_to(14, 7)?;
    assert_eq!(after_ack.settled(), std::slice::from_ref(&order_id));
    assert!(after_ack.pending_settlement().is_empty());
    Ok(())
}

#[test]
fn runtime_quota_queue_carries_to_next_window_and_service_sets_are_explicit(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(100, 100)?;
    owner.advance_to(1, 0)?;
    let first = owner.submit_order(
        "account-quota-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-quota-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(80)? },
    )?;
    let second = owner.submit_order(
        "account-quota-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-quota-2".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(30)? },
    )?;
    let first_id = first.order().order_id().to_owned();
    let second_id = second.order().order_id().to_owned();
    assert_eq!(second.order().status(), FundOrderStatusV1::Queued);

    let waiting = owner.advance_to(12, 6)?;
    assert_eq!(waiting.waiting_nav(), std::slice::from_ref(&first_id));
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-quota-close-1".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let first_window = owner.advance_to(12, 6)?;
    assert_eq!(
        first_window.newly_confirmed(),
        std::slice::from_ref(&first_id)
    );
    assert_eq!(first_window.queued(), std::slice::from_ref(&second_id));
    assert_eq!(
        owner
            .book()
            .order(&second_id)
            .ok_or("second order is missing")?
            .nav_cutoff_tick(),
        24
    );

    owner.advance_to(25, 12)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-quota-close-2".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let second_window = owner.advance_to(26, 13)?;
    assert_eq!(
        second_window.newly_confirmed(),
        std::slice::from_ref(&second_id)
    );
    assert!(second_window.queued().is_empty());
    Ok(())
}

#[test]
fn window_boundary_after_cutoff_uses_next_nav_and_does_not_backfill(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1_000, 1_000)?;
    owner.advance_to(11, 5)?;
    let order = owner.submit_order(
        "account-boundary-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-boundary-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
    )?;
    let order_id = order.order().order_id().to_owned();
    assert_eq!(order.order().nav_cutoff_tick(), 24);

    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-boundary-close-1".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let old_window = owner.advance_to(12, 6)?;
    assert!(old_window.confirmed().is_empty());
    assert_eq!(
        owner
            .book()
            .order(&order_id)
            .ok_or("boundary order is missing")?
            .nav_cutoff_tick(),
        24
    );

    owner.advance_to(25, 12)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(12_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-boundary-close-2".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let next_window = owner.advance_to(26, 13)?;
    assert_eq!(
        next_window.newly_confirmed(),
        std::slice::from_ref(&order_id)
    );
    assert_eq!(
        owner
            .book()
            .order(&order_id)
            .and_then(|value| value.confirmed_nav()),
        Some(Price::from_raw(12_000)?)
    );
    Ok(())
}

#[test]
fn nav_replay_is_idempotent_and_backward_history_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1_000, 1_000)?;
    owner.advance_to(11, 5)?;
    let source = FundNavSourceV1::CompositeIndexClose {
        index_id: INDEX_ID.to_owned(),
        certified_snapshot_id: "runtime-history-close-1".to_owned(),
    };
    let first = owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        source.clone(),
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let cursor = owner
        .nav_cursor(COMPOSITE_INDEX_FUND_ID)
        .ok_or("NAV cursor is missing")?;
    assert_eq!(cursor.last_cutoff_tick(), 10);
    assert_eq!(cursor.last_published_tick(), 11);
    let records = owner.book().records().len();

    let replay = owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        source,
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    assert_eq!(replay.outcome(), sxb_funds::FundMutationOutcomeV1::Replayed);
    assert_eq!(replay.value(), first.value());
    assert_eq!(owner.book().records().len(), records);

    owner.advance_to(25, 12)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(11_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-history-close-2".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let backward = owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        38,
        24,
        Price::from_raw(12_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-history-close-3".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    );
    assert_eq!(
        backward.map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidTime)
    );
    Ok(())
}

#[test]
fn termination_waits_for_in_flight_orders_and_records_final_nav(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(10, 10)?;
    owner.advance_to(1, 0)?;
    let accepted = owner.submit_order(
        "account-termination-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-termination-1".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
    )?;
    let queued = owner.submit_order(
        "account-termination-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-termination-2".to_owned(),
        FundOrderRequestV1::Subscribe { amount: whole(10)? },
    )?;
    let accepted_id = accepted.order().order_id().to_owned();
    let queued_id = queued.order().order_id().to_owned();
    owner.begin_termination(
        COMPOSITE_INDEX_FUND_ID,
        "runtime-termination-event-1".to_owned(),
    )?;
    let terminated_advance = owner.advance_to(1, 0)?;
    assert_eq!(
        terminated_advance.cancelled(),
        std::slice::from_ref(&queued_id)
    );
    assert_eq!(
        owner
            .book()
            .order(&queued_id)
            .ok_or("queued termination order is missing")?
            .status(),
        FundOrderStatusV1::Cancelled
    );
    assert_eq!(
        owner
            .complete_termination(
                COMPOSITE_INDEX_FUND_ID,
                "runtime-termination-event-1",
                "missing-final-nav",
            )
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );

    owner.advance_to(12, 6)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-termination-close-1".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    owner.advance_to(12, 6)?;
    owner.advance_to(14, 7)?;
    owner.acknowledge_settlement(&accepted_id, "external-ledger-termination-1".to_owned())?;

    owner.advance_to(25, 12)?;
    let final_nav = owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(10_500)?,
        FundNavSourceV1::TerminationMedian {
            termination_id: "runtime-termination-event-1".to_owned(),
            record_series_id: "runtime-termination-series-1".to_owned(),
            record_version: 1,
        },
        "runtime-termination-fixture-v1".to_owned(),
    )?;
    let completed = owner.complete_termination(
        COMPOSITE_INDEX_FUND_ID,
        "runtime-termination-event-1",
        final_nav.value().snapshot_id(),
    )?;
    assert_eq!(
        completed.outcome(),
        sxb_funds::FundMutationOutcomeV1::Applied
    );
    assert_eq!(
        owner
            .book()
            .runtime(COMPOSITE_INDEX_FUND_ID)
            .ok_or("terminated runtime is missing")?
            .status(),
        FundTerminationStatusV1::Terminated
    );
    assert_eq!(
        owner
            .submit_order(
                "account-termination-1".to_owned(),
                COMPOSITE_INDEX_FUND_ID,
                "runtime-after-termination".to_owned(),
                FundOrderRequestV1::Subscribe { amount: whole(1)? },
            )
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );
    owner.advance_to(26, 13)?;
    assert_eq!(
        owner
            .publish_nav(
                COMPOSITE_INDEX_FUND_ID,
                38,
                26,
                Price::from_raw(10_750)?,
                FundNavSourceV1::TerminationMedian {
                    termination_id: "runtime-termination-event-1".to_owned(),
                    record_series_id: "runtime-termination-series-1".to_owned(),
                    record_version: 2,
                },
                "runtime-termination-fixture-v2".to_owned(),
            )
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );
    Ok(())
}

#[test]
fn runtime_reports_rejected_order_after_impossible_confirmation(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1, 1)?;
    owner.advance_to(1, 0)?;
    let order = owner.submit_order(
        "account-rejected-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "runtime-rejected-1".to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: Money::from_minor_units(1),
        },
    )?;
    let order_id = order.order().order_id().to_owned();
    owner.advance_to(12, 6)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-rejected-close".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let result = owner.advance_to(12, 6)?;
    assert_eq!(result.rejected(), std::slice::from_ref(&order_id));
    assert_eq!(
        owner
            .book()
            .order(&order_id)
            .ok_or("rejected order is missing")?
            .status(),
        FundOrderStatusV1::Rejected
    );
    Ok(())
}

#[test]
fn service_clock_rejects_backward_tick_and_day_and_requires_initialization(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1_000, 1_000)?;
    assert_eq!(
        owner
            .submit_order(
                "account-clock-1".to_owned(),
                COMPOSITE_INDEX_FUND_ID,
                "runtime-before-clock".to_owned(),
                FundOrderRequestV1::Subscribe { amount: whole(1)? },
            )
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );
    owner.advance_to(10, 5)?;
    assert_eq!(
        owner.advance_to(9, 5).map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidTime)
    );
    assert_eq!(
        owner.advance_to(10, 4).map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidTime)
    );
    assert_eq!(
        owner
            .publish_nav(
                COMPOSITE_INDEX_FUND_ID,
                10,
                11,
                Price::from_raw(10_000)?,
                FundNavSourceV1::CompositeIndexClose {
                    index_id: INDEX_ID.to_owned(),
                    certified_snapshot_id: "future-close".to_owned(),
                },
                "runtime-nav-fixture-v1".to_owned(),
            )
            .map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidTime)
    );
    owner.advance_to(10, 5)?;
    Ok(())
}

#[test]
fn runtime_snapshot_rejects_duplicate_cursor_old_version_and_tampering(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = runtime_owner(1_000, 1_000)?;
    owner.advance_to(12, 6)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "runtime-snapshot-close".to_owned(),
        },
        "runtime-nav-fixture-v1".to_owned(),
    )?;
    let encoded = encode_fund_runtime_snapshot(&owner)?;
    assert_eq!(decode_fund_runtime_snapshot(&encoded)?, owner);

    let mut value: serde_json::Value = serde_json::from_str(&encoded)?;
    value["stateHash"] = serde_json::Value::String("0".repeat(64));
    let tampered = serde_json::to_string(&value)?;
    assert_eq!(
        decode_fund_runtime_snapshot(&tampered).map_err(|error| error.code()),
        Err(FundErrorCodeV1::InvalidState)
    );

    let mut duplicate: serde_json::Value = serde_json::from_str(&encoded)?;
    let cursor = duplicate["navCursors"]
        .as_array()
        .and_then(|values| values.first())
        .cloned()
        .ok_or("NAV cursor fixture is missing")?;
    duplicate["navCursors"]
        .as_array_mut()
        .ok_or("NAV cursors are not an array")?
        .push(cursor);
    let duplicate_text = serde_json::to_string(&duplicate)?;
    assert_eq!(
        decode_fund_runtime_snapshot(&duplicate_text).map_err(|error| error.code()),
        Err(FundErrorCodeV1::NonCanonicalJson)
    );

    let mut old: serde_json::Value = serde_json::from_str(&encoded)?;
    old["schemaVersion"] = serde_json::Value::from(0);
    let old_text = serde_json::to_string(&old)?;
    assert_eq!(
        decode_fund_runtime_snapshot(&old_text).map_err(|error| error.code()),
        Err(FundErrorCodeV1::UnsupportedVersion)
    );

    let mut bad_book: serde_json::Value = serde_json::from_str(&encoded)?;
    bad_book["bookStateHash"] = serde_json::Value::String("0".repeat(64));
    let bad_book_text = serde_json::to_string(&bad_book)?;
    assert_eq!(
        decode_fund_runtime_snapshot(&bad_book_text).map_err(|error| error.code()),
        Err(FundErrorCodeV1::NonCanonicalJson)
    );
    Ok(())
}

#[test]
fn runtime_rejects_wrong_fixed_product_identity() -> Result<(), Box<dyn std::error::Error>> {
    let index = index_definition(fee_policy(0, 0, 0)?, quota(100, 100)?)?;
    let money = money_definition(fee_policy(0, 0, 0)?, quota(100, 100)?)?;
    let wrong = FundDefinitionV1::new(
        "wrong-composite-index-id".to_owned(),
        FundKindV1::CompositeIndex,
        FundUnderlyingV1::CompositeIndex {
            index_id: INDEX_ID.to_owned(),
        },
        "fund.composite-index.wrong".to_owned(),
        "CR".to_owned(),
        "wrong-nav-policy".to_owned(),
        "wrong-subscription-policy".to_owned(),
        "wrong-redemption-policy".to_owned(),
        "wrong-termination-policy".to_owned(),
        fee_policy(0, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        quota(100, 100)?,
    )?;
    assert_eq!(
        FundRuntimeOwnerV1::new(RUNTIME_ID.to_owned(), wrong, money,).map_err(|error| error.code()),
        Err(FundErrorCodeV1::Conflict)
    );
    assert!(FundRuntimeOwnerV1::new(
        RUNTIME_ID.to_owned(),
        index,
        money_definition(fee_policy(0, 0, 0)?, quota(100, 100)?)?,
    )
    .is_ok());
    Ok(())
}

fn runtime_owner(
    subscription_credits: i64,
    redemption_units: i64,
) -> Result<FundRuntimeOwnerV1, Box<dyn std::error::Error>> {
    Ok(FundRuntimeOwnerV1::new(
        RUNTIME_ID.to_owned(),
        index_definition(
            fee_policy(10, 10_000, 5_000)?,
            quota(subscription_credits, redemption_units)?,
        )?,
        money_definition(
            fee_policy(100, 0, 0)?,
            quota(subscription_credits, redemption_units)?,
        )?,
    )?)
}

fn index_definition(
    fee_policy: FundFeePolicyV1,
    quota_policy: FundQuotaPolicyV1,
) -> Result<FundDefinitionV1, FundError> {
    FundDefinitionV1::stage5_composite_index(
        INDEX_ID.to_owned(),
        fee_policy,
        FundCalendarPolicyV1::stage5_default()?,
        quota_policy,
    )
}

fn money_definition(
    fee_policy: FundFeePolicyV1,
    quota_policy: FundQuotaPolicyV1,
) -> Result<FundDefinitionV1, FundError> {
    FundDefinitionV1::stage5_money_market(
        MONEY_MARKET_POLICY_ID.to_owned(),
        fee_policy,
        FundCalendarPolicyV1::stage5_default()?,
        quota_policy,
    )
}

fn fee_policy(
    management_fee_ppm_per_day: i64,
    subscription_fee_ppm: i64,
    redemption_fee_ppm: i64,
) -> Result<FundFeePolicyV1, FundError> {
    FundFeePolicyV1::new(
        management_fee_ppm_per_day,
        subscription_fee_ppm,
        redemption_fee_ppm,
    )
}

fn quota(subscription_credits: i64, redemption_units: i64) -> Result<FundQuotaPolicyV1, FundError> {
    let amount = Money::from_whole_credits(subscription_credits)?;
    FundQuotaPolicyV1::new(amount, redemption_units)
}

fn whole(credits: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(credits)?)
}
