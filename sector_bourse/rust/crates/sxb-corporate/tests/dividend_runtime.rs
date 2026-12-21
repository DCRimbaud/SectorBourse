//! NPC 分红 runtime owner、冻结输入、支付回执和规范快照测试。
//!
//! 夹具只使用纯 Rust 公司/分红领域，不访问游戏、文件、UI 或账本。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::collections::BTreeMap;

use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    decode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot, explicit_dividend_period,
    resolve_monthly_report_period, DividendActionStatusV1, DividendActionV1,
    DividendEntitlementDirectionV1, DividendIncomeDomainKindV1, DividendMonthlyReportClaimLineV1,
    DividendPaymentStatusV1, DividendPositionSnapshotV1, DividendRuntimeErrorCodeV1,
    DividendRuntimeOutcomeV1, DividendRuntimeOwnerV1, EXPLICIT_DIVIDEND_DOMAIN_POLICY_VERSION_V1,
    MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1,
};
use sxb_types::Money;

#[test]
fn normal_long_short_claims_freeze_once_and_payment_batch_replays(
) -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-runtime-1", "equity:core", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    let record_positions = positions(
        "equity:core",
        &[("acct-long", 100), ("acct-short", -40), ("acct-zero", 0)],
    );
    let frozen = owner.freeze_record_day("dividend-runtime-1", 2, &record_positions)?;
    assert_eq!(frozen.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(frozen.claims().len(), 2);
    assert_eq!(
        frozen.claims()[0].direction(),
        DividendEntitlementDirectionV1::Receivable
    );
    assert_eq!(
        frozen.claims()[1].direction(),
        DividendEntitlementDirectionV1::Payable
    );
    assert_eq!(
        owner
            .registry()
            .action("dividend-runtime-1")
            .ok_or("action is missing")?
            .status(),
        DividendActionStatusV1::Recorded
    );
    assert_eq!(owner.domain_claims().len(), 2);
    let long_domain = owner
        .domain_claim("acct-long", "equity:core", 0)
        .ok_or("long explicit domain claim is missing")?;
    assert_eq!(
        long_domain.domain(),
        DividendIncomeDomainKindV1::ExplicitDividend
    );
    assert_eq!(long_domain.owner_id(), "dividend-runtime-1");
    assert_eq!(
        long_domain.policy_version(),
        EXPLICIT_DIVIDEND_DOMAIN_POLICY_VERSION_V1
    );

    let replay = owner.freeze_record_day("dividend-runtime-1", 2, &record_positions)?;
    assert_eq!(replay.outcome(), DividendRuntimeOutcomeV1::Replayed);
    assert_eq!(replay.claims().len(), 2);
    let different = positions("equity:core", &[("acct-long", 101)]);
    assert_eq!(
        owner
            .freeze_record_day("dividend-runtime-1", 2, &different)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );

    let payable = owner.advance_to(4)?;
    assert_eq!(
        payable.newly_payable_action_ids(),
        &["dividend-runtime-1".to_owned()]
    );
    let batch = owner.prepare_payment_batch("dividend-runtime-1")?;
    assert_eq!(batch.items().len(), 2);
    assert_eq!(
        owner
            .prepare_payment_batch("dividend-runtime-1")?
            .batch_hash(),
        batch.batch_hash()
    );

    let long_claim = frozen
        .claims()
        .iter()
        .find(|claim| claim.account_id() == "acct-long")
        .ok_or("long claim is missing")?;
    let paid_long = owner.record_payment_result(
        long_claim.claim_id(),
        Some("ledger-long-1".to_owned()),
        DividendPaymentStatusV1::Paid,
        long_claim.amount(),
        4,
    )?;
    assert!(!paid_long.action_paid());

    let short_claim = frozen
        .claims()
        .iter()
        .find(|claim| claim.account_id() == "acct-short")
        .ok_or("short claim is missing")?;
    let failed = owner.record_payment_result(
        short_claim.claim_id(),
        None,
        DividendPaymentStatusV1::Failed,
        Money::zero(),
        4,
    )?;
    assert_eq!(failed.receipt().status(), DividendPaymentStatusV1::Failed);
    assert_eq!(
        owner
            .prepare_payment_batch("dividend-runtime-1")?
            .items()
            .len(),
        1
    );

    let partial = owner.record_payment_result(
        short_claim.claim_id(),
        Some("ledger-short-1".to_owned()),
        DividendPaymentStatusV1::PartiallyPaid,
        Money::from_minor_units(1_000),
        4,
    )?;
    assert_eq!(
        partial.receipt().status(),
        DividendPaymentStatusV1::PartiallyPaid
    );
    let partial_batch = owner.prepare_payment_batch("dividend-runtime-1")?;
    assert_eq!(partial_batch.items().len(), 1);
    let partial_item = &partial_batch.items()[0];
    assert_eq!(partial_item.claim_amount(), short_claim.amount());
    assert_eq!(
        partial_item.cumulative_paid_amount(),
        Money::from_minor_units(1_000)
    );
    assert_eq!(
        partial_item.remaining_amount(),
        short_claim
            .amount()
            .checked_sub(Money::from_minor_units(1_000))?
    );
    assert_eq!(
        partial_item.ledger_source(),
        format!("sector_bourse.dividend-payment/{}", short_claim.claim_id())
    );

    assert_eq!(
        owner
            .record_payment_result(
                short_claim.claim_id(),
                Some("ledger-short-1".to_owned()),
                DividendPaymentStatusV1::PartiallyPaid,
                Money::from_minor_units(2_000),
                4,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );

    let paid_short = owner.record_payment_result(
        short_claim.claim_id(),
        Some("ledger-short-2".to_owned()),
        DividendPaymentStatusV1::Paid,
        partial_item
            .cumulative_paid_amount()
            .checked_add(partial_item.remaining_amount())?,
        4,
    )?;
    assert!(paid_short.action_paid());
    assert_eq!(
        owner
            .registry()
            .action("dividend-runtime-1")
            .ok_or("action is missing")?
            .status(),
        DividendActionStatusV1::Paid
    );
    let replay_paid = owner.record_payment_result(
        short_claim.claim_id(),
        Some("ledger-short-2".to_owned()),
        DividendPaymentStatusV1::Paid,
        short_claim.amount(),
        4,
    )?;
    assert_eq!(replay_paid.outcome(), DividendRuntimeOutcomeV1::Replayed);
    assert!(owner
        .prepare_payment_batch("dividend-runtime-1")?
        .items()
        .is_empty());
    Ok(())
}

#[test]
fn partial_payment_batch_uses_remaining_amount_and_ledger_delta(
) -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-partial-regression", "equity:partial", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    let frozen = owner.freeze_record_day(
        "dividend-partial-regression",
        2,
        &positions("equity:partial", &[("acct-partial", 100)]),
    )?;
    owner.advance_to(4)?;
    let claim = frozen.claims().first().ok_or("partial claim is missing")?;
    let initial = owner.prepare_payment_batch("dividend-partial-regression")?;
    assert_eq!(initial.items()[0].remaining_amount(), claim.amount());

    let partial_amount = Money::from_minor_units(1_000);
    let partial = owner.record_payment_result(
        claim.claim_id(),
        Some("ledger-partial-1".to_owned()),
        DividendPaymentStatusV1::PartiallyPaid,
        partial_amount,
        4,
    )?;
    assert_eq!(
        partial.receipt().previous_cumulative_paid_amount(),
        Money::zero()
    );
    assert_eq!(partial.receipt().cumulative_paid_amount(), partial_amount);
    assert_eq!(partial.receipt().payment_amount(), partial_amount);
    let partial_batch = owner.prepare_payment_batch("dividend-partial-regression")?;
    let partial_item = partial_batch
        .items()
        .first()
        .ok_or("partial item is missing")?;
    assert_eq!(partial_item.claim_amount(), claim.amount());
    assert_eq!(partial_item.cumulative_paid_amount(), partial_amount);
    assert_eq!(
        partial_item.remaining_amount(),
        claim.amount().checked_sub(partial_amount)?
    );
    assert_ne!(partial_batch.batch_hash(), initial.batch_hash());

    assert_eq!(
        owner
            .record_payment_result(
                claim.claim_id(),
                Some("ledger-partial-1".to_owned()),
                DividendPaymentStatusV1::PartiallyPaid,
                Money::from_minor_units(2_000),
                4,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );

    let final_receipt = owner.record_payment_result(
        claim.claim_id(),
        Some("ledger-partial-2".to_owned()),
        DividendPaymentStatusV1::Paid,
        partial_item
            .cumulative_paid_amount()
            .checked_add(partial_item.remaining_amount())?,
        4,
    )?;
    assert_eq!(
        final_receipt.receipt().previous_cumulative_paid_amount(),
        partial_amount
    );
    assert_eq!(
        final_receipt.receipt().payment_amount(),
        partial_item.remaining_amount()
    );
    assert_eq!(final_receipt.receipt().remaining_amount(), Money::zero());
    assert!(final_receipt.action_paid());
    assert!(owner
        .prepare_payment_batch("dividend-partial-regression")?
        .items()
        .is_empty());

    let replay = owner.record_payment_result(
        claim.claim_id(),
        Some("ledger-partial-2".to_owned()),
        DividendPaymentStatusV1::Paid,
        claim.amount(),
        4,
    )?;
    assert_eq!(replay.outcome(), DividendRuntimeOutcomeV1::Replayed);
    Ok(())
}

#[test]
fn record_day_boundary_and_ex_day_input_are_fail_closed() -> Result<(), Box<dyn std::error::Error>>
{
    let action = action("dividend-boundary", "equity:boundary", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-boundary",
        2,
        &positions("equity:boundary", &[("account", 10)]),
    )?;
    owner.advance_to(3)?;
    assert_eq!(
        owner
            .freeze_record_day(
                "dividend-boundary",
                2,
                &positions("equity:boundary", &[("late-account", 10)]),
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidDay)
    );
    assert_eq!(owner.registry().claims().len(), 1);
    Ok(())
}

#[test]
fn service_day_rejects_backward_and_unfrozen_record_day_passed(
) -> Result<(), Box<dyn std::error::Error>> {
    let first_action = action("dividend-time", "equity:time", 1)?;
    let mut owner = owner_with_action(first_action)?;
    owner.advance_to(2)?;
    assert_eq!(
        owner.advance_to(1).map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidDay)
    );
    let second = action("dividend-time-unfrozen", "equity:time-unfrozen", 1)?;
    owner.register_action(second)?;
    assert_eq!(
        owner.advance_to(5).map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidState)
    );
    Ok(())
}

#[test]
fn cancellation_is_allowed_before_record_day_and_conflicts_after_freezing(
) -> Result<(), Box<dyn std::error::Error>> {
    let first_action = action("dividend-cancel", "equity:cancel", 1)?;
    let mut owner = owner_with_action(first_action)?;
    let cancelled = owner.cancel_action("dividend-cancel", 1)?;
    assert_eq!(
        cancelled.action().status(),
        DividendActionStatusV1::Cancelled
    );
    assert_eq!(
        owner.cancel_action("dividend-cancel", 1)?.outcome(),
        DividendRuntimeOutcomeV1::Replayed
    );
    owner.advance_to(2)?;
    assert_eq!(
        owner
            .freeze_record_day(
                "dividend-cancel",
                2,
                &positions("equity:cancel", &[("acct", 1)]),
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidState)
    );

    let action = action("dividend-recorded-cancel", "equity:recorded-cancel", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-recorded-cancel",
        2,
        &positions("equity:recorded-cancel", &[("acct", 1)]),
    )?;
    assert_eq!(
        owner
            .cancel_action("dividend-recorded-cancel", 2)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidState)
    );
    Ok(())
}

#[test]
fn empty_action_and_empty_claim_set_can_be_paid_without_fake_claim(
) -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-empty", "equity:empty", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    let frozen = owner.freeze_record_day("dividend-empty", 2, &BTreeMap::new())?;
    assert!(frozen.claims().is_empty());
    assert!(frozen.receipt().claim_ids().is_empty());
    owner.advance_to(4)?;
    let batch = owner.prepare_payment_batch("dividend-empty")?;
    assert!(batch.items().is_empty());
    let paid = owner.mark_action_paid("dividend-empty", 4)?;
    assert_eq!(paid.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(paid.action().status(), DividendActionStatusV1::Paid);
    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    assert_eq!(decode_dividend_runtime_snapshot(&encoded)?, owner);
    Ok(())
}

#[test]
fn missing_ledger_identity_cannot_be_marked_paid() -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-missing-ledger", "equity:missing", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    let frozen = owner.freeze_record_day(
        "dividend-missing-ledger",
        2,
        &positions("equity:missing", &[("acct", 1)]),
    )?;
    owner.advance_to(4)?;
    let claim = frozen.claims().first().ok_or("claim is missing")?;
    assert_eq!(
        owner
            .record_payment_result(
                claim.claim_id(),
                None,
                DividendPaymentStatusV1::Paid,
                claim.amount(),
                4,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::MissingLedgerTransaction)
    );
    Ok(())
}

#[test]
fn snapshot_roundtrip_and_corruption_rejection() -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-snapshot", "equity:snapshot", 1)?;
    let mut owner = owner_with_action(action)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-snapshot",
        2,
        &positions("equity:snapshot", &[("acct", 10), ("short", -4)]),
    )?;
    owner.advance_to(4)?;
    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    assert_eq!(decode_dividend_runtime_snapshot(&encoded)?, owner);

    let mut old: serde_json::Value = serde_json::from_str(&encoded)?;
    old["schemaVersion"] = serde_json::Value::from(0);
    assert_eq!(
        decode_dividend_runtime_snapshot(&serde_json::to_string(&old)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::UnsupportedVersion)
    );

    let mut unknown: serde_json::Value = serde_json::from_str(&encoded)?;
    unknown["unexpected"] = serde_json::Value::Bool(true);
    assert_eq!(
        decode_dividend_runtime_snapshot(&serde_json::to_string(&unknown)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::NonCanonicalJson)
    );

    let mut tampered: serde_json::Value = serde_json::from_str(&encoded)?;
    tampered["stateHash"] = serde_json::Value::String("0".repeat(64));
    assert_eq!(
        decode_dividend_runtime_snapshot(&serde_json::to_string(&tampered)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::CorruptedSnapshot)
    );

    let mut duplicate: serde_json::Value = serde_json::from_str(&encoded)?;
    let duplicate_action = duplicate["actions"]
        .as_array()
        .and_then(|values| values.first())
        .cloned()
        .ok_or("action fixture is missing")?;
    duplicate["actions"]
        .as_array_mut()
        .ok_or("actions are not an array")?
        .push(duplicate_action);
    assert_eq!(
        decode_dividend_runtime_snapshot(&serde_json::to_string(&duplicate)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::CorruptedSnapshot)
    );
    Ok(())
}

#[test]
fn canonical_v1_snapshot_migrates_to_v2_with_empty_domain_claims(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut writer = CanonicalWriter::new("SXB_DIVIDEND_RUNTIME_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.text("legacy-v1-runtime")?;
    writer.optional_signed_long("serviceDay", Some(2))?;
    writer.optional_signed_long("lastRecordDay", None)?;
    writer.optional_signed_long("lastPaymentDay", None)?;
    let state_hash = writer.finish_hex();
    let legacy = format!(
        concat!(
            "{{\"schemaVersion\":1,\"runtimeId\":\"legacy-v1-runtime\",",
            "\"serviceDay\":2,\"lastRecordDay\":null,\"lastPaymentDay\":null,",
            "\"actions\":[],\"claims\":[],\"recordReceipts\":[],\"paymentReceipts\":[],",
            "\"stateHash\":\"{}\"}}"
        ),
        state_hash
    );
    let migrated = decode_dividend_runtime_snapshot(&legacy)?;
    assert_eq!(migrated.schema_version(), 2);
    assert_eq!(migrated.runtime_id(), "legacy-v1-runtime");
    assert_eq!(migrated.service_day(), Some(2));
    assert!(migrated.domain_claims().is_empty());
    assert_ne!(migrated.state_hash(), state_hash);
    let encoded = encode_dividend_runtime_snapshot(&migrated)?;
    assert!(encoded.contains("\"domainClaims\":[]"));
    assert_eq!(decode_dividend_runtime_snapshot(&encoded)?, migrated);

    let malformed = legacy.replacen(
        "\"paymentReceipts\":[]",
        "\"paymentReceipts\":[],\"domainClaims\":[]",
        1,
    );
    assert_eq!(
        decode_dividend_runtime_snapshot(&malformed).map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::NonCanonicalJson)
    );
    Ok(())
}

#[test]
fn canonical_v1_snapshot_with_claims_synthesizes_explicit_domain_ownership(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = owner_with_action(action("dividend-v1-claim", "equity:v1", 1)?)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-v1-claim",
        2,
        &positions("equity:v1", &[("acct-v1", 10)]),
    )?;
    let encoded_v2 = encode_dividend_runtime_snapshot(&owner)?;

    let mut writer = CanonicalWriter::new("SXB_DIVIDEND_RUNTIME_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.text(owner.runtime_id())?;
    writer.optional_signed_long(
        "serviceDay",
        owner.service_day().map(i64::try_from).transpose()?,
    )?;
    writer.optional_signed_long(
        "lastRecordDay",
        owner.last_record_day().map(i64::try_from).transpose()?,
    )?;
    writer.optional_signed_long(
        "lastPaymentDay",
        owner.last_payment_day().map(i64::try_from).transpose()?,
    )?;
    for (action_id, action) in owner.registry().actions() {
        writer.text(action_id)?;
        writer.text(action.action_hash())?;
        writer.text(action.status().persisted_name())?;
    }
    for (claim_id, claim) in owner.registry().claims() {
        writer.text(claim_id)?;
        writer.text(claim.claim_hash())?;
    }
    for (action_id, receipt) in owner.registry().actions().keys().map(|id| {
        (
            id,
            owner.record_receipt(id).ok_or("record receipt is missing"),
        )
    }) {
        let receipt = receipt?;
        writer.text(action_id)?;
        writer.text(receipt.receipt_hash())?;
    }
    let legacy_state_hash = writer.finish_hex();
    let legacy_schema = encoded_v2.replacen("\"schemaVersion\":2", "\"schemaVersion\":1", 1);
    let domain_start = legacy_schema
        .find(",\"domainClaims\":[")
        .ok_or("v2 snapshot is missing domainClaims")?;
    let state_start = legacy_schema
        .find(",\"stateHash\":")
        .ok_or("v2 snapshot is missing stateHash")?;
    let without_domains = format!(
        "{}{}",
        &legacy_schema[..domain_start],
        &legacy_schema[state_start..]
    );
    let legacy = without_domains.replacen(owner.state_hash(), &legacy_state_hash, 1);
    assert!(!legacy.contains("domainClaims"));
    let migrated = decode_dividend_runtime_snapshot(&legacy)?;
    assert_eq!(migrated, owner);
    assert_eq!(migrated.domain_claims().len(), 1);
    assert_eq!(
        migrated
            .domain_claim("acct-v1", "equity:v1", 0)
            .ok_or("migrated explicit domain claim is missing")?
            .domain(),
        DividendIncomeDomainKindV1::ExplicitDividend
    );
    Ok(())
}

#[test]
fn registration_conflict_is_rejected_without_mutating_registry(
) -> Result<(), Box<dyn std::error::Error>> {
    let action = action("dividend-conflict", "equity:conflict", 1)?;
    let mut owner = owner_with_action(action)?;
    let conflicting = action_with_amount("dividend-conflict", "equity:conflict", 9)?;
    assert_eq!(
        owner
            .register_action(conflicting)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(owner.registry().actions().len(), 1);
    Ok(())
}

#[test]
fn snapshot_rejects_cross_action_and_duplicate_claim_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let first = action("dividend-cross-a", "equity:cross-a", 1)?;
    let second = action("dividend-cross-b", "equity:cross-b", 1)?;
    let mut owner = DividendRuntimeOwnerV1::new("dividend-runtime-cross".to_owned())?;
    owner.register_action(first)?;
    owner.register_action(second)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-cross-a",
        2,
        &positions("equity:cross-a", &[("acct-cross", 10)]),
    )?;
    let encoded = encode_dividend_runtime_snapshot(&owner)?;

    let mut cross: serde_json::Value = serde_json::from_str(&encoded)?;
    cross["claims"][0]["actionId"] = serde_json::Value::String("dividend-cross-b".to_owned());
    assert!(decode_dividend_runtime_snapshot(&serde_json::to_string(&cross)?).is_err());

    let mut duplicate: serde_json::Value = serde_json::from_str(&encoded)?;
    let claim = duplicate["claims"]
        .as_array()
        .and_then(|values| values.first())
        .cloned()
        .ok_or("claim fixture is missing")?;
    duplicate["claims"]
        .as_array_mut()
        .ok_or("claims are not an array")?
        .push(claim);
    assert_eq!(
        decode_dividend_runtime_snapshot(&serde_json::to_string(&duplicate)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::CorruptedSnapshot)
    );
    Ok(())
}

#[test]
fn rekey_company_catalog_rebuilds_dividend_claims_receipts_and_payment_identities(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = owner_with_action(action("dividend-rekey", "equity:legacy", 1)?)?;
    owner.advance_to(2)?;
    let frozen = owner.freeze_record_day(
        "dividend-rekey",
        2,
        &positions("equity:legacy", &[("acct-long", 100), ("acct-short", -40)]),
    )?;
    let legacy_long_claim = frozen
        .claims()
        .iter()
        .find(|claim| claim.account_id() == "acct-long")
        .ok_or("long claim is missing")?
        .clone();
    let legacy_short_claim = frozen
        .claims()
        .iter()
        .find(|claim| claim.account_id() == "acct-short")
        .ok_or("short claim is missing")?
        .clone();
    owner.advance_to(4)?;
    let legacy_batch = owner.prepare_payment_batch("dividend-rekey")?;
    let legacy_long_item = legacy_batch
        .items()
        .iter()
        .find(|item| item.account_id() == "acct-long")
        .ok_or("long payment item is missing")?;
    let legacy_short_item = legacy_batch
        .items()
        .iter()
        .find(|item| item.account_id() == "acct-short")
        .ok_or("short payment item is missing")?;
    let legacy_long_item_identity = legacy_long_item.identity_hash()?;
    let legacy_short_item_identity = legacy_short_item.identity_hash()?;
    assert_eq!(legacy_long_item.identity_hash()?, legacy_long_item_identity);

    owner.record_payment_result(
        legacy_long_claim.claim_id(),
        Some(format!("dividend-payment-item-{legacy_long_item_identity}")),
        DividendPaymentStatusV1::Paid,
        legacy_long_item.remaining_amount(),
        4,
    )?;
    owner.record_payment_result(
        legacy_short_claim.claim_id(),
        Some(format!(
            "dividend-payment-item-{legacy_short_item_identity}"
        )),
        DividendPaymentStatusV1::PartiallyPaid,
        Money::from_whole_credits(10)?,
        4,
    )?;
    let legacy_encoded = encode_dividend_runtime_snapshot(&owner)?;
    assert_eq!(decode_dividend_runtime_snapshot(&legacy_encoded)?, owner);

    let company_ids = BTreeMap::from([(
        "company-dividend-test".to_owned(),
        "company.portable.test".to_owned(),
    )]);
    let instrument_ids =
        BTreeMap::from([("equity:legacy".to_owned(), "eq.portable.test".to_owned())]);
    let rekeyed = owner.rekey_company_catalog(&company_ids, &instrument_ids)?;
    assert_eq!(
        encode_dividend_runtime_snapshot(&owner)?,
        legacy_encoded,
        "source dividend runtime must remain unchanged"
    );

    let migrated = rekeyed.owner();
    assert_eq!(migrated.domain_claims().len(), 2);
    let migrated_domain = migrated
        .domain_claim("acct-long", "eq.portable.test", 0)
        .ok_or("migrated explicit domain claim is missing")?;
    assert_eq!(
        migrated_domain.domain(),
        DividendIncomeDomainKindV1::ExplicitDividend
    );
    assert_eq!(migrated_domain.owner_id(), "dividend-rekey");
    let migrated_action = migrated
        .registry()
        .action("dividend-rekey")
        .ok_or("migrated action is missing")?;
    let legacy_action = owner
        .registry()
        .action("dividend-rekey")
        .ok_or("legacy action is missing")?;
    assert_eq!(migrated_action.company_id(), "company.portable.test");
    assert_eq!(migrated_action.instrument_id(), "eq.portable.test");
    assert_eq!(
        migrated_action.amount_per_share(),
        legacy_action.amount_per_share()
    );
    assert_ne!(migrated_action.action_hash(), legacy_action.action_hash());

    let migrated_long_id = rekeyed
        .claim_ids()
        .get(legacy_long_claim.claim_id())
        .ok_or("long claim mapping is missing")?;
    let migrated_short_id = rekeyed
        .claim_ids()
        .get(legacy_short_claim.claim_id())
        .ok_or("short claim mapping is missing")?;
    assert_ne!(migrated_long_id, legacy_long_claim.claim_id());
    assert_ne!(migrated_short_id, legacy_short_claim.claim_id());
    let migrated_long_claim = migrated
        .registry()
        .claim(migrated_long_id)
        .ok_or("migrated long claim is missing")?;
    assert_eq!(migrated_long_claim.instrument_id(), "eq.portable.test");
    assert_eq!(
        migrated_long_claim.quantity_units(),
        legacy_long_claim.quantity_units()
    );
    assert_eq!(migrated_long_claim.amount(), legacy_long_claim.amount());
    assert_ne!(
        migrated_long_claim.claim_hash(),
        legacy_long_claim.claim_hash()
    );

    let legacy_record_receipt = owner
        .record_receipt("dividend-rekey")
        .ok_or("legacy record receipt is missing")?;
    let migrated_record_receipt = migrated
        .record_receipt("dividend-rekey")
        .ok_or("migrated record receipt is missing")?;
    assert_eq!(
        migrated_record_receipt.claim_ids(),
        &[migrated_long_id.clone(), migrated_short_id.clone()]
    );
    assert_ne!(
        migrated_record_receipt.input_hash(),
        legacy_record_receipt.input_hash()
    );

    let migrated_long_item_identity = rekeyed
        .payment_item_identities()
        .get(&legacy_long_item_identity)
        .ok_or("long payment item mapping is missing")?;
    let migrated_short_item_identity = rekeyed
        .payment_item_identities()
        .get(&legacy_short_item_identity)
        .ok_or("short payment item mapping is missing")?;
    let migrated_long_receipt = migrated
        .payment_receipt(migrated_long_id)
        .ok_or("migrated long payment receipt is missing")?;
    let migrated_short_receipt = migrated
        .payment_receipt(migrated_short_id)
        .ok_or("migrated short payment receipt is missing")?;
    assert_eq!(
        migrated_long_receipt.status(),
        DividendPaymentStatusV1::Paid
    );
    assert_eq!(
        migrated_long_receipt.ledger_transaction_id(),
        Some(format!("dividend-payment-item-{migrated_long_item_identity}").as_str())
    );
    assert_eq!(
        migrated_short_receipt.status(),
        DividendPaymentStatusV1::PartiallyPaid
    );
    assert_eq!(
        migrated_short_receipt.ledger_transaction_id(),
        Some(format!("dividend-payment-item-{migrated_short_item_identity}").as_str())
    );
    let migrated_batch = migrated.prepare_payment_batch("dividend-rekey")?;
    assert_eq!(migrated_batch.items().len(), 1);
    assert_eq!(migrated_batch.items()[0].account_id(), "acct-short");
    assert_eq!(migrated_batch.items()[0].claim_id(), migrated_short_id);
    assert_eq!(
        migrated_batch.items()[0].instrument_id(),
        "eq.portable.test"
    );
    assert_ne!(
        migrated_batch.items()[0].identity_hash()?,
        *migrated_short_item_identity,
        "a partial payment advances the next batch item's cumulative paid identity"
    );

    let migrated_encoded = encode_dividend_runtime_snapshot(migrated)?;
    assert_eq!(
        decode_dividend_runtime_snapshot(&migrated_encoded)?,
        *migrated
    );
    assert!(owner
        .rekey_company_catalog(&BTreeMap::new(), &instrument_ids)
        .is_err());
    assert!(owner
        .rekey_company_catalog(&company_ids, &BTreeMap::new())
        .is_err());
    Ok(())
}

#[test]
fn calendar_resolution_attributes_month_close_and_explicit_payment_periods(
) -> Result<(), Box<dyn std::error::Error>> {
    assert_eq!(resolve_monthly_report_period(0, false)?.period(), 0);
    assert!(!resolve_monthly_report_period(0, false)?.closes_month());
    assert_eq!(resolve_monthly_report_period(29, false)?.period(), 0);
    assert!(!resolve_monthly_report_period(29, false)?.closes_month());
    assert_eq!(resolve_monthly_report_period(30, false)?.period(), 1);
    assert!(!resolve_monthly_report_period(30, false)?.closes_month());
    assert_eq!(resolve_monthly_report_period(31, false)?.period(), 1);
    assert!(!resolve_monthly_report_period(31, false)?.closes_month());
    assert_eq!(resolve_monthly_report_period(60, false)?.period(), 2);
    assert!(!resolve_monthly_report_period(60, false)?.closes_month());
    assert_eq!(resolve_monthly_report_period(30, true)?.period(), 0);
    assert!(resolve_monthly_report_period(30, true)?.closes_month());
    assert_eq!(resolve_monthly_report_period(31, true)?.period(), 0);
    assert!(resolve_monthly_report_period(31, true)?.closes_month());
    assert_eq!(resolve_monthly_report_period(60, true)?.period(), 1);
    assert!(resolve_monthly_report_period(60, true)?.closes_month());
    assert_eq!(resolve_monthly_report_period(360, true)?.period(), 11);
    assert!(resolve_monthly_report_period(360, true)?.closes_month());
    assert!(resolve_monthly_report_period(29, true).is_err());
    assert_eq!(explicit_dividend_period(29)?, 0);
    assert_eq!(explicit_dividend_period(30)?, 1);
    assert_eq!(
        resolve_monthly_report_period(i64::MAX as u64 + 1, false).map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidDay)
    );
    Ok(())
}

#[test]
fn monthly_report_claims_are_idempotent_atomic_and_reject_payload_changes(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = DividendRuntimeOwnerV1::new("monthly-domain-runtime".to_owned())?;
    let lines = vec![
        monthly_line("equity:long", 100, 10_000_000, 100_000, false)?,
        monthly_line("equity:short", -40, 8_000_000, 32_000, true)?,
    ];
    assert_eq!(
        owner
            .claim_monthly_report_period(
                "acct",
                31,
                false,
                "monthly-dividend-value-yield-v1",
                &lines,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::InvalidDay)
    );
    let applied = owner.claim_monthly_report_period(
        "acct",
        30,
        true,
        "monthly-dividend-value-yield-v1",
        &lines,
    )?;
    assert_eq!(applied.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(applied.period(), 0);
    assert_eq!(applied.reporting_day(), 30);
    assert_eq!(owner.domain_claims().len(), 2);
    let long_claim = owner
        .domain_claim("acct", "equity:long", 0)
        .ok_or("long monthly domain claim is missing")?;
    assert_eq!(
        long_claim.domain(),
        DividendIncomeDomainKindV1::MonthlyReport
    );
    assert_eq!(
        long_claim.owner_id(),
        MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1
    );
    assert_eq!(long_claim.record_day(), 30);
    assert_eq!(long_claim.pay_day(), 30);

    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    assert_eq!(decode_dividend_runtime_snapshot(&encoded)?, owner);
    let replay = owner.claim_monthly_report_period(
        "acct",
        30,
        true,
        "monthly-dividend-value-yield-v1",
        &lines,
    )?;
    assert_eq!(replay.outcome(), DividendRuntimeOutcomeV1::Replayed);
    assert_eq!(encode_dividend_runtime_snapshot(&owner)?, encoded);

    let original = owner.clone();
    let changed = vec![
        monthly_line("equity:long", 101, 10_000_000, 101_000, false)?,
        monthly_line("equity:short", -40, 8_000_000, 32_000, true)?,
    ];
    assert_eq!(
        owner
            .claim_monthly_report_period(
                "acct",
                30,
                true,
                "monthly-dividend-value-yield-v1",
                &changed,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(owner, original);

    let next_month = owner.claim_monthly_report_period(
        "acct",
        60,
        true,
        "monthly-dividend-value-yield-v1",
        &changed,
    )?;
    assert_eq!(next_month.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(next_month.period(), 1);
    assert_eq!(owner.domain_claims().len(), 4);
    let other_account = owner.claim_monthly_report_period(
        "other-account",
        30,
        true,
        "monthly-dividend-value-yield-v1",
        &[monthly_line("equity:long", 50, 10_000_000, 50_000, false)?],
    )?;
    assert_eq!(other_account.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(owner.domain_claims().len(), 5);

    let mut delayed_boundary = DividendRuntimeOwnerV1::new("delayed-boundary".to_owned())?;
    let delayed = delayed_boundary.claim_monthly_report_period(
        "acct",
        31,
        true,
        "monthly-dividend-value-yield-v1",
        &lines,
    )?;
    assert_eq!(delayed.period(), 0);
    assert_eq!(delayed.reporting_day(), 31);
    assert_eq!(
        delayed_boundary
            .domain_claim("acct", "equity:long", 0)
            .ok_or("delayed monthly domain claim is missing")?
            .record_day(),
        31
    );
    assert_eq!(
        decode_dividend_runtime_snapshot(&encode_dividend_runtime_snapshot(&delayed_boundary)?)?,
        delayed_boundary
    );
    Ok(())
}

#[test]
fn explicit_and_monthly_domains_conflict_without_partial_freeze_or_registration(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut explicit_owner = owner_with_action(action("dividend-domain-a", "equity:shared", 1)?)?;
    explicit_owner.advance_to(2)?;
    let frozen = explicit_owner.freeze_record_day(
        "dividend-domain-a",
        2,
        &positions("equity:shared", &[("acct", 100), ("zero", 0)]),
    )?;
    assert_eq!(frozen.outcome(), DividendRuntimeOutcomeV1::Applied);
    assert_eq!(explicit_owner.domain_claims().len(), 1);
    let replayed = explicit_owner.freeze_record_day(
        "dividend-domain-a",
        2,
        &positions("equity:shared", &[("acct", 100), ("zero", 0)]),
    )?;
    assert_eq!(replayed.outcome(), DividendRuntimeOutcomeV1::Replayed);

    explicit_owner.register_action(action("dividend-domain-b", "equity:shared", 2)?)?;
    let after_registration = explicit_owner.clone();
    assert_eq!(
        explicit_owner
            .freeze_record_day(
                "dividend-domain-b",
                2,
                &positions("equity:shared", &[("acct", 100)]),
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(explicit_owner, after_registration);
    assert_eq!(explicit_owner.domain_claims().len(), 1);

    let monthly_lines = vec![monthly_line(
        "equity:shared",
        100,
        10_000_000,
        100_000,
        false,
    )?];
    let mut monthly_after_explicit = explicit_owner.clone();
    let before_monthly = monthly_after_explicit.clone();
    assert_eq!(
        monthly_after_explicit
            .claim_monthly_report_period(
                "acct",
                30,
                true,
                "monthly-dividend-value-yield-v1",
                &monthly_lines,
            )
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(monthly_after_explicit, before_monthly);

    let mut monthly_owner = DividendRuntimeOwnerV1::new("monthly-before-explicit".to_owned())?;
    monthly_owner.claim_monthly_report_period(
        "acct",
        30,
        true,
        "monthly-dividend-value-yield-v1",
        &monthly_lines,
    )?;
    let before_register = monthly_owner.clone();
    assert_eq!(
        monthly_owner
            .register_action(action("dividend-domain-c", "equity:shared", 1)?)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(monthly_owner, before_register);
    let spanning_action = DividendActionV1::new(
        "dividend-spanning-payment".to_owned(),
        "company-dividend-test".to_owned(),
        "equity:shared".to_owned(),
        0,
        29,
        30,
        60,
        Money::from_whole_credits(1)?,
    )?;
    assert_eq!(
        monthly_owner
            .register_action(spanning_action)
            .map_err(|error| error.code()),
        Err(DividendRuntimeErrorCodeV1::Conflict)
    );
    assert_eq!(monthly_owner, before_register);

    let mut cross_period = DividendRuntimeOwnerV1::new("cross-period-runtime".to_owned())?;
    cross_period.advance_to(30)?;
    cross_period.claim_monthly_report_period(
        "acct",
        30,
        true,
        "monthly-dividend-value-yield-v1",
        &monthly_lines,
    )?;
    let future_payment = DividendActionV1::new(
        "dividend-next-period".to_owned(),
        "company-dividend-test".to_owned(),
        "equity:shared".to_owned(),
        30,
        30,
        31,
        60,
        Money::from_whole_credits(1)?,
    )?;
    cross_period.register_action(future_payment)?;
    cross_period.freeze_record_day(
        "dividend-next-period",
        30,
        &positions("equity:shared", &[("acct", 100)]),
    )?;
    assert_eq!(
        cross_period
            .domain_claim("acct", "equity:shared", 1)
            .ok_or("cross-period explicit domain claim is missing")?
            .domain(),
        DividendIncomeDomainKindV1::ExplicitDividend
    );
    assert_eq!(
        cross_period
            .domain_claim("acct", "equity:shared", 0)
            .ok_or("monthly domain claim is missing")?
            .domain(),
        DividendIncomeDomainKindV1::MonthlyReport
    );
    Ok(())
}

fn owner_with_action(
    action: DividendActionV1,
) -> Result<DividendRuntimeOwnerV1, Box<dyn std::error::Error>> {
    let mut owner = DividendRuntimeOwnerV1::new("dividend-runtime-test".to_owned())?;
    owner.register_action(action)?;
    owner.advance_to(1)?;
    Ok(owner)
}

fn action(
    action_id: &str,
    instrument_id: &str,
    amount_per_share: i64,
) -> Result<DividendActionV1, Box<dyn std::error::Error>> {
    action_with_amount(action_id, instrument_id, amount_per_share)
}

fn action_with_amount(
    action_id: &str,
    instrument_id: &str,
    amount_per_share: i64,
) -> Result<DividendActionV1, Box<dyn std::error::Error>> {
    Ok(DividendActionV1::new(
        action_id.to_owned(),
        "company-dividend-test".to_owned(),
        instrument_id.to_owned(),
        1,
        2,
        3,
        4,
        Money::from_whole_credits(amount_per_share)?,
    )?)
}

fn positions(instrument_id: &str, values: &[(&str, i64)]) -> DividendPositionSnapshotV1 {
    let mut accounts = BTreeMap::new();
    for (account, units) in values {
        accounts.insert((*account).to_owned(), *units);
    }
    let mut positions = BTreeMap::new();
    positions.insert(instrument_id.to_owned(), accounts);
    positions
}

fn monthly_line(
    instrument_id: &str,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
) -> Result<DividendMonthlyReportClaimLineV1, Box<dyn std::error::Error>> {
    Ok(DividendMonthlyReportClaimLineV1::new(
        instrument_id.to_owned(),
        signed_units,
        clean_mark_raw,
        amount_minor_units,
        payable,
    )?)
}
