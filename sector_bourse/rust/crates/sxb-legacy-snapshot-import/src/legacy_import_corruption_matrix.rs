//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_import_corruption_matrix.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   为旧六域导入器的根、存储条目、MARKET、ACCOUNTS、JOURNAL、HISTORY、参与者上下文、
//!   归档封条、preview/reconstruct 与确认令牌提供统一固定 seed 损坏性质矩阵。
//!
//! 边界与不变量：
//!   仅测试构建存在，只读取仓库冻结向量和内存字节；每类变异固定 128 例，大输入先覆盖
//!   JSON/换行结构边界再补 128 个全长度固定 seed 截断位置。任何 panic、静默接受损坏载荷
//!   或把坏档重建为可确认状态都失败。
//!
//! 失败语义：
//!   失败诊断同时记录目标入口、变异类别、seed、位置、原始/候选长度、候选 SHA-256 与解码
//!   或重建摘要，不连接磁盘、JNI、Java 或游戏生命周期。
//!
//! 已知风险：
//!   每个目标每类 128 次固定 seed 变异不是穷举字节组合；本矩阵不证明真实旧档 I/O、掉电、
//!   生产 PersistentData 接线或实机重载。参与者二进制载荷本身不内嵌外部摘要，独立解码允许
//!   规范变换为另一份有效上下文；其外层 MARKET 摘要绑定由嵌入式矩阵单独拒绝。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use crate::confirmation::{LegacyConfirmationErrorCode, LegacyConfirmationToken};
use crate::encoding::hash_text;
use crate::json::{parse_object, JsonValue};
use crate::legacy_accounts_codec::{decode_accounts, encode_referenced_orders_payload};
use crate::legacy_journal_codec::decode_journal_v3_plus;
use crate::legacy_json::{required_string, LegacyLedgerIndex};
use crate::legacy_live_runtime::{
    decode_legacy_live_cash_stock_snapshot, decode_legacy_live_quotes_array_json,
};
use crate::legacy_market_codec::{decode_market, DecodedMarket};
use crate::model::{LegacyDomain, LegacyImportStatus, LegacySnapshotInput, LegacyStorageEntry};
use crate::{
    confirm, decode_legacy_participant_market_context, preview, reconstruct,
    LegacyReconstructionStatus,
};
use flate2::write::DeflateEncoder;
use flate2::Compression;
use sha2::{Digest, Sha256};
use std::any::Any;
use std::collections::BTreeSet;
use std::io::Write as _;
use std::panic::{catch_unwind, AssertUnwindSafe};
use sxb_corporate::{
    encode_dividend_runtime_snapshot, CompaniesStatePartV1, CorporateStatePartV1,
    DividendRuntimeOwnerV1,
};
use sxb_funds::{
    encode_fund_book, encode_fund_runtime_snapshot, FundBookV1, FundCalendarPolicyV1,
    FundDefinitionV1, FundFeePolicyV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
};
use sxb_orders::{
    InMemoryOrderOwner, OrderFillPolicy, OrderSubmissionCommandV1, OrderV2,
    RuntimeCashOrderSnapshotV1, RuntimeOrderSubmissionEvidenceV1, TimeInForce,
};
use sxb_products::{encode_commodity_quotes, CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1};
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_statestore::{encode_accounts_part, AccountsPartV1};
use sxb_types::{GenerationId, Money};

type TestResult = Result<(), Box<dyn std::error::Error>>;
type MatrixResult<T> = Result<T, String>;

const BASE_SEED: u64 = 0x5750_325f_4c45_4741;
const CASES_PER_OPERATION: usize = 128;
const FULL_TRUNCATION_LIMIT: usize = 4_096;
const TRUNCATION_STREAM: u64 = 0x5452_554e_4341_5445;
const BIT_FLIP_STREAM: u64 = 0x4249_5446_4c49_5053;
const REPLACE_STREAM: u64 = 0x5245_504c_4143_4531;
const INSERT_STREAM: u64 = 0x494e_5345_5254_3031;
const DELETE_STREAM: u64 = 0x4445_4c45_5445_3031;
const MUTATION_ASCII: &[u8] = b"\"\\{}[]:,01x \t\n\0";

const GENERATION: &str = "0000000001";

const ROOT_V2: &str = include_str!("../tests/vectors/primary-root-v2.json");
const ROOT_V1: &str = include_str!("../tests/vectors/old-root-v1.json");
const MARKET_V2: &str = include_str!("../tests/vectors/market-v2.json");
const MARKET_V2_SINGLE: &str = include_str!("../tests/vectors/market-v2-single.json");
const MARKET_V4: &str = include_str!("../tests/vectors/market-v4.json");
const MARKET_V4_SINGLE: &str = include_str!("../tests/vectors/market-v4-single.json");
const MARKET_V5: &str = include_str!("../tests/vectors/market-v5.json");
const MARKET_V2_PARTICIPANT_CONTEXT: &str =
    include_str!("../tests/vectors/market-v2-single-participant-context.json");
const MARKET_V5_PARTICIPANT_CONTEXT: &str =
    include_str!("../tests/vectors/market-v5-participant-context.json");
const MARKET_V5_COMPACTED_PARTICIPANT_CONTEXT: &str =
    include_str!("../tests/vectors/market-v5-compacted-participant-context.json");
const ACCOUNTS_V2: &str = include_str!("../tests/vectors/accounts-v2.json");
const JOURNAL_V3: &str = include_str!("../tests/vectors/journal-v3.json");
const JOURNAL_V4: &str = include_str!("../tests/vectors/journal-v4.json");
const JOURNAL_V5: &str = include_str!("../tests/vectors/journal-v5.json");

const COMPANIES: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const LIVE_SNAPSHOT: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");
const PRODUCT_CATALOG: &str = include_str!("../../../fixtures/abi/empty-product-catalog-v2.json");
const PRODUCT_QUOTES: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-quotes-v1.json");
const HISTORY_STAGE1: &str = include_str!("../../../fixtures/statestore/history-legacy-v1.json");

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum CorruptionPolicy {
    StrictReject,
    // 仅用于本身不含外部摘要、但会校验精确规范重编码的参与者上下文载荷。
    AllowCanonicalTransform,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum MutationKind {
    BitFlip,
    Replace,
    Insert,
    Delete,
}

impl MutationKind {
    const fn label(self) -> &'static str {
        match self {
            Self::BitFlip => "bit-flip",
            Self::Replace => "replace",
            Self::Insert => "insert",
            Self::Delete => "delete",
        }
    }

    const fn stream_seed(self) -> u64 {
        match self {
            Self::BitFlip => BIT_FLIP_STREAM,
            Self::Replace => REPLACE_STREAM,
            Self::Insert => INSERT_STREAM,
            Self::Delete => DELETE_STREAM,
        }
    }
}

const MUTATION_KINDS: [MutationKind; 4] = [
    MutationKind::BitFlip,
    MutationKind::Replace,
    MutationKind::Insert,
    MutationKind::Delete,
];

#[derive(Clone, Copy)]
struct MutationDetail {
    position: usize,
    bit: Option<u8>,
    replacement: Option<u8>,
    removed: Option<u8>,
}

struct MutationContext {
    target: &'static str,
    category: &'static str,
    case_index: usize,
    seed: u64,
    original_len: usize,
    detail: MutationDetail,
}

impl MutationContext {
    fn error(&self, candidate: &[u8], diagnostic: impl AsRef<str>) -> String {
        format!(
            "旧档损坏性质失败 target={} category={} case={}/{} seed={:#018x} position={} \
             original_len={} candidate_len={} bit={:?} replacement={:?} removed={:?} \
             candidate_sha256={} diagnostic={}",
            self.target,
            self.category,
            self.case_index,
            CASES_PER_OPERATION,
            self.seed,
            self.detail.position,
            self.original_len,
            candidate.len(),
            self.detail.bit,
            self.detail.replacement,
            self.detail.removed,
            sha256_hex(candidate),
            diagnostic.as_ref()
        )
    }
}

#[derive(Clone, Debug)]
struct MatrixStats {
    target: &'static str,
    input_len: usize,
    truncations: usize,
    bit_flips: usize,
    replacements: usize,
    insertions: usize,
    deletions: usize,
    fixed_field_samples: usize,
    accepted_candidates: usize,
}

impl MatrixStats {
    fn new(target: &'static str, input_len: usize) -> Self {
        Self {
            target,
            input_len,
            truncations: 0,
            bit_flips: 0,
            replacements: 0,
            insertions: 0,
            deletions: 0,
            fixed_field_samples: 0,
            accepted_candidates: 0,
        }
    }

    fn total(&self) -> usize {
        self.truncations
            .saturating_add(self.bit_flips)
            .saturating_add(self.replacements)
            .saturating_add(self.insertions)
            .saturating_add(self.deletions)
            .saturating_add(self.fixed_field_samples)
    }

    fn record_mutation(&mut self, kind: MutationKind) {
        match kind {
            MutationKind::BitFlip => {
                self.bit_flips = self.bit_flips.saturating_add(1);
            }
            MutationKind::Replace => {
                self.replacements = self.replacements.saturating_add(1);
            }
            MutationKind::Insert => {
                self.insertions = self.insertions.saturating_add(1);
            }
            MutationKind::Delete => {
                self.deletions = self.deletions.saturating_add(1);
            }
        }
    }
}

struct FixedSeedRng {
    state: u64,
}

impl FixedSeedRng {
    const fn new(seed: u64) -> Self {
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
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let remainder = match self.next_u64().checked_rem(divisor) {
            Some(value) => value,
            None => return 0,
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

enum DecodeObservation {
    Accepted(String),
    Rejected(String),
    Panicked(String),
}

#[test]
fn root_envelopes_fixed_seed_corruption_matrix() -> TestResult {
    for (target, source, seed_name) in [
        ("root_v1", trim(ROOT_V1), "root_v1"),
        ("root_v2", trim(ROOT_V2), "root_v2"),
    ] {
        let stats = run_string_corruption_matrix(
            target,
            source,
            seed_for(seed_name),
            decode_root_signature,
            CorruptionPolicy::StrictReject,
        )?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn market_codecs_fixed_seed_corruption_matrix() -> TestResult {
    let ledger_snapshot =
        crate::legacy_accounts_codec::extract_accounts_ledger(trim(ACCOUNTS_V2), 2)
            .ok_or("ACCOUNTS_V2 缺少可用账本索引")?;
    let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
    let generation = GenerationId::parse(GENERATION)?;
    let market_v2_hash = object_string_hash(trim(MARKET_V2), "portfolio_hash")?;
    let market_v4_hash = object_string_hash(trim(MARKET_V4), "portfolio_hash")?;
    let market_v3 = compact_envelope(
        trim(MARKET_V2),
        3,
        "portfolio_hash",
        &market_v2_hash,
        CompactCodec::Sxbz1,
    )?;
    let market_v3_sxbl1 = compact_envelope(
        trim(MARKET_V2),
        3,
        "portfolio_hash",
        &market_v2_hash,
        CompactCodec::Sxbl1,
    )?;
    let market_v4_compact = compact_envelope(
        trim(MARKET_V4),
        4,
        "portfolio_hash",
        &market_v4_hash,
        CompactCodec::Sxbz1,
    )?;
    let targets: [(&'static str, String, u32); 11] = [
        ("market_v2_portfolio", trim(MARKET_V2).to_owned(), 2),
        ("market_v2_single", trim(MARKET_V2_SINGLE).to_owned(), 2),
        (
            "market_v2_participant_single",
            trim(MARKET_V2_PARTICIPANT_CONTEXT).to_owned(),
            2,
        ),
        ("market_v3_compact_sxbz1", market_v3, 3),
        ("market_v3_compact_sxbl1", market_v3_sxbl1, 3),
        ("market_v4_portfolio", trim(MARKET_V4).to_owned(), 4),
        ("market_v4_single", trim(MARKET_V4_SINGLE).to_owned(), 4),
        ("market_v4_compact_sxbz1", market_v4_compact, 4),
        ("market_v5_sealed", trim(MARKET_V5).to_owned(), 5),
        (
            "market_v5_participant",
            trim(MARKET_V5_PARTICIPANT_CONTEXT).to_owned(),
            5,
        ),
        (
            "market_v5_compacted_participant",
            trim(MARKET_V5_COMPACTED_PARTICIPANT_CONTEXT).to_owned(),
            5,
        ),
    ];
    for (target, source, version) in targets {
        let stats = run_string_corruption_matrix(
            target,
            &source,
            seed_for(target),
            |candidate| decode_market_signature(candidate, version, &ledger, generation),
            CorruptionPolicy::StrictReject,
        )?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn accounts_codecs_fixed_seed_corruption_matrix() -> TestResult {
    let accounts_v2 = trim(ACCOUNTS_V2).to_owned();
    let accounts_state_hash = object_string_hash(&accounts_v2, "state_hash")?;
    let accounts_v3 = compact_envelope(
        &accounts_v2,
        3,
        "state_hash",
        &accounts_state_hash,
        CompactCodec::Sxbz1,
    )?;
    let accounts_v2_order_v6 = build_accounts_with_order_v6()?;
    let accounts_v6_hash = object_string_hash(&accounts_v2_order_v6, "state_hash")?;
    let accounts_v3_order_v6 = compact_envelope(
        &accounts_v2_order_v6,
        3,
        "state_hash",
        &accounts_v6_hash,
        CompactCodec::Sxbz1,
    )?;
    let targets: [(&'static str, String, u32); 4] = [
        ("accounts_v2_order_v5", accounts_v2, 2),
        ("accounts_v3_compact_order_v5", accounts_v3, 3),
        ("accounts_v2_order_v6", accounts_v2_order_v6, 2),
        ("accounts_v3_compact_order_v6", accounts_v3_order_v6, 3),
    ];
    for (target, source, version) in targets {
        let stats = run_string_corruption_matrix(
            target,
            &source,
            seed_for(target),
            |candidate| decode_accounts_signature(candidate, version),
            CorruptionPolicy::StrictReject,
        )?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn journal_codecs_fixed_seed_corruption_matrix() -> TestResult {
    for (target, source, version) in [
        ("journal_v3", trim(JOURNAL_V3), 3_u32),
        ("journal_v4", trim(JOURNAL_V4), 4),
        ("journal_v5", trim(JOURNAL_V5), 5),
    ] {
        let stats = run_string_corruption_matrix(
            target,
            source,
            seed_for(target),
            |candidate| decode_journal_signature(candidate, version),
            CorruptionPolicy::StrictReject,
        )?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn participant_context_and_sealed_members_corruption_matrix() -> TestResult {
    let ledger_snapshot =
        crate::legacy_accounts_codec::extract_accounts_ledger(trim(ACCOUNTS_V2), 2)
            .ok_or("ACCOUNTS_V2 缺少可用账本索引")?;
    let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
    let generation = GenerationId::parse(GENERATION)?;

    let participant_payload = extract_participant_payload(trim(MARKET_V2_PARTICIPANT_CONTEXT))?;
    // 独立载荷只要求规范可重编码；紧邻的嵌入式矩阵证明外层 state_hash 拒绝任何上下文变化。
    let participant_stats = run_string_corruption_matrix(
        "participant_context_payload",
        &participant_payload,
        seed_for("participant_context_payload"),
        |candidate| {
            decode_legacy_participant_market_context(candidate)
                .map(|value| value.context_hash().to_owned())
                .map_err(|error| error.to_string())
        },
        CorruptionPolicy::AllowCanonicalTransform,
    )?;
    report_stats(&participant_stats);

    let participant_market = trim(MARKET_V2_PARTICIPANT_CONTEXT);
    let participant_embedded_stats = run_string_corruption_matrix(
        "participant_context_embedded_market_v2",
        &participant_payload,
        seed_for("participant_context_embedded_market_v2"),
        |candidate| {
            let mutated = replace_once(participant_market, &participant_payload, candidate)?;
            decode_market_signature(&mutated, 2, &ledger, generation)
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&participant_embedded_stats);

    let (archive_source, seal_source) = market_v5_sealed_slices()?;
    let market_v5 = trim(MARKET_V5);
    let archive_stats = run_string_corruption_matrix(
        "sealed_archive_embedded_market_v5",
        &archive_source,
        seed_for("sealed_archive_embedded_market_v5"),
        |candidate| {
            let mutated = replace_once(market_v5, &archive_source, candidate)?;
            decode_market_signature(&mutated, 5, &ledger, generation)
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&archive_stats);

    let seal_stats = run_string_corruption_matrix(
        "sealed_record_embedded_market_v5",
        &seal_source,
        seed_for("sealed_record_embedded_market_v5"),
        |candidate| {
            let mutated = replace_once(market_v5, &seal_source, candidate)?;
            decode_market_signature(&mutated, 5, &ledger, generation)
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&seal_stats);
    Ok(())
}

#[test]
fn history_wrappers_and_payloads_fixed_seed_corruption_matrix() -> TestResult {
    let live = trim(LIVE_SNAPSHOT);
    let live_stats = run_string_corruption_matrix(
        "history_live_runtime_payload",
        live,
        seed_for("history_live_runtime_payload"),
        decode_legacy_live_signature,
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&live_stats);

    let quotes_fixture = trim(PRODUCT_QUOTES);
    let legacy_quotes_stats = run_string_corruption_matrix(
        "history_legacy_quote_array",
        quotes_fixture,
        seed_for("history_legacy_quote_array"),
        |candidate| {
            decode_legacy_live_quotes_array_json(candidate).map(|quotes| quotes.len().to_string())
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&legacy_quotes_stats);

    let catalog = trim(PRODUCT_CATALOG);
    let quotes = encode_commodity_quotes(&CommodityQuoteSnapshotV1::new(
        CommodityQuoteRegistryV1::empty()?,
    ))?;
    let fund_book = encode_fund_book(&FundBookV1::empty()?)?;
    let fund_runtime = fund_runtime_payload()?;
    let dividend = encode_dividend_runtime_snapshot(&DividendRuntimeOwnerV1::new(
        "history-corruption-dividend-v1".to_owned(),
    )?)?;
    let generation = GenerationId::parse(GENERATION)?;
    let cases: [(u32, &'static str, Vec<&str>); 6] = [
        (1, "history_wrapper_v1", vec![live]),
        (2, "history_wrapper_v2", vec![live, catalog]),
        (
            3,
            "history_wrapper_v3",
            vec![live, catalog, quotes.as_str()],
        ),
        (
            4,
            "history_wrapper_v4",
            vec![live, catalog, quotes.as_str(), fund_book.as_str()],
        ),
        (
            5,
            "history_wrapper_v5",
            vec![live, catalog, quotes.as_str(), fund_runtime.as_str()],
        ),
        (
            6,
            "history_wrapper_v6",
            vec![live, catalog, quotes.as_str(), "none", dividend.as_str()],
        ),
    ];
    for (version, target, payloads) in cases {
        let wrapper = history_wrapper_from_payloads(version, &payloads);
        let stats = run_string_corruption_matrix(
            target,
            &wrapper,
            seed_for(target),
            |candidate| decode_history_wrapper_signature(candidate, version, generation),
            CorruptionPolicy::StrictReject,
        )?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn storage_entries_preview_reconstruct_corruption_matrix() -> TestResult {
    let baseline = valid_full_input()?;
    let baseline_clone = baseline.clone();
    let first_preview = preview(&baseline);
    let second_preview = preview(&baseline);
    assert_eq!(first_preview, second_preview);
    assert_eq!(baseline, baseline_clone);
    assert_eq!(
        first_preview.status(),
        LegacyImportStatus::NeedsConfirmation
    );
    let reconstructed = reconstruct(&baseline);
    assert_eq!(
        reconstructed.status(),
        LegacyReconstructionStatus::ReadyForConfirmation,
        "{:?}",
        reconstructed.gaps()
    );
    let baseline_token = LegacyConfirmationToken::from_preview(&first_preview)?;
    let handoff = confirm(&baseline, &baseline_token)?;
    assert_eq!(handoff.confirmation_token(), &baseline_token);
    assert_eq!(handoff.evidence_sha256(), baseline_token.evidence_sha256());

    let targets: [(&'static str, usize, EntryField); 14] = [
        ("storage.key.root", 0, EntryField::Key),
        ("storage.value.root", 0, EntryField::Value),
        ("storage.key.market", 1, EntryField::Key),
        ("storage.value.market", 1, EntryField::Value),
        ("storage.key.accounts", 2, EntryField::Key),
        ("storage.value.accounts", 2, EntryField::Value),
        ("storage.key.companies", 3, EntryField::Key),
        ("storage.value.companies", 3, EntryField::Value),
        ("storage.key.corporate", 4, EntryField::Key),
        ("storage.value.corporate", 4, EntryField::Value),
        ("storage.key.history", 5, EntryField::Key),
        ("storage.value.history", 5, EntryField::Value),
        ("storage.key.journal", 6, EntryField::Key),
        ("storage.value.journal", 6, EntryField::Value),
    ];
    for (target, entry_index, field) in targets {
        let entry = baseline
            .entries()
            .get(entry_index)
            .ok_or_else(|| format!("missing baseline entry index {entry_index}"))?;
        let bytes = match field {
            EntryField::Key => entry.key_bytes(),
            EntryField::Value => entry.value_bytes(),
        };
        let stats =
            run_raw_corruption_matrix(target, bytes, seed_for(target), |candidate, ctx| {
                let mutated = replace_storage_component(&baseline, entry_index, field, candidate)
                    .map_err(|detail| ctx.error(candidate, detail))?;
                validate_corrupted_storage_input(&mutated, candidate, ctx)
            })?;
        report_stats(&stats);
    }
    Ok(())
}

#[test]
fn confirmation_token_field_binding_corruption_matrix() -> TestResult {
    let baseline = valid_full_input()?;
    let baseline_preview = preview(&baseline);
    let baseline_token = LegacyConfirmationToken::from_preview(&baseline_preview)?;
    let repeated_token = LegacyConfirmationToken::from_preview(&baseline_preview)?;
    assert_eq!(baseline_token, repeated_token);
    let handoff = confirm(&baseline, &baseline_token)?;
    assert_eq!(handoff.confirmation_token(), &baseline_token);
    assert_eq!(handoff.evidence_sha256(), baseline_token.evidence_sha256());
    assert_eq!(
        handoff.handoff_sha256(),
        confirm(&baseline, &baseline_token)?.handoff_sha256()
    );

    let evidence_signature = baseline_token.evidence_sha256().to_owned();
    let token_signature = baseline_token.token_sha256().to_owned();
    let evidence_stats = run_string_corruption_matrix(
        "confirmation_token.evidence_sha256",
        &evidence_signature,
        seed_for("confirmation_token.evidence_sha256"),
        |candidate| {
            let token = LegacyConfirmationToken::test_from_fields(
                baseline_token.schema_version(),
                candidate.to_owned(),
                token_signature.clone(),
            );
            confirm_token_candidate(&baseline, &token)
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&evidence_stats);

    let token_signature_stats = run_string_corruption_matrix(
        "confirmation_token.token_sha256",
        &token_signature,
        seed_for("confirmation_token.token_sha256"),
        |candidate| {
            let token = LegacyConfirmationToken::test_from_fields(
                baseline_token.schema_version(),
                evidence_signature.clone(),
                candidate.to_owned(),
            );
            confirm_token_candidate(&baseline, &token)
        },
        CorruptionPolicy::StrictReject,
    )?;
    report_stats(&token_signature_stats);

    let schema_stats = confirmation_token_schema_field_matrix(&baseline, &baseline_token)?;
    report_stats(&schema_stats);
    Ok(())
}

fn run_string_corruption_matrix<D>(
    target: &'static str,
    baseline: &str,
    seed: u64,
    decode: D,
    policy: CorruptionPolicy,
) -> MatrixResult<MatrixStats>
where
    D: Fn(&str) -> Result<String, String>,
{
    if baseline.is_empty() {
        return Err(format!("{target}: baseline is empty"));
    }
    if !baseline.is_ascii() {
        return Err(format!(
            "{target}: baseline must be ASCII for byte-aligned mutations"
        ));
    }
    let baseline_signature = match observe_decode(baseline, &decode) {
        DecodeObservation::Accepted(signature) => signature,
        DecodeObservation::Rejected(reason) => {
            return Err(format!(
                "target={target} seed={seed:#018x} original_len={} baseline rejected: {reason}",
                baseline.len()
            ));
        }
        DecodeObservation::Panicked(message) => {
            return Err(format!(
                "target={target} seed={seed:#018x} original_len={} baseline panicked: {message}",
                baseline.len()
            ));
        }
    };

    let mut stats = MatrixStats::new(target, baseline.len());
    for position in truncation_positions(baseline.as_bytes(), seed) {
        let candidate = baseline
            .get(..position)
            .ok_or_else(|| format!("{target}: truncation offset {position} escaped UTF-8"))?;
        let context = MutationContext {
            target,
            category: "truncate",
            case_index: position,
            seed,
            original_len: baseline.len(),
            detail: MutationDetail {
                position,
                bit: None,
                replacement: None,
                removed: None,
            },
        };
        let accepted = check_string_candidate(
            candidate,
            baseline,
            &baseline_signature,
            &decode,
            policy,
            &context,
        )?;
        stats.truncations = stats.truncations.saturating_add(1);
        if accepted {
            stats.accepted_candidates = stats.accepted_candidates.saturating_add(1);
        }
    }

    for kind in MUTATION_KINDS {
        let operation_seed = seed ^ kind.stream_seed();
        let mut rng = FixedSeedRng::new(operation_seed);
        for case_index in 0..CASES_PER_OPERATION {
            let mut bytes = baseline.as_bytes().to_vec();
            let detail = mutate_once(&mut bytes, kind, &mut rng, true)?;
            let candidate = String::from_utf8(bytes).map_err(|error| {
                format!("{target}: ASCII mutation became invalid UTF-8: {error}")
            })?;
            if candidate == baseline {
                return Err(format!(
                    "{target}: {} case {case_index} did not change baseline",
                    kind.label()
                ));
            }
            let context = MutationContext {
                target,
                category: kind.label(),
                case_index,
                seed: operation_seed,
                original_len: baseline.len(),
                detail,
            };
            let accepted = check_string_candidate(
                &candidate,
                baseline,
                &baseline_signature,
                &decode,
                policy,
                &context,
            )?;
            stats.record_mutation(kind);
            if accepted {
                stats.accepted_candidates = stats.accepted_candidates.saturating_add(1);
            }
        }
    }
    Ok(stats)
}

fn run_raw_corruption_matrix<F>(
    target: &'static str,
    baseline: &[u8],
    seed: u64,
    validate: F,
) -> MatrixResult<MatrixStats>
where
    F: Fn(&[u8], &MutationContext) -> MatrixResult<()>,
{
    if baseline.is_empty() {
        return Err(format!("{target}: baseline bytes are empty"));
    }
    let mut stats = MatrixStats::new(target, baseline.len());
    for position in truncation_positions(baseline, seed) {
        let candidate = baseline
            .get(..position)
            .ok_or_else(|| format!("{target}: byte truncation offset escaped"))?;
        let context = MutationContext {
            target,
            category: "truncate",
            case_index: position,
            seed,
            original_len: baseline.len(),
            detail: MutationDetail {
                position,
                bit: None,
                replacement: None,
                removed: None,
            },
        };
        validate(candidate, &context)?;
        stats.truncations = stats.truncations.saturating_add(1);
    }
    for kind in MUTATION_KINDS {
        let operation_seed = seed ^ kind.stream_seed();
        let mut rng = FixedSeedRng::new(operation_seed);
        for case_index in 0..CASES_PER_OPERATION {
            let mut bytes = baseline.to_vec();
            let detail = mutate_once(&mut bytes, kind, &mut rng, false)?;
            if bytes == baseline {
                return Err(format!(
                    "{target}: {} case {case_index} did not change baseline bytes",
                    kind.label()
                ));
            }
            let context = MutationContext {
                target,
                category: kind.label(),
                case_index,
                seed: operation_seed,
                original_len: baseline.len(),
                detail,
            };
            validate(&bytes, &context)?;
            stats.record_mutation(kind);
        }
    }
    Ok(stats)
}

fn check_string_candidate<D>(
    candidate: &str,
    baseline: &str,
    baseline_signature: &str,
    decode: &D,
    policy: CorruptionPolicy,
    context: &MutationContext,
) -> MatrixResult<bool>
where
    D: Fn(&str) -> Result<String, String>,
{
    if candidate == baseline {
        return Err(context.error(candidate.as_bytes(), "mutation equals baseline"));
    }
    match observe_decode(candidate, decode) {
        DecodeObservation::Rejected(_) => Ok(false),
        DecodeObservation::Panicked(message) => {
            Err(context.error(candidate.as_bytes(), format!("decoder panicked: {message}")))
        }
        DecodeObservation::Accepted(signature) => match policy {
            CorruptionPolicy::StrictReject => Err(context.error(
                candidate.as_bytes(),
                format!(
                    "corrupted input was accepted; accepted_signature_sha256={}",
                    sha256_hex(signature.as_bytes())
                ),
            )),
            CorruptionPolicy::AllowCanonicalTransform if signature != baseline_signature => {
                Ok(true)
            }
            CorruptionPolicy::AllowCanonicalTransform => Err(context.error(
                candidate.as_bytes(),
                "canonical transform preserved the baseline semantic hash",
            )),
        },
    }
}

fn observe_decode<D>(source: &str, decode: &D) -> DecodeObservation
where
    D: Fn(&str) -> Result<String, String>,
{
    match catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(signature)) => DecodeObservation::Accepted(signature),
        Ok(Err(reason)) => DecodeObservation::Rejected(reason),
        Err(payload) => DecodeObservation::Panicked(panic_message(payload)),
    }
}

fn mutate_once(
    bytes: &mut Vec<u8>,
    kind: MutationKind,
    rng: &mut FixedSeedRng,
    ascii_only: bool,
) -> MatrixResult<MutationDetail> {
    if bytes.is_empty() {
        return Err("cannot mutate empty byte sequence".to_owned());
    }
    match kind {
        MutationKind::BitFlip => {
            let position = rng.bounded(bytes.len());
            let bit = u8::try_from(rng.bounded(7)).map_err(|error| error.to_string())?;
            let mask = 1_u8
                .checked_shl(u32::from(bit))
                .ok_or("bit-flip mask escaped u8")?;
            let target = bytes
                .get_mut(position)
                .ok_or("bit-flip position escaped candidate")?;
            *target ^= mask;
            Ok(MutationDetail {
                position,
                bit: Some(bit),
                replacement: None,
                removed: None,
            })
        }
        MutationKind::Replace => {
            let position = rng.bounded(bytes.len());
            let original = *bytes
                .get(position)
                .ok_or("replace position escaped candidate")?;
            let replacement = if ascii_only {
                next_ascii_replacement(rng, original)
            } else {
                next_raw_replacement(rng, original)
            };
            let target = bytes
                .get_mut(position)
                .ok_or("replace position escaped candidate")?;
            *target = replacement;
            Ok(MutationDetail {
                position,
                bit: None,
                replacement: Some(replacement),
                removed: Some(original),
            })
        }
        MutationKind::Insert => {
            let position = rng.bounded(bytes.len().saturating_add(1));
            let replacement = if ascii_only {
                next_ascii_replacement(rng, 0xff)
            } else {
                next_raw_replacement(rng, 0xff)
            };
            bytes.insert(position, replacement);
            Ok(MutationDetail {
                position,
                bit: None,
                replacement: Some(replacement),
                removed: None,
            })
        }
        MutationKind::Delete => {
            let position = rng.bounded(bytes.len());
            let removed = bytes.remove(position);
            Ok(MutationDetail {
                position,
                bit: None,
                replacement: None,
                removed: Some(removed),
            })
        }
    }
}

fn next_ascii_replacement(rng: &mut FixedSeedRng, original: u8) -> u8 {
    let chosen = MUTATION_ASCII
        .get(rng.bounded(MUTATION_ASCII.len()))
        .copied()
        .unwrap_or(b'?');
    if chosen != original {
        return chosen;
    }
    MUTATION_ASCII
        .iter()
        .copied()
        .find(|candidate| *candidate != original)
        .unwrap_or(b'?')
}

fn next_raw_replacement(rng: &mut FixedSeedRng, original: u8) -> u8 {
    let chosen = u8::try_from(rng.next_u64() & 0xff).unwrap_or(0);
    if chosen != original {
        chosen
    } else {
        chosen.wrapping_add(1)
    }
}

fn truncation_positions(source: &[u8], seed: u64) -> Vec<usize> {
    let length = source.len();
    if length <= FULL_TRUNCATION_LIMIT {
        let mut positions: Vec<usize> = (0..length).collect();
        let mut rng = FixedSeedRng::new(seed ^ TRUNCATION_STREAM);
        // 短输入已穷举全部位置；不足 128 次时以固定 seed 重复采样补足每类试验下限。
        while positions.len() < CASES_PER_OPERATION {
            positions.push(rng.bounded(length));
        }
        return positions;
    }
    let mut positions = BTreeSet::new();
    if let Ok(text) = std::str::from_utf8(source) {
        for position in structural_boundaries(text) {
            if position < length {
                positions.insert(position);
            }
        }
    }
    let mut rng = FixedSeedRng::new(seed ^ TRUNCATION_STREAM);
    for _ in 0..CASES_PER_OPERATION {
        positions.insert(rng.bounded(length));
    }
    positions.into_iter().collect()
}

fn structural_boundaries(source: &str) -> Vec<usize> {
    let mut boundaries = BTreeSet::new();
    let trimmed = source.trim_start_matches([' ', '\t', '\n', '\r']);
    if !trimmed.starts_with('{') && !trimmed.starts_with('[') {
        for (index, byte) in source.bytes().enumerate() {
            if matches!(byte, b'\n' | b'\r') {
                boundaries.insert(index);
                let next = index.saturating_add(1);
                if next < source.len() {
                    boundaries.insert(next);
                }
            }
        }
        return boundaries.into_iter().collect();
    }
    let mut depth = 0_usize;
    let mut in_string = false;
    let mut escaped = false;
    for (index, byte) in source.bytes().enumerate() {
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
            b'{' | b'[' => {
                if depth <= 1 {
                    boundaries.insert(index);
                    let next = index.saturating_add(1);
                    if next < source.len() {
                        boundaries.insert(next);
                    }
                }
                depth = depth.saturating_add(1);
            }
            b'}' | b']' => {
                depth = depth.saturating_sub(1);
                if depth <= 1 {
                    boundaries.insert(index);
                    let next = index.saturating_add(1);
                    if next < source.len() {
                        boundaries.insert(next);
                    }
                }
            }
            b',' | b':' if depth <= 1 => {
                boundaries.insert(index);
                let next = index.saturating_add(1);
                if next < source.len() {
                    boundaries.insert(next);
                }
            }
            _ => {}
        }
    }
    boundaries.into_iter().collect()
}

fn decode_root_signature(source: &str) -> Result<String, String> {
    let outcome = crate::root::parse_root(source);
    match outcome.root {
        Some(root) if outcome.issues.is_empty() => Ok(format!("{root:?}")),
        _ => Err(format!("root rejected: {:?}", outcome.issues)),
    }
}

fn decode_market_signature(
    source: &str,
    version: u32,
    ledger: &LegacyLedgerIndex,
    generation: GenerationId,
) -> Result<String, String> {
    let decoded =
        decode_market(source, version, generation, ledger).map_err(|error| format!("{error:?}"))?;
    match decoded {
        DecodedMarket::Full {
            portfolio,
            normalized_output,
        } => Ok(format!(
            "{}:{}",
            portfolio.state_hash(),
            sha256_hex(normalized_output.as_bytes())
        )),
        DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        } => Ok(format!(
            "{}:{}",
            portfolio.state_hash(),
            sha256_hex(normalized_output.as_bytes())
        )),
        DecodedMarket::Sealed {
            portfolio,
            normalized_output,
        } => Ok(format!(
            "{}:{}",
            portfolio.state_hash(),
            sha256_hex(normalized_output.as_bytes())
        )),
    }
}

fn decode_accounts_signature(source: &str, version: u32) -> Result<String, String> {
    let decoded = decode_accounts(source, version).map_err(|error| format!("{error:?}"))?;
    Ok(format!(
        "{}:{}",
        decoded.part.state_hash(),
        sha256_hex(decoded.normalized_output.as_bytes())
    ))
}

fn decode_journal_signature(source: &str, version: u32) -> Result<String, String> {
    // 生产顺序先由域解析器核对摘要，再由重建器核对固定顺序、枚举与精确规范文本。
    let outcome = crate::domain::parse_domain(LegacyDomain::Journal, source, "$.domains.journal");
    if outcome.version != Some(version) {
        return Err(format!(
            "journal outer parser recognized version {:?} instead of {version}",
            outcome.version
        ));
    }
    if !outcome.issues.is_empty() {
        return Err(format!(
            "journal outer parser rejected: {:?}",
            outcome.issues
        ));
    }
    let decoded = decode_journal_v3_plus(source, version)?;
    Ok(format!(
        "{}:{}:{}",
        decoded.version,
        decoded.journal_snapshot_hash,
        sha256_hex(decoded.normalized_output.as_bytes())
    ))
}

fn decode_legacy_live_signature(source: &str) -> Result<String, String> {
    let summary = decode_legacy_live_cash_stock_snapshot(source)?;
    Ok(format!(
        "v{}:{}:{}:{}",
        summary.schema_version(),
        summary.state_hash(),
        summary.quote_count(),
        summary.normalized_encoding_matches()
    ))
}

fn decode_history_wrapper_signature(
    source: &str,
    version: u32,
    generation: GenerationId,
) -> Result<String, String> {
    let history = crate::reconstruction::reconstruct_history_for_test(source, version, generation);
    if !history.is_complete() {
        let gap = history
            .gap()
            .map(|value| format!("{:?}", value.code()))
            .unwrap_or_else(|| "UNKNOWN".to_owned());
        return Err(format!("history wrapper gap={gap}"));
    }
    match history.normalized_output() {
        Some(output) => Ok(format!("v{version}:{}", sha256_hex(output.as_bytes()))),
        None => Err("history wrapper complete without normalized output".to_owned()),
    }
}

fn confirm_token_candidate(
    valid_input: &LegacySnapshotInput,
    token: &LegacyConfirmationToken,
) -> Result<String, String> {
    match confirm(valid_input, token) {
        Ok(handoff) => Ok(handoff.handoff_sha256().to_owned()),
        Err(error) if error.code() == LegacyConfirmationErrorCode::ConfirmationTokenMismatch => {
            Err("CONFIRMATION_TOKEN_MISMATCH".to_owned())
        }
        Err(error) => Ok(format!("unexpected_error_code={:?}", error.code())),
    }
}

fn confirmation_token_schema_field_matrix(
    baseline: &LegacySnapshotInput,
    baseline_token: &LegacyConfirmationToken,
) -> MatrixResult<MatrixStats> {
    let target = "confirmation_token.schema_version";
    let seed = seed_for(target);
    let mut rng = FixedSeedRng::new(seed);
    let mut stats = MatrixStats::new(target, 4);
    for case_index in 0..CASES_PER_OPERATION {
        let low = u32::try_from(rng.next_u64() & u64::from(u32::MAX))
            .map_err(|error| format!("{target}: schema sample overflowed: {error}"))?;
        let schema_version = if low == 1 { 0 } else { low };
        let token = LegacyConfirmationToken::test_from_fields(
            schema_version,
            baseline_token.evidence_sha256().to_owned(),
            baseline_token.token_sha256().to_owned(),
        );
        let context = MutationContext {
            target,
            category: "fixed-u32",
            case_index,
            seed,
            original_len: 4,
            detail: MutationDetail {
                position: 0,
                bit: None,
                replacement: Some(u8::try_from(low & 0xff).unwrap_or(0)),
                removed: None,
            },
        };
        match catch_unwind(AssertUnwindSafe(|| confirm(baseline, &token))) {
            Ok(Ok(_)) => {
                return Err(context.error(
                    &schema_version.to_le_bytes(),
                    "corrupted token schema_version was accepted",
                ));
            }
            Ok(Err(error))
                if error.code() == LegacyConfirmationErrorCode::ConfirmationTokenMismatch => {}
            Ok(Err(error)) => {
                return Err(context.error(
                    &schema_version.to_le_bytes(),
                    format!("unexpected token error code {:?}", error.code()),
                ));
            }
            Err(payload) => {
                return Err(context.error(
                    &schema_version.to_le_bytes(),
                    format!("confirm panicked: {}", panic_message(payload)),
                ));
            }
        }
        stats.fixed_field_samples = stats.fixed_field_samples.saturating_add(1);
    }
    Ok(stats)
}

fn validate_corrupted_storage_input(
    candidate: &LegacySnapshotInput,
    mutated_component: &[u8],
    context: &MutationContext,
) -> MatrixResult<()> {
    let reconstruction = match catch_unwind(AssertUnwindSafe(|| reconstruct(candidate))) {
        Ok(value) => value,
        Err(payload) => {
            return Err(context.error(
                mutated_component,
                format!("reconstruct panicked: {}", panic_message(payload)),
            ));
        }
    };
    if reconstruction.is_ready_for_confirmation() {
        return Err(context.error(
            mutated_component,
            "corrupted storage input still reached ReadyForConfirmation",
        ));
    }
    let preview = reconstruction.preview();
    if preview.evidence().entries().len() != candidate.entries().len() {
        return Err(context.error(
            mutated_component,
            "evidence entry count differs from mutated input",
        ));
    }
    if preview.needs_confirmation() {
        let token = match catch_unwind(AssertUnwindSafe(|| {
            LegacyConfirmationToken::from_preview(preview)
        })) {
            Ok(Ok(token)) => token,
            Ok(Err(error)) => {
                return Err(context.error(
                    mutated_component,
                    format!("validated preview refused token issuance: {error}"),
                ));
            }
            Err(payload) => {
                return Err(context.error(
                    mutated_component,
                    format!("token issuance panicked: {}", panic_message(payload)),
                ));
            }
        };
        if token.evidence_sha256() != preview.evidence().aggregate_sha256() {
            return Err(context.error(
                mutated_component,
                "issued token evidence digest differs from preview evidence",
            ));
        }
        match catch_unwind(AssertUnwindSafe(|| confirm(candidate, &token))) {
            Ok(Ok(_)) => {
                return Err(context.error(
                    mutated_component,
                    "corrupted input confirmed with its own issued token",
                ));
            }
            Ok(Err(error))
                if error.code() == LegacyConfirmationErrorCode::ReconstructionNotReady => {}
            Ok(Err(error)) => {
                return Err(context.error(
                    mutated_component,
                    format!("unexpected confirmation error code {:?}", error.code()),
                ));
            }
            Err(payload) => {
                return Err(context.error(
                    mutated_component,
                    format!("confirm panicked: {}", panic_message(payload)),
                ));
            }
        }
    } else {
        match catch_unwind(AssertUnwindSafe(|| {
            LegacyConfirmationToken::from_preview(preview)
        })) {
            Ok(Err(_)) => {}
            Ok(Ok(_)) => {
                return Err(context.error(
                    mutated_component,
                    "blocked preview unexpectedly issued a confirmation token",
                ));
            }
            Err(payload) => {
                return Err(context.error(
                    mutated_component,
                    format!("token issuance panicked: {}", panic_message(payload)),
                ));
            }
        }
    }
    Ok(())
}

fn replace_storage_component(
    baseline: &LegacySnapshotInput,
    entry_index: usize,
    field: EntryField,
    candidate: &[u8],
) -> Result<LegacySnapshotInput, String> {
    let mut entries = baseline.entries().to_vec();
    let entry = entries
        .get(entry_index)
        .cloned()
        .ok_or_else(|| format!("baseline entry index {entry_index} is missing"))?;
    let replacement = match field {
        EntryField::Key => {
            LegacyStorageEntry::new(candidate.to_vec(), entry.value_bytes().to_vec())
        }
        EntryField::Value => {
            LegacyStorageEntry::new(entry.key_bytes().to_vec(), candidate.to_vec())
        }
    };
    let target = entries
        .get_mut(entry_index)
        .ok_or_else(|| format!("candidate entry index {entry_index} is missing"))?;
    *target = replacement;
    Ok(LegacySnapshotInput::new(entries))
}

fn object_string_hash(source: &str, key: &str) -> MatrixResult<String> {
    let object = parse_object(source).map_err(|error| error.to_string())?;
    required_string(&object, key).map(str::to_owned)
}

fn extract_participant_payload(source: &str) -> MatrixResult<String> {
    let marker = "\"participant_context_payload\":\"";
    let start = source
        .find(marker)
        .and_then(|index| index.checked_add(marker.len()))
        .ok_or("participant context payload marker is missing")?;
    let remainder = source
        .get(start..)
        .ok_or("participant context payload start escaped source")?;
    let end = remainder
        .find('"')
        .ok_or("participant context payload terminator is missing")?;
    remainder
        .get(..end)
        .map(str::to_owned)
        .ok_or_else(|| "participant context payload slice escaped source".to_owned())
}

fn market_v5_sealed_slices() -> MatrixResult<(String, String)> {
    let root = parse_object(trim(MARKET_V5)).map_err(|error| error.to_string())?;
    let markets = root
        .get("markets")
        .and_then(JsonValue::as_array)
        .ok_or("MARKET_V5 markets array is missing")?;
    let market = markets
        .first()
        .and_then(JsonValue::as_object)
        .ok_or("MARKET_V5 first market is missing")?;
    let sealed = market
        .get("sealed_fills")
        .and_then(JsonValue::as_object)
        .ok_or("MARKET_V5 sealed_fills object is missing")?;
    let archive = sealed
        .get("archived_records")
        .ok_or("MARKET_V5 archived_records is missing")?;
    let seals = archive
        .as_object()
        .and_then(|object| object.get("archived_records"))
        .and_then(JsonValue::as_array)
        .ok_or("MARKET_V5 archived_records array is missing")?;
    let seal = seals
        .first()
        .ok_or("MARKET_V5 archived record seal is missing")?;
    Ok((archive.to_json_text(), seal.to_json_text()))
}

fn replace_once(source: &str, needle: &str, replacement: &str) -> MatrixResult<String> {
    if needle.is_empty() {
        return Err("replace_once needle is empty".to_owned());
    }
    let mut parts = source.splitn(2, needle);
    let prefix = parts.next().ok_or("replace_once prefix is missing")?;
    let suffix = parts
        .next()
        .ok_or("replace_once needle is missing from source")?;
    let capacity = prefix
        .len()
        .checked_add(replacement.len())
        .and_then(|value| value.checked_add(suffix.len()))
        .ok_or("replace_once capacity overflowed")?;
    let mut output = String::with_capacity(capacity);
    output.push_str(prefix);
    output.push_str(replacement);
    output.push_str(suffix);
    Ok(output)
}

fn build_accounts_with_order_v6() -> MatrixResult<String> {
    // 冻结 ACCOUNTS 向量引用 ORDER v5；用同一快照重建 DAY/v6 引用形态以覆盖 v6 分支。
    let decoded = decode_accounts(trim(ACCOUNTS_V2), 2).map_err(|error| format!("{error:?}"))?;
    let base = decoded.part;
    let ledger = LegacyLedgerIndex::from_snapshot(base.ledger())?;
    let orders = rebuild_policy_orders(base.orders(), TimeInForce::Day, OrderFillPolicy::Day)?;
    let referenced_orders = encode_referenced_orders_payload(&orders, 2, &ledger)
        .map_err(|error| format!("{error:?}"))?;
    let part = AccountsPartV1::new(
        base.runtime_id().to_owned(),
        base.generation_id(),
        base.component_ids().to_vec(),
        base.composition_hash().to_owned(),
        base.reservation_policy().clone(),
        base.positions().clone(),
        orders,
        base.ledger().clone(),
    )
    .map_err(|error| error.to_string())?;
    let canonical_v1 = encode_accounts_part(&part).map_err(|error| error.to_string())?;
    let mut root = parse_object(&canonical_v1).map_err(|error| error.to_string())?;
    crate::legacy_json::set_integer(&mut root, "canonical_encoding_version", 2)?;
    let referenced_object = parse_object(&referenced_orders).map_err(|error| error.to_string())?;
    root.insert("orders", JsonValue::Object(referenced_object));
    Ok(JsonValue::Object(root).to_json_text())
}

fn rebuild_policy_orders(
    snapshot: &RuntimeCashOrderSnapshotV1,
    time_in_force: TimeInForce,
    fill_policy: OrderFillPolicy,
) -> MatrixResult<RuntimeCashOrderSnapshotV1> {
    let orders = snapshot
        .orders()
        .iter()
        .map(|order| rebuild_order_policy(order, time_in_force, fill_policy))
        .collect::<Result<Vec<_>, _>>()
        .map_err(|error| format!("{error:?}"))?;
    let submissions = snapshot
        .submissions()
        .iter()
        .map(|evidence| rebuild_submission(evidence, time_in_force, fill_policy))
        .collect::<Result<Vec<_>, _>>()
        .map_err(|error| format!("{error:?}"))?;
    let mutated = RuntimeCashOrderSnapshotV1::new(
        orders,
        snapshot.reservations().to_vec(),
        snapshot.event_buckets().to_vec(),
        submissions,
        snapshot.fills().to_vec(),
        snapshot.observation_keys().clone(),
        snapshot.next_order_numbers().clone(),
        snapshot.next_sequences().clone(),
        snapshot.next_global_sequence(),
    )
    .map_err(|error| format!("{error:?}"))?;
    InMemoryOrderOwner::restore_snapshot(mutated.clone()).map_err(|error| format!("{error:?}"))?;
    Ok(mutated)
}

fn rebuild_order_policy(
    order: &OrderV2,
    time_in_force: TimeInForce,
    fill_policy: OrderFillPolicy,
) -> Result<OrderV2, sxb_orders::OrderError> {
    assert!(
        order.advanced_spec().is_none(),
        "ORDER fixture unexpectedly has an advanced spec"
    );
    OrderV2::new(
        order.account_id().to_owned(),
        order.generation_id(),
        order.order_id().to_owned(),
        order.instrument_id().to_owned(),
        order.order_type(),
        order.side(),
        order.requested_quantity(),
        order.remaining_quantity(),
        order.limit_price(),
        order.trigger_price(),
        order.protection_bps(),
        time_in_force,
        order.status(),
        order.reservation_id().map(str::to_owned),
        fill_policy,
        order.version(),
        order.idempotency_key().to_owned(),
        order.created_moment(),
        order.sequence_no(),
        order.global_sequence_no(),
        order.reason_code(),
    )
}

fn rebuild_submission(
    evidence: &RuntimeOrderSubmissionEvidenceV1,
    time_in_force: TimeInForce,
    fill_policy: OrderFillPolicy,
) -> Result<RuntimeOrderSubmissionEvidenceV1, sxb_orders::OrderError> {
    let command = evidence.command();
    let rebuilt = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        command.account_id().to_owned(),
        command.instrument_id().to_owned(),
        command.order_type(),
        command.side(),
        command.requested_quantity(),
        command.limit_price(),
        command.trigger_price(),
        command.protection_bps(),
        time_in_force,
        command.generation_id(),
        command.idempotency_key().to_owned(),
        command.created_moment(),
        command.global_sequence_no(),
        command.advanced_spec().cloned(),
        command.margin_leverage(),
        fill_policy,
    )?;
    RuntimeOrderSubmissionEvidenceV1::new(
        rebuilt,
        evidence.account_id().to_owned(),
        evidence.order_id().to_owned(),
    )
}

fn valid_full_input() -> MatrixResult<LegacySnapshotInput> {
    // 存储条目矩阵用小 HISTORY stage1 保留 14 个键值目标并控制成本；HISTORY v1-v6 由专用矩阵覆盖。
    let corporate = complete_empty_corporate()?;
    build_full_input(
        trim(MARKET_V5),
        trim(ACCOUNTS_V2),
        &corporate,
        trim(HISTORY_STAGE1),
        trim(JOURNAL_V4),
    )
}

fn complete_empty_corporate() -> MatrixResult<String> {
    let companies_key = domain_key(LegacyDomain::Companies);
    let companies_part = CompaniesStatePartV1::from_state_store(&companies_key, trim(COMPANIES))
        .map_err(|error| error.to_string())?;
    let companies = companies_part
        .decoded_snapshot()
        .map_err(|error| error.to_string())?;
    let events = TerminationEventSnapshotV1::empty().map_err(|error| error.to_string())?;
    let store = TerminationStoreSnapshotV1::empty().map_err(|error| error.to_string())?;
    let generation = GenerationId::parse(GENERATION).map_err(|error| error.to_string())?;
    let corporate = CorporateStatePartV1::new(generation, &events, &store, &companies)
        .map_err(|error| error.to_string())?;
    Ok(corporate.payload().to_owned())
}

fn fund_runtime_payload() -> MatrixResult<String> {
    let index = FundDefinitionV1::stage5_composite_index(
        "index-import-corruption-v1".to_owned(),
        FundFeePolicyV1::new(10, 10_000, 5_000).map_err(|error| error.to_string())?,
        FundCalendarPolicyV1::stage5_default().map_err(|error| error.to_string())?,
        FundQuotaPolicyV1::new(
            Money::from_whole_credits(100).map_err(|error| error.to_string())?,
            100,
        )
        .map_err(|error| error.to_string())?,
    )
    .map_err(|error| error.to_string())?;
    let money_market = FundDefinitionV1::stage5_money_market(
        "money-import-corruption-v1".to_owned(),
        FundFeePolicyV1::new(100, 0, 0).map_err(|error| error.to_string())?,
        FundCalendarPolicyV1::stage5_default().map_err(|error| error.to_string())?,
        FundQuotaPolicyV1::new(
            Money::from_whole_credits(100).map_err(|error| error.to_string())?,
            100,
        )
        .map_err(|error| error.to_string())?,
    )
    .map_err(|error| error.to_string())?;
    let runtime = FundRuntimeOwnerV1::new(
        "fund-runtime-import-corruption-v1".to_owned(),
        index,
        money_market,
    )
    .map_err(|error| error.to_string())?;
    encode_fund_runtime_snapshot(&runtime).map_err(|error| error.to_string())
}

fn history_wrapper_from_payloads(version: u32, payloads: &[&str]) -> String {
    let mut lines = vec![format!("SXB-RUST-LIVE-V{version}")];
    for payload in payloads {
        if *payload == "none" {
            lines.push("none".to_owned());
        } else {
            lines.push(hash_text(payload));
        }
    }
    lines.extend(payloads.iter().map(|payload| (*payload).to_owned()));
    lines.join("\n")
}

#[allow(clippy::too_many_arguments)]
fn build_full_input(
    market: &str,
    accounts: &str,
    corporate: &str,
    history: &str,
    journal: &str,
) -> MatrixResult<LegacySnapshotInput> {
    let mut parts = String::from("{");
    let mut first = true;
    for domain in LegacyDomain::MANIFEST_ORDER {
        let value = match domain {
            LegacyDomain::Accounts => accounts,
            LegacyDomain::Companies => trim(COMPANIES),
            LegacyDomain::Corporate => corporate,
            LegacyDomain::History => history,
            LegacyDomain::Journal => journal,
            LegacyDomain::Market => market,
        };
        if !first {
            parts.push(',');
        }
        parts.push('"');
        parts.push_str(domain.key_suffix());
        parts.push_str("\":{\"key\":\"");
        parts.push_str(&domain_key(domain));
        parts.push_str("\",\"sha256_utf8\":\"");
        parts.push_str(&hash_text(value));
        parts.push_str("\",\"java_chars\":");
        parts.push_str(&value.encode_utf16().count().to_string());
        parts.push_str(",\"utf8_bytes\":");
        parts.push_str(&value.len().to_string());
        parts.push_str(",\"required\":");
        parts.push_str(if domain.manifest_required() {
            "true"
        } else {
            "false"
        });
        parts.push('}');
        first = false;
    }
    parts.push('}');
    let manifest_hash = hash_text(&parts);
    let manifest = format!(
        "{{\"generation_id\":\"{GENERATION}\",\"save_attempt_id\":\"save-attempt-1\",\
         \"manifest_sha256\":\"{manifest_hash}\",\"parts\":{parts}}}"
    );
    let payload = format!(
        "{{\"root_schema_version\":2,\"state_schema_version\":5,\
         \"minimum_reader_root_schema_version\":1,\"minimum_reader_state_schema_version\":1,\
         \"root_commit_sequence\":1,\"producer_mod_version\":\"0.9.0\",\
         \"lineage_id\":\"lineage-a\",\"branch_id\":\"main\",\"opening_basis_id\":\"basis-v3\",\
         \"extension_schema\":{{\"compatibility\":1,\"diagnostics\":1,\"economy_sample\":1}},\
         \"active_generation\":{manifest},\"previous_generation\":null,\"recovery_ref\":null,\
         \"compatibility\":{{\"extension_version\":1,\"decision\":\"pass\",\
         \"host_version\":\"0.98a-RC8\",\"environment_hash\":\"{}\",\
         \"mod_order_hash\":\"{}\",\"settings_hash\":\"{}\"}},\
         \"risk_policy\":{{\"policy_id\":\"risk-v1\",\"default_max_leverage\":2,\
         \"experimental_20x_enabled\":false}},\
         \"economy_sample\":{{\"sample_id\":\"sample-a\",\"game_day\":7,\"sha256\":\"{}\"}},\
         \"diagnostics_summary\":{{\"extension_version\":1,\"report_id\":\"diagnostics-a\",\
         \"report_sha256\":\"{}\",\"game_day\":7}},\"written_at_game_day\":7,\"terminal\":null}}",
        hash_text(&"a".repeat(64)),
        hash_text(&"b".repeat(64)),
        hash_text(&"c".repeat(64)),
        hash_text(&"d".repeat(64)),
        hash_text(&"e".repeat(64))
    );
    let root_commit_id = hash_text(&payload);
    let root = payload.replacen(
        "\"root_commit_sequence\":1,",
        &format!("\"root_commit_sequence\":1,\"root_commit_id\":\"{root_commit_id}\","),
        1,
    );
    Ok(LegacySnapshotInput::new(vec![
        LegacyStorageEntry::from_text("sector_bourse.root", root),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Market), trim(market)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Accounts), trim(accounts)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Companies), trim(COMPANIES)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Corporate), trim(corporate)),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::History), history),
        LegacyStorageEntry::from_text(domain_key(LegacyDomain::Journal), trim(journal)),
    ]))
}

fn domain_key(domain: LegacyDomain) -> String {
    format!("sector_bourse.gen.{GENERATION}.{}", domain.key_suffix())
}

#[derive(Clone, Copy)]
enum EntryField {
    Key,
    Value,
}

#[derive(Clone, Copy)]
enum CompactCodec {
    Sxbz1,
    Sxbl1,
}

fn compact_envelope(
    expanded: &str,
    outer_version: u32,
    hash_key: &str,
    business_hash: &str,
    codec: CompactCodec,
) -> MatrixResult<String> {
    let (codec_id, encoded_payload) = match codec {
        CompactCodec::Sxbz1 => {
            let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
            encoder
                .write_all(expanded.as_bytes())
                .map_err(|error| error.to_string())?;
            let compressed = encoder.finish().map_err(|error| error.to_string())?;
            ("SXBZ1", base64_encode(&compressed))
        }
        CompactCodec::Sxbl1 => ("SXBL1", base64_encode(&sxbl1_literal_payload(expanded)?)),
    };
    let payload = format!("{codec_id}:{encoded_payload}");
    Ok(format!(
        "{{\"schema_version\":1,\"canonical_encoding_version\":{outer_version},\
         \"payload_codec\":\"{codec_id}\",\"expanded_java_chars\":{},\
         \"payload_java_chars\":{},\"expanded_sha256\":\"{}\",\
         \"payload_sha256\":\"{}\",\"{hash_key}\":\"{business_hash}\",\"payload\":\"{payload}\"}}",
        expanded.encode_utf16().count(),
        payload.encode_utf16().count(),
        hash_text(expanded),
        hash_text(&payload)
    ))
}

fn sxbl1_literal_payload(source: &str) -> MatrixResult<Vec<u8>> {
    let mut output = Vec::new();
    for chunk in source.as_bytes().chunks(128) {
        let length = chunk.len();
        if length == 0 {
            return Err("SXBL1 literal chunk must not be empty".to_owned());
        }
        let control = u8::try_from(
            length
                .checked_sub(1)
                .ok_or("SXBL1 literal length underflowed")?,
        )
        .map_err(|error| error.to_string())?;
        output.push(control);
        output.extend_from_slice(chunk);
    }
    Ok(output)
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

fn seed_for(name: &str) -> u64 {
    name.bytes().fold(BASE_SEED, |seed, byte| {
        seed.rotate_left(5) ^ u64::from(byte)
    })
}

fn sha256_hex(value: &[u8]) -> String {
    let digest = Sha256::digest(value);
    let mut output = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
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

fn report_stats(stats: &MatrixStats) {
    println!(
        "CORRUPTION_MATRIX target={} input_len={} truncations={} bit_flips={} replacements={} \
         insertions={} deletions={} fixed_field_samples={} total={} accepted_candidates={}",
        stats.target,
        stats.input_len,
        stats.truncations,
        stats.bit_flips,
        stats.replacements,
        stats.insertions,
        stats.deletions,
        stats.fixed_field_samples,
        stats.total(),
        stats.accepted_candidates
    );
}

fn trim(value: &str) -> &str {
    value.trim_end_matches(['\r', '\n'])
}
