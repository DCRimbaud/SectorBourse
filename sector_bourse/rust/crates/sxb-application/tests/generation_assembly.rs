//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/generation_assembly.rs
//! Crate：sxb-application
//!
//! 职责：
//!   验证六域 owner 到物理 generation 的装配、清单和根最后写入计划。
//!
//! 边界与不变量：
//!   每个域必须由 owner codec 解码并保留精确规范文本；测试不写物理映射。
//!
//! 已知风险：
//!   必须同时覆盖缺失、多余、跨代、非规范和根恢复篡改路径。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 六域 owner 到物理载荷装配服务的集成测试。

use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use std::thread;
use sxb_application::{
    decode_runtime_fill_market_part, encode_sector_bourse_journal, GenerationAssemblyRequestV1,
    GenerationAssemblyServiceV1, GenerationOwnerPayloadsV1, HistoryPartV1, SaveReloadErrorCodeV1,
    SaveReloadErrorV1, SaveReloadRequestV1, SaveReloadServiceV1,
};
use sxb_corporate::{
    decode_company_lifecycle_snapshot, CompaniesStatePartV1, CorporateStatePartV1,
};
use sxb_ledger::decode_snapshot as decode_ledger_snapshot;
use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
use sxb_positions::decode_position_snapshot;
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_statestore::{
    decode_root, decode_save_attempt_recovery, encode_accounts_part, encode_domain_placeholder,
    encode_root, AccountsPartV1, GenerationDomain, GenerationManifest, GenerationPartSetV1,
    LoadedGenerationSelectionV1, PublicationRecoveryV1, PublicationRollbackStatusV1,
    PublicationSaveAttemptSidecarV1, PublicationTextStoreV1, PublicationWriteKindV1, RecoveryRef,
    RootEnvelope, RootLastLoadFailureCodeV1, RootLastLoadResultV1, RootLastPublisherV1,
    RootPublicationFailureCodeV1, StateStoreError,
};
use sxb_types::{GenerationId, Money, RateBps};

const MARKET_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const POSITIONS_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER_JSON: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
const COMPANIES_JSON: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const JOURNAL_JSON: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-empty-wallet-v1.json");
const LEGACY_HISTORY_JSON: &str =
    include_str!("../../../fixtures/statestore/history-legacy-v1.json");
const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
const TERMINAL_ROOT_JSON: &str =
    include_str!("../../../fixtures/statestore/root-envelope-terminal-v1.json");
const SAVE_ATTEMPT_JSON: &str =
    include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000001")?)
}

fn canonical(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn complete_parts(
    generation_id: GenerationId,
) -> Result<BTreeMap<String, String>, Box<dyn std::error::Error>> {
    let positions = decode_position_snapshot(canonical(POSITIONS_JSON))?;
    let orders = decode_order_snapshot(canonical(ORDERS_JSON))?;
    let ledger = decode_ledger_snapshot(canonical(LEDGER_JSON))?;
    let policy = OrderReservationPolicyV1::new(
        "cash-reservation-v1".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )?;
    let accounts = AccountsPartV1::new(
        "runtime-assembly".to_owned(),
        generation_id,
        vec![
            "org.sectorbourse.ledger".to_owned(),
            "org.sectorbourse.orders".to_owned(),
            "org.sectorbourse.positions".to_owned(),
        ],
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned(),
        policy,
        positions,
        orders,
        ledger,
    )?;
    let accounts = encode_accounts_part(&accounts)?;

    let companies_snapshot = decode_company_lifecycle_snapshot(canonical(COMPANIES_JSON))?;
    let companies = CompaniesStatePartV1::new(generation_id, &companies_snapshot)?;
    let corporate = CorporateStatePartV1::new(
        generation_id,
        &TerminationEventSnapshotV1::empty()?,
        &TerminationStoreSnapshotV1::empty()?,
        &companies_snapshot,
    )?;
    let history = encode_domain_placeholder(GenerationDomain::History)?;

    // 先解码一次，确认所选 fixture 是规范编码，再使用其精确文本。
    let market_source = canonical(MARKET_JSON).to_owned();
    decode_runtime_fill_market_part(&market_source)?;
    let journal_source = canonical(JOURNAL_JSON).to_owned();
    let journal = sxb_application::decode_sector_bourse_journal(&journal_source)?;
    assert_eq!(encode_sector_bourse_journal(&journal)?, journal_source);

    Ok(BTreeMap::from([
        (GenerationDomain::Market.key(generation_id), market_source),
        (GenerationDomain::Accounts.key(generation_id), accounts),
        (
            GenerationDomain::Companies.key(generation_id),
            companies.payload().to_owned(),
        ),
        (
            GenerationDomain::Corporate.key(generation_id),
            corporate.payload().to_owned(),
        ),
        (GenerationDomain::History.key(generation_id), history),
        (GenerationDomain::Journal.key(generation_id), journal_source),
    ]))
}

fn request(
    parts: BTreeMap<String, String>,
) -> Result<GenerationAssemblyRequestV1, Box<dyn std::error::Error>> {
    Ok(GenerationAssemblyRequestV1::new(
        generation()?,
        "save-attempt-assembly".to_owned(),
        GenerationOwnerPayloadsV1::new(parts),
    ))
}

fn root_for_manifest(
    manifest: &sxb_statestore::GenerationManifest,
) -> Result<RootEnvelope, StateStoreError> {
    root_for_manifest_with(manifest, None, None)
}

fn root_for_manifest_with(
    manifest: &GenerationManifest,
    recovery: Option<&PublicationRecoveryV1>,
    previous: Option<GenerationManifest>,
) -> Result<RootEnvelope, StateStoreError> {
    let template = decode_root(canonical(ROOT_JSON))?;
    let recovery_ref = recovery
        .map(|value| RecoveryRef::create(value.schema_version(), value.sha256_utf8().to_owned()))
        .transpose()?;
    RootEnvelope::draft(
        template.root_schema_version(),
        5,
        1,
        1,
        13,
        template.metadata().clone(),
        Some(manifest.clone()),
        previous,
        recovery_ref,
        None,
    )?
    .bind_root_commit_id()
}

fn root_builder(
    manifest: &sxb_statestore::GenerationManifest,
) -> Result<RootEnvelope, StateStoreError> {
    root_for_manifest(manifest)
}

fn save_request(
    recovery: Option<PublicationRecoveryV1>,
    save_attempt: Option<PublicationSaveAttemptSidecarV1>,
) -> Result<SaveReloadRequestV1, Box<dyn std::error::Error>> {
    Ok(SaveReloadRequestV1::new(
        request(complete_parts(generation()?)?)?,
        recovery,
        save_attempt,
    ))
}

fn valid_sidecar() -> Result<PublicationSaveAttemptSidecarV1, Box<dyn std::error::Error>> {
    let record = decode_save_attempt_recovery(canonical(SAVE_ATTEMPT_JSON))?;
    Ok(PublicationSaveAttemptSidecarV1::from_record(&record)?)
}

#[test]
fn assembles_all_six_owners_manifest_and_root_last_plan() -> Result<(), Box<dyn std::error::Error>>
{
    let generation_id = generation()?;
    let assembled = GenerationAssemblyServiceV1::new()
        .assemble_and_plan(request(complete_parts(generation_id)?)?, root_builder)?;

    assert_eq!(
        assembled.assembly().part_set().generation_id(),
        generation_id
    );
    assert_eq!(
        assembled.assembly().manifest().generation_id(),
        generation_id
    );
    assert_eq!(
        assembled.assembly().manifest().save_attempt_id(),
        "save-attempt-assembly"
    );
    assert_eq!(
        assembled.assembly().owners().market().generation_id(),
        generation_id
    );
    assert_eq!(
        assembled.assembly().owners().accounts().generation_id(),
        generation_id
    );
    assert_eq!(
        assembled.assembly().owners().companies().generation_id(),
        generation_id
    );
    assert_eq!(
        assembled.assembly().owners().corporate().generation_id(),
        generation_id
    );
    assert!(matches!(
        assembled.assembly().owners().history(),
        HistoryPartV1::Placeholder { .. }
    ));

    assert_eq!(
        assembled
            .publication_plan()
            .writes()
            .iter()
            .map(sxb_statestore::PublicationWriteV1::kind)
            .collect::<Vec<_>>(),
        vec![
            PublicationWriteKindV1::GenerationPart(GenerationDomain::Market),
            PublicationWriteKindV1::GenerationPart(GenerationDomain::Accounts),
            PublicationWriteKindV1::GenerationPart(GenerationDomain::Companies),
            PublicationWriteKindV1::GenerationPart(GenerationDomain::Corporate),
            PublicationWriteKindV1::GenerationPart(GenerationDomain::History),
            PublicationWriteKindV1::GenerationPart(GenerationDomain::Journal),
            PublicationWriteKindV1::Root,
        ]
    );
    assert_eq!(assembled.publication_plan().generation_id(), generation_id);
    assert_eq!(
        assembled.publication_plan().manifest(),
        assembled.assembly().manifest()
    );
    Ok(())
}

#[test]
fn root_builder_must_reuse_the_assembled_manifest_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    let result = GenerationAssemblyServiceV1::new().assemble_and_plan(
        request(complete_parts(generation_id)?)?,
        |manifest| {
            let mismatched = sxb_statestore::GenerationManifest::build(
                manifest.generation_id(),
                "different-save-attempt".to_owned(),
                manifest.parts().clone(),
            )?;
            root_for_manifest(&mismatched)
        },
    );

    assert!(
        result.is_err(),
        "root builder replaced the assembled manifest identity"
    );
    Ok(())
}

#[test]
fn each_single_domain_corruption_fails_closed() -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    let baseline = complete_parts(generation_id)?;
    for domain in [
        GenerationDomain::Market,
        GenerationDomain::Accounts,
        GenerationDomain::Companies,
        GenerationDomain::Corporate,
        GenerationDomain::History,
        GenerationDomain::Journal,
    ] {
        let mut parts = baseline.clone();
        parts.insert(domain.key(generation_id), "{}".to_owned());
        let failure = GenerationAssemblyServiceV1::new()
            .assemble(request(parts)?)
            .err()
            .ok_or("corrupt owner payload unexpectedly assembled")?;
        assert!(
            failure
                .diagnostic()
                .is_some_and(|text| text.contains(&domain.key_suffix().to_ascii_uppercase())),
            "unexpected {domain:?} diagnostic: {failure}"
        );
    }
    Ok(())
}

#[test]
fn each_domain_rejects_noncanonical_equivalent_json() -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    let baseline = complete_parts(generation_id)?;
    for domain in [
        GenerationDomain::Market,
        GenerationDomain::Accounts,
        GenerationDomain::Companies,
        GenerationDomain::Corporate,
        GenerationDomain::History,
        GenerationDomain::Journal,
    ] {
        let key = domain.key(generation_id);
        let mut parts = baseline.clone();
        let source = parts.get(&key).ok_or("missing canonical domain payload")?;
        let noncanonical = source.replacen('{', "{\n", 1);
        assert_ne!(&noncanonical, source);
        parts.insert(key, noncanonical);
        assert!(
            GenerationAssemblyServiceV1::new()
                .assemble(request(parts)?)
                .is_err(),
            "{domain:?} noncanonical payload unexpectedly assembled"
        );
    }
    Ok(())
}

#[test]
fn missing_extra_and_generation_mismatch_fail_before_owner_assembly(
) -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    let baseline = complete_parts(generation_id)?;

    let mut missing = baseline.clone();
    missing.remove(&GenerationDomain::Corporate.key(generation_id));
    assert!(GenerationAssemblyServiceV1::new()
        .assemble(request(missing)?)
        .is_err());

    let mut extra = baseline.clone();
    extra.insert(
        "sector_bourse.gen.0000000001.unknown".to_owned(),
        "{}".to_owned(),
    );
    assert!(GenerationAssemblyServiceV1::new()
        .assemble(request(extra)?)
        .is_err());

    let mut physical_mismatch = baseline.clone();
    let market = physical_mismatch
        .remove(&GenerationDomain::Market.key(generation_id))
        .ok_or("missing market payload")?;
    physical_mismatch.insert("sector_bourse.gen.0000000002.market".to_owned(), market);
    let failure = GenerationAssemblyServiceV1::new()
        .assemble(request(physical_mismatch)?)
        .err()
        .ok_or("physical generation mismatch unexpectedly assembled")?;
    assert!(failure
        .diagnostic()
        .is_some_and(|text| text.contains("generation")));

    let generation_two = GenerationId::parse("0000000002")?;
    let mut wrong_nested = BTreeMap::new();
    for (key, payload) in baseline {
        let suffix = key.rsplit_once('.').ok_or("malformed physical key")?.1;
        let domain = GenerationDomain::from_key_suffix(suffix).ok_or("unknown domain")?;
        wrong_nested.insert(domain.key(generation_two), payload);
    }
    let wrong_request = GenerationAssemblyRequestV1::new(
        generation_two,
        "save-attempt-assembly".to_owned(),
        GenerationOwnerPayloadsV1::new(wrong_nested),
    );
    assert!(GenerationAssemblyServiceV1::new()
        .assemble(wrong_request)
        .is_err());
    Ok(())
}

#[test]
fn legacy_history_is_decoded_without_schema_reinterpretation(
) -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    let mut parts = complete_parts(generation_id)?;
    parts.insert(
        GenerationDomain::History.key(generation_id),
        canonical(LEGACY_HISTORY_JSON).to_owned(),
    );
    let assembled = GenerationAssemblyServiceV1::new().assemble(request(parts)?)?;
    assert!(matches!(
        assembled.owners().history(),
        HistoryPartV1::Legacy(value)
            if value.source() == canonical(LEGACY_HISTORY_JSON)
    ));
    Ok(())
}

#[test]
fn save_reload_without_auxiliary_evidence_is_root_last_and_replayable(
) -> Result<(), Box<dyn std::error::Error>> {
    let shared = SharedStore::new();
    let mut service = SaveReloadServiceV1::new(shared.clone());
    let request = save_request(None, None)?;

    let first = service.execute(request.clone(), |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    })?;
    assert_eq!(first.publication_plan().writes().len(), 7);
    assert_eq!(
        first
            .publication_plan()
            .writes()
            .last()
            .map(|write| write.kind()),
        Some(PublicationWriteKindV1::Root)
    );
    assert_eq!(
        shared.last_operation()?,
        Some("put:sector_bourse.root".to_owned())
    );
    let loaded = match first.loaded() {
        RootLastLoadResultV1::Generation(value) => value,
        other => return Err(format!("expected active generation, got {other:?}").into()),
    };
    assert_eq!(loaded.selection(), &LoadedGenerationSelectionV1::Active);
    assert_eq!(loaded.part_set().generation_id(), generation()?);
    assert_eq!(loaded.recovery(), None);
    assert_eq!(loaded.save_attempt_text(), None);

    let replay = service.execute(request, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    })?;
    assert_eq!(first.assembly(), replay.assembly());
    assert_eq!(first.publication_plan(), replay.publication_plan());
    assert_eq!(first.published(), replay.published());
    assert_eq!(first.loaded(), replay.loaded());
    Ok(())
}

#[test]
fn conflicting_generation_identity_is_rejected_before_any_write(
) -> Result<(), Box<dyn std::error::Error>> {
    let shared = SharedStore::new();
    let mut service = SaveReloadServiceV1::new(shared.clone());
    service.execute(save_request(None, None)?, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    })?;
    let before = shared.values_snapshot()?;
    let conflicting = SaveReloadRequestV1::new(
        GenerationAssemblyRequestV1::new(
            generation()?,
            "save-attempt-conflict".to_owned(),
            GenerationOwnerPayloadsV1::new(complete_parts(generation()?)?),
        ),
        None,
        None,
    );

    let failure = match service.execute(conflicting, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    }) {
        Ok(_) => return Err("conflicting generation identity unexpectedly published".into()),
        Err(failure) => failure,
    };

    assert_eq!(failure.code(), SaveReloadErrorCodeV1::GenerationFence);
    assert_eq!(shared.values_snapshot()?, before);
    Ok(())
}

#[test]
fn save_reload_with_recovery_and_sidecar_preserves_required_auxiliaries(
) -> Result<(), Box<dyn std::error::Error>> {
    let recovery = PublicationRecoveryV1::new(
        "{\"recovery_schema_version\":1,\"payload\":\"required\"}".to_owned(),
    )?;
    let sidecar = valid_sidecar()?;
    let expected_recovery = recovery.clone();
    let shared = SharedStore::new();
    let mut service = SaveReloadServiceV1::new(shared);
    let request = save_request(Some(recovery), Some(sidecar.clone()))?;
    let outcome = service.publish_and_load(request.clone(), move |manifest, recovery| {
        assert_eq!(recovery, Some(&expected_recovery));
        root_for_manifest_with(manifest, recovery, None)
    })?;
    assert_eq!(outcome.publication_plan().writes().len(), 9);
    let loaded = match outcome.loaded() {
        RootLastLoadResultV1::Generation(value) => value,
        other => return Err(format!("expected active generation, got {other:?}").into()),
    };
    assert_eq!(
        loaded.recovery().map(PublicationRecoveryV1::text),
        Some("{\"recovery_schema_version\":1,\"payload\":\"required\"}")
    );
    assert_eq!(loaded.save_attempt_text(), Some(sidecar.text()));

    let failure = match service.execute(request, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    }) {
        Ok(_) => return Err("pending save-attempt sidecar unexpectedly allowed replay".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), SaveReloadErrorCodeV1::GenerationFence);
    Ok(())
}

#[test]
fn root_recovery_reference_requires_exact_recovery_payload(
) -> Result<(), Box<dyn std::error::Error>> {
    let referenced = PublicationRecoveryV1::new(
        "{\"recovery_schema_version\":1,\"payload\":\"missing\"}".to_owned(),
    )?;
    let mut service = SaveReloadServiceV1::new(SharedStore::new());
    let failure = match service.execute(save_request(None, None)?, move |manifest, _| {
        root_for_manifest_with(manifest, Some(&referenced), None)
    }) {
        Ok(_) => {
            return Err("root recovery reference without payload unexpectedly succeeded".into())
        }
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), SaveReloadErrorCodeV1::PublicationPlan);
    Ok(())
}

#[test]
fn write_failure_rolls_back_every_touched_key() -> Result<(), Box<dyn std::error::Error>> {
    let shared = SharedStore::new();
    shared.set_fail_put_at(5);
    let mut service = SaveReloadServiceV1::new(shared.clone());
    let failure = match service.execute(save_request(None, None)?, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    }) {
        Ok(_) => return Err("injected write failure unexpectedly succeeded".into()),
        Err(failure) => failure,
    };
    match failure {
        SaveReloadErrorV1::Publication(failure) => {
            assert_eq!(failure.code(), RootPublicationFailureCodeV1::Write);
            assert_eq!(
                failure.rollback_status(),
                PublicationRollbackStatusV1::Restored
            );
        }
        other => return Err(format!("unexpected failure: {other}").into()),
    }
    assert!(shared.values_snapshot()?.is_empty());
    Ok(())
}

#[test]
fn unstable_publication_readback_rolls_back_the_generation(
) -> Result<(), Box<dyn std::error::Error>> {
    let shared = SharedStore::new();
    shared.set_unstable_root_reads();
    let mut service = SaveReloadServiceV1::new(shared.clone());
    let failure = match service.execute(save_request(None, None)?, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    }) {
        Ok(_) => return Err("unstable readback unexpectedly succeeded".into()),
        Err(failure) => failure,
    };
    match failure {
        SaveReloadErrorV1::Publication(failure) => {
            assert_eq!(
                failure.code(),
                RootPublicationFailureCodeV1::UnstableReadback
            );
            assert_eq!(
                failure.rollback_status(),
                PublicationRollbackStatusV1::Restored
            );
        }
        other => return Err(format!("unexpected failure: {other}").into()),
    }
    assert!(shared.values_snapshot()?.is_empty());
    Ok(())
}

#[test]
fn reload_surfaces_unstable_read_without_mutating_published_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let shared = SharedStore::new();
    let mut service = SaveReloadServiceV1::new(shared.clone());
    service.execute(save_request(None, None)?, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    })?;
    let before = shared.values_snapshot()?;
    shared.set_unstable_key(GenerationDomain::Market.key(generation()?));
    let failure = match service.load() {
        Ok(_) => return Err("unstable reload unexpectedly succeeded".into()),
        Err(failure) => failure,
    };
    match failure {
        SaveReloadErrorV1::Reload(failure) => {
            assert_eq!(failure.code(), RootLastLoadFailureCodeV1::UnstableRead);
        }
        other => return Err(format!("unexpected failure: {other}").into()),
    }
    assert_eq!(shared.values_snapshot()?, before);
    Ok(())
}

#[test]
fn mixed_active_generation_fails_closed_without_previous() -> Result<(), Box<dyn std::error::Error>>
{
    let shared = SharedStore::new();
    let mut service = SaveReloadServiceV1::new(shared.clone());
    service.execute(save_request(None, None)?, |manifest, recovery| {
        root_for_manifest_with(manifest, recovery, None)
    })?;
    shared.remove_raw(&GenerationDomain::Market.key(generation()?))?;
    let failure = match service.load() {
        Ok(_) => return Err("mixed active generation unexpectedly loaded".into()),
        Err(failure) => failure,
    };
    match failure {
        SaveReloadErrorV1::Reload(failure) => {
            assert_eq!(failure.code(), RootLastLoadFailureCodeV1::PartMissing);
        }
        other => return Err(format!("unexpected failure: {other}").into()),
    }
    Ok(())
}

#[test]
fn previous_generation_is_selected_read_only_when_active_is_mixed(
) -> Result<(), Box<dyn std::error::Error>> {
    let generation_one = generation()?;
    let generation_zero = GenerationId::parse("0000000000")?;
    let shared = SharedStore::new();
    let previous_parts = complete_parts(generation_one)?
        .into_iter()
        .map(|(key, text)| {
            let suffix = key
                .rsplit_once('.')
                .map(|(_, suffix)| suffix)
                .ok_or("malformed fixture key")?;
            let domain = GenerationDomain::from_key_suffix(suffix).ok_or("unknown domain")?;
            Ok((domain, text))
        })
        .collect::<Result<BTreeMap<_, _>, Box<dyn std::error::Error>>>()?;
    let previous_set = GenerationPartSetV1::new(generation_zero, previous_parts)?;
    let previous_manifest = previous_set.build_manifest("save-attempt-0".to_owned())?;
    for (domain, text) in previous_set.parts() {
        shared.insert_raw(&domain.key(generation_zero), text.clone())?;
    }

    let assembled =
        GenerationAssemblyServiceV1::new().assemble(request(complete_parts(generation_one)?)?)?;
    let root = root_for_manifest_with(assembled.manifest(), None, Some(previous_manifest))?;
    let plan = sxb_statestore::GenerationRootPublicationPlanV1::new(assembled.part_set(), &root)?;
    let mut publisher_store = shared.clone();
    RootLastPublisherV1::publish(&plan, &mut publisher_store)?;
    let mut service = SaveReloadServiceV1::new(shared.clone());
    shared.insert_raw(
        &GenerationDomain::Market.key(generation_one),
        "{}".to_owned(),
    )?;
    let outcome = service.load()?;
    let loaded = match outcome {
        RootLastLoadResultV1::Generation(value) => value,
        other => return Err(format!("expected previous generation, got {other:?}").into()),
    };
    assert_eq!(loaded.part_set().generation_id(), generation_zero);
    match loaded.selection() {
        LoadedGenerationSelectionV1::ReadOnlyPrevious { active_diagnostic } => {
            assert!(!active_diagnostic.is_empty());
        }
        LoadedGenerationSelectionV1::Active => {
            return Err("previous fallback must be read-only".into())
        }
    }
    Ok(())
}

#[test]
fn terminal_root_loads_without_generation_selection() -> Result<(), Box<dyn std::error::Error>> {
    let terminal = terminal_root()?;
    let shared = SharedStore::new();
    shared.insert_raw("sector_bourse.root", encode_root(&terminal))?;
    let mut service = SaveReloadServiceV1::new(shared);
    match service.load()? {
        RootLastLoadResultV1::Decommissioned { root } => {
            assert_eq!(root.root_commit_id(), terminal.root_commit_id());
        }
        other => return Err(format!("expected terminal root, got {other:?}").into()),
    }
    Ok(())
}

#[test]
fn owner_thread_boundary_rejects_cross_thread_use() -> Result<(), Box<dyn std::error::Error>> {
    let mut service = SaveReloadServiceV1::new(SharedStore::new());
    let joined = thread::scope(|scope| scope.spawn(move || service.load()).join());
    let result = match joined {
        Ok(result) => result,
        Err(_) => return Err("owner-thread test panicked".into()),
    };
    match result {
        Err(failure) => assert_eq!(failure.code(), SaveReloadErrorCodeV1::OwnerThreadMismatch),
        Ok(_) => return Err("cross-thread use unexpectedly succeeded".into()),
    }
    Ok(())
}

fn terminal_root() -> Result<RootEnvelope, Box<dyn std::error::Error>> {
    let template = decode_root(canonical(TERMINAL_ROOT_JSON))?;
    Ok(RootEnvelope::draft(
        template.root_schema_version(),
        5,
        1,
        1,
        13,
        template.metadata().clone(),
        None,
        None,
        None,
        template.terminal().cloned(),
    )?
    .bind_root_commit_id()?)
}

#[derive(Clone)]
struct SharedStore {
    state: Arc<Mutex<SharedStoreState>>,
}

impl SharedStore {
    fn new() -> Self {
        Self {
            state: Arc::new(Mutex::new(SharedStoreState::default())),
        }
    }

    fn set_fail_put_at(&self, count: usize) {
        if let Ok(mut state) = self.state.lock() {
            state.fail_put_at = Some(count);
        }
    }

    fn set_unstable_root_reads(&self) {
        if let Ok(mut state) = self.state.lock() {
            state.unstable_root_reads = true;
            state.root_read_count = 0;
        }
    }

    fn set_unstable_key(&self, key: String) {
        if let Ok(mut state) = self.state.lock() {
            state.unstable_key = Some(key);
            state.unstable_key_first_read = true;
        }
    }

    fn values_snapshot(&self) -> Result<BTreeMap<String, String>, String> {
        Ok(self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?
            .values
            .clone())
    }

    fn last_operation(&self) -> Result<Option<String>, String> {
        Ok(self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?
            .operations
            .last()
            .cloned())
    }

    fn insert_raw(&self, key: &str, value: String) -> Result<(), String> {
        self.state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?
            .values
            .insert(key.to_owned(), value);
        Ok(())
    }

    fn remove_raw(&self, key: &str) -> Result<(), String> {
        self.state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?
            .values
            .remove(key);
        Ok(())
    }
}

#[derive(Default)]
struct SharedStoreState {
    values: BTreeMap<String, String>,
    operations: Vec<String>,
    put_count: usize,
    fail_put_at: Option<usize>,
    remove_count: usize,
    fail_remove_at: Option<usize>,
    unstable_root_reads: bool,
    root_read_count: usize,
    unstable_key: Option<String>,
    unstable_key_first_read: bool,
}

impl PublicationTextStoreV1 for SharedStore {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        Ok(self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?
            .values
            .keys()
            .cloned()
            .collect())
    }

    fn get(&mut self, key: &str) -> Result<Option<String>, String> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?;
        if state.unstable_key.as_deref() == Some(key) {
            if state.unstable_key_first_read {
                state.unstable_key_first_read = false;
            } else {
                state.unstable_key = None;
                return Ok(state
                    .values
                    .get(key)
                    .map(|value| format!("{value}#unstable")));
            }
        }
        if key == "sector_bourse.root"
            && state.unstable_root_reads
            && state.values.contains_key("sector_bourse.root")
        {
            state.root_read_count = state.root_read_count.saturating_add(1);
            if state.root_read_count == 3 {
                return Ok(state
                    .values
                    .get(key)
                    .map(|value| format!("{value}#unstable")));
            }
        }
        Ok(state.values.get(key).cloned())
    }

    fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?;
        state.put_count = state.put_count.saturating_add(1);
        state.operations.push(format!("put:{key}"));
        if state.fail_put_at == Some(state.put_count) {
            state.fail_put_at = None;
            return Err(format!("injected put failure for {key}"));
        }
        state.values.insert(key.to_owned(), value.to_owned());
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| "shared store lock failed".to_owned())?;
        state.remove_count = state.remove_count.saturating_add(1);
        state.operations.push(format!("remove:{key}"));
        if state.fail_remove_at == Some(state.remove_count) {
            state.fail_remove_at = None;
            return Err(format!("injected remove failure for {key}"));
        }
        state.values.remove(key);
        Ok(())
    }
}

#[test]
fn legacy_history_rejects_values_outside_java_numeric_ranges(
) -> Result<(), Box<dyn std::error::Error>> {
    let generation_id = generation()?;
    for (original, replacement) in [
        (
            "\"committedWalletTransactions\":\"1\"",
            "\"committedWalletTransactions\":\"2147483648\"",
        ),
        (
            "\"latestTick\":\"12\"",
            "\"latestTick\":\"9223372036854775808\"",
        ),
    ] {
        let mut parts = complete_parts(generation_id)?;
        let source = canonical(LEGACY_HISTORY_JSON).replace(original, replacement);
        assert_ne!(source, canonical(LEGACY_HISTORY_JSON));
        parts.insert(GenerationDomain::History.key(generation_id), source);
        assert!(
            GenerationAssemblyServiceV1::new()
                .assemble(request(parts)?)
                .is_err(),
            "out-of-range legacy HISTORY value unexpectedly assembled: {replacement}"
        );
    }
    Ok(())
}
