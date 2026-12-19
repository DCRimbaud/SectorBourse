//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/tests/corporate_state_parts.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   验证 COMPANIES/CORPORATE 键、owner 解码 settlement fixture、多对象排序、失败状态绑定、legacy/empty 边界和篡改拒绝。
//!
//! 边界与不变量：
//!   settlement child 只能由 sxb-settlement 构造器或解码器产生，测试不得手写伪造结构。
//!
//! 已知风险：
//!   必须覆盖 command hash、悬空 batch/cashflow/queue、跨公司和状态历史缺失。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
//! COMPANIES 与 CORPORATE StateStore owner part 的外部测试。

use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeSet;
use sxb_corporate::{
    CompaniesStatePartV1, CompanyAggregationKindV1, CompanyIdentityV1, CompanyLifecycleBlockerV1,
    CompanyLifecycleEventV1, CompanyLifecycleReasonCodeV1, CompanyLifecycleSnapshotV1,
    CompanyLifecycleStateV1, CompanyMarketObservationV1, CompanyMarketOwnership,
    CompanyMarketVisibility, CorporateOwnerPartSetV1, CorporateStatePartKeyV1,
    CorporateStatePartV1, HistoryMaturity, InstrumentLifecycle, MarketExistence,
    ObservationQuality, OwnershipReview,
};
use sxb_settlement::{
    decode_termination_settlement_result, decode_termination_store_snapshot,
    encode_termination_event_snapshot, encode_termination_settlement_result,
    encode_termination_store_snapshot, CompanyTerminationEventV1, TerminationEventSnapshotV1,
    TerminationKindV1, TerminationSettlementCommandV1, TerminationSettlementReasonCodeV1,
    TerminationSettlementResultV1, TerminationSettlementStatusV1,
    TerminationStoreSettlementEntryV1, TerminationStoreSnapshotV1,
};
use sxb_types::{GenerationId, Money, RatePpm};

const STORE_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
const MULTI_STORE_JSON: &str =
    include_str!("../../../fixtures/company/corporate-store-multi-v1.json");
const COMPANY_STATE_HASH: &str = "16f5b53c31e50f7d7e92654587361a162dcf8e5f8c4db2d487041e8496225142";
const COMPANY_ID: &str = "d3d2c5b2128e262ad9d68d26341e8023f4e9aa30490ab09675a5fd651423c2d5";
const EVENT_HASH: &str = "f0403c7dd0c4d777919f46fde3bcc2e07766468a4ed28fce97b6aff3c3c2af59";
const FEE_POLICY_HASH: &str = "ff27449957edadf34cf24f60f916299e179824889aee3d43067139f28b76983c";

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000001")?)
}

fn company_state(
    lifecycle: InstrumentLifecycle,
    lifecycle_version: u64,
    blockers: Vec<CompanyLifecycleBlockerV1>,
) -> Result<CompanyLifecycleStateV1, Box<dyn std::error::Error>> {
    let identity = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        "faction-dynamic".to_owned(),
        "sector-dynamic".to_owned(),
        None,
        0,
        "company.dynamic".to_owned(),
    )?;
    let observation = CompanyMarketObservationV1::new(
        "market-dynamic".to_owned(),
        "market-instance-dynamic".to_owned(),
        "a".repeat(64),
        Some("faction-dynamic".to_owned()),
        CompanyMarketOwnership::Npc,
        CompanyMarketVisibility::Visible,
        "sector-dynamic".to_owned(),
        true,
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        true,
        true,
        0,
        false,
    )?;
    Ok(CompanyLifecycleStateV1::new(
        identity,
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::Mature,
        OwnershipReview::None,
        lifecycle,
        false,
        lifecycle_version,
        2,
        2,
        0,
        0,
        0,
        0,
        10,
        Some("b".repeat(64)),
        "c".repeat(64),
        "d".repeat(64),
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        vec!["market-dynamic".to_owned()],
        vec![observation],
        Vec::new(),
        blockers,
        "e".repeat(64),
    )?)
}

fn company_snapshot() -> Result<CompanyLifecycleSnapshotV1, Box<dyn std::error::Error>> {
    let state = company_state(InstrumentLifecycle::DelistPending, 2, Vec::new())?;
    Ok(CompanyLifecycleSnapshotV1::new(
        vec![state],
        Vec::new(),
        Vec::new(),
        -1,
    )?)
}

fn company_history_snapshot() -> Result<CompanyLifecycleSnapshotV1, Box<dyn std::error::Error>> {
    let before = company_state(InstrumentLifecycle::DelistPending, 2, Vec::new())?;
    let after = company_state(
        InstrumentLifecycle::Settled,
        3,
        vec![CompanyLifecycleBlockerV1::Settled],
    )?;
    let event = CompanyLifecycleEventV1::new(
        "company-history-event".to_owned(),
        "company-history-event-key".to_owned(),
        before.identity().company_id().to_owned(),
        Some(before.clone()),
        after.clone(),
        12,
        "f".repeat(64),
        CompanyLifecycleReasonCodeV1::InstrumentSettled,
        "e".repeat(64),
    )?;
    Ok(CompanyLifecycleSnapshotV1::new(
        vec![after],
        vec![event],
        Vec::new(),
        -1,
    )?)
}

fn company_snapshot_with_other_company(
) -> Result<CompanyLifecycleSnapshotV1, Box<dyn std::error::Error>> {
    let original = company_snapshot()?;
    let identity = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        "faction-other".to_owned(),
        "sector-other".to_owned(),
        None,
        0,
        "company.other".to_owned(),
    )?;
    let observation = CompanyMarketObservationV1::new(
        "market-other".to_owned(),
        "market-instance-other".to_owned(),
        "f".repeat(64),
        Some("faction-other".to_owned()),
        CompanyMarketOwnership::Npc,
        CompanyMarketVisibility::Visible,
        "sector-other".to_owned(),
        true,
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        true,
        true,
        0,
        false,
    )?;
    let other = CompanyLifecycleStateV1::new(
        identity,
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::Mature,
        OwnershipReview::None,
        InstrumentLifecycle::DelistPending,
        false,
        2,
        2,
        2,
        0,
        0,
        0,
        0,
        10,
        Some("b".repeat(64)),
        "c".repeat(64),
        "d".repeat(64),
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        vec!["market-other".to_owned()],
        vec![observation],
        Vec::new(),
        Vec::new(),
        "e".repeat(64),
    )?;
    Ok(CompanyLifecycleSnapshotV1::new(
        vec![original.states()[0].clone(), other],
        Vec::new(),
        Vec::new(),
        -1,
    )?)
}

fn termination_events() -> Result<TerminationEventSnapshotV1, Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let state = companies
        .states()
        .first()
        .ok_or("typed company fixture has no state")?;
    let unsigned = CompanyTerminationEventV1::new(
        "termination-a".to_owned(),
        "termination-a-key".to_owned(),
        state.identity().company_id().to_owned(),
        "equity:a".to_owned(),
        TerminationKindV1::StockDelist,
        10,
        state.state_hash().to_owned(),
        "1".repeat(64),
        FEE_POLICY_HASH.to_owned(),
        Money::from_minor_units(100_000),
        "0".repeat(64),
    )?;
    let event_hash = unsigned.recompute_event_hash()?;
    let event = CompanyTerminationEventV1::new(
        unsigned.event_id().to_owned(),
        unsigned.idempotency_key().to_owned(),
        unsigned.company_id().to_owned(),
        unsigned.instrument_id().to_owned(),
        unsigned.kind(),
        unsigned.game_day(),
        unsigned.company_state_hash().to_owned(),
        unsigned.source_evidence_hash().to_owned(),
        unsigned.fee_policy_hash().to_owned(),
        unsigned.termination_fee(),
        event_hash,
    )?;
    Ok(TerminationEventSnapshotV1::new(vec![event])?)
}

fn settlement_store() -> Result<TerminationStoreSnapshotV1, Box<dyn std::error::Error>> {
    Ok(decode_termination_store_snapshot(
        STORE_JSON.trim_end_matches(['\r', '\n']),
    )?)
}

fn multi_settlement_store() -> Result<TerminationStoreSnapshotV1, Box<dyn std::error::Error>> {
    Ok(decode_termination_store_snapshot(
        MULTI_STORE_JSON.trim_end_matches(['\r', '\n']),
    )?)
}

fn owner_set() -> Result<CorporateOwnerPartSetV1, Box<dyn std::error::Error>> {
    Ok(CorporateOwnerPartSetV1::new(
        generation()?,
        &company_snapshot()?,
        &termination_events()?,
        &settlement_store()?,
    )?)
}

fn multi_owner_set() -> Result<CorporateOwnerPartSetV1, Box<dyn std::error::Error>> {
    Ok(CorporateOwnerPartSetV1::new(
        generation()?,
        &company_snapshot()?,
        &termination_events()?,
        &multi_settlement_store()?,
    )?)
}

#[derive(Serialize)]
struct UntrustedCorporateEnvelope<'a> {
    schema_version: u32,
    canonical_encoding_version: u32,
    termination_events: &'a str,
    termination_store: &'a str,
    state_hash: String,
}

fn untrusted_envelope(
    termination_events: &str,
    termination_store: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    Ok(serde_json::to_string(&UntrustedCorporateEnvelope {
        schema_version: 1,
        canonical_encoding_version: 1,
        termination_events,
        termination_store,
        state_hash: "0".repeat(64),
    })?)
}

fn mutate_settlement_entry(
    command_edit: impl FnOnce(&mut Value),
    result_edit: impl FnOnce(&mut Value),
) -> Result<String, Box<dyn std::error::Error>> {
    let mut root: Value = serde_json::from_str(STORE_JSON.trim_end_matches(['\r', '\n']))?;
    let entries = root["settlement_entries"]
        .as_array_mut()
        .ok_or("settlement_entries is not an array")?;
    let mut entry: Value = serde_json::from_str(
        entries
            .first()
            .and_then(Value::as_str)
            .ok_or("settlement entry is not a string")?,
    )?;
    let mut command: Value =
        serde_json::from_str(entry["command"].as_str().ok_or("command is not a string")?)?;
    let mut result: Value =
        serde_json::from_str(entry["result"].as_str().ok_or("result is not a string")?)?;
    command_edit(&mut command);
    result_edit(&mut result);
    entry["command"] = Value::String(serde_json::to_string(&command)?);
    entry["result"] = Value::String(serde_json::to_string(&result)?);
    entries[0] = Value::String(serde_json::to_string(&entry)?);
    Ok(serde_json::to_string(&root)?)
}

fn replace_named_settlement_result(
    source: &str,
    command_key: &str,
    replacement: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    let mut root: Value = serde_json::from_str(source)?;
    let entries = root["settlement_entries"]
        .as_array_mut()
        .ok_or("settlement_entries is not an array")?;
    for entry_text in entries.iter_mut() {
        let mut entry: Value = serde_json::from_str(
            entry_text
                .as_str()
                .ok_or("settlement entry is not a string")?,
        )?;
        let command: Value =
            serde_json::from_str(entry["command"].as_str().ok_or("command is not a string")?)?;
        if command["idempotency_key"].as_str() != Some(command_key) {
            continue;
        }
        entry["result"] = Value::String(replacement.to_owned());
        *entry_text = Value::String(serde_json::to_string(&entry)?);
        return Ok(serde_json::to_string(&root)?);
    }
    Err(format!("settlement command not found: {command_key}").into())
}

fn named_result_source(
    source: &str,
    command_key: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    let root: Value = serde_json::from_str(source)?;
    for entry_text in root["settlement_entries"]
        .as_array()
        .ok_or("settlement_entries is not an array")?
    {
        let entry: Value = serde_json::from_str(
            entry_text
                .as_str()
                .ok_or("settlement entry is not a string")?,
        )?;
        let command: Value =
            serde_json::from_str(entry["command"].as_str().ok_or("command is not a string")?)?;
        if command["idempotency_key"].as_str() == Some(command_key) {
            return Ok(entry["result"]
                .as_str()
                .ok_or("result is not a string")?
                .to_owned());
        }
    }
    Err(format!("settlement command not found: {command_key}").into())
}

fn duplicate_first_child(source: &str, field: &str) -> Result<String, Box<dyn std::error::Error>> {
    let mut root: Value = serde_json::from_str(source)?;
    let values = root[field]
        .as_array_mut()
        .ok_or_else(|| format!("{field} is not an array"))?;
    let first = values
        .first()
        .cloned()
        .ok_or_else(|| format!("{field} is empty"))?;
    values.push(first);
    Ok(serde_json::to_string(&root)?)
}

#[test]
fn owner_parts_use_java_keys_and_owner_decoded_settlement_fixture(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    assert_eq!(companies.states()[0].identity().company_id(), COMPANY_ID);
    assert_eq!(companies.states()[0].state_hash(), COMPANY_STATE_HASH);
    let events = termination_events()?;
    assert_eq!(events.events()[0].event_hash(), EVENT_HASH);
    let store = settlement_store()?;
    assert_eq!(
        store.settlement_entries()[0].command().company_id(),
        COMPANY_ID
    );

    let set = CorporateOwnerPartSetV1::new(generation()?, &companies, &events, &store)?;
    assert_eq!(
        set.companies().part_key(),
        "sector_bourse.gen.0000000001.companies"
    );
    assert_eq!(
        set.corporate().part_key(),
        "sector_bourse.gen.0000000001.corporate"
    );
    let parts = set.to_state_store_parts();
    assert_eq!(parts.len(), 2);
    assert_eq!(
        CorporateOwnerPartSetV1::from_state_store(generation()?, &parts)?,
        set
    );
    Ok(())
}

#[test]
fn multi_object_store_preserves_accounts_sorting_and_reference_counts(
) -> Result<(), Box<dyn std::error::Error>> {
    let store = multi_settlement_store()?;
    assert_eq!(store.quotes().len(), 2);
    assert_eq!(store.queues().len(), 2);
    assert_eq!(store.batches().len(), 2);
    assert_eq!(store.cashflows().len(), 2);
    assert_eq!(store.settlement_entries().len(), 6);
    assert_eq!(
        store
            .settlement_entries()
            .iter()
            .map(|entry| entry.command().account_id())
            .collect::<BTreeSet<_>>(),
        BTreeSet::from(["account-a", "account-b"])
    );
    assert!(store
        .quotes()
        .windows(2)
        .all(|pair| pair[0].quote_id() < pair[1].quote_id()));
    assert!(store
        .queues()
        .windows(2)
        .all(|pair| pair[0].queue_id() < pair[1].queue_id()));
    assert!(store
        .batches()
        .windows(2)
        .all(|pair| pair[0].batch_id() < pair[1].batch_id()));
    assert!(store
        .settlement_entries()
        .windows(2)
        .all(|pair| pair[0].command().idempotency_key() < pair[1].command().idempotency_key()));
    assert_eq!(
        encode_termination_store_snapshot(&store)?,
        MULTI_STORE_JSON.trim_end_matches(['\r', '\n'])
    );

    let set = multi_owner_set()?;
    let parts = set.to_state_store_parts();
    assert_eq!(
        CorporateOwnerPartSetV1::from_state_store(generation()?, &parts)?,
        set
    );
    Ok(())
}

#[test]
fn failure_settlement_entries_bind_status_reason_and_recovery_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let store = multi_settlement_store()?;
    let mut applied = 0;
    for entry in store.settlement_entries() {
        let result = entry.result();
        match entry.command().idempotency_key() {
            "account-b-command" | "snapshot-key" => {
                assert_eq!(result.status(), TerminationSettlementStatusV1::Applied);
                assert!(result.batch_id().is_some());
                assert!(result.cashflow_id().is_some());
                assert!(result.queue_id().is_some());
                assert!(result.reason_code().is_none());
                assert!(result.recovery_evidence().is_none());
                applied += 1;
            }
            "deferred-command" => {
                assert_eq!(result.status(), TerminationSettlementStatusV1::Deferred);
                assert_eq!(
                    result.reason_code(),
                    Some(TerminationSettlementReasonCodeV1::NoLiquidity)
                );
                assert!(result.recovery_evidence().is_none());
                assert!(result.batch_id().is_none());
            }
            "rejected-command" => {
                assert_eq!(result.status(), TerminationSettlementStatusV1::Rejected);
                assert_eq!(
                    result.reason_code(),
                    Some(TerminationSettlementReasonCodeV1::ActiveOrders)
                );
                assert!(result.recovery_evidence().is_none());
                assert!(result.cashflow_id().is_none());
            }
            "conflict-command" => {
                assert_eq!(result.status(), TerminationSettlementStatusV1::Conflict);
                assert_eq!(
                    result.reason_code(),
                    Some(TerminationSettlementReasonCodeV1::IdempotencyConflict)
                );
                assert!(result.recovery_evidence().is_none());
                assert!(result.queue_id().is_none());
            }
            "recovery-command" => {
                assert_eq!(
                    result.status(),
                    TerminationSettlementStatusV1::RecoveryRequired
                );
                assert_eq!(
                    result.reason_code(),
                    Some(TerminationSettlementReasonCodeV1::RecoveryRequired)
                );
                assert_eq!(
                    result.recovery_evidence(),
                    Some("ledger partial commit; rollback not proven")
                );
                assert!(result.batch_id().is_none());
            }
            key => return Err(format!("unexpected settlement command: {key}").into()),
        }
    }
    assert_eq!(applied, 2);
    Ok(())
}

#[test]
fn legacy_event_only_corporate_part_remains_readable() -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = termination_events()?;
    let event_payload = encode_termination_event_snapshot(&events)?;
    let legacy = CorporateStatePartV1::from_state_store(
        "sector_bourse.gen.0000000001.corporate",
        &event_payload,
        &companies,
    )?;
    let empty = TerminationStoreSnapshotV1::empty()?;
    let wrapped = CorporateStatePartV1::new(generation()?, &events, &empty, &companies)?;
    assert_eq!(legacy.payload(), event_payload);
    assert_eq!(legacy.state_hash(), wrapped.state_hash());
    assert_eq!(
        legacy.termination_store_payload(),
        encode_termination_store_snapshot(&empty)?
    );
    Ok(())
}

#[test]
fn empty_events_and_empty_store_are_a_valid_corporate_part(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = TerminationEventSnapshotV1::empty()?;
    let store = TerminationStoreSnapshotV1::empty()?;
    let part = CorporateStatePartV1::new(generation()?, &events, &store, &companies)?;
    let decoded =
        CorporateStatePartV1::from_state_store(&part.part_key(), part.payload(), &companies)?;
    assert_eq!(decoded, part);
    assert_eq!(decoded.termination_events_state_hash(), events.state_hash());
    assert_eq!(decoded.termination_store_state_hash(), store.state_hash());
    Ok(())
}

#[test]
fn key_parser_rejects_noncanonical_generation_and_unknown_domain() {
    assert!(CorporateStatePartKeyV1::parse("sector_bourse.gen.0000000001.companies").is_ok());
    for invalid in [
        "sector_bourse.gen.1.companies",
        "sector_bourse.gen.0000000001.Companies",
        "sector_bourse.gen.0000000001.history",
        "market/0000000001/companies",
        "sector_bourse.gen.0000000001.companies.extra",
    ] {
        assert!(
            CorporateStatePartKeyV1::parse(invalid).is_err(),
            "{invalid}"
        );
    }
}

#[test]
fn owner_loader_rejects_missing_extra_duplicate_and_stale_generation_parts(
) -> Result<(), Box<dyn std::error::Error>> {
    let set = owner_set()?;
    let valid = set.to_state_store_parts();

    let mut missing = valid.clone();
    missing.remove(&set.corporate().part_key());
    assert!(CorporateOwnerPartSetV1::from_state_store(generation()?, &missing).is_err());

    let mut extra = valid.clone();
    extra.insert(
        "sector_bourse.gen.0000000001.history".to_owned(),
        "{}".to_owned(),
    );
    assert!(CorporateOwnerPartSetV1::from_state_store(generation()?, &extra).is_err());

    let mut duplicate_domain = valid.clone();
    duplicate_domain.remove(&set.corporate().part_key());
    duplicate_domain.insert(
        set.companies().part_key(),
        set.companies().payload().to_owned(),
    );
    assert!(CorporateOwnerPartSetV1::from_state_store(generation()?, &duplicate_domain).is_err());

    let mut stale_generation = valid;
    let companies_payload = stale_generation
        .remove(&set.companies().part_key())
        .ok_or("missing companies payload")?;
    stale_generation.insert(
        "sector_bourse.gen.0000000002.companies".to_owned(),
        companies_payload,
    );
    assert!(CorporateOwnerPartSetV1::from_state_store(generation()?, &stale_generation).is_err());
    Ok(())
}

#[test]
fn forged_command_hash_is_rejected_by_settlement_owner_decoder(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = encode_termination_event_snapshot(&termination_events()?)?;
    let mutated = mutate_settlement_entry(
        |command| command["command_hash"] = Value::String("0".repeat(64)),
        |_| {},
    )?;
    let payload = untrusted_envelope(&events, &mutated)?;
    let failure = CorporateStatePartV1::from_state_store(
        "sector_bourse.gen.0000000001.corporate",
        &payload,
        &companies,
    )
    .err()
    .ok_or("forged command hash must fail")?;
    assert!(failure
        .message()
        .contains("termination-store snapshot decoding failed"));
    let settlement_failure = decode_termination_store_snapshot(&mutated)
        .err()
        .ok_or("settlement owner must reject the forged command hash")?;
    assert!(
        settlement_failure
            .message()
            .to_ascii_lowercase()
            .contains("command hash"),
        "{}",
        settlement_failure.message()
    );
    Ok(())
}

#[test]
fn dangling_applied_batch_cashflow_and_queue_references_are_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = encode_termination_event_snapshot(&termination_events()?)?;
    for field in ["batch_id", "cashflow_id", "queue_id"] {
        let mutated = mutate_settlement_entry(
            |_| {},
            |result| result[field] = Value::String(format!("missing-{field}")),
        )?;
        let payload = untrusted_envelope(&events, &mutated)?;
        let failure = CorporateStatePartV1::from_state_store(
            "sector_bourse.gen.0000000001.corporate",
            &payload,
            &companies,
        )
        .err()
        .ok_or_else(|| format!("dangling {field} must fail"))?;
        assert!(
            failure
                .message()
                .contains("termination-store snapshot decoding failed"),
            "{field}: {}",
            failure.message()
        );
        assert!(
            decode_termination_store_snapshot(&mutated).is_err(),
            "{field}"
        );
    }
    Ok(())
}

#[test]
fn command_company_must_match_the_quote_bound_termination_event(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot_with_other_company()?;
    let other = companies
        .states()
        .iter()
        .find(|state| state.identity().company_id() != COMPANY_ID)
        .ok_or("other company fixture is missing")?;
    let events = termination_events()?;
    let source = settlement_store()?;
    let original_entry = source
        .settlement_entries()
        .first()
        .ok_or("settlement fixture entry is missing")?;
    let command = original_entry.command();
    let mismatched_command = TerminationSettlementCommandV1::new(
        command.idempotency_key().to_owned(),
        command.account_id().to_owned(),
        other.identity().company_id().to_owned(),
        command.instrument_id().to_owned(),
        command.plan_id().to_owned(),
        command.quote_id().to_owned(),
        command.quote_hash().to_owned(),
        other.state_hash().to_owned(),
        command.expected_market_evidence_hash().to_owned(),
        command.expected_generation_id(),
        command.settlement_game_day(),
        command.state_generation(),
    )?;
    let entry =
        TerminationStoreSettlementEntryV1::new(mismatched_command, original_entry.result().clone());
    let mismatched_store = TerminationStoreSnapshotV1::new(
        source.price_records().to_vec(),
        source.plans().to_vec(),
        vec![entry],
        source.queues().to_vec(),
        source.batches().to_vec(),
        source.cashflows().to_vec(),
        source.quotes().to_vec(),
    )?;

    let failure = CorporateStatePartV1::new(generation()?, &events, &mismatched_store, &companies)
        .err()
        .ok_or("cross-company command binding must be rejected")?;
    assert!(
        failure.message().contains("quote/event fence mismatch"),
        "{}",
        failure.message()
    );
    Ok(())
}

#[test]
fn command_company_state_hash_must_belong_to_the_command_company(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot_with_other_company()?;
    let other = companies
        .states()
        .iter()
        .find(|state| state.identity().company_id() != COMPANY_ID)
        .ok_or("other company fixture is missing")?;
    let events = termination_events()?;
    let source = settlement_store()?;
    let original_entry = source
        .settlement_entries()
        .first()
        .ok_or("settlement fixture entry is missing")?;
    let command = original_entry.command();
    let mismatched_command = TerminationSettlementCommandV1::new(
        command.idempotency_key().to_owned(),
        command.account_id().to_owned(),
        command.company_id().to_owned(),
        command.instrument_id().to_owned(),
        command.plan_id().to_owned(),
        command.quote_id().to_owned(),
        command.quote_hash().to_owned(),
        other.state_hash().to_owned(),
        command.expected_market_evidence_hash().to_owned(),
        command.expected_generation_id(),
        command.settlement_game_day(),
        command.state_generation(),
    )?;
    let entry =
        TerminationStoreSettlementEntryV1::new(mismatched_command, original_entry.result().clone());
    let mismatched_store = TerminationStoreSnapshotV1::new(
        source.price_records().to_vec(),
        source.plans().to_vec(),
        vec![entry],
        source.queues().to_vec(),
        source.batches().to_vec(),
        source.cashflows().to_vec(),
        source.quotes().to_vec(),
    )?;

    let failure = CorporateStatePartV1::new(generation()?, &events, &mismatched_store, &companies)
        .err()
        .ok_or("cross-company state-hash binding must be rejected")?;
    assert!(
        failure.message().contains("company-state fence is missing"),
        "{}",
        failure.message()
    );
    Ok(())
}

#[test]
fn company_history_state_hash_is_a_valid_cross_owner_fence(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_history_snapshot()?;
    assert_ne!(companies.states()[0].state_hash(), COMPANY_STATE_HASH);
    let events = termination_events()?;
    let store = multi_settlement_store()?;
    CorporateStatePartV1::new(generation()?, &events, &store, &companies)?;

    let current_only =
        CompanyLifecycleSnapshotV1::new(companies.states().to_vec(), Vec::new(), Vec::new(), -1)?;
    let failure = CorporateStatePartV1::new(generation()?, &events, &store, &current_only)
        .err()
        .ok_or("missing historical company state must fail")?;
    assert!(
        failure
            .message()
            .contains("company-state reference is missing"),
        "{}",
        failure.message()
    );
    Ok(())
}

#[test]
fn failed_result_status_payload_coupling_is_rejected_by_owner_decoder(
) -> Result<(), Box<dyn std::error::Error>> {
    for (command_key, mutate, expected) in [
        (
            "deferred-command",
            "missing_reason",
            "settlement reason is missing",
        ),
        (
            "rejected-command",
            "unexpected_recovery",
            "must not contain recovery evidence",
        ),
        (
            "conflict-command",
            "wrong_reason",
            "conflict result payload is inconsistent",
        ),
        (
            "recovery-command",
            "missing_recovery",
            "recovery evidence is missing",
        ),
    ] {
        let source =
            named_result_source(MULTI_STORE_JSON.trim_end_matches(['\r', '\n']), command_key)?;
        let mut result: Value = serde_json::from_str(&source)?;
        match mutate {
            "missing_reason" => result["reason_code"] = Value::Null,
            "unexpected_recovery" => {
                result["recovery_evidence"] = Value::String("unexpected".to_owned());
            }
            "wrong_reason" => result["reason_code"] = Value::String("NO_LIQUIDITY".to_owned()),
            "missing_recovery" => result["recovery_evidence"] = Value::Null,
            _ => return Err("unknown mutation".into()),
        }
        let failure = decode_termination_settlement_result(&serde_json::to_string(&result)?)
            .err()
            .ok_or_else(|| format!("{command_key} payload coupling must fail"))?;
        assert!(
            failure.message().contains(expected),
            "{command_key}: {}",
            failure.message()
        );
    }
    Ok(())
}

#[test]
fn every_multi_object_settlement_category_rejects_duplicate_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = encode_termination_event_snapshot(&termination_events()?)?;
    for field in [
        "price_records",
        "plans",
        "quotes",
        "queues",
        "batches",
        "cashflows",
        "settlement_entries",
    ] {
        let duplicated =
            duplicate_first_child(MULTI_STORE_JSON.trim_end_matches(['\r', '\n']), field)?;
        let failure = decode_termination_store_snapshot(&duplicated)
            .err()
            .ok_or_else(|| format!("duplicate {field} must fail"))?;
        assert!(
            failure.message().to_ascii_lowercase().contains("duplicate"),
            "{field}: {}",
            failure.message()
        );
        assert!(CorporateStatePartV1::from_state_store(
            "sector_bourse.gen.0000000001.corporate",
            &untrusted_envelope(&events, &duplicated)?,
            &companies
        )
        .is_err());
    }
    Ok(())
}

#[test]
fn duplicate_sorting_and_reused_success_references_are_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let companies = company_snapshot()?;
    let events = encode_termination_event_snapshot(&termination_events()?)?;

    let mut duplicate_quote: Value =
        serde_json::from_str(MULTI_STORE_JSON.trim_end_matches(['\r', '\n']))?;
    let quote = duplicate_quote["quotes"][0].clone();
    duplicate_quote["quotes"]
        .as_array_mut()
        .ok_or("quotes is not an array")?
        .push(quote);
    let duplicate_quote = serde_json::to_string(&duplicate_quote)?;
    assert!(decode_termination_store_snapshot(&duplicate_quote).is_err());
    assert!(CorporateStatePartV1::from_state_store(
        "sector_bourse.gen.0000000001.corporate",
        &untrusted_envelope(&events, &duplicate_quote)?,
        &companies
    )
    .is_err());

    let mut unsorted: Value =
        serde_json::from_str(MULTI_STORE_JSON.trim_end_matches(['\r', '\n']))?;
    unsorted["quotes"]
        .as_array_mut()
        .ok_or("quotes is not an array")?
        .reverse();
    let unsorted = serde_json::to_string(&unsorted)?;
    assert!(decode_termination_store_snapshot(&unsorted).is_err());

    let reused_result =
        encode_termination_settlement_result(&TerminationSettlementResultV1::applied(
            "batch-b".to_owned(),
            "cashflow-b".to_owned(),
            "queue-b".to_owned(),
        ))?;
    let reused_success = replace_named_settlement_result(
        MULTI_STORE_JSON.trim_end_matches(['\r', '\n']),
        "deferred-command",
        &reused_result,
    )?;
    let failure = decode_termination_store_snapshot(&reused_success)
        .err()
        .ok_or("reused batch/cashflow success references must fail")?;
    assert!(
        failure.message().contains("exactly one settlement entry"),
        "{}",
        failure.message()
    );
    Ok(())
}

#[test]
fn canonical_wrapper_and_hash_tampering_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let set = owner_set()?;
    let companies = set.companies().decoded_snapshot()?;
    let key = set.corporate().part_key();
    let payload = set.corporate().payload();
    assert!(CorporateStatePartV1::from_state_store(&key, payload, &companies).is_ok());

    for tampered in [
        format!("{payload}\n"),
        payload.replacen('{', "{ ", 1),
        payload.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"unexpected\":0",
            1,
        ),
        payload.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            1,
        ),
        payload.replacen(set.corporate().state_hash(), &"0".repeat(64), 1),
    ] {
        assert!(CorporateStatePartV1::from_state_store(&key, &tampered, &companies).is_err());
    }

    let stores = set.corporate().termination_store_payload();
    let tampered_store = stores.replacen(
        set.corporate().termination_store_state_hash(),
        &"0".repeat(64),
        1,
    );
    assert!(CorporateStatePartV1::from_state_store(
        &key,
        &untrusted_envelope(
            set.corporate().termination_events_payload(),
            &tampered_store
        )?,
        &companies
    )
    .is_err());

    let companies_key = set.companies().part_key();
    assert!(CompaniesStatePartV1::from_state_store(&companies_key, "{}\n").is_err());
    Ok(())
}
