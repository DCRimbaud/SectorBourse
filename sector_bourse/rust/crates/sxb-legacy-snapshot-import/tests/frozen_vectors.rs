//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/tests/frozen_vectors.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   用独立计算并固定落盘的旧六域向量验证版本、根、journal、HISTORY 包装、结构化重建、压缩与拒绝路径。
//!
//! 边界与不变量：
//!   测试只构造内存输入；正向量期望值固定为常量或冻结 fixture，不调用被测 crate 生成期望。
//!
//! 已知风险：
//!   ACCOUNTS 引用的 ORDER v6 验证合法 `DAY` 回环及非法组合拒绝；旧参与者上下文只作为 legacy-only sidecar 保留。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use flate2::write::DeflateEncoder;
use flate2::Compression;
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::io::Write as _;
use sxb_application::{
    decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot, LiveCashStockSnapshotV1,
};
use sxb_corporate::{
    encode_dividend_runtime_snapshot, CompaniesStatePartV1, CorporateStatePartV1,
    DividendRuntimeOwnerV1,
};
use sxb_funds::{
    encode_fund_book, encode_fund_runtime_snapshot, FundBookV1, FundCalendarPolicyV1,
    FundDefinitionV1, FundFeePolicyV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
};
use sxb_ledger::decode_snapshot;
use sxb_legacy_snapshot_import::{
    decode_legacy_participant_market_context, preview, reconstruct, LegacyDomain,
    LegacyDomainModel, LegacyDomainReconstruction, LegacyGapCode, LegacyHistoryKind,
    LegacyImportPreview, LegacyImportStatus, LegacyIssueCode, LegacyMarketRepresentation,
    LegacyParticipantContextScopeV1, LegacyReconstructionStatus, LegacySnapshotInput,
    LegacyStorageEntry,
};
use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
use sxb_positions::decode_position_snapshot;
use sxb_products::{encode_commodity_quotes, CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1};
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_types::{GenerationId, Money, RateBps};

type TestResult = Result<(), Box<dyn std::error::Error>>;

const MARKET: &str = include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const POSITIONS: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS: &str = include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
const COMPANIES: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const TERMINATION_EVENTS: &str =
    include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.json");
const TERMINATION_STORE: &str =
    include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
const JOURNAL_V1: &str = include_str!("../../../fixtures/journal/sector-bourse-journal-v1.json");
const HISTORY_STAGE1: &str = include_str!("../../../fixtures/statestore/history-legacy-v1.json");
const LIVE_SNAPSHOT: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");
const PRODUCT_CATALOG: &str = include_str!("../../../fixtures/abi/empty-product-catalog-v2.json");
const PRODUCT_QUOTES: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-quotes-v1.json");

const ROOT_V2: &str = include_str!("vectors/primary-root-v2.json");
const ROOT_V1: &str = include_str!("vectors/old-root-v1.json");
const JOURNAL_V3: &str = include_str!("vectors/journal-v3.json");
const JOURNAL_V4: &str = include_str!("vectors/journal-v4.json");
const JOURNAL_V5: &str = include_str!("vectors/journal-v5.json");
const ACCOUNTS_V2: &str = include_str!("vectors/accounts-v2.json");
const MARKET_V2: &str = include_str!("vectors/market-v2.json");
const MARKET_V2_SINGLE: &str = include_str!("vectors/market-v2-single.json");
const MARKET_V4: &str = include_str!("vectors/market-v4.json");
const MARKET_V4_SINGLE: &str = include_str!("vectors/market-v4-single.json");
const MARKET_V5: &str = include_str!("vectors/market-v5.json");
const MARKET_V2_PARTICIPANT_CONTEXT: &str =
    include_str!("vectors/market-v2-single-participant-context.json");
const MARKET_V5_PARTICIPANT_CONTEXT: &str =
    include_str!("vectors/market-v5-participant-context.json");
const MARKET_V5_COMPACTED_PARTICIPANT_CONTEXT: &str =
    include_str!("vectors/market-v5-compacted-participant-context.json");

const GENERATION: &str = "0000000001";
const POLICY_HASH: &str = "30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1";
const ACCOUNTS_STATE_HASH: &str =
    "sha256:8c9cfc24d8b70ecd2f849db75849aa1a866326d8b432c193d29e9ced404efe8e";
const CORPORATE_HASH: &str = "2905fe6bbfa34294d5adaabc18ddfd2cd3596aa7e6c5d00e9a7590736ecc9d80";
const LIVE_HASH: &str = "d0eb15b43ebd2b3148143e4b110c44d5e3f84d3925d418f15c5ff020293be907";
const CATALOG_HASH: &str = "4c14dc847276a04b3cbe1bc2fd35361130d3f08711d3e729db94973af6cb915f";
const QUOTES_HASH: &str = "1103ac402788d49b8c55fc185a8d20ae062ab1ebbcc4f265eae8e342f02a9d14";
const PRIMARY_AGGREGATE: &str =
    "sha256:d19e251f5ba78621367fcbac04e6bfe68e77f20761c80177c5436f936570144a";
const OLD_AGGREGATE: &str =
    "sha256:c9e97c090aeb10515aea11ef34149227b4db400a9f31b5e7af1fda062e2d94b9";
const MARKET_SHA: &str = "sha256:49dc72579e5feee9bc89b4db24f9f72bf5e860a602c8f1fffccbe68a4d264209";
const ACCOUNTS_SHA: &str =
    "sha256:42e2f62af3eb3c95b70f534bfaf316adeb85fc9921c91873da986b142fc3a640";
const ACCOUNTS_V2_STATE_HASH: &str =
    "sha256:d735a3c35b0eaecd7b0aac3b588a4e76f070644c166af09d5fe826bfc3dd4c1e";
const ACCOUNTS_DAY_ORDER_STATE_HASH: &str =
    "cf7d902c3efc60bb55198b3f7f5d8799679d1050c82acde649366563753ea85c";
const ACCOUNTS_DAY_V2_STATE_HASH: &str =
    "sha256:7fbc25d06ed46bfa0e54b2ce6d3d1495ce67bdba0f0556fcf960a2f3837b24e5";
const MERGED_LEDGER_STATE_HASH: &str =
    "c351519e5ba06004449c75a950009c5a8ce3a62970d4684297dbd606e9e90fd2";
const MARKET_STATE_HASH: &str = "c81152653305aa226c566d6606969fb0751c8f87a14e2a38ac9f00de8544b12f";
const MARKET_V5_PORTFOLIO_HASH: &str =
    "9138584f0631a3672ba9e4d032e938d68e7e323d6f8472df32fc97a1ed7812d4";
const MARKET_V5_LANE_HASH: &str =
    "a7474c862c7387d4ba617a101b446d3ab9c45b49b58334c88fa02d6446bf4dd9";
const MARKET_V5_RETAINED_HASH: &str =
    "78be5fe619669e89eb230a71d9429754d74235c18653bd7a28af8cfffc640a8a";
const MARKET_V5_ARCHIVE_HASH: &str =
    "7b8ed821f7ffc8405b4905b9288b002f3a703814020d3883c88737070870c01d";
const MARKET_V5_REMOVED_PREFIX_DIGEST: &str =
    "0c643fa86828536fbb02715ae7328d6a289de09766f4b7cbdf8252c7c53a8fb6";
const COMPANIES_SHA: &str =
    "sha256:0e452129d254aa95cba227998b415c0e1ad54710b20040b65a07150fe85b90d1";
const CORPORATE_SHA: &str =
    "sha256:94995279b8ade8b554e14644e5b758c48ea9f626119c35d52b739b98e0069174";
const HISTORY_V3_SHA: &str =
    "sha256:a5175d03face2293b4eac0dbd620ae2aba01404feddf7d7e6a3069057e777350";
const JOURNAL_V3_SHA: &str =
    "sha256:d827ebb7e0db5bfb9f275aa0faa5a0558aac38ebcd4288b7daad0c39b9862632";

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum DescriptorCorruption {
    None,
    Utf8Bytes,
    Sha256,
}

#[test]
fn frozen_v3_and_old_v1_vectors_validate_without_write_authority() -> TestResult {
    let primary = primary_input();
    let original = primary.clone();
    let first = preview(&primary);
    let second = preview(&primary);
    assert_eq!(first, second);
    assert_eq!(primary, original);
    assert_eq!(first.status(), LegacyImportStatus::NeedsConfirmation);
    assert_eq!(first.status().as_str(), "NEEDS_CONFIRMATION");
    let serialized = serde_json::to_value(&first)?;
    assert_eq!(serialized["status"].as_str(), Some("NEEDS_CONFIRMATION"));
    assert!(!serialized.to_string().contains("IMPORTABLE"));
    assert!(first.is_validated_preview());
    assert!(first.needs_confirmation());
    assert!(first.missing().is_empty(), "{first:?}");
    assert!(first.conflicts().is_empty(), "{first:?}");
    assert!(first.rejections().is_empty(), "{first:?}");
    assert!(first.out_of_scope().is_empty());
    assert_eq!(first.evidence().aggregate_sha256(), PRIMARY_AGGREGATE);
    assert_eq!(first.versions().root_schema(), Some(2));
    assert_eq!(first.versions().state_schema(), Some(5));
    assert_eq!(first.versions().market_encoding(), Some(1));
    assert_eq!(first.versions().accounts_encoding(), Some(1));
    assert_eq!(first.versions().companies_schema(), Some(1));
    assert_eq!(first.versions().corporate_schema(), Some(1));
    assert_eq!(first.versions().history_version(), Some(3));
    assert_eq!(
        first.versions().history_kind(),
        Some(LegacyHistoryKind::RustLiveWrapper)
    );
    assert_eq!(first.versions().journal_schema(), Some(3));
    assert_eq!(first.domains().len(), 6);
    for domain in first.domains() {
        assert!(domain.present() && domain.accepted(), "{domain:?}");
        assert_eq!(domain.actual_sha256(), Some(expected_sha(domain.domain())));
        assert!(domain.declared_sha256().is_some());
    }
    for (record, entry) in first.evidence().entries().iter().zip(primary.entries()) {
        assert_eq!(record.key_bytes(), entry.key_bytes());
        assert_eq!(record.value_bytes(), entry.value_bytes());
        assert_eq!(record.value_sha256(), sha_prefixed(entry.value_bytes()));
    }

    let old = preview(&old_input());
    assert_eq!(old.status(), LegacyImportStatus::NeedsConfirmation);
    assert!(old.needs_confirmation(), "{old:?}");
    assert_eq!(old.evidence().aggregate_sha256(), OLD_AGGREGATE);
    assert_eq!(old.versions().root_schema(), Some(1));
    assert_eq!(old.versions().state_schema(), Some(5));
    assert_eq!(old.versions().history_version(), Some(1));
    assert_eq!(old.versions().journal_schema(), Some(1));
    assert_eq!(old.domains().len(), 6);
    let old_reconstruction = reconstruct(&old_input());
    assert_eq!(
        old_reconstruction
            .root()
            .ok_or("missing old root model")?
            .root_schema_version(),
        1
    );
    let old_history = old_reconstruction
        .domain(LegacyDomain::History)
        .ok_or("missing old history reconstruction")?;
    let LegacyDomainModel::History(old_history_model) = old_history
        .model()
        .ok_or("old HISTORY v1 should be completely reconstructed")?
    else {
        return Err("wrong old HISTORY model".into());
    };
    assert_eq!(old_history_model.kind(), LegacyHistoryKind::RustLiveWrapper);
    assert_eq!(old_history_model.version(), 1);
    let old_journal = old_reconstruction
        .domain(LegacyDomain::Journal)
        .ok_or("missing old journal reconstruction")?;
    assert!(old_journal.is_complete());
    assert!(old_journal.normalized_output_is_canonical());
    Ok(())
}

#[test]
fn out_of_scope_entries_remain_in_evidence_and_are_reported() -> TestResult {
    let mut entries = primary_input().entries().to_vec();
    let extras = [
        (
            "sector_bourse.gen.0000000002.market",
            trim(MARKET).to_owned(),
        ),
        ("sector_bourse.recovery", "{\"opaque\":true}".to_owned()),
        (
            "sector_bourse.save_attempt.0000000003",
            "{\"opaque\":true}".to_owned(),
        ),
        ("unexpected.sidecar", "opaque".to_owned()),
    ];
    for (key, value) in extras {
        entries.push(LegacyStorageEntry::from_text(key, value));
    }
    let result = preview(&LegacySnapshotInput::new(entries));
    assert_eq!(result.status(), LegacyImportStatus::NeedsConfirmation);
    assert_eq!(result.out_of_scope().len(), 4);
    assert!(result
        .out_of_scope()
        .iter()
        .all(|finding| finding.code() == LegacyIssueCode::OutOfScope));
    assert_eq!(result.evidence().entries().len(), 11);
    assert_eq!(
        result.evidence().entries()[7].key_bytes(),
        b"sector_bourse.gen.0000000002.market"
    );
    assert_eq!(result.evidence().entries()[10].value_bytes(), b"opaque");
    Ok(())
}

#[test]
fn missing_domain_and_legacy_corporate_never_use_zero_fill() -> TestResult {
    let entries = primary_input()
        .entries()
        .iter()
        .filter(|entry| {
            entry.key_bytes() != format!("sector_bourse.gen.{GENERATION}.corporate").as_bytes()
        })
        .cloned()
        .collect();
    let missing = preview(&LegacySnapshotInput::new(entries));
    assert_eq!(missing.status(), LegacyImportStatus::Blocked);
    assert!(missing.missing().iter().any(|finding| {
        finding.code() == LegacyIssueCode::MissingDomain && finding.path() == "$.domains.corporate"
    }));
    let corporate = missing
        .domains()
        .iter()
        .find(|summary| summary.domain() == LegacyDomain::Corporate)
        .ok_or("missing corporate summary")?;
    assert!(!corporate.present() && !corporate.accepted());
    assert!(corporate.actual_sha256().is_none());

    let missing_history_entries = primary_input()
        .entries()
        .iter()
        .filter(|entry| {
            entry.key_bytes() != format!("sector_bourse.gen.{GENERATION}.history").as_bytes()
        })
        .cloned()
        .collect();
    let missing_history = preview(&LegacySnapshotInput::new(missing_history_entries));
    assert!(missing_history.missing().iter().any(|finding| {
        finding.code() == LegacyIssueCode::MissingDomain && finding.path() == "$.domains.history"
    }));

    let legacy_corporate = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        trim(TERMINATION_EVENTS),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let legacy = preview(&legacy_corporate);
    assert_eq!(legacy.status(), LegacyImportStatus::Blocked);
    assert!(legacy.missing().iter().any(|finding| {
        finding.code() == LegacyIssueCode::LegacyImplicitEmpty
            && finding.path() == "$.domains.corporate.termination_store"
    }));
    assert!(!legacy
        .domains()
        .iter()
        .find(|summary| summary.domain() == LegacyDomain::Corporate)
        .ok_or("missing legacy corporate summary")?
        .accepted());
    assert!(!legacy.needs_confirmation());
    Ok(())
}

#[test]
fn cross_domain_conflict_and_generation_conflict_block() -> TestResult {
    let input = build_vector(
        2,
        Some("basis-a"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let result = preview(&input);
    assert_eq!(result.status(), LegacyImportStatus::Blocked);
    assert!(result.conflicts().iter().any(|finding| {
        finding.code() == LegacyIssueCode::CrossDomainConflict
            && finding.path() == "$.domains.journal.opening_balance.opening_basis_id"
    }));

    let wrong_accounts = accounts().replace(GENERATION, "0000000002");
    let generation = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &wrong_accounts,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let generation_result = preview(&generation);
    assert!(generation_result.conflicts().iter().any(|finding| {
        finding.code() == LegacyIssueCode::GenerationMismatch
            && finding.path() == "$.domains.accounts.runtime_identity.generation_id"
    }));
    Ok(())
}

#[test]
fn unknown_versions_are_unsupported_with_code_evidence() -> TestResult {
    let unknown_history = "SXB-RUST-LIVE-V7\nnot-a-v7-format";
    let input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        unknown_history,
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let result = preview(&input);
    let finding = result
        .rejections()
        .iter()
        .find(|finding| {
            finding.code() == LegacyIssueCode::Unsupported
                && finding.path() == "$.domains.history.prefix"
        })
        .ok_or("missing unsupported HISTORY finding")?;
    assert!(!finding.code_evidence().is_empty());
    assert_eq!(result.versions().history_version(), Some(7));

    let mut entries = primary_input().entries().to_vec();
    let root_index = entries
        .iter()
        .position(|entry| entry.key_bytes() == b"sector_bourse.root")
        .ok_or("missing root")?;
    let root = std::str::from_utf8(entries[root_index].value_bytes())?;
    entries[root_index] = LegacyStorageEntry::from_text(
        "sector_bourse.root",
        root.replace("\"state_schema_version\":5", "\"state_schema_version\":6"),
    );
    let state = preview(&LegacySnapshotInput::new(entries));
    let finding = state
        .rejections()
        .iter()
        .find(|finding| {
            finding.code() == LegacyIssueCode::Unsupported
                && finding.path() == "$.state_schema_version"
        })
        .ok_or("missing unsupported state finding")?;
    assert!(!finding.code_evidence().is_empty());
    Ok(())
}

#[test]
fn declared_length_hash_and_duplicate_domain_conflicts_fail_closed() -> TestResult {
    let length_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::Utf8Bytes,
    );
    let length_result = preview(&length_input);
    assert!(length_result.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::DeclaredLengthMismatch
            && finding.path() == "$.active_generation.parts.accounts.utf8_bytes"
    }));

    let hash_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::Sha256,
    );
    let hash_result = preview(&hash_input);
    assert!(hash_result.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::DeclaredHashMismatch
            && finding.path() == "$.active_generation.parts.accounts.sha256_utf8"
    }));

    let mut duplicate = primary_input().entries().to_vec();
    duplicate.push(
        primary_input()
            .entries()
            .iter()
            .find(|entry| {
                entry.key_bytes() == format!("sector_bourse.gen.{GENERATION}.market").as_bytes()
            })
            .cloned()
            .ok_or("missing market")?,
    );
    let duplicate_result = preview(&LegacySnapshotInput::new(duplicate));
    assert!(duplicate_result.conflicts().iter().any(|finding| {
        finding.code() == LegacyIssueCode::DuplicateDomain
            || finding.code() == LegacyIssueCode::DuplicateStorageKey
    }));
    Ok(())
}

#[test]
fn invalid_json_control_duplicates_unknown_domain_and_utf8_are_rejected() -> TestResult {
    let base = primary_input();
    let mut unknown = base.entries().to_vec();
    unknown.push(LegacyStorageEntry::from_text(
        format!("sector_bourse.gen.{GENERATION}.future"),
        "{}",
    ));
    let unknown_result = preview(&LegacySnapshotInput::new(unknown));
    assert!(unknown_result
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::UnknownDomain));

    let controlled_market = trim(MARKET).replace("instrument-fill", "instrument-\u{0001}fill");
    let control_input = build_vector(
        2,
        Some("basis-v3"),
        &controlled_market,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let control = preview(&control_input);
    assert!(control
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::ControlCharacter));

    let mut malformed = base.entries().to_vec();
    let root_index = malformed
        .iter()
        .position(|entry| entry.key_bytes() == b"sector_bourse.root")
        .ok_or("missing root")?;
    let root = std::str::from_utf8(malformed[root_index].value_bytes())?.to_owned();
    malformed[root_index] =
        LegacyStorageEntry::from_text("sector_bourse.root", root.trim_end_matches('}'));
    let truncated = preview(&LegacySnapshotInput::new(malformed));
    assert!(truncated
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::TruncatedJson));

    let mut invalid = base.entries().to_vec();
    invalid[root_index] = LegacyStorageEntry::from_text("sector_bourse.root", "{bad}");
    let invalid_result = preview(&LegacySnapshotInput::new(invalid));
    assert!(invalid_result
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::JsonSyntaxInvalid));

    let mut duplicate_json = base.entries().to_vec();
    let duplicated = root.replacen(
        "\"root_schema_version\":2,",
        "\"root_schema_version\":2,\"root_schema_version\":2,",
        1,
    );
    duplicate_json[root_index] = LegacyStorageEntry::from_text("sector_bourse.root", duplicated);
    let duplicate_json_result = preview(&LegacySnapshotInput::new(duplicate_json));
    assert!(duplicate_json_result
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::JsonDuplicateKey));

    let invalid_utf8 = preview(&LegacySnapshotInput::new(vec![LegacyStorageEntry::new(
        b"sector_bourse.root".to_vec(),
        vec![0xff, 0xfe, 0x00],
    )]));
    assert!(invalid_utf8
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::InvalidUtf8));
    assert_eq!(
        invalid_utf8.evidence().entries()[0].value_bytes(),
        &[0xff, 0xfe, 0x00]
    );
    Ok(())
}

#[test]
fn stage1_history_placeholder_and_owner_formats_are_recognized() -> TestResult {
    let stage1 = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        trim(HISTORY_STAGE1),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let stage1_result = preview(&stage1);
    assert_eq!(
        stage1_result.status(),
        LegacyImportStatus::NeedsConfirmation
    );
    assert_eq!(stage1_result.versions().history_version(), Some(1));
    assert_eq!(
        stage1_result.versions().history_kind(),
        Some(LegacyHistoryKind::Stage1Evidence)
    );
    let stage1_reconstruction = reconstruct(&stage1);
    let stage1_history = stage1_reconstruction
        .domain(LegacyDomain::History)
        .ok_or("missing reconstructed stage1 history")?;
    let Some(LegacyDomainModel::History(stage1_history)) = stage1_history.model() else {
        return Err(format!("stage1 history should be reconstructed: {stage1_history:?}").into());
    };
    assert_eq!(stage1_history.kind(), LegacyHistoryKind::Stage1Evidence);
    assert_eq!(stage1_history.wallet_intent_id(), Some("wallet-intent-a"));
    assert_eq!(stage1_history.wallet_state(), Some("COMPLETED"));

    let placeholder = r#"{"schema_version":1,"canonical_encoding_version":1,"domain":"history","state_hash":"sha256:72a67addcb4d838f57c1ef86bdf63c29a769e13b60ed576a3f131ecdf91e5d7d"}"#;
    let placeholder_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        placeholder,
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let placeholder_result = preview(&placeholder_input);
    assert_eq!(
        placeholder_result.status(),
        LegacyImportStatus::NeedsConfirmation
    );
    assert_eq!(
        placeholder_result.versions().history_kind(),
        Some(LegacyHistoryKind::Placeholder)
    );
    let placeholder_reconstruction = reconstruct(&placeholder_input);
    let placeholder_history = placeholder_reconstruction
        .domain(LegacyDomain::History)
        .ok_or("missing reconstructed placeholder history")?;
    let Some(LegacyDomainModel::History(placeholder_history)) = placeholder_history.model() else {
        return Err(format!(
            "placeholder history should be reconstructed: {placeholder_history:?}"
        )
        .into());
    };
    assert_eq!(placeholder_history.kind(), LegacyHistoryKind::Placeholder);
    assert!(placeholder_history.components().is_empty());

    for (owner, version) in [(history_owner_v1(), 1), (history_owner_v3(), 3)] {
        let owner = owner?;
        let owner_input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &owner,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        let owner_result = preview(&owner_input);
        assert!(owner_result.needs_confirmation(), "{owner_result:?}");
        assert_eq!(owner_result.versions().history_version(), Some(version));
        assert_eq!(
            owner_result.versions().history_kind(),
            Some(LegacyHistoryKind::RustAuthorityOwner)
        );
        let owner_reconstruction = reconstruct(&owner_input);
        let owner_domain = owner_reconstruction
            .domain(LegacyDomain::History)
            .ok_or("missing reconstructed owner history")?;
        let Some(LegacyDomainModel::History(owner_history)) = owner_domain.model() else {
            return Err(format!("owner history should be reconstructed: {owner_domain:?}").into());
        };
        assert_eq!(owner_history.kind(), LegacyHistoryKind::RustAuthorityOwner);
        assert_eq!(owner_history.version(), version);
        let owner_document: serde_json::Value = serde_json::from_str(&owner)?;
        let expected_owner_hash = owner_document
            .get("owner_hash")
            .and_then(serde_json::Value::as_str)
            .ok_or("missing owner hash")?;
        assert_eq!(owner_history.owner_hash(), Some(expected_owner_hash));
        assert!(owner_domain.normalized_output_is_canonical());
        assert_eq!(owner_domain.normalized_output(), Some(owner.as_str()));
        let live_component = owner_history
            .components()
            .iter()
            .find(|component| component.slot() == "live_runtime")
            .ok_or("missing live runtime history component")?;
        assert!(live_component.state_hash().is_some());
        assert_eq!(
            live_component.item_count(),
            None,
            "market quotes are owned outside the standalone live runtime snapshot"
        );
    }

    let valid_live = canonical_owner_live_snapshot()?;
    let invalid_live =
        valid_live.replacen("\"max_active_orders\":16", "\"max_active_orders\":17", 1);
    assert_ne!(invalid_live, valid_live);
    let bad_owner = history_owner_v1_from_live(&invalid_live)?;
    let bad_owner_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &bad_owner,
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let bad_owner_result = reconstruct(&bad_owner_input);
    let bad_owner_domain = bad_owner_result
        .domain(LegacyDomain::History)
        .ok_or("missing rejected owner history")?;
    let bad_owner_gap = bad_owner_domain
        .gap()
        .ok_or("tampered owner hash should expose a gap")?;
    assert_eq!(
        bad_owner_gap.code(),
        LegacyGapCode::HistoryAuthorityDecoderFailed
    );
    assert!(bad_owner_gap
        .code_evidence()
        .iter()
        .any(|path| path.contains("rust_authority_history_owner.rs")));
    Ok(())
}

#[test]
fn history_wrapper_reports_exact_canonical_output_and_failed_payloads() -> TestResult {
    let canonical_live = canonical_owner_live_snapshot()?;
    let canonical_wrapper = format!(
        "SXB-RUST-LIVE-V1\n{}\n{}",
        sha_prefixed(canonical_live.as_bytes()),
        canonical_live
    );
    let canonical_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &canonical_wrapper,
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let canonical_result = reconstruct(&canonical_input);
    let canonical_history = canonical_result
        .domain(LegacyDomain::History)
        .ok_or("missing canonical history")?;
    assert!(canonical_history.is_complete());
    assert!(canonical_history.normalized_output_is_canonical());
    assert_eq!(
        canonical_history.normalized_output(),
        Some(canonical_wrapper.as_str())
    );

    let invalid_wrapper = format!("SXB-RUST-LIVE-V1\n{}\n{{}}", sha_prefixed(b"{}"));
    let invalid_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &invalid_wrapper,
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&invalid_input).needs_confirmation());
    let invalid_result = reconstruct(&invalid_input);
    let invalid_history = invalid_result
        .domain(LegacyDomain::History)
        .ok_or("missing invalid history")?;
    assert!(!invalid_history.is_complete());
    assert_eq!(
        invalid_history
            .gap()
            .ok_or("invalid wrapper should expose a gap")?
            .code(),
        LegacyGapCode::HistoryLiveRuntimeDecoderFailed
    );
    assert_eq!(
        invalid_history.normalized_output(),
        Some(invalid_wrapper.as_str())
    );
    assert!(!invalid_history.normalized_output_is_canonical());
    Ok(())
}

#[test]
fn history_wrapper_v2_through_v6_reconstruct_typed_components() -> TestResult {
    let live = canonical_owner_live_snapshot()?;
    let catalog = trim(PRODUCT_CATALOG);
    let quotes = encode_commodity_quotes(&CommodityQuoteSnapshotV1::new(
        CommodityQuoteRegistryV1::empty()?,
    ))?;
    let fund_book = encode_fund_book(&FundBookV1::empty()?)?;
    let fund_runtime = fund_runtime_payload()?;
    let dividend = encode_dividend_runtime_snapshot(&DividendRuntimeOwnerV1::new(
        "dividend-runtime-import-v1".to_owned(),
    )?)?;
    let cases: [(u32, Vec<&str>, Vec<&str>); 5] = [
        (
            2,
            vec![live.as_str(), catalog],
            vec!["live_runtime", "product_catalog"],
        ),
        (
            3,
            vec![live.as_str(), catalog, quotes.as_str()],
            vec!["live_runtime", "product_catalog", "product_quotes"],
        ),
        (
            4,
            vec![live.as_str(), catalog, quotes.as_str(), fund_book.as_str()],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "fund_book",
            ],
        ),
        (
            5,
            vec![
                live.as_str(),
                catalog,
                quotes.as_str(),
                fund_runtime.as_str(),
            ],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "fund_runtime",
            ],
        ),
        (
            6,
            vec![
                live.as_str(),
                catalog,
                quotes.as_str(),
                "none",
                dividend.as_str(),
            ],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "dividend_runtime",
            ],
        ),
    ];
    for (version, payloads, expected_slots) in cases {
        let wrapper = history_wrapper_from_payloads(version, &payloads);
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &wrapper,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        assert!(preview(&input).needs_confirmation());
        let result = reconstruct(&input);
        let history = result
            .domain(LegacyDomain::History)
            .ok_or("missing history reconstruction")?;
        let LegacyDomainModel::History(model) = history
            .model()
            .ok_or("history wrapper should be completely reconstructed")?
        else {
            return Err("wrong history wrapper model".into());
        };
        assert_eq!(model.version(), version);
        assert_eq!(
            model
                .components()
                .iter()
                .map(|component| component.slot())
                .collect::<Vec<_>>(),
            expected_slots
        );
        assert!(model
            .components()
            .iter()
            .all(|component| component.state_hash().is_some()));
        assert!(history.normalized_output_is_canonical());
        assert_eq!(history.normalized_output(), Some(wrapper.as_str()));
    }
    Ok(())
}

#[test]
fn legacy_history_wrappers_v1_through_v6_reconstruct_with_quote_counts() -> TestResult {
    let live = trim(LIVE_SNAPSHOT);
    let catalog = trim(PRODUCT_CATALOG);
    let quotes = encode_commodity_quotes(&CommodityQuoteSnapshotV1::new(
        CommodityQuoteRegistryV1::empty()?,
    ))?;
    let fund_book = encode_fund_book(&FundBookV1::empty()?)?;
    let fund_runtime = fund_runtime_payload()?;
    let dividend = encode_dividend_runtime_snapshot(&DividendRuntimeOwnerV1::new(
        "legacy-history-dividend-v1".to_owned(),
    )?)?;
    let cases: [(u32, Vec<&str>, Vec<&str>); 6] = [
        (1, vec![live], vec!["live_runtime"]),
        (
            2,
            vec![live, catalog],
            vec!["live_runtime", "product_catalog"],
        ),
        (
            3,
            vec![live, catalog, quotes.as_str()],
            vec!["live_runtime", "product_catalog", "product_quotes"],
        ),
        (
            4,
            vec![live, catalog, quotes.as_str(), fund_book.as_str()],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "fund_book",
            ],
        ),
        (
            5,
            vec![live, catalog, quotes.as_str(), fund_runtime.as_str()],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "fund_runtime",
            ],
        ),
        (
            6,
            vec![live, catalog, quotes.as_str(), "none", dividend.as_str()],
            vec![
                "live_runtime",
                "product_catalog",
                "product_quotes",
                "dividend_runtime",
            ],
        ),
    ];
    for (version, payloads, expected_slots) in cases {
        let wrapper = history_wrapper_from_payloads(version, &payloads);
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &wrapper,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        let result = reconstruct(&input);
        let history = result
            .domain(LegacyDomain::History)
            .ok_or("missing history reconstruction")?;
        let LegacyDomainModel::History(model) = history
            .model()
            .ok_or_else(|| format!("legacy history v{version} should reconstruct: {history:?}"))?
        else {
            return Err("wrong history model".into());
        };
        assert_eq!(model.version(), version);
        assert_eq!(
            model
                .components()
                .iter()
                .map(|component| component.slot())
                .collect::<Vec<_>>(),
            expected_slots
        );
        let live_component = &model.components()[0];
        assert_eq!(
            live_component.state_hash(),
            Some("8da62cf0ed75918c9df03182d741fc3ff3d7cdfef07dbb536478ac31af11c15e")
        );
        assert_eq!(live_component.item_count(), Some(2));
        assert_eq!(live_component.identity(), Some(GENERATION));
        assert!(history.is_complete());
        assert!(!history.normalized_output_is_canonical());
        assert_eq!(history.normalized_output(), Some(wrapper.as_str()));
    }
    Ok(())
}

#[test]
fn current_live_snapshot_rejects_legacy_market_fields() -> TestResult {
    let legacy_error = decode_live_cash_stock_snapshot(trim(LIVE_SNAPSHOT))
        .err()
        .ok_or("production live decoder unexpectedly accepted a legacy HISTORY payload")?;
    assert!(
        legacy_error.to_string().contains("day_id")
            || legacy_error.to_string().contains("unknown field")
    );

    let current = canonical_owner_live_snapshot()?;
    decode_live_cash_stock_snapshot(&current)?;
    let mut value: serde_json::Value = serde_json::from_str(&current)?;
    value
        .as_object_mut()
        .ok_or("current live snapshot is not an object")?
        .insert("day_id".to_owned(), serde_json::Value::from(2));
    assert!(decode_live_cash_stock_snapshot(&serde_json::to_string(&value)?).is_err());
    Ok(())
}

#[test]
fn legacy_live_payload_tampering_fails_closed() -> TestResult {
    let live = trim(LIVE_SNAPSHOT);
    let tampered_state_hash = live.replacen(
        "\"state_hash\":\"8da62cf0ed75918c9df03182d741fc3ff3d7cdfef07dbb536478ac31af11c15e\"",
        "\"state_hash\":\"0000000000000000000000000000000000000000000000000000000000000000\"",
        1,
    );
    let tampered_field = live.replacen("\"clean_mark\":100000", "\"clean_mark\":100001", 1);
    let tampered_quote_hash = live.replacen(
        "\"snapshot_hash\":\"b5b928b517492fa21a228188510861c3a20f3e8288221b49ead65cbe9452aec5\"",
        "\"snapshot_hash\":\"0000000000000000000000000000000000000000000000000000000000000000\"",
        1,
    );
    let noncanonical = live.replacen("{\"schema_version\":1,", "{\"schema_version\": 1,", 1);
    for (label, tampered) in [
        ("state_hash", tampered_state_hash),
        ("field", tampered_field),
        ("quote_snapshot_hash", tampered_quote_hash),
        ("canonical_json", noncanonical),
    ] {
        assert_ne!(tampered, live, "{label} tamper did not change payload");
        let wrapper = history_wrapper_from_payloads(1, &[tampered.as_str()]);
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &wrapper,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        let result = reconstruct(&input);
        let history = result
            .domain(LegacyDomain::History)
            .ok_or_else(|| format!("missing {label} history reconstruction"))?;
        assert!(
            !history.is_complete(),
            "{label} tamper should not reconstruct"
        );
        let gap = history
            .gap()
            .ok_or_else(|| format!("missing {label} tamper gap"))?;
        assert_eq!(
            gap.code(),
            LegacyGapCode::HistoryLiveRuntimeDecoderFailed,
            "{label}: {gap:?}"
        );
        assert!(!history.normalized_output_is_canonical(), "{label}");
        assert_eq!(
            history.normalized_output(),
            Some(wrapper.as_str()),
            "{label}"
        );
    }
    Ok(())
}

#[test]
fn legacy_history_product_quote_array_fails_closed() -> TestResult {
    let quotes = trim(PRODUCT_QUOTES);
    let tampered_hash = quotes.replacen(
        "\"snapshotHash\":\"83428ce20443608a2e70eb4bf8df70de1305477dcd0fef275e0369d77cef0db2\"",
        "\"snapshotHash\":\"0000000000000000000000000000000000000000000000000000000000000000\"",
        1,
    );
    let noncanonical = quotes.replacen('[', " [", 1);
    for (label, payload) in [
        ("snapshot_hash", tampered_hash),
        ("canonical_json", noncanonical),
    ] {
        assert_ne!(payload, quotes, "{label}");
        let wrapper = history_wrapper_from_payloads(
            3,
            &[trim(LIVE_SNAPSHOT), trim(PRODUCT_CATALOG), &payload],
        );
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &wrapper,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        let result = reconstruct(&input);
        let history = result
            .domain(LegacyDomain::History)
            .ok_or_else(|| format!("missing {label} quote history"))?;
        let gap = history
            .gap()
            .ok_or_else(|| format!("missing {label} quote gap"))?;
        assert_eq!(
            gap.code(),
            LegacyGapCode::HistoryProductQuoteDecoderFailed,
            "{label}: {gap:?}"
        );
    }
    Ok(())
}

#[test]
fn journal_v4_and_v5_versions_validate_known_section_hashes() -> TestResult {
    for (journal, version) in [(JOURNAL_V4, 4), (JOURNAL_V5, 5)] {
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &history_v3(),
            journal,
            DescriptorCorruption::None,
        );
        let result = preview(&input);
        assert!(result.needs_confirmation(), "v{version}: {result:?}");
        assert_eq!(result.versions().journal_schema(), Some(version));
        let reconstruction = reconstruct(&input);
        let journal_domain = reconstruction
            .domain(LegacyDomain::Journal)
            .ok_or("missing journal reconstruction")?;
        let LegacyDomainModel::Journal(model) = journal_domain.model().ok_or_else(|| {
            format!("journal v{version} should be reconstructed: {journal_domain:?}")
        })?
        else {
            return Err("wrong journal model".into());
        };
        assert_eq!(model.version(), version);
        assert!(journal_domain.normalized_output_is_canonical());
        if version == 4 {
            let archive = model
                .company_news_archive()
                .ok_or("journal v4 archive summary missing")?;
            assert_eq!(archive.entry_count(), 0);
            assert_eq!(
                archive.state_hash(),
                "277d340c333298b6b14b70e41abbcf732e0c5092c558b271b6d612546a029037"
            );
            let disruption = model
                .industry_disruption()
                .ok_or("journal v4 disruption summary missing")?;
            assert_eq!(disruption.last_game_day(), 0);
            assert_eq!(disruption.facility_count(), 0);
            assert_eq!(
                disruption.observation_hash(),
                "d10ed68bd973e0c97cb8c88692a26b407d1916876ff8f74485c2a9a6d060283f"
            );
            assert_eq!(
                disruption.state_hash(),
                "eda14ff1c4b1969136f719b3e33fe07b021472485cdba903ee6565fd209add72"
            );
            assert!(model.campaign_start_configuration().is_none());
        } else {
            let configuration = model
                .campaign_start_configuration()
                .ok_or("journal v5 campaign summary missing")?;
            assert_eq!(configuration.ticks_per_day(), 1);
            assert_eq!(configuration.board_lot_size(), 100);
            assert_eq!(configuration.maximum_instrument_count(), 100);
            assert_eq!(configuration.eligible_role_count(), 7);
            assert_eq!(configuration.eligible_kind_count(), 1);
            assert_eq!(
                configuration.configuration_hash(),
                "c456e4cde0eb5895ee97ff700f0cc49ad8759bdad19a2518b70ef37438acc829"
            );
            assert!(model.company_news_archive().is_none());
            assert!(model.industry_disruption().is_none());
        }
    }
    Ok(())
}

#[test]
fn reconstruction_builds_typed_models_and_reports_unavailable_versions() -> TestResult {
    let input = primary_input();
    let original = input.clone();
    let first = reconstruct(&input);
    let second = reconstruct(&input);
    assert_eq!(first, second);
    assert_eq!(input, original);
    assert_eq!(first.status(), LegacyReconstructionStatus::PartialGaps);
    assert!(!first.is_ready_for_confirmation());
    let root = first.root().ok_or("missing reconstructed root")?;
    assert_eq!(root.root_schema_version(), 2);
    assert_eq!(root.state_schema_version(), 5);
    assert_eq!(root.opening_basis_id(), Some("basis-v3"));
    assert_eq!(root.active_generation_id(), GENERATION);
    assert_eq!(root.normalized_output(), trim(ROOT_V2));
    assert_eq!(first.domains().len(), 6);

    let market = first
        .domain(LegacyDomain::Market)
        .ok_or("missing market")?
        .model()
        .ok_or("market should be reconstructed")?;
    let LegacyDomainModel::Market(market) = market else {
        return Err("wrong market model variant".into());
    };
    assert_eq!(market.encoding_version(), 1);
    assert_eq!(market.primary_instrument_id(), "instrument-fill");
    assert_eq!(market.instrument_ids().len(), 1);
    assert!(market.market_state_count() >= 2);
    assert!(market.fill_record_count() >= 1);
    assert!(first
        .domain(LegacyDomain::Market)
        .ok_or("missing market")?
        .normalized_output_is_canonical());

    let accounts = first
        .domain(LegacyDomain::Accounts)
        .ok_or("missing accounts")?;
    let LegacyDomainModel::Accounts(accounts) =
        accounts.model().ok_or("accounts should be reconstructed")?
    else {
        return Err("wrong accounts model variant".into());
    };
    assert_eq!(accounts.runtime_id(), "runtime-test");
    assert_eq!(accounts.generation_id(), GENERATION);
    assert_eq!(accounts.state_hash(), ACCOUNTS_STATE_HASH);

    let companies = first
        .domain(LegacyDomain::Companies)
        .ok_or("missing companies")?;
    let LegacyDomainModel::Companies(companies) = companies
        .model()
        .ok_or("companies should be reconstructed")?
    else {
        return Err("wrong companies model variant".into());
    };
    assert_eq!(companies.state_count(), 1);
    assert!(companies.state_hash().len() == 64);

    let corporate = first
        .domain(LegacyDomain::Corporate)
        .ok_or("missing corporate")?;
    if let Some(gap) = corporate.gap() {
        assert_eq!(gap.code(), LegacyGapCode::CorporateBusinessDecoderFailed);
        assert!(!gap.code_evidence().is_empty());
    } else {
        assert!(matches!(
            corporate.model(),
            Some(LegacyDomainModel::Corporate(_))
        ));
    }

    let history = first
        .domain(LegacyDomain::History)
        .ok_or("missing history")?;
    let Some(LegacyDomainModel::History(history_model)) = history.model() else {
        return Err(format!("history should be reconstructed: {history:?}").into());
    };
    assert_eq!(history_model.kind(), LegacyHistoryKind::RustLiveWrapper);
    assert_eq!(history_model.version(), 3);
    let slots: Vec<&str> = history_model
        .components()
        .iter()
        .map(|component| component.slot())
        .collect();
    assert_eq!(
        slots,
        vec!["live_runtime", "product_catalog", "product_quotes"]
    );
    let live = &history_model.components()[0];
    assert_eq!(live.item_count(), Some(2));
    assert_eq!(
        live.state_hash(),
        Some("8da62cf0ed75918c9df03182d741fc3ff3d7cdfef07dbb536478ac31af11c15e")
    );
    let quotes = &history_model.components()[2];
    assert_eq!(quotes.identity(), Some("legacy_live_quotes_array"));
    assert_eq!(quotes.item_count(), Some(2));
    assert_eq!(history.normalized_output(), Some(history_v3().as_str()));
    assert!(!history.normalized_output_is_canonical());

    let journal = first
        .domain(LegacyDomain::Journal)
        .ok_or("missing journal")?;
    assert!(journal.is_complete(), "{journal:?}");
    assert!(journal.normalized_output_is_canonical());
    let LegacyDomainModel::Journal(journal_model) =
        journal.model().ok_or("journal v3 model is missing")?
    else {
        return Err("wrong journal model variant".into());
    };
    assert_eq!(journal_model.version(), 3);
    assert_eq!(journal_model.opening_basis_id(), "basis-v3");
    let archive = journal_model
        .company_news_archive()
        .ok_or("journal v3 archive summary is missing")?;
    assert_eq!(archive.entry_count(), 1);
    assert_eq!(
        archive.state_hash(),
        "71cc53361b81de8fb5d08ee43912feca36a41d2e821650f31db04e27aa26470c"
    );
    assert!(journal_model.industry_disruption().is_none());
    assert!(journal_model.campaign_start_configuration().is_none());
    Ok(())
}

#[test]
fn reconstruction_completes_all_six_domains_when_decoders_support_the_source() -> TestResult {
    let corporate = complete_empty_corporate()?;
    let history = format!(
        "SXB-RUST-LIVE-V1\nsha256:{LIVE_HASH}\n{}",
        trim(LIVE_SNAPSHOT)
    );
    let input = build_vector(
        2,
        Some("basis-a"),
        MARKET,
        &accounts(),
        COMPANIES,
        &corporate,
        &history,
        JOURNAL_V1,
        DescriptorCorruption::None,
    );
    let result = reconstruct(&input);
    assert_eq!(
        result.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        result.gaps()
    );
    assert!(result.is_ready_for_confirmation(), "{result:?}");
    assert!(result.gaps().is_empty());
    assert_eq!(result.domains().len(), 6);
    assert!(result
        .domains()
        .iter()
        .all(LegacyDomainReconstruction::is_complete));
    for domain in [
        LegacyDomain::Market,
        LegacyDomain::Accounts,
        LegacyDomain::Companies,
        LegacyDomain::Corporate,
        LegacyDomain::Journal,
    ] {
        assert!(
            result
                .domain(domain)
                .ok_or("missing canonical domain")?
                .normalized_output_is_canonical(),
            "{domain:?}"
        );
    }
    assert!(!result
        .domain(LegacyDomain::History)
        .ok_or("missing history domain")?
        .normalized_output_is_canonical());
    let LegacyDomainModel::Corporate(model) = result
        .domain(LegacyDomain::Corporate)
        .ok_or("missing corporate")?
        .model()
        .ok_or("corporate model missing")?
    else {
        return Err("wrong corporate model".into());
    };
    assert_eq!(model.termination_event_count(), 0);
    assert_eq!(model.termination_store_count("quotes"), Some(0));
    let LegacyDomainModel::Journal(journal) = result
        .domain(LegacyDomain::Journal)
        .ok_or("missing journal")?
        .model()
        .ok_or("journal model missing")?
    else {
        return Err("wrong journal model".into());
    };
    assert_eq!(journal.version(), 1);
    assert_eq!(journal.opening_basis_id(), "basis-a");
    assert!(journal.wallet_intent_count() > 0);
    assert!(journal.wallet_snapshot_hash().is_some());
    Ok(())
}

#[test]
fn reconstruction_decodes_referenced_accounts_and_market_versions() -> TestResult {
    for (market_source, expected_version) in [(MARKET_V2, 2), (MARKET_V4, 4)] {
        let input = build_vector(
            2,
            Some("basis-v3"),
            market_source,
            ACCOUNTS_V2,
            COMPANIES,
            &composed_corporate(),
            &history_v3(),
            JOURNAL_V4,
            DescriptorCorruption::None,
        );
        let result = reconstruct(&input);
        let accounts = result
            .domain(LegacyDomain::Accounts)
            .ok_or("missing accounts reconstruction")?;
        let LegacyDomainModel::Accounts(accounts_model) = accounts
            .model()
            .ok_or_else(|| format!("accounts v2 should decode: {accounts:?}"))?
        else {
            return Err("wrong accounts model".into());
        };
        assert_eq!(accounts_model.encoding_version(), 2);
        assert_eq!(accounts_model.runtime_id(), "runtime-test");
        assert_eq!(accounts_model.generation_id(), GENERATION);
        assert_eq!(accounts_model.ledger_state_hash(), MERGED_LEDGER_STATE_HASH);
        assert_eq!(accounts_model.state_hash(), ACCOUNTS_V2_STATE_HASH);
        assert!(accounts.normalized_output_is_canonical());
        assert_eq!(accounts.normalized_output(), Some(ACCOUNTS_V2));

        let market = result
            .domain(LegacyDomain::Market)
            .ok_or("missing market reconstruction")?;
        let LegacyDomainModel::Market(market_model) = market
            .model()
            .ok_or_else(|| format!("market v{expected_version} should decode: {market:?}"))?
        else {
            return Err("wrong market model".into());
        };
        assert_eq!(market_model.encoding_version(), expected_version);
        assert_eq!(
            market_model.representation(),
            sxb_legacy_snapshot_import::LegacyMarketRepresentation::Portfolio
        );
        assert_eq!(market_model.primary_instrument_id(), "instrument-fill");
        assert_eq!(
            market_model.instrument_ids(),
            &["instrument-fill".to_owned()]
        );
        assert_eq!(market_model.market_state_count(), 2);
        assert_eq!(market_model.fill_record_count(), 1);
        assert_eq!(market_model.state_hash(), MARKET_STATE_HASH);
        assert!(market.normalized_output_is_canonical());
        assert_eq!(market.normalized_output(), Some(market_source));

        let journal = result
            .domain(LegacyDomain::Journal)
            .ok_or("missing journal reconstruction")?;
        assert!(journal.is_complete(), "{journal:?}");
        assert!(journal.normalized_output_is_canonical());
    }
    Ok(())
}

#[test]
fn legacy_single_market_v2_and_v4_frozen_vectors_reconstruct_to_single_lane() -> TestResult {
    let corporate = composed_corporate();
    let history = history_v3();
    for (source, expected_version) in [
        (trim(MARKET_V2_SINGLE), 2_u32),
        (trim(MARKET_V4_SINGLE), 4_u32),
    ] {
        let input = build_vector(
            2,
            Some("basis-v3"),
            source,
            ACCOUNTS_V2,
            COMPANIES,
            &corporate,
            &history,
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        let original = input.clone();
        let preview_result = preview(&input);
        assert_eq!(
            preview_result.status(),
            LegacyImportStatus::NeedsConfirmation,
            "{preview_result:?}"
        );
        assert_eq!(
            preview_result.versions().market_encoding(),
            Some(expected_version)
        );
        let market_summary = preview_result
            .domains()
            .iter()
            .find(|summary| summary.domain() == LegacyDomain::Market)
            .ok_or("missing legacy single-market summary")?;
        assert!(market_summary.present() && market_summary.accepted());
        let market_key = domain_key(LegacyDomain::Market);
        let market_evidence = preview_result
            .evidence()
            .entries()
            .iter()
            .find(|record| record.key_bytes() == market_key.as_bytes())
            .ok_or("missing legacy single-market evidence")?;
        assert_eq!(market_evidence.value_bytes(), source.as_bytes());
        assert_eq!(input, original);

        let reconstructed = reconstruct(&input);
        let market_domain = reconstructed
            .domain(LegacyDomain::Market)
            .ok_or("missing reconstructed legacy single-market domain")?;
        let LegacyDomainModel::Market(market) = market_domain
            .model()
            .ok_or_else(|| format!("legacy single-market v{expected_version} should decode"))?
        else {
            return Err("wrong legacy single-market model variant".into());
        };
        assert_eq!(market.encoding_version(), expected_version);
        assert_eq!(
            market.representation(),
            LegacyMarketRepresentation::LegacySingleMarket
        );
        assert_eq!(market.generation_id(), GENERATION);
        assert_eq!(market.primary_instrument_id(), "instrument-fill");
        assert_eq!(market.instrument_ids(), &["instrument-fill".to_owned()]);
        assert_eq!(market.market_state_count(), 2);
        assert_eq!(market.fill_record_count(), 1);
        assert_eq!(market.state_hash(), MARKET_STATE_HASH);
        assert!(market_domain.normalized_output_is_canonical());
        assert_eq!(market_domain.normalized_output(), Some(trim(MARKET)));
    }
    Ok(())
}

#[test]
fn legacy_single_market_rejects_missing_conflicting_and_unknown_fields() -> TestResult {
    let corporate = composed_corporate();
    let history = history_v3();
    for (source, expected_version) in [
        (trim(MARKET_V2_SINGLE), 2_u32),
        (trim(MARKET_V4_SINGLE), 4_u32),
    ] {
        let build = |market: &str| {
            build_vector(
                2,
                Some("basis-v3"),
                market,
                ACCOUNTS_V2,
                COMPANIES,
                &corporate,
                &history,
                JOURNAL_V3,
                DescriptorCorruption::None,
            )
        };

        let missing_state_hash = format!(
            "{}}}",
            source
                .rsplit_once(",\"state_hash\":\"")
                .ok_or("fixed single-market vector is missing state_hash")?
                .0
        );
        let missing_input = build(&missing_state_hash);
        let missing_preview = preview(&missing_input);
        assert_eq!(missing_preview.status(), LegacyImportStatus::Blocked);
        assert!(missing_preview.missing().iter().any(|finding| {
            finding.code() == LegacyIssueCode::MissingField
                && finding.path() == "$.domains.market.state_hash"
        }));
        assert_eq!(
            preview_market_value(&missing_preview)?,
            missing_state_hash.as_bytes()
        );
        let missing_reconstruction = reconstruct(&missing_input);
        assert_eq!(
            missing_reconstruction.status(),
            LegacyReconstructionStatus::Blocked
        );
        assert!(missing_reconstruction.domains().is_empty());
        assert_eq!(
            missing_reconstruction.gaps()[0].code(),
            LegacyGapCode::InputPreviewBlocked
        );

        let unknown = source.replacen("\"state_hash\":", "\"unexpected\":0,\"state_hash\":", 1);
        let unknown_input = build(&unknown);
        let unknown_preview = preview(&unknown_input);
        assert_eq!(unknown_preview.status(), LegacyImportStatus::Blocked);
        assert!(unknown_preview.rejections().iter().any(|finding| {
            finding.code() == LegacyIssueCode::SchemaInvalid
                && finding.path() == "$.domains.market.unexpected"
        }));
        assert_eq!(preview_market_value(&unknown_preview)?, unknown.as_bytes());

        let missing_nested = source.replacen(",\"executable_price_raw\":10000", "", 1);
        assert_fail_closed_market_gap(
            build(&missing_nested),
            &missing_nested,
            expected_version,
            "executable_price_raw",
        )?;

        let unknown_nested = source.replacen(
            "\"executable_price_raw\":10000}",
            "\"executable_price_raw\":10000,\"unexpected\":0}",
            1,
        );
        assert_fail_closed_market_gap(
            build(&unknown_nested),
            &unknown_nested,
            expected_version,
            "unexpected",
        )?;

        let conflicting_reference =
            source.replacen("\"transaction_hash\":\"", "\"transaction_hash\":\"0", 1);
        assert_fail_closed_market_gap(
            build(&conflicting_reference),
            &conflicting_reference,
            expected_version,
            "hash mismatch",
        )?;
    }
    Ok(())
}

#[test]
fn sealed_market_v5_frozen_vector_reconstructs_full_source_semantics() -> TestResult {
    let corporate = complete_empty_corporate()?;
    let sealed_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET_V5,
        ACCOUNTS_V2,
        COMPANIES,
        &corporate,
        &history_v3(),
        JOURNAL_V4,
        DescriptorCorruption::None,
    );
    let sealed_preview = preview(&sealed_input);
    assert_eq!(
        sealed_preview.status(),
        LegacyImportStatus::NeedsConfirmation,
        "{sealed_preview:?}"
    );
    assert_eq!(sealed_preview.versions().market_encoding(), Some(5));
    assert!(sealed_preview.missing().is_empty(), "{sealed_preview:?}");
    assert!(sealed_preview.conflicts().is_empty(), "{sealed_preview:?}");
    assert!(sealed_preview.rejections().is_empty(), "{sealed_preview:?}");

    let sealed_result = reconstruct(&sealed_input);
    assert_eq!(
        sealed_result.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        sealed_result.gaps()
    );
    let sealed_domain = sealed_result
        .domain(LegacyDomain::Market)
        .ok_or("missing sealed market domain")?;
    assert!(matches!(
        sealed_domain.model(),
        Some(LegacyDomainModel::Market(_))
    ));
    assert!(sealed_domain.normalized_output_is_canonical());
    assert_eq!(sealed_domain.normalized_output(), Some(trim(MARKET_V5)));
    let LegacyDomainModel::Market(model) = sealed_domain
        .model()
        .ok_or("sealed market should reconstruct")?
    else {
        return Err("wrong sealed market model variant".into());
    };
    assert_eq!(model.encoding_version(), 5);
    assert_eq!(
        model.representation(),
        LegacyMarketRepresentation::Portfolio
    );
    assert_eq!(model.generation_id(), GENERATION);
    assert_eq!(model.primary_instrument_id(), "instrument-fill");
    assert_eq!(model.instrument_ids(), &["instrument-fill".to_owned()]);
    assert_eq!(model.market_state_count(), 1);
    assert_eq!(model.fill_record_count(), 1);
    assert_eq!(model.state_hash(), MARKET_V5_PORTFOLIO_HASH);
    assert!(model.full_portfolio().is_none());
    let sealed = model
        .sealed_portfolio()
        .ok_or("v5 model should retain sealed typed payload")?;
    assert_eq!(sealed.generation_id(), GENERATION);
    assert_eq!(sealed.state_hash(), MARKET_V5_PORTFOLIO_HASH);
    assert_eq!(
        sealed.impact_transition_policy_hash(),
        "eef7ce9e05243b996ef4553099644f5b2594b9ae3e2ff4fdfe7d2ad07352ed2f"
    );
    assert_eq!(sealed.retained_market_state_count(), 1);
    assert_eq!(sealed.retained_fill_record_count(), 0);
    assert_eq!(sealed.archived_fill_record_count(), 1);
    assert_eq!(sealed.display_history_count(), 2);
    let lane = sealed
        .markets()
        .get("instrument-fill")
        .ok_or("missing sealed lane")?;
    assert_eq!(lane.schema_version(), 2);
    assert!(lane.is_compacted());
    assert_eq!(lane.retained_market_state_count(), 1);
    assert_eq!(lane.retained_tail_state_count(), 0);
    assert!(lane.retained_records().is_empty());
    assert_eq!(lane.state_hash(), MARKET_V5_LANE_HASH);
    assert_eq!(
        lane.retained_snapshot().state_hash(),
        MARKET_V5_RETAINED_HASH
    );
    assert_eq!(
        lane.initial_state_snapshot().market_history()[0]
            .snapshot()
            .snapshot_hash(),
        "c4b5d78cb0d8b5cf56ddc5844706c07231fb2b35c91138c268ec4d5c86076ed3"
    );
    assert_eq!(
        lane.retained_snapshot().market_history()[0]
            .snapshot()
            .snapshot_hash(),
        "8ad495ea79979b4aae79d5f7dde5c7b894a64d2800c36ff6bc23d6b9ed0fc45d"
    );
    assert_eq!(
        lane.removed_prefix_digest(),
        MARKET_V5_REMOVED_PREFIX_DIGEST
    );
    assert_eq!(lane.display_history().len(), 2);
    for sample in lane.display_history() {
        assert_eq!(sample.day_id(), 1);
        assert_eq!(sample.tick(), 0);
        assert_eq!(sample.price_raw(), 10_000);
        assert_eq!(sample.activity_volume_units(), 25);
    }
    let archive = lane.archived_records();
    assert_eq!(archive.len(), 1);
    assert_eq!(archive.state_hash(), MARKET_V5_ARCHIVE_HASH);
    let seal = &archive.seals()[0];
    assert_eq!(seal.schema_version(), 1);
    assert_eq!(seal.fill_id(), "fill-1");
    assert_eq!(seal.account_id(), "account-fill");
    assert_eq!(seal.generation_id(), GENERATION);
    assert_eq!(seal.instrument_id(), "instrument-fill");
    assert_eq!(
        seal.record_digest(),
        "8582ea15938c85ec3383cb89d9b738e1e20cefbabfb10501e84e1c1eac62e7a2"
    );
    assert_eq!(
        seal.before_market_state_digest(),
        "a336f1cd8aeee328f03834ef9ab6e7e416a1bfa0925169d192eae8b6245fbfe3"
    );
    assert_eq!(
        seal.after_market_state_digest(),
        "39e31c9b260a481696d3622623882db3703084bed4d432696c66070c81a8fb02"
    );
    Ok(())
}

#[test]
fn participant_context_single_and_sealed_vectors_reconstruct_without_loss() -> TestResult {
    let single_source = trim(MARKET_V2_PARTICIPANT_CONTEXT);
    let single_input = build_vector(
        2,
        Some("basis-v3"),
        single_source,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&single_input).needs_confirmation());
    let single_result = reconstruct(&single_input);
    let single_market = single_result
        .domain(LegacyDomain::Market)
        .ok_or("missing participant-context single market domain")?;
    assert!(single_market.is_complete(), "{single_market:?}");
    assert!(single_market.normalized_output_is_canonical());
    let LegacyDomainModel::Market(single_model) = single_market
        .model()
        .ok_or("missing participant-context single market model")?
    else {
        return Err("wrong single market model".into());
    };
    assert_eq!(single_model.encoding_version(), 2);
    assert_eq!(single_model.primary_instrument_id(), "instrument-a");
    assert_eq!(
        single_model.state_hash(),
        "88a416fce976976e32822b7a513b89ec14d923522417398353b00bdbe642690c"
    );
    assert!(single_model.full_portfolio().is_none());
    assert!(single_model.legacy_participant_portfolio().is_some());
    assert_eq!(single_model.participant_contexts().len(), 1);
    let single_context = &single_model.participant_contexts()[0];
    assert_eq!(
        single_context.scope(),
        LegacyParticipantContextScopeV1::MarketState
    );
    assert_eq!(single_context.instrument_id(), "instrument-a");
    assert_eq!(single_context.market_state_index(), 0);
    let single_decoded =
        decode_legacy_participant_market_context(single_context.context().canonical_payload())?;
    assert_eq!(single_context.context(), &single_decoded);
    let normalized = single_market
        .normalized_output()
        .ok_or("missing normalized single portfolio")?;
    let normalized_document: serde_json::Value = serde_json::from_str(normalized)?;
    assert_eq!(
        normalized_document["portfolio_hash"].as_str(),
        Some("88a416fce976976e32822b7a513b89ec14d923522417398353b00bdbe642690c")
    );
    assert_eq!(
        normalized_document["markets"][0]["fills"]["market_history"][0]
            ["participant_context_payload"]
            .as_str(),
        Some(single_context.context().canonical_payload())
    );

    let sealed_source = trim(MARKET_V5_PARTICIPANT_CONTEXT);
    let sealed_input = build_market_v5_input(sealed_source)?;
    assert!(preview(&sealed_input).needs_confirmation());
    let sealed_result = reconstruct(&sealed_input);
    let sealed_market = sealed_result
        .domain(LegacyDomain::Market)
        .ok_or("missing participant-context sealed market domain")?;
    assert!(sealed_market.is_complete(), "{sealed_market:?}");
    assert!(sealed_market.normalized_output_is_canonical());
    assert_eq!(sealed_market.normalized_output(), Some(sealed_source));
    let LegacyDomainModel::Market(sealed_model) = sealed_market
        .model()
        .ok_or("missing participant-context sealed market model")?
    else {
        return Err("wrong sealed market model".into());
    };
    assert_eq!(sealed_model.encoding_version(), 5);
    assert_eq!(
        sealed_model.state_hash(),
        "d6e16b2fed051638dd180d21b10de60a2f2c8415e07526b10e6f291a2a273b30"
    );
    assert!(sealed_model.full_portfolio().is_none());
    assert!(sealed_model.legacy_participant_portfolio().is_none());
    assert_eq!(sealed_model.participant_contexts().len(), 2);
    assert_eq!(
        sealed_model
            .participant_contexts()
            .iter()
            .filter(
                |entry| entry.scope() == LegacyParticipantContextScopeV1::SealedInitialMarketState
            )
            .count(),
        1
    );
    assert_eq!(
        sealed_model
            .participant_contexts()
            .iter()
            .filter(|entry| entry.scope() == LegacyParticipantContextScopeV1::MarketState)
            .count(),
        1
    );
    let sealed_portfolio = sealed_model
        .sealed_portfolio()
        .ok_or("missing sealed portfolio model")?;
    assert_eq!(
        sealed_portfolio.state_hash(),
        "d6e16b2fed051638dd180d21b10de60a2f2c8415e07526b10e6f291a2a273b30"
    );
    let sealed_lane = sealed_portfolio
        .markets()
        .get("instrument-a")
        .ok_or("missing sealed participant-context lane")?;
    assert_eq!(
        sealed_lane.state_hash(),
        "5ec330d25c5f588db3b8504db793b0ad1b004cda7d0dd3dcc117c8241d5a0cfc"
    );
    assert_eq!(
        sealed_lane.retained_state_hash(),
        "4d5832df8ed8350dfcb3bd239cc8a8b058d3fd715f07c984d44d67413ea416b3"
    );
    assert!(sealed_lane.initial_participant_context().is_some());
    assert_eq!(sealed_lane.retained_participant_contexts().len(), 1);
    assert!(sealed_lane.retained_participant_contexts()[0].is_some());
    Ok(())
}

#[test]
fn compacted_participant_context_sealed_vector_preserves_initial_and_tail_state_contexts(
) -> TestResult {
    let source = trim(MARKET_V5_COMPACTED_PARTICIPANT_CONTEXT);
    let input = build_market_v5_input(source)?;
    assert!(preview(&input).needs_confirmation());
    let result = reconstruct(&input);
    let market = result
        .domain(LegacyDomain::Market)
        .ok_or("missing compacted participant-context sealed market")?;
    assert!(market.is_complete(), "{market:?}");
    assert!(market.normalized_output_is_canonical());
    assert_eq!(market.normalized_output(), Some(source));
    let LegacyDomainModel::Market(model) = market
        .model()
        .ok_or("missing compacted participant-context sealed model")?
    else {
        return Err("wrong compacted sealed market model".into());
    };
    assert_eq!(
        model.state_hash(),
        "af78728b181b47310a28b8e77901ce8b52a48fbcde42bddd8451143f5bbf6f09"
    );
    assert!(model.full_portfolio().is_none());
    assert!(model.legacy_participant_portfolio().is_none());
    assert_eq!(model.participant_contexts().len(), 3);
    assert_eq!(
        model
            .participant_contexts()
            .iter()
            .filter(
                |entry| entry.scope() == LegacyParticipantContextScopeV1::SealedInitialMarketState
            )
            .count(),
        1
    );
    let retained_entries: Vec<_> = model
        .participant_contexts()
        .iter()
        .filter(|entry| entry.scope() == LegacyParticipantContextScopeV1::MarketState)
        .collect();
    assert_eq!(retained_entries.len(), 2);
    assert_eq!(retained_entries[0].market_state_index(), 0);
    assert_eq!(retained_entries[1].market_state_index(), 1);
    assert_eq!(
        retained_entries[0].context().canonical_payload(),
        retained_entries[1].context().canonical_payload()
    );

    let sealed = model
        .sealed_portfolio()
        .ok_or("missing compacted sealed portfolio")?;
    assert_eq!(
        sealed.state_hash(),
        "af78728b181b47310a28b8e77901ce8b52a48fbcde42bddd8451143f5bbf6f09"
    );
    let lane = sealed
        .markets()
        .get("instrument-a")
        .ok_or("missing compacted sealed lane")?;
    assert!(lane.is_compacted());
    assert_eq!(
        lane.state_hash(),
        "efdd541ba7b6008c970376fe760b8516d8c5d2a674a32830845ecc0607f959ad"
    );
    assert_eq!(
        lane.retained_state_hash(),
        "ccd77a52934da42bf8ebdf48edaa494afd47750c4f473d76c94ad9f7b78decda"
    );
    assert_eq!(
        lane.removed_prefix_digest(),
        "daf367092b393a462f146952f66fa265420c3a685e40a0d14df7c2a77a977139"
    );
    assert!(lane.initial_participant_context().is_some());
    assert_eq!(lane.retained_participant_contexts().len(), 2);
    assert!(lane
        .retained_participant_contexts()
        .iter()
        .all(Option::is_some));
    assert_ne!(
        lane.initial_participant_context()
            .zip(
                lane.retained_participant_contexts()
                    .first()
                    .and_then(Option::as_ref)
            )
            .map(|(initial, retained)| initial == retained),
        Some(true)
    );

    let compact = compact_envelope(
        source,
        5,
        "portfolio_hash",
        "af78728b181b47310a28b8e77901ce8b52a48fbcde42bddd8451143f5bbf6f09",
    )?;
    let compact_result = reconstruct(&build_market_v5_input(&compact)?);
    let compact_market = compact_result
        .domain(LegacyDomain::Market)
        .ok_or("missing compacted compact participant-context market")?;
    assert!(compact_market.is_complete(), "{compact_market:?}");
    assert_eq!(compact_market.normalized_output(), Some(compact.as_str()));
    assert!(compact_market.normalized_output_is_canonical());
    Ok(())
}

#[test]
fn participant_context_compact_envelopes_keep_payload_and_business_hashes() -> TestResult {
    let single_source = trim(MARKET_V2_PARTICIPANT_CONTEXT);
    let single_input = build_vector(
        2,
        Some("basis-v3"),
        single_source,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let single_result = reconstruct(&single_input);
    let single_market = single_result
        .domain(LegacyDomain::Market)
        .ok_or("missing participant-context single market")?;
    let normalized = single_market
        .normalized_output()
        .ok_or("missing normalized participant-context single market")?;
    let expanded_v2 = normalized
        .replacen(
            "\"canonical_encoding_version\":1,\"primary_instrument_id\"",
            "\"canonical_encoding_version\":2,\"primary_instrument_id\"",
            1,
        )
        .replacen(
            "\"fills\":{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "\"fills\":{\"schema_version\":1,\"canonical_encoding_version\":2,",
            1,
        );
    assert_ne!(expanded_v2, normalized);
    let compact_v3 = compact_envelope(
        &expanded_v2,
        3,
        "portfolio_hash",
        "88a416fce976976e32822b7a513b89ec14d923522417398353b00bdbe642690c",
    )?;
    let compact_v3_input = build_vector(
        2,
        Some("basis-v3"),
        &compact_v3,
        &accounts(),
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let compact_v3_result = reconstruct(&compact_v3_input);
    let compact_v3_market = compact_v3_result
        .domain(LegacyDomain::Market)
        .ok_or("missing compact v3 participant-context market")?;
    assert!(compact_v3_market.is_complete(), "{compact_v3_market:?}");
    assert!(compact_v3_market.normalized_output_is_canonical());
    assert_eq!(
        compact_v3_market.normalized_output(),
        Some(compact_v3.as_str())
    );
    let LegacyDomainModel::Market(compact_v3_model) = compact_v3_market
        .model()
        .ok_or("missing compact v3 participant-context model")?
    else {
        return Err("wrong compact v3 market model".into());
    };
    assert_eq!(compact_v3_model.encoding_version(), 3);
    assert_eq!(compact_v3_model.participant_contexts().len(), 1);
    assert_eq!(
        compact_v3_model.state_hash(),
        "88a416fce976976e32822b7a513b89ec14d923522417398353b00bdbe642690c"
    );

    let sealed_source = trim(MARKET_V5_PARTICIPANT_CONTEXT);
    let compact_v5 = compact_envelope(
        sealed_source,
        5,
        "portfolio_hash",
        "d6e16b2fed051638dd180d21b10de60a2f2c8415e07526b10e6f291a2a273b30",
    )?;
    let compact_v5_input = build_market_v5_input(&compact_v5)?;
    let compact_v5_result = reconstruct(&compact_v5_input);
    let compact_v5_market = compact_v5_result
        .domain(LegacyDomain::Market)
        .ok_or("missing compact v5 participant-context market")?;
    assert!(compact_v5_market.is_complete(), "{compact_v5_market:?}");
    assert!(compact_v5_market.normalized_output_is_canonical());
    assert_eq!(
        compact_v5_market.normalized_output(),
        Some(compact_v5.as_str())
    );
    let LegacyDomainModel::Market(compact_v5_model) = compact_v5_market
        .model()
        .ok_or("missing compact v5 participant-context model")?
    else {
        return Err("wrong compact v5 market model".into());
    };
    assert_eq!(compact_v5_model.encoding_version(), 5);
    assert_eq!(compact_v5_model.participant_contexts().len(), 2);
    assert_eq!(
        compact_v5_model.state_hash(),
        "d6e16b2fed051638dd180d21b10de60a2f2c8415e07526b10e6f291a2a273b30"
    );
    Ok(())
}

#[test]
fn participant_context_vector_corruptions_fail_closed_without_partial_model() -> TestResult {
    let source = trim(MARKET_V2_PARTICIPANT_CONTEXT);
    let payload_start = source
        .find("SXB-PMC-1:")
        .ok_or("missing participant context payload")?;
    let payload_end = source[payload_start..]
        .find('"')
        .ok_or("missing participant context payload end")?
        .checked_add(payload_start)
        .ok_or("participant context payload offset overflow")?;
    let payload = &source[payload_start..payload_end];
    let without_payload = source.replacen(
        &format!(",\"participant_context_payload\":\"{payload}\""),
        "",
        1,
    );
    let corruptions = [
        ("prefix", source.replacen("SXB-PMC-1:", "SXB-PMC-2:", 1)),
        (
            "truncated-base64",
            source.replacen(payload, &payload[..payload.len() - 4], 1),
        ),
        (
            "state-hash",
            source.replacen(
                "4d5832df8ed8350dfcb3bd239cc8a8b058d3fd715f07c984d44d67413ea416b3",
                "0000000000000000000000000000000000000000000000000000000000000000",
                1,
            ),
        ),
        ("missing-payload", without_payload),
    ];
    for (label, corrupted) in corruptions {
        assert_ne!(
            corrupted, source,
            "{label} corruption did not change vector"
        );
        let input = build_vector(
            2,
            Some("basis-v3"),
            &corrupted,
            &accounts(),
            COMPANIES,
            &composed_corporate(),
            &history_v3(),
            JOURNAL_V3,
            DescriptorCorruption::None,
        );
        assert!(preview(&input).needs_confirmation(), "{label}");
        let result = reconstruct(&input);
        let market = result
            .domain(LegacyDomain::Market)
            .ok_or_else(|| format!("{label}: missing corrupted market domain"))?;
        assert!(!market.is_complete(), "{label}: {market:?}");
        let gap = market
            .gap()
            .ok_or_else(|| format!("{label}: missing corrupted market gap"))?;
        assert_eq!(
            gap.code(),
            LegacyGapCode::MarketBusinessDecoderFailed,
            "{label}: {gap:?}"
        );
        assert_eq!(market.normalized_output(), Some(corrupted.as_str()));
    }
    Ok(())
}

#[test]
fn sealed_market_v5_compact_round_trips_and_rejects_length_mismatch() -> TestResult {
    let corporate = complete_empty_corporate()?;
    let expanded = trim(MARKET_V5);
    let compact = compact_envelope(expanded, 5, "portfolio_hash", MARKET_V5_PORTFOLIO_HASH)?;
    let compact_input = build_vector(
        2,
        Some("basis-v3"),
        &compact,
        ACCOUNTS_V2,
        COMPANIES,
        &corporate,
        &history_v3(),
        JOURNAL_V4,
        DescriptorCorruption::None,
    );
    assert!(preview(&compact_input).needs_confirmation());
    let compact_result = reconstruct(&compact_input);
    assert_eq!(
        compact_result.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        compact_result.gaps()
    );
    let compact_domain = compact_result
        .domain(LegacyDomain::Market)
        .ok_or("missing compact sealed market domain")?;
    assert!(compact_domain.normalized_output_is_canonical());
    assert_eq!(compact_domain.normalized_output(), Some(compact.as_str()));
    let LegacyDomainModel::Market(compact_model) = compact_domain
        .model()
        .ok_or("compact sealed market should reconstruct")?
    else {
        return Err("wrong compact sealed market model variant".into());
    };
    assert_eq!(compact_model.state_hash(), MARKET_V5_PORTFOLIO_HASH);
    assert_eq!(
        compact_model
            .sealed_portfolio()
            .ok_or("missing compact sealed payload")?
            .markets()["instrument-fill"]
            .state_hash(),
        MARKET_V5_LANE_HASH
    );

    let expanded_chars = expanded.encode_utf16().count();
    let bad_length = compact.replacen(
        &format!("\"expanded_java_chars\":{expanded_chars}"),
        "\"expanded_java_chars\":1",
        1,
    );
    assert_ne!(bad_length, compact);
    let bad_length_input = build_vector(
        2,
        Some("basis-v3"),
        &bad_length,
        ACCOUNTS_V2,
        COMPANIES,
        &corporate,
        &history_v3(),
        JOURNAL_V4,
        DescriptorCorruption::None,
    );
    let bad_preview = preview(&bad_length_input);
    assert_eq!(bad_preview.status(), LegacyImportStatus::Blocked);
    assert!(bad_preview.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::DeclaredLengthMismatch
            && finding.path().contains("expanded_java_chars")
    }));
    Ok(())
}

#[test]
fn sealed_market_v5_rejects_missing_unknown_noncanonical_hash_and_partition_mismatches(
) -> TestResult {
    let valid = trim(MARKET_V5);
    let whitespace = valid.replacen("\"sealed_fills\":{", "\"sealed_fills\": {", 1);
    assert_ne!(whitespace, valid);
    assert_fail_closed_market_gap(
        build_market_v5_input(&whitespace)?,
        &whitespace,
        5,
        "not exact canonical",
    )?;

    let bad_state_hash = valid.replacen("\"state_hash\":\"a747", "\"state_hash\":\"b747", 1);
    assert_ne!(bad_state_hash, valid);
    assert_fail_closed_market_gap(
        build_market_v5_input(&bad_state_hash)?,
        &bad_state_hash,
        5,
        "state_hash mismatch",
    )?;

    let replacement_hash = format!("0{}", &MARKET_V5_PORTFOLIO_HASH[..63]);
    let bad_portfolio_hash = valid.replacen(MARKET_V5_PORTFOLIO_HASH, &replacement_hash, 1);
    assert_ne!(bad_portfolio_hash, valid);
    assert_fail_closed_market_gap(
        build_market_v5_input(&bad_portfolio_hash)?,
        &bad_portfolio_hash,
        5,
        "portfolio_hash mismatch",
    )?;

    let bad_archive_hash = valid.replacen(
        MARKET_V5_ARCHIVE_HASH,
        &format!("0{}", &MARKET_V5_ARCHIVE_HASH[..63]),
        1,
    );
    assert_ne!(bad_archive_hash, valid);
    assert_fail_closed_market_gap(
        build_market_v5_input(&bad_archive_hash)?,
        &bad_archive_hash,
        5,
        "archive state_hash mismatch",
    )?;

    let bad_display = valid.replacen(
        "},{\"day_id\":1,\"tick\":0,\"price_raw\":10000,\"activity_volume_units\":25}]",
        "},{\"day_id\":1,\"tick\":0,\"price_raw\":10001,\"activity_volume_units\":25}]",
        1,
    );
    assert_ne!(bad_display, valid);
    assert_fail_closed_market_gap(
        build_market_v5_input(&bad_display)?,
        &bad_display,
        5,
        "does not close over the retained market state sequence",
    )?;

    let retained_start = valid
        .find("\"retained_snapshot\":")
        .ok_or("missing retained snapshot marker")?
        + "\"retained_snapshot\":".len();
    let retained_end = valid
        .find(",\"archived_records\":")
        .ok_or("missing archived records marker")?;
    let overlapping = format!(
        "{}{}{}",
        &valid[..retained_start],
        market_v2_fills()?,
        &valid[retained_end..]
    );
    assert_fail_closed_market_gap(
        build_market_v5_input(&overlapping)?,
        &overlapping,
        5,
        "overlaps an archived record seal",
    )?;

    let removed_field = format!(",\"removed_prefix_digest\":\"{MARKET_V5_REMOVED_PREFIX_DIGEST}\"");
    let missing = valid.replacen(&removed_field, "", 1);
    assert_ne!(missing, valid);
    let missing_preview = preview(&build_market_v5_input(&missing)?);
    assert_eq!(missing_preview.status(), LegacyImportStatus::Blocked);
    assert!(missing_preview.missing().iter().any(|finding| {
        finding.code() == LegacyIssueCode::MissingField
            && finding
                .path()
                .ends_with(".sealed_fills.removed_prefix_digest")
    }));

    let unknown_version = valid.replacen(
        "\"sealed_fills\":{\"schema_version\":2",
        "\"sealed_fills\":{\"schema_version\":3",
        1,
    );
    assert_ne!(unknown_version, valid);
    let version_preview = preview(&build_market_v5_input(&unknown_version)?);
    assert_eq!(version_preview.status(), LegacyImportStatus::Blocked);
    assert!(version_preview.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::Unsupported
            && finding.path().ends_with(".sealed_fills.schema_version")
    }));

    let unknown_field = valid.replacen(
        ",\"removed_prefix_digest\":",
        ",\"unexpected\":0,\"removed_prefix_digest\":",
        1,
    );
    assert_ne!(unknown_field, valid);
    let unknown_preview = preview(&build_market_v5_input(&unknown_field)?);
    assert_eq!(unknown_preview.status(), LegacyImportStatus::Blocked);
    assert!(unknown_preview.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::SchemaInvalid
            && finding.path().ends_with(".sealed_fills.unexpected")
    }));

    let with_participant_context = valid.replacen(
        "\"instrument_status\":\"ACTIVE\",\"availability\":\"TRADABLE\",\"executable_price_raw\":10000}",
        "\"instrument_status\":\"ACTIVE\",\"availability\":\"TRADABLE\",\"executable_price_raw\":10000,\"participant_context_payload\":\"opaque\"}",
        1,
    );
    assert_ne!(with_participant_context, valid);
    let context_input = build_market_v5_input(&with_participant_context)?;
    assert!(preview(&context_input).needs_confirmation());
    let context_result = reconstruct(&context_input);
    let context_gap = context_result
        .domain(LegacyDomain::Market)
        .ok_or("missing participant-context market domain")?
        .gap()
        .ok_or("participant context should remain an explicit gap")?;
    assert_eq!(
        context_gap.code(),
        LegacyGapCode::MarketBusinessDecoderFailed
    );
    assert!(context_gap
        .message()
        .contains("participant context prefix is unsupported"));
    Ok(())
}

#[test]
fn accounts_day_order_round_trips_with_same_generation_ledger() -> TestResult {
    let day_accounts = day_accounts_vector();
    let day_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET_V2,
        &day_accounts,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V4,
        DescriptorCorruption::None,
    );
    assert!(preview(&day_input).needs_confirmation());
    let day_result = reconstruct(&day_input);
    let accounts_domain = day_result
        .domain(LegacyDomain::Accounts)
        .ok_or("missing day accounts domain")?;
    let LegacyDomainModel::Accounts(accounts_model) = accounts_domain
        .model()
        .ok_or("day accounts domain should reconstruct")?
    else {
        return Err("wrong day accounts model".into());
    };
    assert_eq!(accounts_model.encoding_version(), 2);
    assert_eq!(accounts_model.state_hash(), ACCOUNTS_DAY_V2_STATE_HASH);
    assert!(accounts_domain.normalized_output_is_canonical());
    assert_eq!(
        accounts_domain.normalized_output(),
        Some(day_accounts.as_str())
    );
    assert!(day_accounts.contains(ACCOUNTS_DAY_ORDER_STATE_HASH));
    assert!(day_accounts.contains("\"time_in_force\":\"DAY\""));
    assert!(day_accounts.contains("\"fill_policy\":\"DAY\""));

    let market_domain = day_result
        .domain(LegacyDomain::Market)
        .ok_or("missing market domain with extracted ledger")?;
    assert!(
        market_domain.is_complete(),
        "MARKET should still decode from the valid same-generation ledger: {market_domain:?}"
    );
    Ok(())
}

#[test]
fn referenced_accounts_order_day_invalid_policy_or_shape_fails_closed() -> TestResult {
    let day_accounts = day_accounts_vector();
    let gtc_day = day_accounts.replace("\"time_in_force\":\"DAY\"", "\"time_in_force\":\"GTC\"");
    let unknown_policy = day_accounts.replacen(
        "\"margin_leverage_half_units\":4,\"fill_policy\":\"DAY\"",
        "\"margin_leverage_half_units\":4,\"fill_policy\":\"FUTURE\"",
        1,
    );
    let noncanonical = day_accounts.replacen(
        "\"canonical_encoding_version\":6",
        "\"canonical_encoding_version\": 6",
        1,
    );

    for (label, source) in [
        ("GTC + DAY", gtc_day),
        ("unknown policy", unknown_policy),
        ("noncanonical", noncanonical),
    ] {
        let input = build_vector(
            2,
            Some("basis-v3"),
            MARKET_V2,
            &source,
            COMPANIES,
            &composed_corporate(),
            &history_v3(),
            JOURNAL_V4,
            DescriptorCorruption::None,
        );
        let result = reconstruct(&input);
        let accounts_domain = result
            .domain(LegacyDomain::Accounts)
            .ok_or("missing rejected ACCOUNTS domain")?;
        let gap = accounts_domain
            .gap()
            .ok_or_else(|| format!("{label} should expose an ACCOUNTS gap"))?;
        assert_eq!(
            gap.code(),
            LegacyGapCode::AccountsBusinessDecoderFailed,
            "{label}: {accounts_domain:?}"
        );
        assert!(!accounts_domain.is_complete(), "{label}");
    }
    Ok(())
}

fn day_accounts_vector() -> String {
    ACCOUNTS_V2
        .replacen(
            "\"orders\":{\"schema_version\":1,\"canonical_encoding_version\":5",
            "\"orders\":{\"schema_version\":1,\"canonical_encoding_version\":6",
            1,
        )
        .replace("\"time_in_force\":\"GTC\"", "\"time_in_force\":\"DAY\"")
        .replacen(
            "\"fill_policy\":\"PARTIAL_CANCEL\"",
            "\"fill_policy\":\"DAY\"",
            1,
        )
        .replacen(
            "\"margin_leverage_half_units\":4}}",
            "\"margin_leverage_half_units\":4,\"fill_policy\":\"DAY\"}}",
            1,
        )
        .replacen(
            "2651d668103b32781a27d01df016260ec13afa38010665f090cb70700c72349c",
            ACCOUNTS_DAY_ORDER_STATE_HASH,
            1,
        )
        .replacen(ACCOUNTS_V2_STATE_HASH, ACCOUNTS_DAY_V2_STATE_HASH, 1)
}

#[test]
fn reconstruction_preserves_out_of_scope_and_blocks_bad_preview() -> TestResult {
    let mut entries = primary_input().entries().to_vec();
    entries.push(LegacyStorageEntry::from_text(
        "sector_bourse.recovery",
        "{\"opaque\":true}",
    ));
    let out_of_scope = reconstruct(&LegacySnapshotInput::new(entries));
    assert_eq!(out_of_scope.out_of_scope().len(), 1);
    assert_eq!(
        out_of_scope.out_of_scope()[0].code(),
        LegacyIssueCode::OutOfScope
    );
    assert_eq!(out_of_scope.preview().evidence().entries().len(), 8);

    let blocked_entries = primary_input()
        .entries()
        .iter()
        .filter(|entry| entry.key_bytes() != domain_key(LegacyDomain::Corporate).as_bytes())
        .cloned()
        .collect();
    let blocked = reconstruct(&LegacySnapshotInput::new(blocked_entries));
    assert_eq!(blocked.status(), LegacyReconstructionStatus::Blocked);
    assert!(blocked.root().is_none());
    assert!(blocked.domains().is_empty());
    assert_eq!(blocked.gaps()[0].code(), LegacyGapCode::InputPreviewBlocked);
    assert!(blocked.preview().missing().iter().any(|finding| {
        finding.code() == LegacyIssueCode::MissingDomain && finding.path() == "$.domains.corporate"
    }));
    Ok(())
}

#[test]
fn compact_accounts_and_market_v3_reconstruct_and_reject_corruption() -> TestResult {
    let expanded_accounts = ACCOUNTS_V2;
    let wrapped_accounts =
        compact_envelope(expanded_accounts, 3, "state_hash", ACCOUNTS_V2_STATE_HASH)?;
    let input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &wrapped_accounts,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let result = preview(&input);
    assert!(result.needs_confirmation(), "{result:?}");
    assert_eq!(result.versions().accounts_encoding(), Some(3));
    let reconstruction = reconstruct(&input);
    let accounts_reconstruction = reconstruction
        .domain(LegacyDomain::Accounts)
        .ok_or("missing reconstructed accounts")?;
    let LegacyDomainModel::Accounts(accounts_model) = accounts_reconstruction
        .model()
        .ok_or_else(|| format!("compact accounts should decode: {accounts_reconstruction:?}"))?
    else {
        return Err("wrong compact accounts model".into());
    };
    assert_eq!(accounts_model.encoding_version(), 3);
    assert_eq!(accounts_model.state_hash(), ACCOUNTS_V2_STATE_HASH);
    assert!(accounts_reconstruction.normalized_output_is_canonical());
    assert_eq!(
        accounts_reconstruction.normalized_output(),
        Some(wrapped_accounts.as_str())
    );

    let expanded_market = MARKET_V2;
    let wrapped_market = compact_envelope(expanded_market, 3, "portfolio_hash", MARKET_STATE_HASH)?;
    let market_input = build_vector(
        2,
        Some("basis-v3"),
        &wrapped_market,
        ACCOUNTS_V2,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&market_input).needs_confirmation());
    let market_reconstruction = reconstruct(&market_input);
    let market_domain = market_reconstruction
        .domain(LegacyDomain::Market)
        .ok_or("missing compact market")?;
    let LegacyDomainModel::Market(market_model) = market_domain
        .model()
        .ok_or_else(|| format!("compact market should decode: {market_domain:?}"))?
    else {
        return Err("wrong compact market model".into());
    };
    assert_eq!(market_model.encoding_version(), 3);
    assert_eq!(market_model.state_hash(), MARKET_STATE_HASH);
    assert!(market_domain.normalized_output_is_canonical());
    assert_eq!(
        market_domain.normalized_output(),
        Some(wrapped_market.as_str())
    );

    let wrapped_market_v4 = compact_envelope(MARKET_V4, 4, "portfolio_hash", MARKET_STATE_HASH)?;
    let market_v4_input = build_vector(
        2,
        Some("basis-v3"),
        &wrapped_market_v4,
        ACCOUNTS_V2,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&market_v4_input).needs_confirmation());
    let market_v4_reconstruction = reconstruct(&market_v4_input);
    let market_v4_domain = market_v4_reconstruction
        .domain(LegacyDomain::Market)
        .ok_or("missing compact market v4")?;
    let LegacyDomainModel::Market(market_v4_model) = market_v4_domain
        .model()
        .ok_or_else(|| format!("compact market v4 should decode: {market_v4_domain:?}"))?
    else {
        return Err("wrong compact market v4 model".into());
    };
    assert_eq!(market_v4_model.encoding_version(), 4);
    assert_eq!(market_v4_model.state_hash(), MARKET_STATE_HASH);
    assert!(market_v4_domain.normalized_output_is_canonical());
    assert_eq!(
        market_v4_domain.normalized_output(),
        Some(wrapped_market_v4.as_str())
    );

    let corrupted_market =
        MARKET_V2.replacen("\"transaction_hash\":\"", "\"transaction_hash\":\"0", 1);
    let corrupted_market_input = build_vector(
        2,
        Some("basis-v3"),
        &corrupted_market,
        ACCOUNTS_V2,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&corrupted_market_input).needs_confirmation());
    let corrupted_market_result = reconstruct(&corrupted_market_input);
    assert_eq!(
        corrupted_market_result
            .domain(LegacyDomain::Market)
            .ok_or("missing corrupted market")?
            .gap()
            .ok_or("corrupted market reference should expose a gap")?
            .code(),
        LegacyGapCode::MarketBusinessDecoderFailed
    );

    let corrupted_accounts =
        ACCOUNTS_V2.replacen("\"transaction_hash\":\"", "\"transaction_hash\":\"0", 1);
    let corrupted_accounts_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET_V2,
        &corrupted_accounts,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    assert!(preview(&corrupted_accounts_input).needs_confirmation());
    let corrupted_accounts_result = reconstruct(&corrupted_accounts_input);
    assert_eq!(
        corrupted_accounts_result
            .domain(LegacyDomain::Accounts)
            .ok_or("missing corrupted accounts")?
            .gap()
            .ok_or("corrupted ORDER reference should expose a gap")?
            .code(),
        LegacyGapCode::AccountsBusinessDecoderFailed
    );

    let invalid = wrapped_accounts.replace("SXBZ1:", "SXBZ1:AAAA");
    let invalid_input = build_vector(
        2,
        Some("basis-v3"),
        MARKET,
        &invalid,
        COMPANIES,
        &composed_corporate(),
        &history_v3(),
        JOURNAL_V3,
        DescriptorCorruption::None,
    );
    let invalid_result = preview(&invalid_input);
    assert!(invalid_result.rejections().iter().any(|finding| {
        finding.code() == LegacyIssueCode::CompressionInvalid
            || finding.code() == LegacyIssueCode::DeclaredLengthMismatch
            || finding.code() == LegacyIssueCode::DomainHashMismatch
    }));
    Ok(())
}

fn preview_market_value(
    preview_result: &LegacyImportPreview,
) -> Result<&[u8], Box<dyn std::error::Error>> {
    let market_key = domain_key(LegacyDomain::Market);
    preview_result
        .evidence()
        .entries()
        .iter()
        .find(|record| record.key_bytes() == market_key.as_bytes())
        .map(|record| record.value_bytes())
        .ok_or_else(|| "missing MARKET evidence".into())
}

fn assert_fail_closed_market_gap(
    input: LegacySnapshotInput,
    source: &str,
    expected_version: u32,
    expected_message_fragment: &str,
) -> TestResult {
    let preview_result = preview(&input);
    assert_eq!(
        preview_result.status(),
        LegacyImportStatus::NeedsConfirmation,
        "{preview_result:?}"
    );
    assert_eq!(
        preview_result.versions().market_encoding(),
        Some(expected_version)
    );
    assert_eq!(preview_market_value(&preview_result)?, source.as_bytes());

    let reconstructed = reconstruct(&input);
    assert_eq!(
        reconstructed.status(),
        LegacyReconstructionStatus::PartialGaps,
        "{reconstructed:?}"
    );
    let market = reconstructed
        .domain(LegacyDomain::Market)
        .ok_or("missing failed legacy single-market domain")?;
    assert!(market.model().is_none(), "{market:?}");
    let gap = market
        .gap()
        .ok_or("legacy single-market should expose a gap")?;
    assert_eq!(gap.code(), LegacyGapCode::MarketBusinessDecoderFailed);
    assert!(gap.message().contains(expected_message_fragment), "{gap:?}");
    assert!(!market.normalized_output_is_canonical());
    assert_eq!(market.normalized_output(), Some(source));
    Ok(())
}

fn primary_input() -> LegacySnapshotInput {
    LegacySnapshotInput::new(vec![
        LegacyStorageEntry::from_text("sector_bourse.root", trim(ROOT_V2)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Market), trim(MARKET)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Accounts), accounts()),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Companies), trim(COMPANIES)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Corporate), composed_corporate()),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::History), history_v3()),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Journal), trim(JOURNAL_V3)),
    ])
}

fn build_market_v5_input(market: &str) -> Result<LegacySnapshotInput, Box<dyn std::error::Error>> {
    let corporate = complete_empty_corporate()?;
    Ok(build_vector(
        2,
        Some("basis-v3"),
        market,
        ACCOUNTS_V2,
        COMPANIES,
        &corporate,
        &history_v3(),
        JOURNAL_V4,
        DescriptorCorruption::None,
    ))
}

fn market_v2_fills() -> Result<&'static str, Box<dyn std::error::Error>> {
    let marker = "\"instrument_id\":\"instrument-fill\",\"fills\":";
    let start = MARKET_V2
        .find(marker)
        .ok_or("missing MARKET_V2 fills marker")?
        .checked_add(marker.len())
        .ok_or("MARKET_V2 fills offset overflow")?;
    let end = MARKET_V2
        .rfind("}],\"portfolio_hash\"")
        .ok_or("missing MARKET_V2 market close")?;
    Ok(&MARKET_V2[start..end])
}

fn old_input() -> LegacySnapshotInput {
    LegacySnapshotInput::new(vec![
        LegacyStorageEntry::from_text("sector_bourse.root", trim(ROOT_V1)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Market), trim(MARKET)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Accounts), accounts()),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Companies), trim(COMPANIES)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Corporate), composed_corporate()),
        LegacyStorageEntry::from_text(
            domain_key(LegacyDomain::History),
            format!(
                "SXB-RUST-LIVE-V1\nsha256:{LIVE_HASH}\n{}",
                trim(LIVE_SNAPSHOT)
            ),
        ),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Journal), trim(JOURNAL_V1)),
    ])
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
    format!(
        concat!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "\"termination_events\":\"{}\",\"termination_store\":\"{}\",",
            "\"state_hash\":\"{}\"}}"
        ),
        json_escape(trim(TERMINATION_EVENTS)),
        json_escape(trim(TERMINATION_STORE)),
        CORPORATE_HASH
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

fn history_v3() -> String {
    format!(
        concat!("SXB-RUST-LIVE-V3\nsha256:{}\nsha256:{}\nsha256:{}\n{}\n{}\n{}"),
        LIVE_HASH,
        CATALOG_HASH,
        QUOTES_HASH,
        trim(LIVE_SNAPSHOT),
        trim(PRODUCT_CATALOG),
        trim(PRODUCT_QUOTES)
    )
}

fn history_owner_v1() -> Result<String, Box<dyn std::error::Error>> {
    let live = canonical_owner_live_snapshot()?;
    history_owner_v1_from_live(&live)
}

fn history_owner_v1_from_live(live: &str) -> Result<String, Box<dyn std::error::Error>> {
    let live_value: serde_json::Value = serde_json::from_str(live)?;
    let state_hash = live_value
        .get("state_hash")
        .and_then(serde_json::Value::as_str)
        .ok_or("missing live state hash")?;
    let live_hash = raw_sha256(live.as_bytes());
    let owner_hash = owner_hash_v1(&live_hash, state_hash);
    Ok(format!(
        concat!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "\"generation_id\":\"{}\",\"owner_kind\":\"RUST_AUTHORITY_LIVE_HISTORY_V1\",",
            "\"live_runtime_payload\":\"{}\",\"live_runtime_payload_hash\":\"{}\",",
            "\"live_runtime_state_hash\":\"{}\",\"legacy_history_payload\":null,",
            "\"legacy_history_payload_hash\":null,\"owner_hash\":\"{}\"}}"
        ),
        GENERATION,
        json_escape(live),
        live_hash,
        state_hash,
        owner_hash
    ))
}

fn history_owner_v3() -> Result<String, Box<dyn std::error::Error>> {
    let live = canonical_owner_live_snapshot()?;
    let live_value: serde_json::Value = serde_json::from_str(&live)?;
    let state_hash = live_value
        .get("state_hash")
        .and_then(serde_json::Value::as_str)
        .ok_or("missing live state hash")?;
    let live_hash = raw_sha256(live.as_bytes());
    let catalog = trim(PRODUCT_CATALOG);
    let quotes = encode_commodity_quotes(&CommodityQuoteSnapshotV1::new(
        CommodityQuoteRegistryV1::empty()?,
    ))?;
    let quotes_hash = raw_sha256(quotes.as_bytes());
    let owner_hash = owner_hash_v3(&live_hash, state_hash, CATALOG_HASH, &quotes_hash);
    Ok(format!(
        concat!(
            "{{\"schema_version\":3,\"canonical_encoding_version\":3,",
            "\"generation_id\":\"{}\",\"owner_kind\":\"RUST_AUTHORITY_LIVE_HISTORY_V1\",",
            "\"live_runtime_payload\":\"{}\",\"live_runtime_payload_hash\":\"{}\",",
            "\"live_runtime_state_hash\":\"{}\",\"product_catalog_payload\":\"{}\",",
            "\"product_catalog_payload_hash\":\"{}\",\"product_quote_payload\":\"{}\",",
            "\"product_quote_payload_hash\":\"{}\",\"legacy_history_payload\":null,",
            "\"legacy_history_payload_hash\":null,\"owner_hash\":\"{}\"}}"
        ),
        GENERATION,
        json_escape(&live),
        live_hash,
        state_hash,
        json_escape(catalog),
        CATALOG_HASH,
        json_escape(&quotes),
        quotes_hash,
        owner_hash
    ))
}

fn canonical_owner_live_snapshot() -> Result<String, Box<dyn std::error::Error>> {
    #[derive(serde::Deserialize)]
    struct LegacyPolicyFixture {
        policy_id: String,
        price_buffer_bps: i64,
        impact_buffer_bps: i64,
        fee_rate_bps: i64,
        minimum_fee: i64,
    }
    #[derive(serde::Deserialize)]
    struct LegacyLiveFixture {
        reservation_policy: LegacyPolicyFixture,
        ledger: Box<serde_json::value::RawValue>,
        positions: Box<serde_json::value::RawValue>,
        orders: Box<serde_json::value::RawValue>,
    }
    let legacy: LegacyLiveFixture = serde_json::from_str(trim(LIVE_SNAPSHOT))?;
    let policy = legacy.reservation_policy;
    let reservation_policy = OrderReservationPolicyV1::new(
        policy.policy_id,
        RateBps::from_minor_units(policy.price_buffer_bps)?,
        RateBps::from_minor_units(policy.impact_buffer_bps)?,
        RateBps::from_minor_units(policy.fee_rate_bps)?,
        Money::from_minor_units(policy.minimum_fee),
    )?;
    let ledger = decode_snapshot(legacy.ledger.get())?;
    let positions = decode_position_snapshot(legacy.positions.get())?;
    let orders = decode_order_snapshot(legacy.orders.get())?;
    let snapshot = LiveCashStockSnapshotV1::new(
        2,
        GenerationId::parse(GENERATION)?,
        2,
        3,
        2,
        16,
        reservation_policy,
        Vec::new(),
        vec!["acct-alpha".to_owned(), "acct-beta".to_owned()],
        ledger,
        positions,
        orders,
        BTreeMap::new(),
        BTreeMap::new(),
        Vec::new(),
    )?;
    Ok(encode_live_cash_stock_snapshot(&snapshot)?)
}

fn history_wrapper_from_payloads(version: u32, payloads: &[&str]) -> String {
    let mut lines = vec![format!("SXB-RUST-LIVE-V{version}")];
    for payload in payloads {
        lines.push(if *payload == "none" {
            "none".to_owned()
        } else {
            sha_prefixed(payload.as_bytes())
        });
    }
    lines.extend(payloads.iter().map(|payload| (*payload).to_owned()));
    lines.join("\n")
}

fn fund_runtime_payload() -> Result<String, Box<dyn std::error::Error>> {
    let index = FundDefinitionV1::stage5_composite_index(
        "index-import-v1".to_owned(),
        FundFeePolicyV1::new(10, 10_000, 5_000)?,
        FundCalendarPolicyV1::stage5_default()?,
        FundQuotaPolicyV1::new(Money::from_whole_credits(100)?, 100)?,
    )?;
    let money_market = FundDefinitionV1::stage5_money_market(
        "money-import-v1".to_owned(),
        FundFeePolicyV1::new(100, 0, 0)?,
        FundCalendarPolicyV1::stage5_default()?,
        FundQuotaPolicyV1::new(Money::from_whole_credits(100)?, 100)?,
    )?;
    let runtime =
        FundRuntimeOwnerV1::new("fund-runtime-import-v1".to_owned(), index, money_market)?;
    Ok(encode_fund_runtime_snapshot(&runtime)?)
}

fn owner_hash_v1(live_hash: &str, state_hash: &str) -> String {
    let mut bytes = Vec::new();
    push_text(&mut bytes, "SXB_RUST_AUTHORITY_HISTORY_OWNER_V1");
    push_unsigned(&mut bytes, "schemaVersion", 1);
    push_unsigned(&mut bytes, "canonicalEncodingVersion", 1);
    push_text(&mut bytes, "RUST_AUTHORITY_LIVE_HISTORY_V1");
    push_text(&mut bytes, GENERATION);
    push_hash_reference(&mut bytes, "liveRuntimePayloadHash", live_hash);
    push_text(&mut bytes, "liveRuntimeStateHash");
    push_text(&mut bytes, state_hash);
    push_text(&mut bytes, "legacyHistory:none");
    raw_sha256(&bytes)
}

fn owner_hash_v3(
    live_hash: &str,
    state_hash: &str,
    catalog_hash: &str,
    quotes_hash: &str,
) -> String {
    let mut bytes = Vec::new();
    push_text(&mut bytes, "SXB_RUST_AUTHORITY_HISTORY_OWNER_V1");
    push_unsigned(&mut bytes, "schemaVersion", 3);
    push_unsigned(&mut bytes, "canonicalEncodingVersion", 3);
    push_text(&mut bytes, "RUST_AUTHORITY_LIVE_HISTORY_V1");
    push_text(&mut bytes, GENERATION);
    push_hash_reference(&mut bytes, "liveRuntimePayloadHash", live_hash);
    push_text(&mut bytes, "liveRuntimeStateHash");
    push_text(&mut bytes, state_hash);
    push_text(&mut bytes, "productCatalog:present");
    push_hash_reference(&mut bytes, "productCatalogPayloadHash", catalog_hash);
    push_text(&mut bytes, "productQuotes:present");
    push_hash_reference(&mut bytes, "productQuotePayloadHash", quotes_hash);
    push_text(&mut bytes, "legacyHistory:none");
    raw_sha256(&bytes)
}

fn push_unsigned(target: &mut Vec<u8>, tag: &str, value: u32) {
    push_text(target, tag);
    target.extend_from_slice(&value.to_be_bytes());
}

fn push_hash_reference(target: &mut Vec<u8>, tag: &str, value: &str) {
    push_text(target, tag);
    for pair in value.as_bytes().chunks_exact(2) {
        let high = (pair[0] as char).to_digit(16).unwrap_or(0) as u8;
        let low = (pair[1] as char).to_digit(16).unwrap_or(0) as u8;
        target.push((high << 4) | low);
    }
}

fn push_text(target: &mut Vec<u8>, value: &str) {
    let bytes = value.as_bytes();
    target.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
    target.extend_from_slice(bytes);
}

fn expected_sha(domain: LegacyDomain) -> &'static str {
    match domain {
        LegacyDomain::Market => MARKET_SHA,
        LegacyDomain::Accounts => ACCOUNTS_SHA,
        LegacyDomain::Companies => COMPANIES_SHA,
        LegacyDomain::Corporate => CORPORATE_SHA,
        LegacyDomain::History => HISTORY_V3_SHA,
        LegacyDomain::Journal => JOURNAL_V3_SHA,
    }
}

#[allow(clippy::too_many_arguments)]
fn build_vector(
    root_schema: u32,
    opening_basis: Option<&str>,
    market: &str,
    accounts: &str,
    companies: &str,
    corporate: &str,
    history: &str,
    journal: &str,
    corruption: DescriptorCorruption,
) -> LegacySnapshotInput {
    let mut parts = String::from("{");
    let mut first = true;
    for domain in [
        LegacyDomain::Accounts,
        LegacyDomain::Companies,
        LegacyDomain::Corporate,
        LegacyDomain::History,
        LegacyDomain::Journal,
        LegacyDomain::Market,
    ] {
        let value = trim(match domain {
            LegacyDomain::Market => market,
            LegacyDomain::Accounts => accounts,
            LegacyDomain::Companies => companies,
            LegacyDomain::Corporate => corporate,
            LegacyDomain::History => history,
            LegacyDomain::Journal => journal,
        });
        if !first {
            parts.push(',');
        }
        let actual_hash = sha_prefixed(value.as_bytes());
        let declared_hash =
            if domain == LegacyDomain::Accounts && corruption == DescriptorCorruption::Sha256 {
                format!("sha256:{}", "0".repeat(64))
            } else {
                actual_hash
            };
        let declared_bytes =
            if domain == LegacyDomain::Accounts && corruption == DescriptorCorruption::Utf8Bytes {
                value.len().saturating_add(1)
            } else {
                value.len()
            };
        parts.push('"');
        parts.push_str(domain.key_suffix());
        parts.push_str("\":{\"key\":\"");
        parts.push_str(&domain_key(domain));
        parts.push_str("\",\"sha256_utf8\":\"");
        parts.push_str(&declared_hash);
        parts.push_str("\",\"java_chars\":");
        parts.push_str(&value.encode_utf16().count().to_string());
        parts.push_str(",\"utf8_bytes\":");
        parts.push_str(&declared_bytes.to_string());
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
    let opening_basis_field = if root_schema >= 2 {
        format!(
            ",\"opening_basis_id\":\"{}\"",
            opening_basis.unwrap_or("basis-v3")
        )
    } else {
        String::new()
    };
    let payload = format!(
        concat!(
            "{{\"root_schema_version\":{},\"state_schema_version\":5,",
            "\"minimum_reader_root_schema_version\":1,\"minimum_reader_state_schema_version\":1,",
            "\"root_commit_sequence\":1,\"producer_mod_version\":\"0.9.0\",",
            "\"lineage_id\":\"lineage-a\",\"branch_id\":\"main\"{},\"extension_schema\":",
            "{{\"compatibility\":1,\"diagnostics\":1,\"economy_sample\":1}},",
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
        root_schema,
        opening_basis_field,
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
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Accounts), accounts),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Companies), trim(companies)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Corporate), trim(corporate)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::History), history),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Journal), trim(journal)),
    ])
}

fn compact_envelope(
    expanded: &str,
    version: u32,
    hash_key: &str,
    business_hash: &str,
) -> Result<String, Box<dyn std::error::Error>> {
    let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(expanded.as_bytes())?;
    let compressed = encoder.finish()?;
    let payload = format!("SXBZ1:{}", base64_encode(&compressed));
    Ok(format!(
        concat!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":{},",
            "\"payload_codec\":\"SXBZ1\",\"expanded_java_chars\":{},",
            "\"payload_java_chars\":{},\"expanded_sha256\":\"{}\",",
            "\"payload_sha256\":\"{}\",\"{}\":\"{}\",\"payload\":\"{}\"}}"
        ),
        version,
        expanded.encode_utf16().count(),
        payload.encode_utf16().count(),
        sha_prefixed(expanded.as_bytes()),
        sha_prefixed(payload.as_bytes()),
        hash_key,
        business_hash,
        payload
    ))
}

fn base64_encode(source: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut output = String::new();
    let mut chunks = source.chunks_exact(3);
    for chunk in &mut chunks {
        let first = chunk[0];
        let second = chunk[1];
        let third = chunk[2];
        output.push(TABLE[(first >> 2) as usize] as char);
        output.push(TABLE[(((first << 4) | (second >> 4)) & 0x3f) as usize] as char);
        output.push(TABLE[(((second << 2) | (third >> 6)) & 0x3f) as usize] as char);
        output.push(TABLE[(third & 0x3f) as usize] as char);
    }
    let remainder = chunks.remainder();
    match remainder.len() {
        1 => {
            let first = remainder[0];
            output.push(TABLE[(first >> 2) as usize] as char);
            output.push(TABLE[((first << 4) & 0x3f) as usize] as char);
            output.push_str("==");
        }
        2 => {
            let first = remainder[0];
            let second = remainder[1];
            output.push(TABLE[(first >> 2) as usize] as char);
            output.push(TABLE[(((first << 4) | (second >> 4)) & 0x3f) as usize] as char);
            output.push(TABLE[((second << 2) & 0x3f) as usize] as char);
            output.push('=');
        }
        _ => {}
    }
    output
}

fn json_escape(value: &str) -> String {
    value.replace('\\', "\\\\").replace('"', "\\\"")
}

fn domain_key(domain: LegacyDomain) -> String {
    format!("sector_bourse.gen.{GENERATION}.{}", domain.key_suffix())
}

fn sha_prefixed(bytes: &[u8]) -> String {
    format!("sha256:{}", raw_sha256(bytes))
}

fn raw_sha256(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut output = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}

fn trim(value: &str) -> &str {
    value.trim_end_matches(['\r', '\n'])
}
