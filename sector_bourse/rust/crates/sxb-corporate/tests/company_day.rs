//! 测试职责：验证公司日原子事务域、停产基线、快照恢复和拒绝路径。
//! 边界：只使用内存域模型，不访问游戏对象、正式存档或外部服务。
//! 最近修改：2026-12-20。

use sxb_corporate::CompanyLifecyclePolicyV1;
use sxb_corporate::{
    decode_company_day_snapshot, decode_industry_disruption_ledger, derive_company_portable_id_v1,
    encode_company_day_snapshot, encode_company_lifecycle_snapshot,
    encode_industry_disruption_ledger, CompanyCatalogEntryV1, CompanyCatalogV1, CompanyDayDomainV1,
    CompanyDayErrorCodeV1, CompanyDayMutationStatusV1, CompanyDayReasonCodeV1,
    CompanyDaySnapshotV1, CompanyMarketObservationV1, CompanyMarketOwnership,
    CompanyMarketVisibility, CompanyObservationBatchV1, CompanyScanStatus,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionLedgerSnapshotV1,
    ShutdownBaselineDispositionV1, ShutdownBaselineObservationV1,
};
use sxb_types::RatePpm;

type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn company_day_appends_catalog_strictly_and_preserves_existing_entries() -> TestResult {
    let empty = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let company_id = derive_company_portable_id_v1(
        "Some Mod".to_owned(),
        "faction-a".to_owned(),
        "civil".to_owned(),
        "company.faction_a.civil.primary".to_owned(),
    )?;
    let entry = CompanyCatalogEntryV1::new(
        company_id,
        "company.faction_a.civil.primary".to_owned(),
        "Some Mod".to_owned(),
        "faction-a".to_owned(),
        "civil".to_owned(),
        "晨光公司".to_owned(),
        "Dawnlit Company".to_owned(),
        "DWN".to_owned(),
        "RUNTIME_GENERATED".to_owned(),
        "ELIGIBLE_UNLISTED".to_owned(),
    )?;
    let appended = empty.append_catalog_entries(vec![entry.clone()])?;
    assert_eq!(
        appended.lifecycle().catalog().entries(),
        std::slice::from_ref(&entry)
    );
    assert!(appended.append_catalog_entries(vec![entry]).is_err());
    let restored = CompanyDayDomainV1::restore(
        appended.capture_snapshot()?,
        appended.lifecycle().catalog().clone(),
    )?;
    assert_eq!(
        restored.lifecycle().catalog(),
        appended.lifecycle().catalog()
    );
    Ok(())
}

#[test]
fn legacy_lifecycle_rejects_catalog_append_without_silent_catalog_loss() -> TestResult {
    let policy = catalog_policy()?;
    let mut legacy = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let initial = batch(
        "company-batch-legacy-catalog",
        "company-scan-legacy-catalog",
        0,
        1,
        false,
        vec![observation("market-legacy", "instance-legacy")?],
        Vec::new(),
    )?;
    let initial_result = legacy.observe_day(
        &initial,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(initial_result.status(), CompanyDayMutationStatusV1::Applied);
    let before = legacy.capture_snapshot()?;

    let company_id = derive_company_portable_id_v1(
        "Some Mod".to_owned(),
        "faction-a".to_owned(),
        "civil".to_owned(),
        "company.faction_a.civil.primary".to_owned(),
    )?;
    let addition = CompanyCatalogEntryV1::new(
        company_id,
        "company.faction_a.civil.primary".to_owned(),
        "Some Mod".to_owned(),
        "faction-a".to_owned(),
        "civil".to_owned(),
        "晨光公司".to_owned(),
        "Dawnlit Company".to_owned(),
        "DWN".to_owned(),
        "RUNTIME_GENERATED".to_owned(),
        "ELIGIBLE_UNLISTED".to_owned(),
    )?;

    // 无 catalog_origin 的旧式财团快照在恢复时只能保持空目录语义。追加必须在发布前
    // 明确拒绝；绝不能返回 APPLIED 后把候选目录恢复为空，从而让调用方误以为新条目已生效。
    assert!(legacy.append_catalog_entries(vec![addition]).is_err());
    assert_eq!(legacy.capture_snapshot()?, before);
    Ok(())
}

#[test]
fn shutdown_ledger_matches_legacy_hashes_and_round_trips() -> TestResult {
    let day_zero_empty = IndustryDisruptionLedgerSnapshotV1::new(0, Vec::new())?;
    assert_eq!(
        day_zero_empty.observation_hash(),
        "d10ed68bd973e0c97cb8c88692a26b407d1916876ff8f74485c2a9a6d060283f"
    );
    assert_eq!(
        day_zero_empty.state_hash(),
        "eda14ff1c4b1969136f719b3e33fe07b021472485cdba903ee6565fd209add72"
    );

    let empty = IndustryDisruptionLedgerSnapshotV1::empty()?;
    assert!(empty.is_empty());
    assert_eq!(-1, empty.last_game_day());
    assert_eq!("", empty.observation_hash());
    let empty_company_day = CompanyDaySnapshotV1::empty()?;
    assert_eq!(
        decode_company_day_snapshot(&encode_company_day_snapshot(&empty_company_day)?)?,
        empty_company_day
    );

    let first = evidence("market-b:industry-b", Some(20), Some(2_000), true)?;
    let second = evidence("market-a:industry-a", Some(10), Some(1_000), false)?;
    let ledger = IndustryDisruptionLedgerSnapshotV1::new(1, vec![first, second])?;
    assert_eq!("market-a:industry-a", ledger.facilities()[0].facility_id());
    assert_eq!("market-b:industry-b", ledger.facilities()[1].facility_id());

    let encoded = encode_industry_disruption_ledger(&ledger)?;
    assert_eq!(decode_industry_disruption_ledger(&encoded)?, ledger);
    assert!(decode_industry_disruption_ledger(&encoded.replacen(
        "\"last_game_day\":1",
        "\"last_game_day\":2",
        1
    ))
    .is_err());
    Ok(())
}

#[test]
fn company_day_applies_replays_snapshots_and_rolls_back_atomically() -> TestResult {
    let policy = policy()?;
    let batch = batch(
        "company-batch-day-1",
        "company-scan-day-1",
        0,
        1,
        false,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let first_evidence = evidence("market-a:industry-a", Some(30_000), Some(60_000), false)?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let before = domain.capture_snapshot()?;

    let observation = sxb_corporate::CompanyDayObservationV1::new(
        batch.clone(),
        policy.clone(),
        1,
        vec![first_evidence.clone()],
    );
    let mut candidate = domain.prepare(&observation)?;
    assert_eq!(
        candidate.result().status(),
        CompanyDayMutationStatusV1::Applied
    );
    assert_eq!(
        candidate.result().shutdown_baseline(),
        ShutdownBaselineDispositionV1::Applied
    );
    let committed = domain.commit_prepared(&mut candidate)?;
    assert_eq!(committed.status(), CompanyDayMutationStatusV1::Applied);
    assert!(candidate.is_published());
    assert_eq!(domain.lifecycle().all().len(), 1);
    assert_eq!(domain.shutdown_baseline().last_game_day(), 1);
    let after = domain.capture_snapshot()?;
    assert_ne!(after.state_hash(), before.state_hash());

    domain.rollback_prepared(&mut candidate)?;
    assert!(!candidate.is_published());
    assert_eq!(domain.capture_snapshot()?, before);

    let mut candidate = domain.prepare(&observation)?;
    domain.commit_prepared(&mut candidate)?;
    assert_eq!(domain.capture_snapshot()?, after);

    let replay = domain.observe(&observation)?;
    assert_eq!(replay.status(), CompanyDayMutationStatusV1::Replayed);
    assert_eq!(
        replay.shutdown_baseline(),
        ShutdownBaselineDispositionV1::Replayed
    );
    assert_eq!(domain.capture_snapshot()?, after);

    let encoded = encode_company_day_snapshot(&after)?;
    let decoded = decode_company_day_snapshot(&encoded)?;
    assert_eq!(decoded, after);
    let restored = CompanyDayDomainV1::restore(decoded, CompanyCatalogV1::empty())?;
    assert_eq!(restored.capture_snapshot()?, after);

    let legacy_lifecycle =
        encode_company_lifecycle_snapshot(&domain.lifecycle().capture_snapshot()?)?;
    let legacy_wrapped = decode_company_day_snapshot(&legacy_lifecycle)?;
    assert!(legacy_wrapped.shutdown_baseline().is_empty());
    assert_eq!(
        legacy_wrapped.lifecycle().state_hash(),
        after.lifecycle().state_hash()
    );
    Ok(())
}

#[test]
fn company_day_rejects_old_day_duplicate_and_conflicts_without_mutation() -> TestResult {
    let policy = policy()?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let day_two = batch(
        "company-batch-day-2",
        "company-scan-day-2",
        0,
        2,
        false,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let applied = domain.observe_day(
        &day_two,
        &policy,
        2,
        ShutdownBaselineObservationV1::Complete(vec![evidence(
            "market-a:industry-a",
            Some(30_000),
            Some(60_000),
            false,
        )?]),
    )?;
    assert_eq!(applied.status(), CompanyDayMutationStatusV1::Applied);
    let committed = domain.capture_snapshot()?;

    let old_day = batch(
        "company-batch-day-1-late",
        "company-scan-day-1-late",
        0,
        1,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let old_result = domain.observe_day(
        &old_day,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(
        old_result.reason_code(),
        Some(CompanyDayReasonCodeV1::GameDayRegressed)
    );
    assert_eq!(domain.capture_snapshot()?, committed);

    let overlapping = batch(
        "company-batch-overlap",
        "company-scan-overlap",
        1,
        3,
        true,
        vec![observation("market-a", "instance-a")?],
        vec!["market-a".to_owned()],
    )?;
    let overlap_result = domain.observe_day(
        &overlapping,
        &policy,
        3,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(
        overlap_result.reason_code(),
        Some(CompanyDayReasonCodeV1::OverlappingMarketEvidence)
    );

    let duplicate = batch(
        "company-batch-duplicate",
        "company-scan-duplicate",
        1,
        3,
        true,
        vec![
            observation("market-a", "instance-a")?,
            observation("market-a", "instance-b")?,
        ],
        Vec::new(),
    )?;
    let duplicate_result = domain.observe_day(
        &duplicate,
        &policy,
        3,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(
        duplicate_result.reason_code(),
        Some(CompanyDayReasonCodeV1::DuplicateMarketObservation)
    );

    let same_day_refresh = batch(
        "company-batch-day-2-refresh",
        "company-scan-day-2-refresh",
        1,
        2,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let refresh = domain.observe_day(
        &same_day_refresh,
        &policy,
        2,
        ShutdownBaselineObservationV1::Complete(vec![evidence(
            "market-a:industry-a",
            Some(40_000),
            Some(60_000),
            false,
        )?]),
    )?;
    assert_eq!(refresh.status(), CompanyDayMutationStatusV1::Applied);
    let committed = domain.capture_snapshot()?;

    let same_day = batch(
        "company-batch-day-2-second",
        "company-scan-day-2-second",
        2,
        2,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let same_day_conflict = domain.observe_day(
        &same_day,
        &policy,
        2,
        ShutdownBaselineObservationV1::Complete(vec![evidence(
            "market-a:industry-a",
            Some(50_000),
            Some(60_000),
            false,
        )?]),
    )?;
    assert_eq!(
        same_day_conflict.reason_code(),
        Some(CompanyDayReasonCodeV1::ShutdownDayConflict)
    );
    assert_eq!(domain.capture_snapshot()?, committed);

    let conflicting_batch = batch_with_key(
        "company-batch-day-2",
        "company-batch-day-2",
        1,
        2,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let idempotency = domain.observe_day(
        &conflicting_batch,
        &policy,
        2,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(idempotency.status(), CompanyDayMutationStatusV1::Conflict);
    assert_eq!(
        idempotency.reason_code(),
        Some(CompanyDayReasonCodeV1::IdempotencyConflict)
    );
    assert_eq!(domain.capture_snapshot()?, committed);
    Ok(())
}

#[test]
fn live_unprojected_market_is_removed_without_fake_deletion_evidence() -> TestResult {
    let policy = policy()?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let first = batch(
        "company-batch-live-unprojected-1",
        "company-scan-live-unprojected-1",
        0,
        1,
        false,
        vec![
            observation("market-a", "instance-a")?,
            observation("market-b", "instance-b")?,
        ],
        Vec::new(),
    )?;
    let first_result = domain.observe_day(
        &first,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(first_result.status(), CompanyDayMutationStatusV1::Applied);

    // 当前契约：market-b 仍由宿主星区观测，只是被公司投影排除，组装层不会把它写成删除
    // 证据；生命周期必须把这类合法缺口从本公司覆盖中移除，不能报 MarketCoverageMissing
    // 或留下永久 MarketMissing blocker。
    let second = batch(
        "company-batch-live-unprojected-2",
        "company-scan-live-unprojected-2",
        1,
        2,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let second_result = domain.observe_day(
        &second,
        &policy,
        2,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(second_result.status(), CompanyDayMutationStatusV1::Applied);
    let state = domain
        .lifecycle()
        .all()
        .into_iter()
        .next()
        .ok_or("company state missing")?;
    assert_eq!(state.covered_market_ids(), &["market-a".to_owned()]);
    assert!(state.missing_market_ids().is_empty());
    assert_eq!(second_result.reason_code(), None);
    Ok(())
}

#[test]
fn appended_catalog_entry_observes_next_day_after_market_transfer() -> TestResult {
    let policy = catalog_policy()?;
    let old_company_id = derive_company_portable_id_v1(
        "EmergentThreats_IX_Revival".to_owned(),
        "ix_battlegroup".to_owned(),
        "industry".to_owned(),
        "company.ix_battlegroup.parallax_defense_group".to_owned(),
    )?;
    let old_entry = CompanyCatalogEntryV1::new(
        old_company_id.clone(),
        "company.ix_battlegroup.parallax_defense_group".to_owned(),
        "EmergentThreats_IX_Revival".to_owned(),
        "ix_battlegroup".to_owned(),
        "industry".to_owned(),
        "视差防务集团".to_owned(),
        "Parallax Defense Group".to_owned(),
        "PXD".to_owned(),
        "MANUAL".to_owned(),
        "PUBLIC".to_owned(),
    )?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::of(vec![old_entry])?)?;
    let first = batch(
        "company-batch-transfer-1",
        "company-scan-transfer-1",
        0,
        1,
        false,
        vec![
            faction_observation(
                "ix_marzanna_market",
                "ix-instance-marzanna",
                "ix_battlegroup",
                'a',
            )?,
            faction_observation(
                "ix_vertex_market",
                "ix-instance-vertex",
                "ix_battlegroup",
                'b',
            )?,
        ],
        Vec::new(),
    )?;
    let first_result = domain.observe_day(
        &first,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(first_result.status(), CompanyDayMutationStatusV1::Applied);

    // 场景不变量：既有 committed 目录追加新势力条目后，原公司保留的市场继续观察，
    // 被接手的市场改投到新目录公司。下一日必须同时完成原公司缩围与新公司注册，
    // 不能因为原覆盖集合里仍记着被接手市场而报 MARKET_COVERAGE_MISSING。
    let new_company_id = derive_company_portable_id_v1(
        "Red_stripe".to_owned(),
        "red_stripe_vower".to_owned(),
        "industry".to_owned(),
        "company.red_stripe_vower.vowbound_industrial_group".to_owned(),
    )?;
    let new_entry = CompanyCatalogEntryV1::new(
        new_company_id.clone(),
        "company.red_stripe_vower.vowbound_industrial_group".to_owned(),
        "Red_stripe".to_owned(),
        "red_stripe_vower".to_owned(),
        "industry".to_owned(),
        "断桅船台".to_owned(),
        "Brokenmast Slipways".to_owned(),
        "BMS".to_owned(),
        "MANUAL".to_owned(),
        "PUBLIC".to_owned(),
    )?;
    let mut appended = domain.append_catalog_entries(vec![new_entry])?;
    let second = batch(
        "company-batch-transfer-2",
        "company-scan-transfer-2",
        1,
        2,
        true,
        vec![
            faction_observation(
                "ix_marzanna_market",
                "red-instance-marzanna",
                "red_stripe_vower",
                'c',
            )?,
            faction_observation(
                "ix_vertex_market",
                "ix-instance-vertex",
                "ix_battlegroup",
                'b',
            )?,
        ],
        Vec::new(),
    )?;
    let second_result = appended.observe_day(
        &second,
        &policy,
        2,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(second_result.status(), CompanyDayMutationStatusV1::Applied);
    assert_eq!(second_result.reason_code(), None);

    let old_state = appended
        .lifecycle()
        .find(&old_company_id)
        .ok_or("old company state missing")?;
    assert_eq!(
        old_state.covered_market_ids(),
        &["ix_vertex_market".to_owned()]
    );
    assert!(old_state.missing_market_ids().is_empty());
    let new_state = appended
        .lifecycle()
        .find(&new_company_id)
        .ok_or("new company state missing")?;
    assert_eq!(
        new_state.covered_market_ids(),
        &["ix_marzanna_market".to_owned()]
    );
    Ok(())
}

#[test]
fn company_day_enforces_capture_order_baseline_ahead_and_catalog_identity() -> TestResult {
    let policy = policy()?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let first = batch(
        "company-batch-seq",
        "company-scan-seq",
        5,
        1,
        false,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    domain.observe_day(
        &first,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    let out_of_order = batch(
        "company-batch-seq-old",
        "company-scan-seq-old",
        5,
        1,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let out_of_order_result = domain.observe_day(
        &out_of_order,
        &policy,
        1,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(
        out_of_order_result.reason_code(),
        Some(CompanyDayReasonCodeV1::CaptureSequenceOutOfOrder)
    );

    let lifecycle = domain.lifecycle().capture_snapshot()?;
    let ahead_ledger = IndustryDisruptionLedgerSnapshotV1::new(10, Vec::new())?;
    let ahead_snapshot = CompanyDaySnapshotV1::new(lifecycle, ahead_ledger)?;
    let mut ahead_domain = CompanyDayDomainV1::restore(ahead_snapshot, CompanyCatalogV1::empty())?;
    let next = batch(
        "company-batch-ahead",
        "company-scan-ahead",
        0,
        2,
        true,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    let ahead_result = ahead_domain.observe_day(
        &next,
        &policy,
        2,
        ShutdownBaselineObservationV1::Complete(Vec::new()),
    )?;
    assert_eq!(
        ahead_result.reason_code(),
        Some(CompanyDayReasonCodeV1::ShutdownDayRegressed)
    );

    let invalid_catalog_entry = CompanyCatalogEntryV1::new(
        "company.v1.not-derived".to_owned(),
        "profile-a".to_owned(),
        "vanilla".to_owned(),
        "hegemony".to_owned(),
        "industry".to_owned(),
        "天工集团".to_owned(),
        "Tiangong".to_owned(),
        "TG01".to_owned(),
        "builtin".to_owned(),
        "active".to_owned(),
    )?;
    let invalid_catalog = CompanyCatalogV1::of(vec![invalid_catalog_entry])?;
    let error = CompanyDayDomainV1::new(invalid_catalog)
        .err()
        .ok_or("invalid catalog was accepted")?;
    assert_eq!(error.code(), CompanyDayErrorCodeV1::SnapshotCorrupt);
    assert!(error.message().contains("does not recompute"));
    Ok(())
}

#[test]
fn snapshot_tamper_and_restore_failure_keep_old_state() -> TestResult {
    let snapshot = CompanyDaySnapshotV1::empty()?;
    let encoded = encode_company_day_snapshot(&snapshot)?;
    let tampered = encoded.replacen(snapshot.state_hash(), &"0".repeat(64), 1);
    assert!(decode_company_day_snapshot(&tampered).is_err());

    let mut legacy: serde_json::Value = serde_json::from_str(&encoded)?;
    legacy
        .as_object_mut()
        .ok_or("snapshot was not an object")?
        .remove("shutdown_baseline");
    assert_eq!(decode_company_day_snapshot(&legacy.to_string())?, snapshot);

    let domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let before = domain.capture_snapshot()?;
    assert_eq!(domain.capture_snapshot()?, before);
    Ok(())
}

#[test]
fn deletion_evidence_closes_known_market_without_rewriting_shutdown_baseline() -> TestResult {
    let policy = policy()?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    let first = batch(
        "company-batch-closure-1",
        "company-scan-closure-1",
        0,
        1,
        false,
        vec![observation("market-a", "instance-a")?],
        Vec::new(),
    )?;
    domain.observe_day(
        &first,
        &policy,
        1,
        ShutdownBaselineObservationV1::Complete(vec![evidence(
            "market-a:industry-a",
            Some(30_000),
            Some(60_000),
            false,
        )?]),
    )?;
    let baseline_before = domain.shutdown_baseline().clone();
    let deletion = batch(
        "company-batch-closure-2",
        "company-scan-closure-2",
        0,
        2,
        true,
        Vec::new(),
        vec!["market-a".to_owned()],
    )?;
    let result = domain.observe_day(
        &deletion,
        &policy,
        2,
        ShutdownBaselineObservationV1::NotObserved,
    )?;
    assert_eq!(result.status(), CompanyDayMutationStatusV1::Applied);
    assert_eq!(
        result.shutdown_baseline(),
        ShutdownBaselineDispositionV1::Unchanged
    );
    assert_eq!(domain.shutdown_baseline(), &baseline_before);
    assert!(domain
        .lifecycle()
        .all()
        .first()
        .is_some_and(|state| !state.missing_market_ids().is_empty()));
    Ok(())
}

fn policy() -> Result<CompanyLifecyclePolicyV1, Box<dyn std::error::Error>> {
    Ok(CompanyLifecyclePolicyV1::new(
        1,
        1,
        "company-day-test-v1".to_owned(),
        2,
        100,
        200,
        RatePpm::from_unit_interval(500_000)?,
        true,
        1,
        RatePpm::from_unit_interval(600_000)?,
        200,
        300,
        2,
        2,
        2,
        1,
        2,
        3,
        RatePpm::from_unit_interval(400_000)?,
        RatePpm::from_unit_interval(250_000)?,
        2,
    )?)
}

fn catalog_policy() -> Result<CompanyLifecyclePolicyV1, Box<dyn std::error::Error>> {
    Ok(CompanyLifecyclePolicyV1::new(
        1,
        1,
        "company-day-catalog-test-v1".to_owned(),
        2,
        100,
        200,
        RatePpm::from_unit_interval(500_000)?,
        false,
        1,
        RatePpm::from_unit_interval(600_000)?,
        200,
        300,
        2,
        2,
        2,
        1,
        2,
        3,
        RatePpm::from_unit_interval(400_000)?,
        RatePpm::from_unit_interval(250_000)?,
        2,
    )?)
}

fn observation(
    market_id: &str,
    instance_id: &str,
) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
    faction_observation(market_id, instance_id, "hegemony", 'a')
}

fn faction_observation(
    market_id: &str,
    instance_id: &str,
    faction_id: &str,
    fingerprint_byte: char,
) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
    Ok(CompanyMarketObservationV1::new(
        market_id.to_owned(),
        instance_id.to_owned(),
        fingerprint_byte.to_string().repeat(64),
        Some(faction_id.to_owned()),
        CompanyMarketOwnership::Npc,
        CompanyMarketVisibility::Visible,
        "heavy_industry".to_owned(),
        true,
        RatePpm::from_unit_interval(800_000)?,
        1_000,
        2_000,
        true,
        true,
        1,
        false,
    )?)
}

#[test]
fn committed_hashes_match_captured_snapshot_across_one_year_of_history() -> TestResult {
    let policy = policy()?;
    let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
    for day in 1..=366_u64 {
        let batch = batch(
            &format!("company-batch-long-{day:04}"),
            &format!("company-scan-long-{day:04}"),
            0,
            day,
            true,
            vec![observation("market-a", "instance-a")?],
            Vec::new(),
        )?;
        let result = domain.observe_day(
            &batch,
            &policy,
            day,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(result.status(), CompanyDayMutationStatusV1::Applied);
    }
    let snapshot = domain.capture_snapshot()?;
    assert_eq!(domain.state_hash()?, snapshot.state_hash());
    assert_eq!(
        domain.committed_snapshot_state_hash()?,
        snapshot.state_hash()
    );
    assert_eq!(
        domain.committed_lifecycle_state_hash()?,
        snapshot.lifecycle().state_hash()
    );
    let (snapshot_hash, lifecycle_hash) = domain.committed_snapshot_hashes()?;
    assert_eq!(snapshot_hash, snapshot.state_hash());
    assert_eq!(lifecycle_hash, snapshot.lifecycle().state_hash());
    let cloned = domain.clone();
    assert_eq!(cloned.capture_snapshot()?, snapshot);
    Ok(())
}

fn batch(
    idempotency_key: &str,
    scan_id: &str,
    capture_sequence: u64,
    game_day: u64,
    baseline_ready: bool,
    observations: Vec<CompanyMarketObservationV1>,
    deletion_evidence_market_ids: Vec<String>,
) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
    batch_with_key(
        idempotency_key,
        scan_id,
        capture_sequence,
        game_day,
        baseline_ready,
        observations,
        deletion_evidence_market_ids,
    )
}

fn batch_with_key(
    idempotency_key: &str,
    scan_id: &str,
    capture_sequence: u64,
    game_day: u64,
    baseline_ready: bool,
    observations: Vec<CompanyMarketObservationV1>,
    deletion_evidence_market_ids: Vec<String>,
) -> Result<CompanyObservationBatchV1, Box<dyn std::error::Error>> {
    Ok(CompanyObservationBatchV1::new(
        scan_id.to_owned(),
        idempotency_key.to_owned(),
        capture_sequence,
        game_day,
        CompanyScanStatus::Complete,
        true,
        baseline_ready,
        1,
        "b".repeat(64),
        observations,
        deletion_evidence_market_ids,
    )?)
}

fn evidence(
    facility_id: &str,
    income: Option<i64>,
    remaining: Option<i64>,
    functional: bool,
) -> Result<IndustryDisruptionFacilityEvidenceV1, Box<dyn std::error::Error>> {
    Ok(IndustryDisruptionFacilityEvidenceV1::new(
        facility_id.to_owned(),
        income,
        remaining,
        Some(0),
        Some(0),
        functional,
        !functional,
    )?)
}
