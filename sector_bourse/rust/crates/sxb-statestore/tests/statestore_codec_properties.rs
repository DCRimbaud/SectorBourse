//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-statestore/tests/statestore_codec_properties.rs
//! Crate：sxb-statestore
//!
//! 职责：
//!   使用固定 seed 对公开 ACCOUNTS part、manifest、占位符、root 和 save-attempt recovery
//!   codec 执行确定性损坏测试，并回归身份、引用、哈希、金额、状态闭合与无部分发布语义。
//!
//! 边界与不变量：
//!   测试只使用公开 Rust API 和离线 fixture；深闭合负例保持非目标字段在正常小值范围，
//!   避免由容量或源长度拒绝掩盖目标校验。声明计数、源长度和数值表示边界单独断言。
//!
//! 失败语义：
//!   损坏输入必须返回 `Err` 且不得 panic；loader/publisher/CAS 失败不得留下混合 generation、
//!   未确认回滚或部分结算状态。发现真实根因时才修改对应 crate 的最小校验路径。
//!
//! 已知风险：
//!   本测试证明内存规范 codec 与单写者发布边界，不替代真实游戏 Campaign I/O、进程崩溃恢复、
//!   完整覆盖引导 fuzz 或宿主副作用验收。
//!
//! 最近修改：2026-12-20 17:25:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::any::Any;
use std::collections::BTreeMap;
use std::panic::{self, AssertUnwindSafe};
use sxb_canonical::CanonicalWriter;
use sxb_ledger::decode_snapshot as decode_ledger_snapshot;
use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
use sxb_positions::decode_position_snapshot;
use sxb_statestore::{
    decode_accounts_part, decode_domain_placeholder, decode_manifest, decode_root,
    decode_save_attempt_recovery, encode_accounts_part, encode_domain_placeholder, encode_manifest,
    encode_root, encode_save_attempt_recovery, AccountsPartStateV1, AccountsPartV1,
    DomainPlaceholderV1, GenerationDomain, GenerationManifest, GenerationPartSetV1,
    GenerationRootPublicationPlanV1, PartDescriptor, PublicationRecoveryV1,
    PublicationRollbackStatusV1, PublicationTextStoreV1, PublicationWriteKindV1, RecoveryRef,
    RootCommitId, RootEnvelope, RootLastLoadFailureCodeV1, RootLastLoadResultV1, RootLastLoaderV1,
    RootLastPublisherV1, RootPublicationFailureCodeV1, SaveAdjudicationDecisionV1,
    SaveAttemptRecoveryRecordV1, SaveAttemptSettlementCasV1, SaveAttemptSettlementRequestV1,
    SaveAttemptSettlementStatusV1, SaveDiskEvidenceV1, SaveStorageProgressV1, StateStoreErrorCode,
};
use sxb_types::{GenerationId, Money, RateBps};

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const ACCOUNTS_FIXTURE: &str =
    include_str!("../../../fixtures/statestore/accounts-part-v1.properties");
const POSITIONS_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER_JSON: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
const MANIFEST_REQUIRED_JSON: &str =
    include_str!("../../../fixtures/statestore/generation-manifest-v1.json");
const MANIFEST_ALL_SIX_JSON: &str =
    include_str!("../../../fixtures/statestore/generation-manifest-all-six-v1.json");
const ROOT_ACTIVE_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
const ROOT_TERMINAL_JSON: &str =
    include_str!("../../../fixtures/statestore/root-envelope-terminal-v1.json");
const ROOT_LEGACY_JSON: &str =
    include_str!("../../../fixtures/statestore/root-envelope-legacy-v1.json");
const RECORD_JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");
const RECORD_VERIFIED_JSON: &str =
    include_str!("../../../fixtures/save/save-attempt-recovery-verified-v1.json");
const RECORD_TOMBSTONE_JSON: &str =
    include_str!("../../../fixtures/save/save-attempt-recovery-tombstone-v1.json");

const FIXED_SEED: u64 = 0x5358_4253_544f_5250;
const RANDOM_CASES_PER_OPERATION: usize = 128;
const ROOT_KEY: &str = "sector_bourse.root";
const RECOVERY_KEY: &str = "sector_bourse.recovery";
const REPLACEMENT_BYTES: &[u8] = b"\"\\{}[]:,01x \t\n";
const INSERTED_BYTES: &[u8] = b"\"\\{}[]:,01x \t\n09";

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let modulus = u64::try_from(upper).unwrap_or(u64::MAX);
        let remainder = self.next_u64().checked_rem(modulus).unwrap_or(0);
        usize::try_from(remainder).unwrap_or(0)
    }
}

#[test]
fn canonical_public_codecs_round_trip_exactly() -> TestResult<()> {
    let accounts = accounts_part_canonical()?;
    let decoded = decode_accounts_part(&accounts)?;
    assert_eq!(encode_accounts_part(&decoded)?, accounts);

    for manifest in [
        canonical_fixture(MANIFEST_REQUIRED_JSON),
        canonical_fixture(MANIFEST_ALL_SIX_JSON),
    ] {
        let decoded = decode_manifest(manifest)?;
        assert_eq!(encode_manifest(&decoded), manifest);
    }

    for domain in [
        GenerationDomain::Market,
        GenerationDomain::Accounts,
        GenerationDomain::Companies,
        GenerationDomain::Corporate,
        GenerationDomain::History,
        GenerationDomain::Journal,
    ] {
        let encoded = encode_domain_placeholder(domain)?;
        let decoded: DomainPlaceholderV1 = decode_domain_placeholder(&encoded, domain)?;
        assert_eq!(decoded.domain(), domain);
        assert_eq!(encode_domain_placeholder(domain)?, encoded);
    }

    for root in [
        canonical_fixture(ROOT_ACTIVE_JSON),
        canonical_fixture(ROOT_TERMINAL_JSON),
        canonical_fixture(ROOT_LEGACY_JSON),
    ] {
        let decoded = decode_root(root)?;
        assert_eq!(encode_root(&decoded), root);
    }

    for record in [
        canonical_fixture(RECORD_JSON),
        canonical_fixture(RECORD_TOMBSTONE_JSON),
    ] {
        let decoded = decode_save_attempt_recovery(record)?;
        assert_eq!(encode_save_attempt_recovery(&decoded), record);
    }

    let recovery_text = "{\"recovery_schema_version\":1,\"payload\":\"exact\"}";
    let recovery = PublicationRecoveryV1::new(recovery_text.to_owned())?;
    assert_eq!(recovery.text(), recovery_text);
    assert_eq!(recovery.schema_version(), 1);

    let set = runtime_part_set()?;
    let physical: BTreeMap<String, String> = set
        .parts()
        .iter()
        .map(|(domain, text)| (domain.key(set.generation_id()), text.clone()))
        .collect();
    assert_eq!(
        GenerationPartSetV1::from_physical_parts(set.generation_id(), physical)?,
        set
    );
    Ok(())
}

#[test]
fn fixed_seed_public_codec_mutations_fail_closed_without_panicking() -> TestResult<()> {
    let accounts = accounts_part_canonical()?;
    let manifest = canonical_fixture(MANIFEST_REQUIRED_JSON);
    let placeholder = encode_domain_placeholder(GenerationDomain::History)?;
    let root = canonical_fixture(ROOT_ACTIVE_JSON);
    let record = canonical_fixture(RECORD_JSON);

    verify_mutation_matrix(
        "accounts_part",
        &accounts,
        FIXED_SEED ^ 0x4143_434f_554e_5453,
        &[],
        decode_accounts_part,
    )?;
    let manifest_identity_range = json_string_content_range(manifest, "save_attempt_id")?;
    verify_mutation_matrix(
        "manifest",
        manifest,
        FIXED_SEED ^ 0x4d41_4e49_4645_5354,
        &[manifest_identity_range],
        decode_manifest,
    )?;
    verify_mutation_matrix(
        "placeholder",
        &placeholder,
        FIXED_SEED ^ 0x504c_4143_4548_4f4c,
        &[],
        |source| decode_domain_placeholder(source, GenerationDomain::History),
    )?;
    verify_mutation_matrix(
        "root",
        root,
        FIXED_SEED ^ 0x524f_4f54_454e_5631,
        &[],
        decode_root,
    )?;
    verify_mutation_matrix(
        "save_attempt_recovery",
        record,
        FIXED_SEED ^ 0x5341_5645_4154_5456,
        &[],
        decode_save_attempt_recovery,
    )?;
    Ok(())
}

#[test]
fn schema_duplicate_missing_and_noncanonical_forms_fail_closed() -> TestResult<()> {
    let accounts = accounts_part_canonical()?;
    for (label, source) in [
        ("accounts-leading-whitespace", format!(" {accounts}")),
        ("accounts-trailing-newline", format!("{accounts}\n")),
        ("accounts-bom", format!("\u{feff}{accounts}")),
        (
            "accounts-unknown-schema",
            replace_once(
                &accounts,
                "\"schema_version\":1",
                "\"schema_version\":2",
                "accounts schema version",
            )?,
        ),
        (
            "accounts-unknown-encoding",
            replace_once(
                &accounts,
                "\"canonical_encoding_version\":1",
                "\"canonical_encoding_version\":2",
                "accounts canonical version",
            )?,
        ),
        (
            "accounts-duplicate-top-field",
            replace_once(
                &accounts,
                "\"schema_version\":1",
                "\"schema_version\":1,\"schema_version\":1",
                "accounts schema version",
            )?,
        ),
        (
            "accounts-unknown-top-field",
            replace_once(&accounts, "{", "{\"unexpected\":0,", "accounts root")?,
        ),
        (
            "accounts-escaped-key",
            replace_once(
                &accounts,
                "\"schema_version\"",
                "\"\\u0073chema_version\"",
                "accounts schema key",
            )?,
        ),
    ] {
        assert_accounts_rejected(label, &source)?;
    }

    let manifest = canonical_fixture(MANIFEST_REQUIRED_JSON);
    let manifest_cases = vec![
        (
            "manifest-leading-whitespace".to_owned(),
            format!(" {manifest}"),
        ),
        (
            "manifest-duplicate-root-field".to_owned(),
            replace_once(
                manifest,
                "\"generation_id\":\"0000000007\"",
                "\"generation_id\":\"0000000007\",\"generation_id\":\"0000000007\"",
                "manifest generation field",
            )?,
        ),
        (
            "manifest-missing-root-field".to_owned(),
            replace_once(manifest, "\"save_attempt_id\":\"save-attempt-7\",", "", "save attempt")?,
        ),
        (
            "manifest-unknown-root-field".to_owned(),
            replace_once(manifest, "{", "{\"unexpected\":0,", "manifest root")?,
        ),
        (
            "manifest-reordered-fields".to_owned(),
            replace_once(
                manifest,
                "{\"generation_id\":\"0000000007\",\"save_attempt_id\":\"save-attempt-7\",",
                "{\"save_attempt_id\":\"save-attempt-7\",\"generation_id\":\"0000000007\",",
                "manifest prefix",
            )?,
        ),
        (
            "manifest-escaped-key".to_owned(),
            replace_once(
                manifest,
                "\"generation_id\"",
                "\"\\u0067eneration_id\"",
                "manifest generation key",
            )?,
        ),
        (
            "manifest-wrong-hash".to_owned(),
            replace_once(
                manifest,
                "\"manifest_sha256\":\"sha256:da64a9d18cc9cd2498eec421ccf3a5e2ec86873eacb3896aaf9a45ae5852ae33\"",
                "\"manifest_sha256\":\"sha256:ea64a9d18cc9cd2498eec421ccf3a5e2ec86873eacb3896aaf9a45ae5852ae33\"",
                "manifest hash",
            )?,
        ),
        (
            "manifest-missing-required-domain".to_owned(),
            remove_json_member(manifest, "\"market\":{", "manifest market domain")?,
        ),
        (
            "manifest-required-flag-mismatch".to_owned(),
            replace_once(
                manifest,
                "\"required\":true",
                "\"required\":false",
                "accounts required flag",
            )?,
        ),
        (
            "manifest-key-identity-mismatch".to_owned(),
            replace_once(
                manifest,
                "\"key\":\"sector_bourse.gen.0000000007.accounts\"",
                "\"key\":\"sector_bourse.gen.0000000007.companies\"",
                "accounts descriptor key",
            )?,
        ),
        (
            "manifest-bad-hash-format".to_owned(),
            replace_once(
                manifest,
                "\"sha256_utf8\":\"sha256:9898",
                "\"sha256_utf8\":\"sha256:989G",
                "accounts descriptor hash",
            )?,
        ),
    ];
    for (label, source) in manifest_cases {
        assert_manifest_rejected(&label, &source)?;
    }

    let all_six = canonical_fixture(MANIFEST_ALL_SIX_JSON);
    let unknown_domain = replace_once(
        all_six,
        "\"history\":{",
        "\"unknown\":{",
        "history manifest domain",
    )?;
    assert_manifest_rejected("manifest-unknown-domain", &unknown_domain)?;
    let history_required = replace_once(
        all_six,
        "\"required\":false",
        "\"required\":true",
        "history required flag",
    )?;
    assert_manifest_rejected("manifest-history-required-mismatch", &history_required)?;

    let placeholder = encode_domain_placeholder(GenerationDomain::History)?;
    let placeholder_cases = vec![
        (
            "placeholder-wrong-expected-domain".to_owned(),
            placeholder.clone(),
        ),
        (
            "placeholder-unknown-version".to_owned(),
            replace_once(
                &placeholder,
                "\"schema_version\":1",
                "\"schema_version\":2",
                "placeholder version",
            )?,
        ),
        (
            "placeholder-unknown-domain".to_owned(),
            replace_once(
                &placeholder,
                "\"domain\":\"history\"",
                "\"domain\":\"unknown\"",
                "placeholder domain",
            )?,
        ),
        (
            "placeholder-duplicate-field".to_owned(),
            replace_once(
                &placeholder,
                "\"schema_version\":1",
                "\"schema_version\":1,\"schema_version\":1",
                "placeholder schema",
            )?,
        ),
        (
            "placeholder-whitespace".to_owned(),
            format!(" {placeholder}"),
        ),
        (
            "placeholder-escaped-key".to_owned(),
            replace_once(
                &placeholder,
                "\"schema_version\"",
                "\"\\u0073chema_version\"",
                "placeholder schema key",
            )?,
        ),
    ];
    for (label, source) in placeholder_cases {
        if label == "placeholder-wrong-expected-domain" {
            assert!(
                decode_domain_placeholder(&source, GenerationDomain::Journal).is_err(),
                "wrong expected domain unexpectedly decoded"
            );
        } else {
            assert_placeholder_rejected(&label, &source)?;
        }
    }

    let root = canonical_fixture(ROOT_ACTIVE_JSON);
    let root_state_hash = root_field(root, "root_commit_id")?;
    let root_cases = vec![
        ("root-leading-whitespace".to_owned(), format!(" {root}")),
        (
            "root-duplicate-field".to_owned(),
            replace_once(
                root,
                "\"root_schema_version\":2",
                "\"root_schema_version\":2,\"root_schema_version\":2",
                "root schema version",
            )?,
        ),
        (
            "root-missing-field".to_owned(),
            replace_once(root, "\"branch_id\":\"main\",", "", "root branch")?,
        ),
        (
            "root-unknown-field".to_owned(),
            replace_once(root, "{", "{\"unexpected\":0,", "root start")?,
        ),
        (
            "root-unknown-schema".to_owned(),
            replace_once(
                root,
                "\"root_schema_version\":2",
                "\"root_schema_version\":3",
                "root schema",
            )?,
        ),
        (
            "root-unknown-state-schema".to_owned(),
            replace_once(
                root,
                "\"state_schema_version\":5",
                "\"state_schema_version\":4",
                "state schema",
            )?,
        ),
        (
            "root-zero-minimum-reader".to_owned(),
            replace_once(
                root,
                "\"minimum_reader_root_schema_version\":1",
                "\"minimum_reader_root_schema_version\":0",
                "minimum reader version",
            )?,
        ),
        (
            "root-commit-tamper".to_owned(),
            replace_once(
                root,
                &root_state_hash,
                &flip_hex(&root_state_hash)?,
                "root commit id",
            )?,
        ),
        (
            "root-reordered-fields".to_owned(),
            replace_once(
                root,
                "{\"root_schema_version\":2,\"state_schema_version\":5,",
                "{\"state_schema_version\":5,\"root_schema_version\":2,",
                "root prefix",
            )?,
        ),
        (
            "root-escaped-key".to_owned(),
            replace_once(
                root,
                "\"root_schema_version\"",
                "\"\\u0072oot_schema_version\"",
                "root schema key",
            )?,
        ),
    ];
    for (label, source) in root_cases {
        assert_root_rejected(&label, &source)?;
    }

    let record = canonical_fixture(RECORD_JSON);
    let record_hash = root_field(record, "record_hash")?;
    let record_cases = vec![
        ("record-leading-whitespace".to_owned(), format!(" {record}")),
        (
            "record-duplicate-field".to_owned(),
            replace_once(
                record,
                "\"schema_version\":1",
                "\"schema_version\":1,\"schema_version\":1",
                "record schema version",
            )?,
        ),
        (
            "record-missing-field".to_owned(),
            replace_once(record, "\"write_mode\":\"ORDINARY\",", "", "write mode")?,
        ),
        (
            "record-unknown-field".to_owned(),
            replace_once(record, "{", "{\"unexpected\":0,", "record start")?,
        ),
        (
            "record-unknown-schema".to_owned(),
            replace_once(
                record,
                "\"schema_version\":1",
                "\"schema_version\":2",
                "record schema",
            )?,
        ),
        (
            "record-zero-version".to_owned(),
            replace_once(
                record,
                "\"record_version\":1",
                "\"record_version\":0",
                "record version",
            )?,
        ),
        (
            "record-unknown-state".to_owned(),
            replace_once(
                record,
                "\"record_state\":\"ACTIVE\"",
                "\"record_state\":\"UNKNOWN\"",
                "record state",
            )?,
        ),
        (
            "record-unknown-progress".to_owned(),
            replace_once(
                record,
                "\"storage_progress\":\"PREPARED\"",
                "\"storage_progress\":\"UNKNOWN\"",
                "storage progress",
            )?,
        ),
        (
            "record-unknown-phase".to_owned(),
            replace_once(
                record,
                "\"phase\":\"FROZEN\"",
                "\"phase\":\"UNKNOWN\"",
                "phase",
            )?,
        ),
        (
            "record-unknown-write-mode".to_owned(),
            replace_once(
                record,
                "\"write_mode\":\"ORDINARY\"",
                "\"write_mode\":\"UNKNOWN\"",
                "write mode",
            )?,
        ),
        (
            "record-hash-tamper".to_owned(),
            replace_once(
                record,
                &record_hash,
                &flip_hex(&record_hash)?,
                "record hash",
            )?,
        ),
        (
            "record-reordered-fields".to_owned(),
            replace_once(
                record,
                "{\"schema_version\":1,\"record_version\":1,",
                "{\"record_version\":1,\"schema_version\":1,",
                "record prefix",
            )?,
        ),
        (
            "record-escaped-key".to_owned(),
            replace_once(
                record,
                "\"schema_version\"",
                "\"\\u0073chema_version\"",
                "record schema key",
            )?,
        ),
    ];
    for (label, source) in record_cases {
        assert_record_rejected(&label, &source)?;
    }
    Ok(())
}

#[test]
fn accounts_part_identity_hash_quantity_and_amount_closure_are_enforced() -> TestResult<()> {
    let source = accounts_part_canonical()?;
    let changed_generation = replace_once(
        &source,
        "\"runtime_identity\":{\"runtime_id\":\"runtime-test\",\"generation_id\":\"0000000001\"",
        "\"runtime_identity\":{\"runtime_id\":\"runtime-test\",\"generation_id\":\"0000000002\"",
        "runtime generation identity",
    )?;
    let forged_generation = replace_outer_accounts_hash(&changed_generation)?;
    assert_eq!(
        rejected_accounts_code(&forged_generation),
        Err(StateStoreErrorCode::InvalidIdentity)
    );

    let duplicate_component = replace_once(
        &source,
        "\"component_ids\":[\"org.sectorbourse.ledger\",\"org.sectorbourse.orders\",\"org.sectorbourse.positions\"]",
        "\"component_ids\":[\"org.sectorbourse.ledger\",\"org.sectorbourse.ledger\",\"org.sectorbourse.positions\"]",
        "component ids",
    )?;
    assert_eq!(
        rejected_accounts_code(&duplicate_component),
        Err(StateStoreErrorCode::InvalidComponent)
    );

    let empty_components = replace_once(
        &source,
        "\"component_ids\":[\"org.sectorbourse.ledger\",\"org.sectorbourse.orders\",\"org.sectorbourse.positions\"]",
        "\"component_ids\":[]",
        "component ids",
    )?;
    assert_eq!(
        rejected_accounts_code(&empty_components),
        Err(StateStoreErrorCode::InvalidComponent)
    );

    let invalid_runtime = replace_once(
        &source,
        "\"runtime_id\":\"runtime-test\"",
        "\"runtime_id\":\"runtime test\"",
        "runtime identity",
    )?;
    assert_eq!(
        rejected_accounts_code(&invalid_runtime),
        Err(StateStoreErrorCode::InvalidIdentity)
    );

    let overlong_runtime = replace_once(
        &source,
        "\"runtime_id\":\"runtime-test\"",
        &format!("\"runtime_id\":\"{}\"", "r".repeat(129)),
        "runtime identity",
    )?;
    assert_eq!(
        rejected_accounts_code(&overlong_runtime),
        Err(StateStoreErrorCode::InvalidIdentity)
    );

    let bad_composition_hash = replace_once(
        &source,
        "\"composition_hash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"",
        "\"composition_hash\":\"not-a-hash\"",
        "composition hash",
    )?;
    assert_eq!(
        rejected_accounts_code(&bad_composition_hash),
        Err(StateStoreErrorCode::InvalidHash)
    );

    let bad_policy_hash = replace_once(
        &source,
        "\"policy_hash\":\"30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1\"",
        "\"policy_hash\":\"40150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1\"",
        "policy hash",
    )?;
    assert_eq!(
        rejected_accounts_code(&bad_policy_hash),
        Err(StateStoreErrorCode::InvalidHash)
    );

    let negative_fee = replace_once(
        &source,
        "\"minimum_fee_minor_units\":0",
        "\"minimum_fee_minor_units\":-1",
        "minimum fee",
    )?;
    assert_eq!(
        rejected_accounts_code(&negative_fee),
        Err(StateStoreErrorCode::InvalidField)
    );

    let out_of_range_rate = replace_once(
        &source,
        "\"fee_rate_bps\":0",
        "\"fee_rate_bps\":100000001",
        "fee rate",
    )?;
    assert_eq!(
        rejected_accounts_code(&out_of_range_rate),
        Err(StateStoreErrorCode::InvalidField)
    );

    let bad_position_quantity = replace_once(
        &source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":0",
        "position quantity",
    )?;
    let rehashed_outer = replace_outer_accounts_hash(&bad_position_quantity)?;
    assert_eq!(
        rejected_accounts_code(&rehashed_outer),
        Err(StateStoreErrorCode::InvalidField)
    );

    let bad_position_amount = replace_once(
        &source,
        "\"cost_per_unit\":100000",
        "\"cost_per_unit\":0",
        "position cost",
    )?;
    let rehashed_outer = replace_outer_accounts_hash(&bad_position_amount)?;
    assert_eq!(
        rejected_accounts_code(&rehashed_outer),
        Err(StateStoreErrorCode::InvalidField)
    );

    let positions_hash = "cce21278d7ffee387aa19717d7ce5cd486c31c1d06e48acee9065d3cc04d286b";
    let bad_position_hash = replace_once(
        &source,
        positions_hash,
        &flip_hex(positions_hash)?,
        "positions state hash",
    )?;
    let rehashed_outer = replace_outer_accounts_hash(&bad_position_hash)?;
    assert_eq!(
        rejected_accounts_code(&rehashed_outer),
        Err(StateStoreErrorCode::InvalidField)
    );
    Ok(())
}

#[test]
fn manifest_counts_part_set_and_oversized_declarations_fail_before_publish() -> TestResult<()> {
    let set = runtime_part_set()?;
    let actual = set.build_manifest("save-attempt-7".to_owned())?;
    assert_eq!(decode_manifest(&encode_manifest(&actual))?, actual);

    let mut tampered_parts = set.descriptors().clone();
    let companies = tampered_parts
        .get(&GenerationDomain::Companies)
        .ok_or("missing companies descriptor")?;
    let oversized = PartDescriptor::new(
        companies.key().to_owned(),
        companies.sha256_utf8().to_owned(),
        u64::MAX / 4,
        u64::MAX / 3,
        true,
    )?;
    tampered_parts.insert(GenerationDomain::Companies, oversized);
    let draft = GenerationManifest::new(
        set.generation_id(),
        "save-attempt-7".to_owned(),
        "sha256:0000000000000000000000000000000000000000000000000000000000000000".to_owned(),
        tampered_parts,
    )?;
    let tampered_manifest = draft.with_manifest_sha256(draft.recompute_manifest_sha256()?)?;

    let metadata = decode_root(canonical_fixture(ROOT_ACTIVE_JSON))?
        .metadata()
        .clone();
    let tampered_root = RootEnvelope::draft(
        2,
        5,
        1,
        1,
        12,
        metadata,
        Some(tampered_manifest.clone()),
        None,
        None,
        None,
    )?
    .bind_root_commit_id()?;
    assert_eq!(
        GenerationRootPublicationPlanV1::new(&set, &tampered_root)
            .map(|_| ())
            .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidHash)
    );

    let mut store = BTreeMap::new();
    store.insert(ROOT_KEY.to_owned(), encode_root(&tampered_root));
    for (domain, text) in set.parts() {
        store.insert(domain.key(set.generation_id()), text.clone());
    }
    let failure = match RootLastLoaderV1::load_outcome(&mut store) {
        Ok(_) => return Err("oversized manifest declaration unexpectedly loaded".into()),
        Err(failure) => failure,
    };
    assert_eq!(failure.code(), RootLastLoadFailureCodeV1::PartMismatch);

    let mut malformed = BTreeMap::new();
    for (domain, text) in set.parts() {
        let key = if *domain == GenerationDomain::Companies {
            "sector_bourse.gen.0000000008.companies".to_owned()
        } else {
            domain.key(set.generation_id())
        };
        malformed.insert(key, text.clone());
    }
    assert_eq!(
        GenerationPartSetV1::from_physical_parts(set.generation_id(), malformed)
            .map(|_| ())
            .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidIdentity)
    );

    let mut missing = set
        .parts()
        .iter()
        .map(|(domain, text)| (domain.key(set.generation_id()), text.clone()))
        .collect::<BTreeMap<_, _>>();
    missing.remove("sector_bourse.gen.0000000007.history");
    assert_eq!(
        GenerationPartSetV1::from_physical_parts(set.generation_id(), missing)
            .map(|_| ())
            .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidComponent)
    );
    Ok(())
}

#[test]
fn root_identity_schema_and_recovery_closures_fail_closed() -> TestResult<()> {
    let root = decode_root(canonical_fixture(ROOT_ACTIVE_JSON))?;
    let terminal = decode_root(canonical_fixture(ROOT_TERMINAL_JSON))?;
    let set = runtime_part_set()?;
    let manifest = set.build_manifest("save-attempt-7".to_owned())?;

    let metadata_with_basis = root.metadata().clone();
    assert_eq!(
        RootEnvelope::draft(
            1,
            5,
            1,
            1,
            1,
            metadata_with_basis,
            Some(manifest.clone()),
            None,
            None,
            None,
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );

    assert_eq!(
        RootEnvelope::draft(
            2,
            5,
            1,
            1,
            1,
            root.metadata().clone(),
            None,
            None,
            None,
            None,
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );

    assert_eq!(
        RootEnvelope::draft(
            2,
            5,
            1,
            1,
            1,
            root.metadata().clone(),
            Some(manifest.clone()),
            None,
            None,
            terminal.terminal().cloned(),
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );

    let previous_set =
        GenerationPartSetV1::new(GenerationId::parse("0000000006")?, set.parts().clone())?;
    let previous = previous_set.build_manifest("save-attempt-6".to_owned())?;
    assert_eq!(
        RootEnvelope::draft(
            2,
            5,
            1,
            1,
            1,
            root.metadata().clone(),
            Some(previous.clone()),
            Some(manifest.clone()),
            None,
            None,
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );

    let no_opening = decode_root(canonical_fixture(ROOT_LEGACY_JSON))?;
    assert_eq!(
        RootEnvelope::draft(
            2,
            5,
            1,
            1,
            1,
            no_opening.metadata().clone(),
            Some(manifest.clone()),
            None,
            None,
            None,
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );

    let recovery = PublicationRecoveryV1::new(
        "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".to_owned(),
    )?;
    let recovery_ref =
        RecoveryRef::create(recovery.schema_version(), recovery.sha256_utf8().to_owned())?;
    let root_with_recovery = RootEnvelope::draft(
        2,
        5,
        1,
        1,
        12,
        root.metadata().clone(),
        Some(manifest),
        None,
        Some(recovery_ref),
        None,
    )?
    .bind_root_commit_id()?;
    let plan = GenerationRootPublicationPlanV1::new_with_recovery(
        &set,
        &root_with_recovery,
        Some(&recovery),
    )?;
    assert_eq!(
        plan.writes()
            .iter()
            .filter(|write| write.kind() == PublicationWriteKindV1::Recovery)
            .count(),
        1
    );
    let mut store = BTreeMap::new();
    RootLastPublisherV1::publish(&plan, &mut store)?;

    let mut missing_recovery = store.clone();
    missing_recovery.remove(RECOVERY_KEY);
    assert_eq!(
        load_failure_code(&mut missing_recovery),
        Err(RootLastLoadFailureCodeV1::RecoveryMismatch)
    );

    let mut wrong_recovery_version = store.clone();
    wrong_recovery_version.insert(
        RECOVERY_KEY.to_owned(),
        "{\"recovery_schema_version\":2,\"payload\":\"exact\"}".to_owned(),
    );
    assert_eq!(
        load_failure_code(&mut wrong_recovery_version),
        Err(RootLastLoadFailureCodeV1::RecoveryMismatch)
    );

    let mut missing_part = store.clone();
    missing_part.remove(&GenerationDomain::Market.key(set.generation_id()));
    assert_eq!(
        load_failure_code(&mut missing_part),
        Err(RootLastLoadFailureCodeV1::PartMissing)
    );

    let mut tampered_part = store;
    tampered_part.insert(
        GenerationDomain::Accounts.key(set.generation_id()),
        "{}".to_owned(),
    );
    assert_eq!(
        load_failure_code(&mut tampered_part),
        Err(RootLastLoadFailureCodeV1::PartMismatch)
    );

    assert!(PublicationRecoveryV1::new("[1]".to_owned()).is_err());
    assert!(PublicationRecoveryV1::new("{\"recovery_schema_version\":2}".to_owned()).is_err());
    assert!(PublicationRecoveryV1::new(
        "{\"recovery_schema_version\":1,\"recovery_schema_version\":1}".to_owned()
    )
    .is_err());
    Ok(())
}

#[test]
fn save_attempt_decision_callback_and_state_closure_are_enforced() -> TestResult<()> {
    let active = decode_save_attempt_recovery(canonical_fixture(RECORD_JSON))?;
    let verified = active
        .with_storage_progress(SaveStorageProgressV1::PartsStaged)?
        .with_storage_progress(SaveStorageProgressV1::RootWriteIntent)?
        .with_storage_progress(SaveStorageProgressV1::RootWriteReturned)?
        .with_storage_progress(SaveStorageProgressV1::RootVerified)?;
    assert_eq!(
        encode_save_attempt_recovery(&verified),
        canonical_fixture(RECORD_VERIFIED_JSON)
    );
    assert_eq!(
        decode_save_attempt_recovery(&encode_save_attempt_recovery(&verified))?,
        verified
    );

    assert!(active
        .with_storage_progress(SaveStorageProgressV1::RootVerified)
        .is_err());
    assert!(active.mark_tombstone().is_err());
    assert!(active
        .with_decision(SaveAdjudicationDecisionV1::Adopt)
        .is_err());

    let candidate_evidence = SaveDiskEvidenceV1::candidate_complete(
        active.attempt_id().to_owned(),
        active.candidate_root_commit_id().to_owned(),
        active.opening_basis_id().to_owned(),
    )?;
    let with_evidence = active.with_evidence(candidate_evidence)?;
    let tombstone = with_evidence
        .with_decision(SaveAdjudicationDecisionV1::Adopt)?
        .mark_tombstone()?;
    assert!(tombstone.writes_allowed());
    assert_eq!(
        encode_save_attempt_recovery(&tombstone),
        canonical_fixture(RECORD_TOMBSTONE_JSON)
    );

    let old_root = active
        .old_root_commit_id()
        .ok_or("fixture lacks old root")?;
    let old_evidence = SaveDiskEvidenceV1::old_root_complete(
        active.attempt_id().to_owned(),
        old_root.to_owned(),
        active.opening_basis_id().to_owned(),
    )?;
    let replay_evidence = active.with_evidence(old_evidence.clone())?;
    assert!(replay_evidence
        .with_decision(SaveAdjudicationDecisionV1::Replay)
        .is_err());
    let discard = replay_evidence
        .with_decision(SaveAdjudicationDecisionV1::Discard)?
        .mark_tombstone()?;
    assert!(discard.writes_allowed());

    let from_tombstone = decode_save_attempt_recovery(canonical_fixture(RECORD_TOMBSTONE_JSON))?;
    let tombstone_canonical = canonical_fixture(RECORD_TOMBSTONE_JSON);
    assert_eq!(
        forge_record_variant(tombstone_canonical, |_| {})?,
        tombstone_canonical
    );
    let forged_missing_disk = forge_record_variant(tombstone_canonical, |document| {
        document["disk_evidence"] = Value::Null;
    })?;
    assert_record_rejected(
        "record/tombstone-safe-decision-without-evidence",
        &forged_missing_disk,
    )?;
    assert!(from_tombstone.writes_allowed());

    let forged_replay_callback = forge_record_variant(tombstone_canonical, |document| {
        document["disk_evidence"]["kind"] = json!("OLD_ROOT_COMPLETE");
        document["disk_evidence"]["observed_root_commit_id"] =
            document["old_root_commit_id"].clone();
        document["decision"] = json!("REPLAY");
    })?;
    assert_record_rejected(
        "record/replay-with-unsucceeded-callback",
        &forged_replay_callback,
    )?;

    let forged_discard_callback = forge_record_variant(tombstone_canonical, |document| {
        document["phase"] = json!("CALLBACK_SUCCEEDED");
        document["callback"]["outcome"] = json!("SUCCEEDED");
        document["disk_evidence"]["kind"] = json!("OLD_ROOT_COMPLETE");
        document["disk_evidence"]["observed_root_commit_id"] =
            document["old_root_commit_id"].clone();
        document["decision"] = json!("DISCARD");
    })?;
    assert_record_rejected(
        "record/discard-with-succeeded-callback",
        &forged_discard_callback,
    )?;

    let mut oversized_source = " ".repeat(16_385);
    oversized_source.push_str(canonical_fixture(RECORD_JSON));
    assert_eq!(
        decode_save_attempt_recovery(&oversized_source)
            .map(|_| ())
            .map_err(|failure| failure.code()),
        Err(StateStoreErrorCode::InvalidField)
    );
    Ok(())
}

#[test]
fn settlement_cas_rejects_invalid_transition_without_partial_store() -> TestResult<()> {
    let active = decode_save_attempt_recovery(canonical_fixture(RECORD_JSON))?;
    let root = candidate_root(&active)?;
    let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
        active.attempt_id().to_owned(),
        active.candidate_root_commit_id().to_owned(),
        active.opening_basis_id().to_owned(),
    )?)?;
    let invalid_next = active
        .with_storage_progress(SaveStorageProgressV1::PartsStaged)?
        .with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
    let request = SaveAttemptSettlementRequestV1::new(
        active.attempt_id().to_owned(),
        active.record_version(),
        active.record_hash().to_owned(),
        root.root_commit_id().clone(),
        invalid_next,
    )?;
    let original = encode_save_attempt_recovery(&active);
    let mut store = BTreeMap::from([(
        sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
        original.clone(),
    )]);
    let result = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
    assert_eq!(
        result.status(),
        SaveAttemptSettlementStatusV1::ValidationRejected
    );
    assert!(!result.writes_allowed());
    assert_eq!(
        store.get(sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY),
        Some(&original)
    );

    let mut corrupt_store = BTreeMap::from([(
        sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
        "{".to_owned(),
    )]);
    let corrupt = SaveAttemptSettlementCasV1::settle(&mut corrupt_store, &request, &root);
    assert_eq!(
        corrupt.status(),
        SaveAttemptSettlementStatusV1::ValidationRejected
    );
    assert!(!corrupt.writes_allowed());
    assert_eq!(
        corrupt_store
            .get(sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY)
            .map(String::as_str),
        Some("{")
    );

    let applied_next = evidence;
    let applied_request = SaveAttemptSettlementRequestV1::new(
        active.attempt_id().to_owned(),
        active.record_version(),
        active.record_hash().to_owned(),
        root.root_commit_id().clone(),
        applied_next.clone(),
    )?;
    let mut applied_store = BTreeMap::from([(
        sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
        original,
    )]);
    let applied = SaveAttemptSettlementCasV1::settle(&mut applied_store, &applied_request, &root);
    assert_eq!(applied.status(), SaveAttemptSettlementStatusV1::Applied);
    assert_eq!(
        applied_store
            .get(sxb_statestore::SAVE_ATTEMPT_SIDECAR_KEY)
            .map(String::as_str),
        Some(encode_save_attempt_recovery(&applied_next).as_str())
    );
    Ok(())
}

#[test]
fn publisher_rollback_requires_stable_exact_restoration() -> TestResult<()> {
    let set = runtime_part_set()?;
    let root = root_for_set(&set, None)?;
    let plan = GenerationRootPublicationPlanV1::new(&set, &root)?;
    let mut store = RollbackFaultStore::new(BTreeMap::new());
    store.ignore_rollback_remove_once = true;
    store.fail_put_at = Some(plan.writes().len());
    let failure = match RootLastPublisherV1::publish(&plan, &mut store) {
        Ok(_) => return Err("faulted publication unexpectedly succeeded".into()),
        Err(failure) => failure,
    };
    assert_eq!(
        failure.code(),
        RootPublicationFailureCodeV1::RecoveryRequired
    );
    assert_eq!(
        failure.rollback_status(),
        PublicationRollbackStatusV1::RecoveryRequired
    );
    assert!(
        !store.values.is_empty(),
        "ignored rollback removal should remain visible as unresolved state"
    );
    Ok(())
}

fn verify_mutation_matrix<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    excluded: &[(usize, usize)],
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    verify_random_truncations(label, canonical, seed, decode)?;
    verify_random_bit_flips(
        label,
        canonical,
        seed ^ 0x4249_545f_464c_4950,
        excluded,
        decode,
    )?;
    verify_random_replacements(
        label,
        canonical,
        seed ^ 0x5245_504c_4143_4531,
        excluded,
        decode,
    )?;
    verify_random_insertions(
        label,
        canonical,
        seed ^ 0x494e_5345_5254_3031,
        excluded,
        decode,
    )?;
    verify_random_deletions(
        label,
        canonical,
        seed ^ 0x4445_4c45_5445_3031,
        excluded,
        decode,
    )?;
    Ok(())
}

fn verify_random_truncations<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let boundaries: Vec<usize> = canonical.char_indices().map(|(index, _)| index).collect();
    if boundaries.is_empty() {
        return Err("canonical fixture has no character boundary".into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_OPERATION {
        let end = boundaries[rng.bounded(boundaries.len())];
        let source = canonical
            .get(..end)
            .ok_or("random truncation is not a character boundary")?;
        assert_rejected_without_panic(
            &format!("{label}/random-truncation/seed={seed:#018x}/case={case_index}/end={end}"),
            source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_bit_flips<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    excluded: &[(usize, usize)],
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| {
            (byte.is_ascii() && !is_excluded(index, excluded)).then_some(index)
        })
        .collect();
    if positions.is_empty() {
        return Err("canonical fixture has no ASCII byte".into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_OPERATION {
        let offset = positions[rng.bounded(positions.len())];
        let bit = rng.bounded(7);
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes.get_mut(offset).ok_or("bit-flip offset is invalid")?;
        *target ^= 1_u8 << bit;
        let source = String::from_utf8(bytes)?;
        assert_rejected_without_panic(
            &format!(
                "{label}/random-bit-flip/seed={seed:#018x}/case={case_index}/offset={offset}/bit={bit}"
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_replacements<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    excluded: &[(usize, usize)],
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| {
            (byte.is_ascii() && !is_excluded(index, excluded)).then_some(index)
        })
        .collect();
    if positions.is_empty() {
        return Err("canonical fixture has no ASCII byte".into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_OPERATION {
        let offset = positions[rng.bounded(positions.len())];
        let replacement_index = rng.bounded(REPLACEMENT_BYTES.len());
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("replacement offset is invalid")?;
        let mut replacement = *REPLACEMENT_BYTES
            .get(replacement_index)
            .ok_or("replacement byte is missing")?;
        if replacement == *target {
            let next_index = replacement_index
                .checked_add(1)
                .and_then(|index| index.checked_rem(REPLACEMENT_BYTES.len()))
                .ok_or("replacement index overflow")?;
            replacement = REPLACEMENT_BYTES[next_index];
        }
        *target = replacement;
        let source = String::from_utf8(bytes)?;
        assert_rejected_without_panic(
            &format!(
                "{label}/random-replacement/seed={seed:#018x}/case={case_index}/offset={offset}/replacement={replacement:#04x}"
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_insertions<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    excluded: &[(usize, usize)],
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let boundaries: Vec<usize> = canonical
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(canonical.len()))
        .filter(|index| !is_excluded(*index, excluded))
        .collect();
    if boundaries.is_empty() {
        return Err("canonical fixture has no insertion boundary".into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_OPERATION {
        let offset = boundaries[rng.bounded(boundaries.len())];
        let inserted = INSERTED_BYTES[rng.bounded(INSERTED_BYTES.len())];
        let mut bytes =
            Vec::with_capacity(canonical.len().checked_add(1).ok_or("capacity overflow")?);
        bytes.extend_from_slice(
            canonical
                .as_bytes()
                .get(..offset)
                .ok_or("insertion offset prefix is invalid")?,
        );
        bytes.push(inserted);
        bytes.extend_from_slice(
            canonical
                .as_bytes()
                .get(offset..)
                .ok_or("insertion offset suffix is invalid")?,
        );
        let source = String::from_utf8(bytes)?;
        assert_rejected_without_panic(
            &format!(
                "{label}/random-insertion/seed={seed:#018x}/case={case_index}/offset={offset}/inserted={inserted:#04x}"
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_deletions<T, E>(
    label: &str,
    canonical: &str,
    seed: u64,
    excluded: &[(usize, usize)],
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let characters: Vec<(usize, usize)> = canonical
        .char_indices()
        .map(|(index, character)| (index, character.len_utf8()))
        .filter(|(index, _)| !is_excluded(*index, excluded))
        .collect();
    if characters.is_empty() {
        return Err("canonical fixture has no deletable character".into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_OPERATION {
        let (start, length) = characters[rng.bounded(characters.len())];
        let end = start.checked_add(length).ok_or("deletion range overflow")?;
        let mut source = String::with_capacity(
            canonical
                .len()
                .checked_sub(length)
                .ok_or("capacity underflow")?,
        );
        source.push_str(canonical.get(..start).ok_or("deletion prefix is invalid")?);
        source.push_str(canonical.get(end..).ok_or("deletion suffix is invalid")?);
        assert_rejected_without_panic(
            &format!(
                "{label}/random-deletion/seed={seed:#018x}/case={case_index}/start={start}/length={length}"
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn is_excluded(offset: usize, excluded: &[(usize, usize)]) -> bool {
    excluded
        .iter()
        .any(|(start, end)| offset >= *start && offset < *end)
}

fn json_string_content_range(source: &str, key: &str) -> TestResult<(usize, usize)> {
    let marker = format!("\"{key}\":\"");
    let marker_start = source
        .find(&marker)
        .ok_or_else(|| format!("missing JSON string field {key}"))?;
    let content_start = marker_start
        .checked_add(marker.len())
        .ok_or("JSON string field offset overflow")?;
    let bytes = source.as_bytes();
    let mut escaped = false;
    for (index, byte) in bytes.iter().copied().enumerate().skip(content_start) {
        if escaped {
            escaped = false;
        } else if byte == b'\\' {
            escaped = true;
        } else if byte == b'"' {
            return Ok((content_start.saturating_sub(1), index.saturating_add(1)));
        }
    }
    Err(format!("unterminated JSON string field {key}").into())
}

fn assert_rejected_without_panic<T, E>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(failure_context(
            case,
            "corrupted input unexpectedly decoded as Ok",
            source,
        )),
        Err(payload) => Err(failure_context(
            case,
            &format!("decoder panicked: {}", panic_message(payload)),
            source,
        )),
    }
}

fn assert_accounts_rejected(case: &str, source: &str) -> TestResult<()> {
    assert_rejected_without_panic(case, source, decode_accounts_part)
}

fn assert_manifest_rejected(case: &str, source: &str) -> TestResult<()> {
    assert_rejected_without_panic(case, source, decode_manifest)
}

fn assert_placeholder_rejected(case: &str, source: &str) -> TestResult<()> {
    assert_rejected_without_panic(case, source, |value| {
        decode_domain_placeholder(value, GenerationDomain::History)
    })
}

fn assert_root_rejected(case: &str, source: &str) -> TestResult<()> {
    assert_rejected_without_panic(case, source, decode_root)
}

fn assert_record_rejected(case: &str, source: &str) -> TestResult<()> {
    assert_rejected_without_panic(case, source, decode_save_attempt_recovery)
}

fn panic_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        return (*message).to_owned();
    }
    if let Some(message) = payload.downcast_ref::<String>() {
        return message.clone();
    }
    "non-string panic payload".to_owned()
}

fn failure_context(case: &str, detail: &str, source: &str) -> Box<dyn std::error::Error> {
    format!(
        "{case}: {detail}\ninput bytes: {}\ninput sha256: {:x}",
        source.len(),
        Sha256::digest(source.as_bytes())
    )
    .into()
}

fn accounts_part_canonical() -> TestResult<String> {
    let positions = decode_position_snapshot(canonical_fixture(POSITIONS_JSON))?;
    let orders = decode_order_snapshot(canonical_fixture(ORDERS_JSON))?;
    let ledger = decode_ledger_snapshot(canonical_fixture(LEDGER_JSON))?;
    let policy = OrderReservationPolicyV1::new(
        "cash-reservation-v1".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )?;
    let expected = property_value(ACCOUNTS_FIXTURE, "stateHash")?;
    let part = AccountsPartV1::new(
        "runtime-test".to_owned(),
        GenerationId::parse("0000000001")?,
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
    assert_eq!(part.state_hash(), expected);
    Ok(encode_accounts_part(&part)?)
}

fn runtime_part_set() -> TestResult<GenerationPartSetV1> {
    let parts = BTreeMap::from([
        (
            GenerationDomain::Accounts,
            "{\"payload\":\"accounts\"}".to_owned(),
        ),
        (
            GenerationDomain::Companies,
            "{\"payload\":\"公司🙂\"}".to_owned(),
        ),
        (
            GenerationDomain::Corporate,
            "{\"payload\":\"corporate\"}".to_owned(),
        ),
        (
            GenerationDomain::History,
            "{\"payload\":\"history\"}".to_owned(),
        ),
        (
            GenerationDomain::Journal,
            "{\"payload\":\"journal\"}".to_owned(),
        ),
        (
            GenerationDomain::Market,
            "{\"payload\":\"market\"}".to_owned(),
        ),
    ]);
    Ok(GenerationPartSetV1::new(
        GenerationId::parse("0000000007")?,
        parts,
    )?)
}

fn root_for_set(
    set: &GenerationPartSetV1,
    recovery: Option<&PublicationRecoveryV1>,
) -> TestResult<RootEnvelope> {
    let template = decode_root(canonical_fixture(ROOT_ACTIVE_JSON))?;
    let recovery_ref = recovery
        .map(|value| RecoveryRef::create(value.schema_version(), value.sha256_utf8().to_owned()))
        .transpose()?;
    Ok(RootEnvelope::draft(
        template.root_schema_version(),
        5,
        1,
        1,
        12,
        template.metadata().clone(),
        Some(set.build_manifest("save-attempt-7".to_owned())?),
        None,
        recovery_ref,
        None,
    )?
    .bind_root_commit_id()?)
}

fn replace_outer_accounts_hash(source: &str) -> TestResult<String> {
    let value: Value = serde_json::from_str(source)?;
    let identity = value
        .get("runtime_identity")
        .ok_or("missing runtime identity")?;
    let components = identity
        .get("component_ids")
        .and_then(Value::as_array)
        .ok_or("missing component ids")?
        .iter()
        .map(|value| {
            value
                .as_str()
                .map(str::to_owned)
                .ok_or("component id is not a string")
        })
        .collect::<Result<Vec<_>, _>>()?;
    let policy = value
        .get("reservation_policy")
        .ok_or("missing reservation policy")?;
    let state = AccountsPartStateV1::new(
        identity
            .get("runtime_id")
            .and_then(Value::as_str)
            .ok_or("missing runtime id")?
            .to_owned(),
        GenerationId::parse(
            identity
                .get("generation_id")
                .and_then(Value::as_str)
                .ok_or("missing generation id")?,
        )?,
        components,
        identity
            .get("composition_hash")
            .and_then(Value::as_str)
            .ok_or("missing composition hash")?
            .to_owned(),
        policy
            .get("policy_hash")
            .and_then(Value::as_str)
            .ok_or("missing policy hash")?
            .to_owned(),
        value
            .pointer("/positions/state_hash")
            .and_then(Value::as_str)
            .ok_or("missing positions state hash")?
            .to_owned(),
        value
            .pointer("/orders/state_hash")
            .and_then(Value::as_str)
            .ok_or("missing orders state hash")?
            .to_owned(),
        value
            .pointer("/ledger/state_hash")
            .and_then(Value::as_str)
            .ok_or("missing ledger state hash")?
            .to_owned(),
    )?;
    let old_hash = value
        .get("state_hash")
        .and_then(Value::as_str)
        .ok_or("missing outer state hash")?;
    if state.state_hash() == old_hash {
        return Ok(source.to_owned());
    }
    replace_once(
        source,
        &format!("\"state_hash\":\"{old_hash}\""),
        &format!("\"state_hash\":\"{}\"", state.state_hash()),
        "outer accounts state hash",
    )
}

fn rejected_accounts_code(source: &str) -> Result<(), StateStoreErrorCode> {
    decode_accounts_part(source)
        .map(|_| ())
        .map_err(|failure| failure.code())
}

fn load_failure_code(
    store: &mut BTreeMap<String, String>,
) -> Result<RootLastLoadResultV1, RootLastLoadFailureCodeV1> {
    RootLastLoaderV1::load_outcome(store).map_err(|failure| failure.code())
}

fn candidate_root(record: &SaveAttemptRecoveryRecordV1) -> TestResult<RootEnvelope> {
    let generation = record.candidate_generation_id();
    let parts = runtime_part_set()?.descriptors().clone();
    let manifest = GenerationManifest::new(
        generation,
        record.attempt_id().to_owned(),
        record.candidate_manifest_sha256().to_owned(),
        parts,
    )?;
    let metadata = decode_root(canonical_fixture(ROOT_ACTIVE_JSON))?
        .metadata()
        .clone();
    Ok(
        RootEnvelope::draft(2, 5, 1, 1, 1, metadata, Some(manifest), None, None, None)?
            .with_root_commit_id(RootCommitId::parse(
                record.candidate_root_commit_id().to_owned(),
            )?),
    )
}

fn forge_record_variant(canonical: &str, mutate: impl FnOnce(&mut Value)) -> TestResult<String> {
    let original: Value = serde_json::from_str(canonical)?;
    let mut document = original.clone();
    mutate(&mut document);

    let callback_hash = callback_hash(&document["callback"])?;
    document["callback"]["evidence_hash"] = Value::String(callback_hash.clone());

    if !document["disk_evidence"].is_null() {
        let disk_hash = disk_hash(&document["disk_evidence"])?;
        document["disk_evidence"]["evidence_hash"] = Value::String(disk_hash);
    }

    let attempt_hash = attempt_hash(&document)?;
    document["attempt_hash"] = Value::String(attempt_hash);
    let record_hash = record_hash(&document)?;
    document["record_hash"] = Value::String(record_hash);
    encode_record_value(&document)
}

fn callback_hash(callback: &Value) -> TestResult<String> {
    let mut writer = CanonicalWriter::new("SXB_SAVE_CALLBACK_EVIDENCE_V1")?;
    writer.text(required_str(callback, "outcome")?)?;
    write_optional(
        &mut writer,
        callback.get("detail_code").and_then(Value::as_str),
    )?;
    Ok(writer.finish_hex())
}

fn disk_hash(disk: &Value) -> TestResult<String> {
    let mut writer = CanonicalWriter::new("SXB_SAVE_DISK_EVIDENCE_V1")?;
    writer.text(required_str(disk, "attempt_id")?)?;
    writer.text(required_str(disk, "kind")?)?;
    write_optional(
        &mut writer,
        disk.get("observed_root_commit_id").and_then(Value::as_str),
    )?;
    write_optional(
        &mut writer,
        disk.get("opening_basis_id").and_then(Value::as_str),
    )?;
    write_optional(
        &mut writer,
        disk.get("evidence_code").and_then(Value::as_str),
    )?;
    Ok(writer.finish_hex())
}

fn attempt_hash(document: &Value) -> TestResult<String> {
    let phase = required_str(document, "phase")?;
    let consumes_outer = matches!(phase, "ADJUDICATED" | "RECOVERY_REQUIRED");
    let callback = document.get("callback").ok_or("missing callback")?;
    let mut writer = CanonicalWriter::new("SXB_SAVE_ATTEMPT_V1")?;
    writer.text(required_str(document, "session_nonce")?)?;
    writer.text(&required_scalar_text(document, "ordinal")?)?;
    writer.text(required_str(document, "lineage_id")?)?;
    writer.text(required_str(document, "opening_basis_id")?)?;
    write_optional(
        &mut writer,
        document.get("old_root_commit_id").and_then(Value::as_str),
    )?;
    for value in [
        required_str(document, "candidate_root_commit_id")?,
        phase,
        required_str(callback, "evidence_hash")?,
    ] {
        writer.text(value)?;
    }
    match if consumes_outer {
        document
            .get("disk_evidence")
            .filter(|value| !value.is_null())
    } else {
        None
    } {
        Some(disk) => {
            writer.text("disk")?;
            writer.text(required_str(disk, "evidence_hash")?)?;
        }
        None => writer.text("no-disk")?,
    }
    writer.text(if consumes_outer {
        document
            .get("decision")
            .and_then(Value::as_str)
            .unwrap_or("no-decision")
    } else {
        "no-decision"
    })?;
    write_optional(
        &mut writer,
        if consumes_outer {
            document.get("diagnostic_code").and_then(Value::as_str)
        } else {
            None
        },
    )?;
    Ok(writer.finish_hex())
}

fn record_hash(document: &Value) -> TestResult<String> {
    let mut writer = CanonicalWriter::new("SXB_SAVE_ATTEMPT_RECOVERY_RECORD_V1")?;
    writer.text(&required_scalar_text(document, "schema_version")?)?;
    writer.text(&required_scalar_text(document, "record_version")?)?;
    for field in ["record_state", "storage_progress", "session_nonce"] {
        writer.text(required_str(document, field)?)?;
    }
    writer.text(&required_scalar_text(document, "ordinal")?)?;
    for field in ["attempt_id", "lineage_id", "opening_basis_id"] {
        writer.text(required_str(document, field)?)?;
    }
    write_optional(
        &mut writer,
        document.get("old_root_commit_id").and_then(Value::as_str),
    )?;
    for field in ["candidate_root_commit_id", "phase"] {
        writer.text(required_str(document, field)?)?;
    }
    let callback = document.get("callback").ok_or("missing callback")?;
    writer.text(required_str(callback, "outcome")?)?;
    write_optional(
        &mut writer,
        callback.get("detail_code").and_then(Value::as_str),
    )?;
    writer.text(required_str(callback, "evidence_hash")?)?;
    write_optional(
        &mut writer,
        document.get("diagnostic_code").and_then(Value::as_str),
    )?;
    for field in [
        "candidate_generation_id",
        "candidate_manifest_sha256",
        "write_mode",
    ] {
        writer.text(required_str(document, field)?)?;
    }
    match document
        .get("disk_evidence")
        .filter(|value| !value.is_null())
    {
        Some(disk) => {
            writer.text("disk")?;
            for field in ["attempt_id", "kind"] {
                writer.text(required_str(disk, field)?)?;
            }
            write_optional(
                &mut writer,
                disk.get("observed_root_commit_id").and_then(Value::as_str),
            )?;
            write_optional(
                &mut writer,
                disk.get("opening_basis_id").and_then(Value::as_str),
            )?;
            write_optional(
                &mut writer,
                disk.get("evidence_code").and_then(Value::as_str),
            )?;
            writer.text(required_str(disk, "evidence_hash")?)?;
        }
        None => writer.text("no-disk")?,
    }
    writer.text(
        document
            .get("decision")
            .and_then(Value::as_str)
            .unwrap_or("no-decision"),
    )?;
    writer.text(required_str(document, "attempt_hash")?)?;
    Ok(writer.finish_hex())
}

fn write_optional(writer: &mut CanonicalWriter, value: Option<&str>) -> TestResult<()> {
    writer.text(if value.is_some() { "present" } else { "absent" })?;
    if let Some(value) = value {
        writer.text(value)?;
    }
    Ok(())
}

fn encode_record_value(document: &Value) -> TestResult<String> {
    let mut json = String::with_capacity(1536);
    json.push('{');
    let mut first = true;
    for field in [
        "schema_version",
        "record_version",
        "record_state",
        "storage_progress",
        "session_nonce",
        "ordinal",
        "attempt_id",
        "lineage_id",
        "opening_basis_id",
        "old_root_commit_id",
        "candidate_root_commit_id",
        "phase",
    ] {
        append_record_value(
            &mut json,
            field,
            document.get(field).ok_or("missing record field")?,
            &mut first,
        )?;
    }
    append_named_key(&mut json, "callback", &mut first);
    let callback = document.get("callback").ok_or("missing callback")?;
    json.push('{');
    let mut callback_first = true;
    for field in ["outcome", "detail_code", "evidence_hash"] {
        append_record_value(
            &mut json,
            field,
            callback.get(field).ok_or("missing callback field")?,
            &mut callback_first,
        )?;
    }
    json.push('}');
    for field in [
        "diagnostic_code",
        "candidate_generation_id",
        "candidate_manifest_sha256",
        "write_mode",
    ] {
        append_record_value(
            &mut json,
            field,
            document.get(field).ok_or("missing record field")?,
            &mut first,
        )?;
    }
    append_named_key(&mut json, "disk_evidence", &mut first);
    match document
        .get("disk_evidence")
        .filter(|value| !value.is_null())
    {
        Some(disk) => {
            json.push('{');
            let mut disk_first = true;
            for field in [
                "attempt_id",
                "kind",
                "observed_root_commit_id",
                "opening_basis_id",
                "evidence_code",
                "evidence_hash",
            ] {
                append_record_value(
                    &mut json,
                    field,
                    disk.get(field).ok_or("missing disk field")?,
                    &mut disk_first,
                )?;
            }
            json.push('}');
        }
        None => json.push_str("null"),
    }
    for field in ["decision", "attempt_hash", "record_hash"] {
        append_record_value(
            &mut json,
            field,
            document.get(field).ok_or("missing record field")?,
            &mut first,
        )?;
    }
    json.push('}');
    Ok(json)
}

fn append_named_key(json: &mut String, key: &str, first: &mut bool) {
    if !*first {
        json.push(',');
    }
    json.push_str(&serde_json::to_string(key).unwrap_or_else(|_| "\"\"".to_owned()));
    json.push(':');
    *first = false;
}

fn append_record_value(
    json: &mut String,
    key: &str,
    value: &Value,
    first: &mut bool,
) -> TestResult<()> {
    append_named_key(json, key, first);
    match value {
        Value::Null => json.push_str("null"),
        Value::Bool(value) => json.push_str(if *value { "true" } else { "false" }),
        Value::Number(value) => json.push_str(&value.to_string()),
        Value::String(value) => json.push_str(&serde_json::to_string(value)?),
        _ => return Err(format!("field {key} is not a scalar").into()),
    }
    Ok(())
}

fn required_str<'a>(value: &'a Value, field: &str) -> TestResult<&'a str> {
    value
        .get(field)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("missing string field {field}").into())
}

fn required_scalar_text(value: &Value, field: &str) -> TestResult<String> {
    match value.get(field) {
        Some(Value::String(value)) => Ok(value.clone()),
        Some(Value::Number(value)) => Ok(value.to_string()),
        _ => Err(format!("missing scalar field {field}").into()),
    }
}

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn property_value<'a>(source: &'a str, key: &str) -> TestResult<&'a str> {
    source
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}

fn root_field(source: &str, field: &str) -> TestResult<String> {
    let value: Value = serde_json::from_str(source)?;
    required_str(&value, field).map(str::to_owned)
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let replaced = source.replacen(old, new, 1);
    if replaced == source {
        return Err(format!("fixture does not contain {label}").into());
    }
    Ok(replaced)
}

fn remove_json_member(source: &str, member_prefix: &str, label: &str) -> TestResult<String> {
    let start = source
        .find(member_prefix)
        .ok_or_else(|| format!("fixture does not contain {label}"))?;
    let value_start = start
        .checked_add(member_prefix.len())
        .and_then(|offset| offset.checked_sub(1))
        .ok_or("member offset overflow")?;
    let end = find_json_value_end(source, value_start)?;
    let mut remove_start = start;
    if source
        .get(..start)
        .is_some_and(|prefix| prefix.ends_with(','))
    {
        remove_start = remove_start
            .checked_sub(1)
            .ok_or("member start underflow")?;
    } else if source
        .get(end..)
        .is_some_and(|suffix| suffix.starts_with(','))
    {
        remove_start = end.checked_add(1).ok_or("member end overflow")?;
        return Ok(format!(
            "{}{}",
            source.get(..start).ok_or("member prefix invalid")?,
            source.get(remove_start..).ok_or("member suffix invalid")?
        ));
    } else {
        return Err("cannot remove final object member without comma".into());
    }
    Ok(format!(
        "{}{}",
        source.get(..remove_start).ok_or("member prefix invalid")?,
        source.get(end..).ok_or("member suffix invalid")?
    ))
}

fn find_json_value_end(source: &str, value_start: usize) -> TestResult<usize> {
    let bytes = source.as_bytes();
    let first = *bytes
        .get(value_start)
        .ok_or("JSON value start is invalid")?;
    if first == b'"' {
        let mut escaped = false;
        let search_start = value_start
            .checked_add(1)
            .ok_or("JSON string start overflow")?;
        for (index, byte) in bytes.iter().copied().enumerate().skip(search_start) {
            if escaped {
                escaped = false;
            } else if byte == b'\\' {
                escaped = true;
            } else if byte == b'"' {
                return index
                    .checked_add(1)
                    .ok_or_else(|| "JSON string end overflow".into());
            }
        }
        return Err("unterminated JSON string".into());
    }
    let mut depth = 0_usize;
    let mut in_string = false;
    let mut escaped = false;
    for (index, byte) in bytes.iter().copied().enumerate().skip(value_start) {
        if in_string {
            if escaped {
                escaped = false;
            } else if byte == b'\\' {
                escaped = true;
            } else if byte == b'"' {
                in_string = false;
            }
            continue;
        }
        match byte {
            b'"' => in_string = true,
            b'{' | b'[' => depth = depth.checked_add(1).ok_or("JSON depth overflow")?,
            b'}' | b']' if depth == 0 => return Ok(index),
            b'}' | b']' => {
                depth = depth.checked_sub(1).ok_or("unbalanced JSON nesting")?;
            }
            b',' if depth == 0 => return Ok(index),
            _ => {}
        }
    }
    if depth == 0 {
        Ok(source.len())
    } else {
        Err("unbalanced JSON value".into())
    }
}

fn flip_hex(value: &str) -> TestResult<String> {
    let mut bytes = value.as_bytes().to_vec();
    let offset = if value.starts_with("sha256:") { 7 } else { 0 };
    let first = bytes.get_mut(offset).ok_or("hash value is empty")?;
    *first = if *first == b'0' { b'1' } else { b'0' };
    Ok(String::from_utf8(bytes)?)
}

struct RollbackFaultStore {
    values: BTreeMap<String, String>,
    put_count: usize,
    fail_put_at: Option<usize>,
    remove_count: usize,
    ignore_rollback_remove_once: bool,
}

impl RollbackFaultStore {
    fn new(values: BTreeMap<String, String>) -> Self {
        Self {
            values,
            put_count: 0,
            fail_put_at: None,
            remove_count: 0,
            ignore_rollback_remove_once: false,
        }
    }
}

impl PublicationTextStoreV1 for RollbackFaultStore {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        Ok(self.values.keys().cloned().collect())
    }

    fn get(&mut self, key: &str) -> Result<Option<String>, String> {
        Ok(self.values.get(key).cloned())
    }

    fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
        self.put_count = self.put_count.saturating_add(1);
        if self.fail_put_at == Some(self.put_count) {
            self.values
                .insert(key.to_owned(), "ambiguous-write".to_owned());
            return Err("injected put failure".to_owned());
        }
        self.values.insert(key.to_owned(), value.to_owned());
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        self.remove_count = self.remove_count.saturating_add(1);
        if self.ignore_rollback_remove_once && self.remove_count == 1 {
            self.ignore_rollback_remove_once = false;
            return Ok(());
        }
        self.values.remove(key);
        Ok(())
    }
}
