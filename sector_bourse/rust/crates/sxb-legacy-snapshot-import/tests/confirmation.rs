//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/tests/confirmation.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   验证显式确认的稳定令牌、确定性交接身份、令牌与证据摘要绑定，以及阻断、冲突、不支持、字节变化和乱序输入的失败闭合。
//!
//! 边界与不变量：
//!   测试只构造内存中的输入与固定 fixture，不写 StateStore 或磁盘；期望哈希由测试内独立 SHA-256 计算，不调用被测确认实现生成期望。
//!
//! 已知风险：
//!   测试向量只覆盖当前确认契约版本的令牌与交接摘要域；格式版本变化时必须同步更新冻结期望。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use sxb_corporate::{CompaniesStatePartV1, CorporateStatePartV1};
use sxb_legacy_snapshot_import::{
    confirm, preview, reconstruct, LegacyConfirmationError, LegacyConfirmationErrorCode,
    LegacyConfirmationToken, LegacyDomain, LegacyDomainModel, LegacyGapCode, LegacyImportPreview,
    LegacyImportStatus, LegacyReconstructionStatus, LegacySnapshotInput, LegacyStorageEntry,
};
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_types::GenerationId;

type TestResult = Result<(), Box<dyn std::error::Error>>;

const MARKET: &str = include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const MARKET_V5: &str = include_str!("vectors/market-v5.json");
const MARKET_V2_PARTICIPANT_CONTEXT: &str =
    include_str!("vectors/market-v2-single-participant-context.json");
const POSITIONS: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS: &str = include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
const COMPANIES: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const JOURNAL_V1: &str = include_str!("../../../fixtures/journal/sector-bourse-journal-v1.json");
const LIVE_SNAPSHOT: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");

const GENERATION: &str = "0000000001";
const POLICY_HASH: &str = "30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1";
const ACCOUNTS_STATE_HASH: &str =
    "sha256:8c9cfc24d8b70ecd2f849db75849aa1a866326d8b432c193d29e9ced404efe8e";
const LIVE_HASH: &str = "d0eb15b43ebd2b3148143e4b110c44d5e3f84d3925d418f15c5ff020293be907";
const TOKEN_HASH_DOMAIN_V1: &[u8] = b"SXB_LEGACY_SNAPSHOT_IMPORT_CONFIRMATION_TOKEN_V1\0";
const HANDOFF_HASH_DOMAIN_V1: &[u8] = b"SXB_LEGACY_SNAPSHOT_IMPORT_HANDOFF_V1\0";

#[test]
fn confirms_complete_input_with_stable_token_and_handoff() -> TestResult {
    let input = ready_input()?;
    let original = input.clone();
    let derived_preview = preview(&input);
    assert_eq!(
        derived_preview.status(),
        LegacyImportStatus::NeedsConfirmation
    );
    assert!(derived_preview.missing().is_empty(), "{derived_preview:?}");
    assert!(
        derived_preview.conflicts().is_empty(),
        "{derived_preview:?}"
    );
    assert!(
        derived_preview.rejections().is_empty(),
        "{derived_preview:?}"
    );
    let derived_reconstruction = reconstruct(&input);
    assert_eq!(
        derived_reconstruction.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        derived_reconstruction.gaps()
    );

    let token = LegacyConfirmationToken::from_preview(&derived_preview)?;
    let repeated_token = LegacyConfirmationToken::from_preview(&derived_preview)?;
    assert_eq!(token, repeated_token);
    assert_eq!(token.schema_version(), 1);
    assert_eq!(
        token.evidence_sha256(),
        derived_preview.evidence().aggregate_sha256()
    );
    assert_eq!(
        token.token_sha256(),
        expected_token_sha256(token.evidence_sha256())
    );
    assert_eq!(token.token_sha256().len(), 71);

    let handoff = confirm(&input, &token)?;
    let repeated_handoff = confirm(&input, &token)?;
    assert_eq!(handoff, repeated_handoff);
    assert_eq!(input, original);
    assert_eq!(handoff.schema_version(), 1);
    assert_eq!(handoff.confirmation_token(), &token);
    assert_eq!(handoff.evidence_sha256(), token.evidence_sha256());
    assert_eq!(
        handoff.handoff_sha256(),
        expected_handoff_sha256(token.token_sha256(), token.evidence_sha256())
    );
    assert_eq!(handoff.handoff_sha256().len(), 71);
    assert_eq!(handoff.reconstruction(), &derived_reconstruction);
    assert!(handoff.reconstruction().is_ready_for_confirmation());
    assert!(handoff.reconstruction().gaps().is_empty());
    assert_eq!(
        handoff
            .reconstruction()
            .preview()
            .evidence()
            .aggregate_sha256(),
        handoff.evidence_sha256()
    );

    let serialized = serde_json::to_value(&handoff)?;
    assert_eq!(serialized["schema_version"].as_u64(), Some(1));
    assert_eq!(
        serialized["evidence_sha256"].as_str(),
        Some(handoff.evidence_sha256())
    );
    assert_eq!(
        serialized["handoff_sha256"].as_str(),
        Some(handoff.handoff_sha256())
    );

    let consumed = handoff.into_reconstruction();
    assert_eq!(consumed, derived_reconstruction);
    Ok(())
}

#[test]
fn confirms_complete_sealed_market_v5_without_sealed_gap() -> TestResult {
    let input = sealed_market_v5_input(trim(MARKET_V5))?;
    let derived_preview = preview(&input);
    assert_eq!(
        derived_preview.status(),
        LegacyImportStatus::NeedsConfirmation,
        "{derived_preview:?}"
    );
    assert_eq!(derived_preview.versions().market_encoding(), Some(5));
    assert!(derived_preview.missing().is_empty());
    assert!(derived_preview.conflicts().is_empty());
    assert!(derived_preview.rejections().is_empty());

    let derived_reconstruction = reconstruct(&input);
    assert_eq!(
        derived_reconstruction.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        derived_reconstruction.gaps()
    );
    assert!(derived_reconstruction.gaps().is_empty());
    let market = derived_reconstruction
        .domain(LegacyDomain::Market)
        .ok_or("missing reconstructed v5 market")?;
    let LegacyDomainModel::Market(model) = market.model().ok_or("market v5 should decode")? else {
        return Err("wrong v5 market model variant".into());
    };
    assert_eq!(model.encoding_version(), 5);
    assert!(model.sealed_portfolio().is_some());

    let token = LegacyConfirmationToken::from_preview(&derived_preview)?;
    let handoff = confirm(&input, &token)?;
    assert_eq!(
        handoff.reconstruction().status(),
        LegacyReconstructionStatus::ReadyForConfirmation
    );
    assert!(handoff
        .reconstruction()
        .domain(LegacyDomain::Market)
        .ok_or("missing confirmed v5 market")?
        .is_complete());

    let tampered = MARKET_V5.replacen("\"state_hash\":\"a747", "\"state_hash\":\"b747", 1);
    assert_ne!(trim(&tampered), trim(MARKET_V5));
    let tampered_input = sealed_market_v5_input(trim(&tampered))?;
    let tampered_preview = preview(&tampered_input);
    assert_eq!(
        tampered_preview.status(),
        LegacyImportStatus::NeedsConfirmation
    );
    let tampered_token = LegacyConfirmationToken::from_preview(&tampered_preview)?;
    let error = confirmation_error(&tampered_input, &tampered_token)?;
    assert_eq!(
        error.code(),
        LegacyConfirmationErrorCode::ReconstructionNotReady
    );
    assert_eq!(
        error.reconstruction_status(),
        Some(LegacyReconstructionStatus::PartialGaps)
    );
    let gap = error
        .gaps()
        .iter()
        .find(|gap| gap.domain() == Some(LegacyDomain::Market))
        .ok_or("tampered v5 market should report a business gap")?;
    assert_eq!(gap.code(), LegacyGapCode::MarketBusinessDecoderFailed);
    assert!(gap.message().contains("state_hash mismatch"), "{gap:?}");
    Ok(())
}

#[test]
fn confirmation_handoff_preserves_participant_context_in_reconstruction() -> TestResult {
    let input = sealed_market_v5_input(trim(MARKET_V2_PARTICIPANT_CONTEXT))?;
    let original = input.clone();
    let derived_preview = preview(&input);
    assert_eq!(
        derived_preview.status(),
        LegacyImportStatus::NeedsConfirmation,
        "{derived_preview:?}"
    );
    let token = LegacyConfirmationToken::from_preview(&derived_preview)?;
    let handoff = confirm(&input, &token)?;
    assert_eq!(input, original);
    assert_eq!(
        handoff.reconstruction().status(),
        LegacyReconstructionStatus::ReadyForConfirmation
    );
    assert!(handoff.reconstruction().gaps().is_empty());
    let market = handoff
        .reconstruction()
        .domain(LegacyDomain::Market)
        .ok_or("missing confirmed participant-context market")?;
    assert!(market.is_complete());
    assert!(market
        .normalized_output()
        .ok_or("missing confirmed participant-context normalized output")?
        .contains("SXB-PMC-1:"));
    let LegacyDomainModel::Market(model) = market
        .model()
        .ok_or("missing confirmed participant-context market model")?
    else {
        return Err("wrong participant-context market model".into());
    };
    assert_eq!(model.participant_contexts().len(), 1);
    assert!(model.full_portfolio().is_none());
    assert!(model.legacy_participant_portfolio().is_some());

    let serialized = serde_json::to_string(&handoff)?;
    assert!(serialized.contains("\"participant_contexts\":"));
    assert!(serialized.contains("SXB-PMC-1:"));
    Ok(())
}

#[test]
fn rejects_token_mismatch_and_accepts_the_matching_input() -> TestResult {
    let first_input = ready_input()?;
    let first_token = confirmation_token(&first_input)?;

    let mut second_entries = first_input.entries().to_vec();
    second_entries.push(LegacyStorageEntry::from_text(
        "unexpected.sidecar",
        "opaque-v1",
    ));
    let second_input = LegacySnapshotInput::new(second_entries);
    let second_preview = preview(&second_input);
    assert!(second_preview.needs_confirmation(), "{second_preview:?}");
    assert_eq!(second_preview.out_of_scope().len(), 1);
    assert!(reconstruct(&second_input).is_ready_for_confirmation());

    let error = confirmation_error(&second_input, &first_token)?;
    assert_eq!(
        error.code(),
        LegacyConfirmationErrorCode::ConfirmationTokenMismatch
    );
    assert_eq!(
        error.actual_evidence_sha256(),
        second_preview.evidence().aggregate_sha256()
    );
    assert_eq!(
        error.expected_evidence_sha256(),
        Some(first_token.evidence_sha256())
    );
    assert_eq!(
        error.reconstruction_status(),
        Some(LegacyReconstructionStatus::ReadyForConfirmation)
    );
    assert!(error.gaps().is_empty());

    let second_token = confirmation_token(&second_input)?;
    assert_ne!(first_token, second_token);
    let confirmed = confirm(&second_input, &second_token)?;
    assert_eq!(
        confirmed.reconstruction().status(),
        LegacyReconstructionStatus::ReadyForConfirmation
    );
    Ok(())
}

#[test]
fn blocked_conflicting_unsupported_and_incomplete_inputs_fail_closed() -> TestResult {
    let ready = ready_input()?;
    let ready_token = confirmation_token(&ready)?;

    let corporate_key = domain_key(LegacyDomain::Corporate);
    let blocked_entries = ready
        .entries()
        .iter()
        .filter(|entry| entry.key_bytes() != corporate_key.as_bytes())
        .cloned()
        .collect();
    let blocked = LegacySnapshotInput::new(blocked_entries);
    assert_blocked_preview(
        &blocked,
        &ready_token,
        LegacyConfirmationErrorCode::PreviewBlocked,
    )?;

    let market_key = domain_key(LegacyDomain::Market);
    let mut conflict_entries = ready.entries().to_vec();
    let duplicate_market = conflict_entries
        .iter()
        .find(|entry| entry.key_bytes() == market_key.as_bytes())
        .cloned()
        .ok_or("missing market entry")?;
    conflict_entries.push(duplicate_market);
    let conflict = LegacySnapshotInput::new(conflict_entries);
    assert_blocked_preview(
        &conflict,
        &ready_token,
        LegacyConfirmationErrorCode::PreviewConflict,
    )?;

    let history_key = domain_key(LegacyDomain::History);
    let mut unsupported_entries = ready.entries().to_vec();
    let history_index = unsupported_entries
        .iter()
        .position(|entry| entry.key_bytes() == history_key.as_bytes())
        .ok_or("missing history entry")?;
    unsupported_entries[history_index] =
        LegacyStorageEntry::from_text(history_key, "SXB-RUST-LIVE-V7\nnot-supported");
    let unsupported = LegacySnapshotInput::new(unsupported_entries);
    assert_blocked_preview(
        &unsupported,
        &ready_token,
        LegacyConfirmationErrorCode::PreviewUnsupported,
    )?;

    let incomplete = partial_gap_input();
    let incomplete_preview = preview(&incomplete);
    assert!(
        incomplete_preview.needs_confirmation(),
        "{incomplete_preview:?}"
    );
    let incomplete_reconstruction = reconstruct(&incomplete);
    assert_eq!(
        incomplete_reconstruction.status(),
        LegacyReconstructionStatus::PartialGaps
    );
    assert!(!incomplete_reconstruction.gaps().is_empty());
    let incomplete_token = LegacyConfirmationToken::from_preview(&incomplete_preview)?;
    let incomplete_error = confirmation_error(&incomplete, &incomplete_token)?;
    assert_eq!(
        incomplete_error.code(),
        LegacyConfirmationErrorCode::ReconstructionNotReady
    );
    assert_eq!(
        incomplete_error.reconstruction_status(),
        Some(LegacyReconstructionStatus::PartialGaps)
    );
    assert!(!incomplete_error.gaps().is_empty());
    assert_eq!(
        incomplete_error.expected_evidence_sha256(),
        Some(incomplete_token.evidence_sha256())
    );
    Ok(())
}

#[test]
fn same_token_rejects_changed_bytes_and_entry_order() -> TestResult {
    let base = ready_input()?;
    let mut entries = base.entries().to_vec();
    entries.push(LegacyStorageEntry::from_text(
        "unexpected.sidecar",
        "opaque-v1",
    ));
    let original = LegacySnapshotInput::new(entries);
    let token = confirmation_token(&original)?;
    assert!(preview(&original).needs_confirmation());
    assert!(reconstruct(&original).is_ready_for_confirmation());

    let mut changed_entries = original.entries().to_vec();
    let last = changed_entries.pop().ok_or("missing sidecar entry")?;
    assert_eq!(last.value_bytes(), b"opaque-v1");
    changed_entries.push(LegacyStorageEntry::from_text(
        "unexpected.sidecar",
        "opaque-v2",
    ));
    let changed = LegacySnapshotInput::new(changed_entries);
    assert_eq!(changed.entries().len(), original.entries().len());
    assert!(preview(&changed).needs_confirmation());
    assert!(reconstruct(&changed).is_ready_for_confirmation());
    let changed_error = confirmation_error(&changed, &token)?;
    assert_eq!(
        changed_error.code(),
        LegacyConfirmationErrorCode::ConfirmationTokenMismatch
    );
    let expected = changed_error
        .expected_evidence_sha256()
        .ok_or("missing expected evidence digest")?;
    assert_ne!(changed_error.actual_evidence_sha256(), expected);

    let mut reordered_entries = original.entries().to_vec();
    let last_index = reordered_entries
        .len()
        .checked_sub(1)
        .ok_or("missing last entry index")?;
    reordered_entries.swap(0, last_index);
    let reordered = LegacySnapshotInput::new(reordered_entries);
    let reordered_preview = preview(&reordered);
    assert!(
        reordered_preview.needs_confirmation(),
        "{reordered_preview:?}"
    );
    assert!(reconstruct(&reordered).is_ready_for_confirmation());
    assert_ne!(
        reordered_preview.evidence().aggregate_sha256(),
        token.evidence_sha256()
    );
    let reordered_error = confirmation_error(&reordered, &token)?;
    assert_eq!(
        reordered_error.code(),
        LegacyConfirmationErrorCode::ConfirmationTokenMismatch
    );

    let mut tampered_entries = original.entries().to_vec();
    let market_key = domain_key(LegacyDomain::Market);
    let market_index = tampered_entries
        .iter()
        .position(|entry| entry.key_bytes() == market_key.as_bytes())
        .ok_or("missing market entry")?;
    let mut tampered_market = tampered_entries[market_index].value_bytes().to_vec();
    tampered_market.push(b' ');
    tampered_entries[market_index] =
        LegacyStorageEntry::new(market_key.into_bytes(), tampered_market);
    let tampered = LegacySnapshotInput::new(tampered_entries);
    assert_eq!(preview(&tampered).status(), LegacyImportStatus::Blocked);
    let tampered_error = confirmation_error(&tampered, &token)?;
    assert_eq!(
        tampered_error.code(),
        LegacyConfirmationErrorCode::PreviewBlocked
    );
    assert_eq!(
        tampered_error.reconstruction_status(),
        Some(LegacyReconstructionStatus::Blocked)
    );
    Ok(())
}

#[test]
fn empty_and_malformed_inputs_return_structured_errors_without_panicking() -> TestResult {
    let ready = ready_input()?;
    let valid_token = confirmation_token(&ready)?;

    let empty = LegacySnapshotInput::default();
    assert_invalid_input(&empty, &valid_token, true)?;

    let invalid_utf8 =
        LegacySnapshotInput::new(vec![LegacyStorageEntry::new(vec![0xff], vec![0xfe])]);
    assert_invalid_input(&invalid_utf8, &valid_token, false)?;

    let truncated = LegacySnapshotInput::new(vec![LegacyStorageEntry::from_text(
        "sector_bourse.root",
        "{",
    )]);
    assert_invalid_input(&truncated, &valid_token, false)?;
    Ok(())
}

fn assert_invalid_input(
    input: &LegacySnapshotInput,
    valid_token: &LegacyConfirmationToken,
    expect_missing: bool,
) -> TestResult {
    let derived_preview = preview(input);
    assert_eq!(derived_preview.status(), LegacyImportStatus::Blocked);
    let token_error = token_issue_error(&derived_preview)?;
    assert_eq!(
        token_error.code(),
        LegacyConfirmationErrorCode::PreviewBlocked
    );
    assert!(token_error.reconstruction_status().is_none());
    assert!(token_error.gaps().is_empty());

    let confirm_error = confirmation_error(input, valid_token)?;
    assert_eq!(
        confirm_error.code(),
        LegacyConfirmationErrorCode::PreviewBlocked
    );
    assert_eq!(
        confirm_error.reconstruction_status(),
        Some(LegacyReconstructionStatus::Blocked)
    );
    if expect_missing {
        assert!(!confirm_error.missing().is_empty());
    } else {
        assert!(!confirm_error.rejections().is_empty());
    }
    Ok(())
}

fn assert_blocked_preview(
    input: &LegacySnapshotInput,
    valid_token: &LegacyConfirmationToken,
    expected_code: LegacyConfirmationErrorCode,
) -> TestResult {
    let derived_preview = preview(input);
    assert_eq!(derived_preview.status(), LegacyImportStatus::Blocked);
    let token_error = token_issue_error(&derived_preview)?;
    assert_eq!(token_error.code(), expected_code);
    assert!(token_error.reconstruction_status().is_none());

    let confirm_error = confirmation_error(input, valid_token)?;
    assert_eq!(confirm_error.code(), expected_code);
    assert_eq!(
        confirm_error.reconstruction_status(),
        Some(LegacyReconstructionStatus::Blocked)
    );
    assert_eq!(
        confirm_error.actual_evidence_sha256(),
        derived_preview.evidence().aggregate_sha256()
    );
    assert_eq!(
        confirm_error.expected_evidence_sha256(),
        Some(valid_token.evidence_sha256())
    );
    Ok(())
}

fn confirmation_token(
    input: &LegacySnapshotInput,
) -> Result<LegacyConfirmationToken, Box<dyn std::error::Error>> {
    let derived_preview = preview(input);
    Ok(LegacyConfirmationToken::from_preview(&derived_preview)?)
}

fn token_issue_error(
    preview: &LegacyImportPreview,
) -> Result<LegacyConfirmationError, Box<dyn std::error::Error>> {
    match LegacyConfirmationToken::from_preview(preview) {
        Ok(_) => Err("阻断预览不应签发确认令牌。".into()),
        Err(error) => Ok(error),
    }
}

fn confirmation_error(
    input: &LegacySnapshotInput,
    token: &LegacyConfirmationToken,
) -> Result<LegacyConfirmationError, Box<dyn std::error::Error>> {
    match confirm(input, token) {
        Ok(_) => Err("确认不应成功。".into()),
        Err(error) => Ok(error),
    }
}

fn ready_input() -> Result<LegacySnapshotInput, Box<dyn std::error::Error>> {
    let accounts = accounts();
    let corporate = complete_empty_corporate()?;
    let history = history_v1();
    Ok(build_input(
        &accounts,
        &corporate,
        &history,
        trim(JOURNAL_V1),
    ))
}

fn sealed_market_v5_input(market: &str) -> Result<LegacySnapshotInput, Box<dyn std::error::Error>> {
    let accounts = accounts();
    let corporate = complete_empty_corporate()?;
    let history = history_v1();
    Ok(build_input_with_market(
        market,
        &accounts,
        &corporate,
        &history,
        trim(JOURNAL_V1),
    ))
}

fn partial_gap_input() -> LegacySnapshotInput {
    let invalid_accounts =
        accounts().replace(ACCOUNTS_STATE_HASH, &format!("sha256:{}", "0".repeat(64)));
    build_input(
        &invalid_accounts,
        &composed_corporate(),
        &history_v1(),
        trim(JOURNAL_V1),
    )
}

fn accounts() -> String {
    format!(
        concat!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "\"runtime_identity\":{{\"runtime_id\":\"runtime-test\",",
            "\"generation_id\":\"{}\",",
            "\"component_ids\":[\"org.sectorbourse.ledger\",\"org.sectorbourse.orders\",",
            "\"org.sectorbourse.positions\"],",
            "\"composition_hash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}},",
            "\"reservation_policy\":{{\"policy_id\":\"cash-reservation-v1\",",
            "\"price_buffer_bps\":0,\"impact_buffer_bps\":0,\"fee_rate_bps\":0,",
            "\"minimum_fee_minor_units\":0,\"policy_hash\":\"{}\"}},",
            "\"positions\":{},\"orders\":{},\"ledger\":{},\"state_hash\":\"{}\"}}"
        ),
        GENERATION,
        POLICY_HASH,
        trim(POSITIONS),
        trim(ORDERS),
        trim(LEDGER),
        ACCOUNTS_STATE_HASH
    )
}

fn composed_corporate() -> String {
    let events = include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.json");
    let store = include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
    format!(
        concat!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "\"termination_events\":\"{}\",\"termination_store\":\"{}\",",
            "\"state_hash\":\"{}\"}}"
        ),
        json_escape(trim(events)),
        json_escape(trim(store)),
        "2905fe6bbfa34294d5adaabc18ddfd2cd3596aa7e6c5d00e9a7590736ecc9d80"
    )
}

fn complete_empty_corporate() -> Result<String, Box<dyn std::error::Error>> {
    let companies_key = domain_key(LegacyDomain::Companies);
    let companies_part = CompaniesStatePartV1::from_state_store(&companies_key, trim(COMPANIES))?;
    let companies = companies_part.decoded_snapshot()?;
    let events = TerminationEventSnapshotV1::empty()?;
    let store = TerminationStoreSnapshotV1::empty()?;
    let generation = GenerationId::parse(GENERATION)?;
    let corporate = CorporateStatePartV1::new(generation, &events, &store, &companies)?;
    Ok(corporate.payload().to_owned())
}

fn history_v1() -> String {
    format!(
        "SXB-RUST-LIVE-V1\nsha256:{LIVE_HASH}\n{}",
        trim(LIVE_SNAPSHOT)
    )
}

fn build_input(
    accounts: &str,
    corporate: &str,
    history: &str,
    journal: &str,
) -> LegacySnapshotInput {
    build_input_with_market(trim(MARKET), accounts, corporate, history, journal)
}

fn build_input_with_market(
    market: &str,
    accounts: &str,
    corporate: &str,
    history: &str,
    journal: &str,
) -> LegacySnapshotInput {
    let domains = [
        (LegacyDomain::Accounts, trim(accounts)),
        (LegacyDomain::Companies, trim(COMPANIES)),
        (LegacyDomain::Corporate, trim(corporate)),
        (LegacyDomain::History, trim(history)),
        (LegacyDomain::Journal, trim(journal)),
        (LegacyDomain::Market, trim(market)),
    ];
    let mut parts = String::from("{");
    let mut first = true;
    for (domain, value) in domains {
        if !first {
            parts.push(',');
        }
        parts.push('"');
        parts.push_str(domain.key_suffix());
        parts.push_str("\":{\"key\":\"");
        parts.push_str(&domain_key(domain));
        parts.push_str("\",\"sha256_utf8\":\"");
        parts.push_str(&sha_prefixed(value.as_bytes()));
        parts.push_str("\",\"java_chars\":");
        parts.push_str(&value.encode_utf16().count().to_string());
        parts.push_str(",\"utf8_bytes\":");
        parts.push_str(&value.len().to_string());
        parts.push_str(",\"required\":");
        parts.push_str(if matches!(domain, LegacyDomain::History) {
            "false"
        } else {
            "true"
        });
        parts.push('}');
        first = false;
    }
    parts.push('}');
    let manifest_hash = sha_prefixed(parts.as_bytes());
    let manifest = format!(
        "{{\"generation_id\":\"{GENERATION}\",\"save_attempt_id\":\"save-attempt-1\",\"manifest_sha256\":\"{manifest_hash}\",\"parts\":{parts}}}"
    );
    let payload = format!(
        concat!(
            "{{\"root_schema_version\":2,\"state_schema_version\":5,",
            "\"minimum_reader_root_schema_version\":1,\"minimum_reader_state_schema_version\":1,",
            "\"root_commit_sequence\":1,\"producer_mod_version\":\"0.9.0\",",
            "\"lineage_id\":\"lineage-a\",\"branch_id\":\"main\",\"opening_basis_id\":\"basis-a\",",
            "\"extension_schema\":{{\"compatibility\":1,\"diagnostics\":1,\"economy_sample\":1}},",
            "\"active_generation\":{},\"previous_generation\":null,\"recovery_ref\":null,",
            "\"compatibility\":{{\"extension_version\":1,\"decision\":\"pass\",",
            "\"host_version\":\"0.98a-RC8\",",
            "\"environment_hash\":\"sha256:{}\",",
            "\"mod_order_hash\":\"sha256:{}\",",
            "\"settings_hash\":\"sha256:{}\"}},",
            "\"risk_policy\":{{\"policy_id\":\"risk-v1\",\"default_max_leverage\":2,",
            "\"experimental_20x_enabled\":false}},",
            "\"economy_sample\":{{\"sample_id\":\"sample-a\",\"game_day\":7,",
            "\"sha256\":\"sha256:{}\"}},",
            "\"diagnostics_summary\":{{\"extension_version\":1,\"report_id\":\"diagnostics-a\",",
            "\"report_sha256\":\"sha256:{}\",\"game_day\":7}},",
            "\"written_at_game_day\":7,\"terminal\":null}}"
        ),
        manifest,
        "a".repeat(64),
        "b".repeat(64),
        "c".repeat(64),
        "d".repeat(64),
        "e".repeat(64)
    );
    let root_commit_id = sha_prefixed(payload.as_bytes());
    let root = payload.replacen(
        "\"root_commit_sequence\":1,",
        &format!("\"root_commit_sequence\":1,\"root_commit_id\":\"{root_commit_id}\","),
        1,
    );
    LegacySnapshotInput::new(vec![
        LegacyStorageEntry::from_text("sector_bourse.root", root),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Market), trim(market)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Accounts), trim(accounts)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Companies), trim(COMPANIES)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Corporate), trim(corporate)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::History), trim(history)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Journal), trim(journal)),
    ])
}

fn expected_token_sha256(evidence_sha256: &str) -> String {
    let mut material = Vec::new();
    material.extend_from_slice(TOKEN_HASH_DOMAIN_V1);
    material.extend_from_slice(evidence_sha256.as_bytes());
    prefixed_sha256(&material)
}

fn expected_handoff_sha256(token_sha256: &str, evidence_sha256: &str) -> String {
    let mut material = Vec::new();
    material.extend_from_slice(HANDOFF_HASH_DOMAIN_V1);
    material.extend_from_slice(token_sha256.as_bytes());
    material.push(0);
    material.extend_from_slice(evidence_sha256.as_bytes());
    prefixed_sha256(&material)
}

fn domain_key(domain: LegacyDomain) -> String {
    format!("sector_bourse.gen.{GENERATION}.{}", domain.key_suffix())
}

fn sha_prefixed(bytes: &[u8]) -> String {
    format!("sha256:{}", raw_sha256(bytes))
}

fn prefixed_sha256(bytes: &[u8]) -> String {
    format!("sha256:{}", raw_sha256(bytes))
}

fn raw_sha256(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut output = String::new();
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}

fn json_escape(value: &str) -> String {
    value.replace('\\', "\\\\").replace('"', "\\\"")
}

fn trim(value: &str) -> &str {
    value.trim_end_matches(['\r', '\n'])
}
