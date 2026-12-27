//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/application_codec_corruption_matrix.rs
//! Crate：sxb-application
//!
//! 职责：
//!   对应用层运行时、市场会话、成交快照、成交组合与权威保存快照规范 codec 执行固定 seed
//!   损坏性质矩阵，覆盖截断、位翻转、字节替换、插入与删除。
//!
//! 边界与不变量：
//!   测试只读取离线 fixture、构造内存快照并调用公开编解码入口；遇到损坏输入允许返回 Err，
//!   panic 一律失败，Ok 必须能按对应格式稳定重编码，规范格式还要求重编码与候选逐字节一致。
//!
//! 已知风险：
//!   位翻转受 Rust `&str` 边界约束，只翻转 ASCII 规范载荷仍保持 UTF-8 的低 7 位；本矩阵
//!   不替代真实存档 I/O、JNI、游戏生命周期或实机重载验证。
//!
//! 最近修改：2026-12-22 23:27:16 +08:00
//! SXB-RUST-FILE-HEADER:END

use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::any::Any;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Debug;
use std::panic::{self, AssertUnwindSafe};
use sxb_application::{
    decode_host_runtime_bootstrap_json, decode_live_cash_stock_initialize_json,
    decode_live_cash_stock_snapshot, decode_live_external_quotes_array_json,
    decode_live_market_state, decode_live_quotes_array_json, decode_market_impact_policy,
    decode_market_session_clock, decode_runtime_fill_market_part,
    decode_runtime_fill_portfolio_snapshot, decode_runtime_fill_snapshot,
    decode_rust_authority_save_snapshot, decode_sector_bourse_journal,
    encode_live_cash_stock_snapshot, encode_live_market_state, encode_market_impact_policy,
    encode_market_session_clock, encode_runtime_fill_market_part,
    encode_runtime_fill_portfolio_snapshot, encode_runtime_fill_snapshot,
    encode_rust_authority_save_snapshot, HostRuntimeBootstrapResultV1, LiveMarketAdvanceReceiptV1,
    LiveMarketStateV1, RuntimeFillSnapshotV1, RustAuthorityHistoryOwnerV1,
    RustAuthorityJournalOwnerV1, RustAuthoritySaveSnapshotV1,
};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::decode_company_lifecycle_snapshot;
use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
use sxb_statestore::AccountsPartV1;
use sxb_types::GenerationId;

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const FILL_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-snapshot-v1.json");
const FILL_PORTFOLIO_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const JOURNAL_JSON: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-v2-bindings.json");
const COMPANY_JSON: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");

const LIVE_SNAPSHOT_SEED: u64 = 0x4c49_5645_534e_4150;
const MARKET_CLOCK_SEED: u64 = 0x4d41_524b_4554_434c;
const MARKET_POLICY_SEED: u64 = 0x4d41_524b_4554_504f;
const LIVE_MARKET_SEED: u64 = 0x4c49_5645_4d41_524b;
const LEGACY_LIVE_MARKET_SEED: u64 = 0x4c49_5645_4d41_5231;
const FILL_SNAPSHOT_SEED: u64 = 0x4649_4c4c_534e_4150;
const FILL_MARKET_STATE_SEED: u64 = 0x4649_4c4c_4d41_534b;
const FILL_PORTFOLIO_SEED: u64 = 0x4649_4c4c_504f_5254;
const FILL_MARKET_PART_SEED: u64 = 0x4649_4c4c_5041_5254;
const FILL_LEGACY_PART_SEED: u64 = 0x4649_4c4c_4c45_4741;
const SAVE_SNAPSHOT_SEED: u64 = 0x5341_5645_534e_4150;

const TRUNCATION_STREAM: u64 = 0x5452_554e_4341_5445;
const BIT_FLIP_STREAM: u64 = 0x4249_5446_4c49_5053;
const REPLACE_STREAM: u64 = 0x5245_504c_4143_4531;
const INSERT_STREAM: u64 = 0x494e_5345_5254_3031;
const DELETE_STREAM: u64 = 0x4445_4c45_5445_3031;

const RANDOM_TRIALS_PER_KIND: usize = 128;
const FULL_TRUNCATION_MAX_BYTES: usize = 16_384;
const MUTATION_BYTES: &[u8] = b"\"\\{}[]:,01x \t\n\0";
const REPLACEMENT_FALLBACK: u8 = b'@';

#[derive(Clone, Copy)]
struct MutationDescriptor {
    category: &'static str,
    position: usize,
    bit: Option<u8>,
    replacement: Option<u8>,
}

#[derive(Debug)]
struct CodecMatrixStats {
    codec: &'static str,
    input_len: usize,
    canonical_len: usize,
    truncations: usize,
    bit_flips: usize,
    replacements: usize,
    insertions: usize,
    deletions: usize,
    stable_accepted: usize,
}

enum DecodeObservation<T> {
    Decoded(T),
    Rejected,
    Panicked(String),
}

enum TrialOutcome {
    Rejected,
    StableAccepted,
}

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

#[test]
fn live_runtime_codec_v2_corruption_matrix() -> TestResult<()> {
    let bootstrap = bootstrap_runtime()?;
    let snapshot = bootstrap.runtime.capture_snapshot()?;
    let canonical = encode_live_cash_stock_snapshot(&snapshot)?;
    let stats = verify_canonical_codec(
        "live_runtime_snapshot",
        LIVE_SNAPSHOT_SEED,
        &canonical,
        decode_live_cash_stock_snapshot,
        encode_live_cash_stock_snapshot,
    )?;
    verify_removed_live_runtime_decoders(&canonical)?;
    report_stats(&stats);
    Ok(())
}

#[test]
fn market_session_codec_corruption_matrix() -> TestResult<()> {
    let bootstrap = bootstrap_runtime()?;
    let live_market_canonical = encode_live_market_state(&bootstrap.market_state)?;
    let document: Value = serde_json::from_str(&live_market_canonical)?;
    let clock_canonical = document
        .get("clockJson")
        .and_then(Value::as_str)
        .ok_or("encoded live market state is missing clockJson")?
        .to_owned();
    let policy_canonical = document
        .get("impactPolicyJson")
        .and_then(Value::as_str)
        .ok_or("encoded live market state is missing impactPolicyJson")?
        .to_owned();

    let clock_stats = verify_canonical_codec(
        "market_session_clock",
        MARKET_CLOCK_SEED,
        &clock_canonical,
        decode_market_session_clock,
        encode_market_session_clock,
    )?;
    let policy_stats = verify_canonical_codec(
        "market_impact_policy",
        MARKET_POLICY_SEED,
        &policy_canonical,
        decode_market_impact_policy,
        encode_market_impact_policy,
    )?;
    let live_market_stats = verify_canonical_codec(
        "live_market_state",
        LIVE_MARKET_SEED,
        &live_market_canonical,
        decode_live_market_state,
        encode_live_market_state,
    )?;
    let legacy_live_market_canonical = encode_legacy_live_market_state_v1(&bootstrap.market_state)?;
    let legacy_live_market_stats = verify_canonical_codec(
        "live_market_state_v1_legacy",
        LEGACY_LIVE_MARKET_SEED,
        &legacy_live_market_canonical,
        decode_live_market_state,
        encode_legacy_live_market_state_v1,
    )?;
    let legacy_with_price_history_field = legacy_live_market_canonical.replacen(
        "\"stateHash\":",
        "\"priceHistoryJson\":null,\"stateHash\":",
        1,
    );
    if legacy_with_price_history_field == legacy_live_market_canonical {
        return Err(
            "legacy live market fixture has no insertion point for priceHistoryJson".into(),
        );
    }
    if decode_live_market_state(&legacy_with_price_history_field).is_ok() {
        return Err(
            "legacy live market decoder accepted an extra null priceHistoryJson field".into(),
        );
    }
    let legacy_with_whitespace = format!(" {legacy_live_market_canonical}");
    if decode_live_market_state(&legacy_with_whitespace).is_ok() {
        return Err("legacy live market decoder accepted leading whitespace".into());
    }

    report_stats(&clock_stats);
    report_stats(&policy_stats);
    report_stats(&live_market_stats);
    report_stats(&legacy_live_market_stats);
    Ok(())
}

#[test]
fn runtime_fill_snapshot_codec_corruption_matrix() -> TestResult<()> {
    let decoded = decode_runtime_fill_snapshot(canonical_fixture(FILL_SNAPSHOT_JSON))?;
    let canonical = encode_runtime_fill_snapshot(&decoded)?;
    let snapshot_stats = verify_canonical_codec(
        "runtime_fill_snapshot",
        FILL_SNAPSHOT_SEED,
        &canonical,
        decode_runtime_fill_snapshot,
        encode_runtime_fill_snapshot,
    )?;

    let first_state = decoded
        .market_history()
        .first()
        .ok_or("runtime fill fixture has no market state")?;
    let single_state_snapshot = RuntimeFillSnapshotV1::new(
        vec![first_state.clone()],
        Vec::new(),
        decoded.impact_transition_policy().clone(),
    )?;
    let market_state_canonical = single_state_snapshot.single_market_state_json()?;
    let market_state_stats = verify_canonical_codec(
        "runtime_fill_market_state",
        FILL_MARKET_STATE_SEED,
        &market_state_canonical,
        |source| RuntimeFillSnapshotV1::from_market_state_json(source, &single_state_snapshot),
        |value: &RuntimeFillSnapshotV1| value.single_market_state_json(),
    )?;

    report_stats(&snapshot_stats);
    report_stats(&market_state_stats);
    Ok(())
}

#[test]
fn runtime_fill_portfolio_snapshot_codec_corruption_matrix() -> TestResult<()> {
    let portfolio = decode_runtime_fill_portfolio_snapshot(canonical_fixture(FILL_PORTFOLIO_JSON))?;
    let canonical = encode_runtime_fill_portfolio_snapshot(&portfolio)?;
    let direct_stats = verify_canonical_codec(
        "runtime_fill_portfolio_snapshot",
        FILL_PORTFOLIO_SEED,
        &canonical,
        decode_runtime_fill_portfolio_snapshot,
        encode_runtime_fill_portfolio_snapshot,
    )?;
    let market_part_stats = verify_canonical_codec(
        "runtime_fill_portfolio_market_part",
        FILL_MARKET_PART_SEED,
        &canonical,
        decode_runtime_fill_market_part,
        encode_runtime_fill_market_part,
    )?;

    let legacy_snapshot = portfolio
        .markets()
        .get(portfolio.primary_instrument_id())
        .ok_or("runtime fill portfolio fixture is missing its primary lane")?;
    let legacy_canonical = encode_runtime_fill_snapshot(legacy_snapshot)?;
    let legacy_stats = verify_normalizing_codec(
        "runtime_fill_legacy_market_part",
        FILL_LEGACY_PART_SEED,
        &legacy_canonical,
        decode_runtime_fill_market_part,
        encode_runtime_fill_market_part,
    )?;

    report_stats(&direct_stats);
    report_stats(&market_part_stats);
    report_stats(&legacy_stats);
    Ok(())
}

#[test]
fn rust_authority_save_snapshot_codec_corruption_matrix() -> TestResult<()> {
    let snapshot = authority_save_snapshot()?;
    let canonical = encode_rust_authority_save_snapshot(&snapshot)?;
    let stats = verify_canonical_codec(
        "rust_authority_save_snapshot",
        SAVE_SNAPSHOT_SEED,
        &canonical,
        decode_rust_authority_save_snapshot,
        encode_rust_authority_save_snapshot,
    )?;
    report_stats(&stats);
    Ok(())
}

fn verify_canonical_codec<T, DecodeError, EncodeError, D, F>(
    codec: &'static str,
    seed: u64,
    canonical: &str,
    decode: D,
    encode: F,
) -> TestResult<CodecMatrixStats>
where
    T: Debug + PartialEq,
    DecodeError: Debug,
    EncodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    if canonical.is_empty() {
        return Err(codec_error(codec, "canonical baseline is empty").into());
    }
    if !canonical.is_ascii() {
        return Err(codec_error(
            codec,
            "canonical baseline must be ASCII for byte-aligned truncation and &str-safe bit flips",
        )
        .into());
    }
    verify_legal_roundtrip(codec, canonical, &decode, &encode)?;
    let counts = run_mutation_matrix(canonical, seed, |source, descriptor| {
        check_canonical_candidate(codec, seed, canonical, source, descriptor, &decode, &encode)
    })?;
    Ok(matrix_stats(codec, canonical, canonical.len(), counts))
}

fn verify_normalizing_codec<T, DecodeError, EncodeError, D, F>(
    codec: &'static str,
    seed: u64,
    legacy_canonical: &str,
    decode: D,
    encode: F,
) -> TestResult<CodecMatrixStats>
where
    T: Debug + PartialEq,
    DecodeError: Debug,
    EncodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    if legacy_canonical.is_empty() || !legacy_canonical.is_ascii() {
        return Err(codec_error(
            codec,
            "legacy baseline must be non-empty ASCII canonical JSON",
        )
        .into());
    }
    let legacy_value =
        decode_expect_ok(codec, "legacy-baseline-decode", legacy_canonical, &decode)?;
    let canonical = encode_expect_ok(
        codec,
        "legacy-baseline-normalize",
        legacy_canonical,
        &legacy_value,
        &encode,
    )?;
    if canonical == legacy_canonical {
        return Err(codec_error(
            codec,
            "normalizing codec did not rewrite the legacy baseline into its current canonical form",
        )
        .into());
    }
    if canonical.is_empty() || !canonical.is_ascii() {
        return Err(codec_error(
            codec,
            "normalized canonical baseline must be non-empty ASCII",
        )
        .into());
    }
    let normalized_value =
        decode_expect_ok(codec, "normalized-baseline-decode", &canonical, &decode)?;
    if normalized_value != legacy_value {
        return Err(codec_error(
            codec,
            "decoding the normalized baseline changed the snapshot value",
        )
        .into());
    }
    let reencoded = encode_expect_ok(
        codec,
        "normalized-baseline-reencode",
        &canonical,
        &normalized_value,
        &encode,
    )?;
    if reencoded != canonical {
        return Err(codec_error(
            codec,
            "re-encoding the normalized baseline changed canonical bytes",
        )
        .into());
    }

    let counts = run_mutation_matrix(legacy_canonical, seed, |source, descriptor| {
        check_normalizing_candidate(
            codec,
            seed,
            legacy_canonical,
            source,
            descriptor,
            &decode,
            &encode,
        )
    })?;
    Ok(matrix_stats(
        codec,
        legacy_canonical,
        canonical.len(),
        counts,
    ))
}

fn verify_legal_roundtrip<T, DecodeError, EncodeError, D, F>(
    codec: &'static str,
    canonical: &str,
    decode: &D,
    encode: &F,
) -> TestResult<()>
where
    T: Debug + PartialEq,
    DecodeError: Debug,
    EncodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    let decoded = decode_expect_ok(codec, "canonical-decode", canonical, decode)?;
    let encoded = encode_expect_ok(codec, "canonical-reencode", canonical, &decoded, encode)?;
    if encoded != canonical {
        return Err(codec_error(codec, "canonical re-encoding changed baseline bytes").into());
    }
    let roundtripped = decode_expect_ok(codec, "roundtrip-decode", &encoded, decode)?;
    if roundtripped != decoded {
        return Err(codec_error(
            codec,
            "decode(encode(value)) did not preserve the snapshot value",
        )
        .into());
    }
    let reencoded = encode_expect_ok(codec, "roundtrip-reencode", &encoded, &roundtripped, encode)?;
    if reencoded != encoded {
        return Err(codec_error(
            codec,
            "re-encoding the roundtripped value changed canonical bytes",
        )
        .into());
    }
    Ok(())
}

fn check_canonical_candidate<T, DecodeError, EncodeError, D, F>(
    codec: &'static str,
    seed: u64,
    canonical: &str,
    candidate: &str,
    descriptor: MutationDescriptor,
    decode: &D,
    encode: &F,
) -> TestResult<TrialOutcome>
where
    T: Debug + PartialEq,
    DecodeError: Debug,
    EncodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    if candidate == canonical {
        return Err(trial_error(
            codec,
            seed,
            canonical,
            candidate,
            descriptor,
            "mutation did not change the candidate",
        ));
    }
    match observe_decode(candidate, decode) {
        DecodeObservation::Rejected => Ok(TrialOutcome::Rejected),
        DecodeObservation::Panicked(message) => Err(trial_error(
            codec,
            seed,
            canonical,
            candidate,
            descriptor,
            format!("decoder panicked: {message}"),
        )),
        DecodeObservation::Decoded(value) => match panic::catch_unwind(AssertUnwindSafe(|| {
            encode(&value)
        })) {
            Ok(Ok(reencoded)) if reencoded == candidate => Ok(TrialOutcome::StableAccepted),
            Ok(Ok(reencoded)) => Err(trial_error(
                codec,
                seed,
                canonical,
                candidate,
                descriptor,
                format!(
                    "decoder accepted non-canonical candidate; reencoded_len={} reencoded_sha256={}",
                    reencoded.len(),
                    sha256_hex(&reencoded)
                ),
            )),
            Ok(Err(failure)) => Err(trial_error(
                codec,
                seed,
                canonical,
                candidate,
                descriptor,
                format!("decoder returned Ok but canonical re-encoding failed: {failure:?}"),
            )),
            Err(payload) => Err(trial_error(
                codec,
                seed,
                canonical,
                candidate,
                descriptor,
                format!("canonical re-encoder panicked: {}", panic_message(payload)),
            )),
        },
    }
}

fn check_normalizing_candidate<T, DecodeError, EncodeError, D, F>(
    codec: &'static str,
    seed: u64,
    legacy_canonical: &str,
    candidate: &str,
    descriptor: MutationDescriptor,
    decode: &D,
    encode: &F,
) -> TestResult<TrialOutcome>
where
    T: Debug + PartialEq,
    DecodeError: Debug,
    EncodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    if candidate == legacy_canonical {
        return Err(trial_error(
            codec,
            seed,
            legacy_canonical,
            candidate,
            descriptor,
            "mutation did not change the candidate",
        ));
    }
    match observe_decode(candidate, decode) {
        DecodeObservation::Rejected => Ok(TrialOutcome::Rejected),
        DecodeObservation::Panicked(message) => Err(trial_error(
            codec,
            seed,
            legacy_canonical,
            candidate,
            descriptor,
            format!("decoder panicked: {message}"),
        )),
        DecodeObservation::Decoded(value) => {
            let normalized = match panic::catch_unwind(AssertUnwindSafe(|| encode(&value))) {
                Ok(Ok(normalized)) => normalized,
                Ok(Err(failure)) => {
                    return Err(trial_error(
                        codec,
                        seed,
                        legacy_canonical,
                        candidate,
                        descriptor,
                        format!("decoder returned Ok but normalization failed: {failure:?}"),
                    ))
                }
                Err(payload) => {
                    return Err(trial_error(
                        codec,
                        seed,
                        legacy_canonical,
                        candidate,
                        descriptor,
                        format!("normalization encoder panicked: {}", panic_message(payload)),
                    ))
                }
            };
            if normalized.is_empty() || !normalized.is_ascii() {
                return Err(trial_error(
                    codec,
                    seed,
                    legacy_canonical,
                    candidate,
                    descriptor,
                    "normalized output must be non-empty ASCII",
                ));
            }
            let roundtripped = match observe_decode(&normalized, decode) {
                DecodeObservation::Decoded(roundtripped) if roundtripped == value => roundtripped,
                DecodeObservation::Decoded(_) => {
                    return Err(trial_error(
                        codec,
                        seed,
                        legacy_canonical,
                        candidate,
                        descriptor,
                        "normalized canonical output did not preserve decoded value",
                    ))
                }
                DecodeObservation::Rejected => {
                    return Err(trial_error(
                        codec,
                        seed,
                        legacy_canonical,
                        candidate,
                        descriptor,
                        "normalized canonical output was rejected by the same decoder",
                    ))
                }
                DecodeObservation::Panicked(message) => {
                    return Err(trial_error(
                        codec,
                        seed,
                        legacy_canonical,
                        candidate,
                        descriptor,
                        format!("normalized canonical output caused panic: {message}"),
                    ))
                }
            };
            match panic::catch_unwind(AssertUnwindSafe(|| encode(&roundtripped))) {
                Ok(Ok(reencoded)) if reencoded == normalized => Ok(TrialOutcome::StableAccepted),
                Ok(Ok(reencoded)) => Err(trial_error(
                    codec,
                    seed,
                    legacy_canonical,
                    candidate,
                    descriptor,
                    format!(
                        "normalized output did not re-encode byte-identically; len={} sha256={}",
                        reencoded.len(),
                        sha256_hex(&reencoded)
                    ),
                )),
                Ok(Err(failure)) => Err(trial_error(
                    codec,
                    seed,
                    legacy_canonical,
                    candidate,
                    descriptor,
                    format!("normalized output re-encoding failed: {failure:?}"),
                )),
                Err(payload) => Err(trial_error(
                    codec,
                    seed,
                    legacy_canonical,
                    candidate,
                    descriptor,
                    format!(
                        "normalized output re-encoder panicked: {}",
                        panic_message(payload)
                    ),
                )),
            }
        }
    }
}

struct MutationCounts {
    truncations: usize,
    bit_flips: usize,
    replacements: usize,
    insertions: usize,
    deletions: usize,
    stable_accepted: usize,
}

fn run_mutation_matrix(
    canonical: &str,
    seed: u64,
    mut check: impl FnMut(&str, MutationDescriptor) -> TestResult<TrialOutcome>,
) -> TestResult<MutationCounts> {
    if canonical.is_empty() || !canonical.is_ascii() {
        return Err("corruption matrix requires a non-empty ASCII baseline".into());
    }
    let length = canonical.len();
    let mut stable_accepted = 0_usize;
    let truncation_positions = truncation_positions(canonical, seed)?;
    for position in &truncation_positions {
        let candidate = canonical
            .get(..*position)
            .ok_or("truncation offset is outside baseline")?;
        let outcome = check(
            candidate,
            MutationDescriptor {
                category: "truncation",
                position: *position,
                bit: None,
                replacement: None,
            },
        )?;
        if matches!(outcome, TrialOutcome::StableAccepted) {
            stable_accepted = stable_accepted.saturating_add(1);
        }
    }

    let mut rng = DeterministicRng::new(seed ^ BIT_FLIP_STREAM);
    for _ in 0..RANDOM_TRIALS_PER_KIND {
        let position = rng.bounded(length);
        let bit = u8::try_from(rng.bounded(7))?;
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(position)
            .ok_or("bit-flip offset is outside baseline")?;
        let mask = 1_u8
            .checked_shl(u32::from(bit))
            .ok_or("bit-flip mask overflowed")?;
        *target ^= mask;
        let candidate = String::from_utf8(bytes)?;
        let outcome = check(
            &candidate,
            MutationDescriptor {
                category: "bit-flip",
                position,
                bit: Some(bit),
                replacement: None,
            },
        )?;
        if matches!(outcome, TrialOutcome::StableAccepted) {
            stable_accepted = stable_accepted.saturating_add(1);
        }
    }

    let mut rng = DeterministicRng::new(seed ^ REPLACE_STREAM);
    for _ in 0..RANDOM_TRIALS_PER_KIND {
        let position = rng.bounded(length);
        let replacement_index = rng.bounded(MUTATION_BYTES.len());
        let chosen = MUTATION_BYTES
            .get(replacement_index)
            .copied()
            .ok_or("replacement byte is outside table")?;
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(position)
            .ok_or("replacement offset is outside baseline")?;
        let replacement = if *target == chosen {
            REPLACEMENT_FALLBACK
        } else {
            chosen
        };
        *target = replacement;
        let candidate = String::from_utf8(bytes)?;
        let outcome = check(
            &candidate,
            MutationDescriptor {
                category: "byte-replace",
                position,
                bit: None,
                replacement: Some(replacement),
            },
        )?;
        if matches!(outcome, TrialOutcome::StableAccepted) {
            stable_accepted = stable_accepted.saturating_add(1);
        }
    }

    let mut rng = DeterministicRng::new(seed ^ INSERT_STREAM);
    let insertion_boundaries = length
        .checked_add(1)
        .ok_or("insertion boundary count overflowed")?;
    for _ in 0..RANDOM_TRIALS_PER_KIND {
        let position = rng.bounded(insertion_boundaries);
        let byte = MUTATION_BYTES
            .get(rng.bounded(MUTATION_BYTES.len()))
            .copied()
            .ok_or("inserted byte is outside table")?;
        let candidate = insert_ascii_byte(canonical, position, byte)?;
        let outcome = check(
            &candidate,
            MutationDescriptor {
                category: "byte-insert",
                position,
                bit: None,
                replacement: Some(byte),
            },
        )?;
        if matches!(outcome, TrialOutcome::StableAccepted) {
            stable_accepted = stable_accepted.saturating_add(1);
        }
    }

    let mut rng = DeterministicRng::new(seed ^ DELETE_STREAM);
    for _ in 0..RANDOM_TRIALS_PER_KIND {
        let position = rng.bounded(length);
        let candidate = delete_ascii_byte(canonical, position)?;
        let deleted = canonical
            .as_bytes()
            .get(position)
            .copied()
            .ok_or("deleted byte is outside baseline")?;
        let outcome = check(
            &candidate,
            MutationDescriptor {
                category: "byte-delete",
                position,
                bit: None,
                replacement: Some(deleted),
            },
        )?;
        if matches!(outcome, TrialOutcome::StableAccepted) {
            stable_accepted = stable_accepted.saturating_add(1);
        }
    }

    Ok(MutationCounts {
        truncations: truncation_positions.len(),
        bit_flips: RANDOM_TRIALS_PER_KIND,
        replacements: RANDOM_TRIALS_PER_KIND,
        insertions: RANDOM_TRIALS_PER_KIND,
        deletions: RANDOM_TRIALS_PER_KIND,
        stable_accepted,
    })
}

fn truncation_positions(canonical: &str, seed: u64) -> TestResult<Vec<usize>> {
    let length = canonical.len();
    if length == 0 {
        return Err("canonical baseline has no truncation offsets".into());
    }
    let mut rng = DeterministicRng::new(seed ^ TRUNCATION_STREAM);
    // 16 KiB 以内逐个字节截断；更大载荷覆盖外层 JSON 结构边界，并补 128 个
    // 固定 seed、覆盖全长度区间的采样位置。
    if length <= FULL_TRUNCATION_MAX_BYTES {
        let mut positions: Vec<usize> = (0..length).collect();
        while positions.len() < RANDOM_TRIALS_PER_KIND {
            positions.push(rng.bounded(length));
        }
        return Ok(positions);
    }

    let mut positions = outer_json_structural_boundaries(canonical);
    for _ in 0..RANDOM_TRIALS_PER_KIND {
        positions.push(rng.bounded(length));
    }
    Ok(positions)
}

fn outer_json_structural_boundaries(source: &str) -> Vec<usize> {
    let mut boundaries = BTreeSet::new();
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

fn insert_ascii_byte(source: &str, position: usize, byte: u8) -> TestResult<String> {
    let prefix = source
        .get(..position)
        .ok_or("insertion prefix is outside baseline")?;
    let suffix = source
        .get(position..)
        .ok_or("insertion suffix is outside baseline")?;
    let capacity = source
        .len()
        .checked_add(1)
        .ok_or("insertion capacity overflowed")?;
    let mut result = String::with_capacity(capacity);
    result.push_str(prefix);
    result.push(char::from(byte));
    result.push_str(suffix);
    Ok(result)
}

fn delete_ascii_byte(source: &str, position: usize) -> TestResult<String> {
    let suffix_start = position
        .checked_add(1)
        .ok_or("deletion suffix offset overflowed")?;
    let prefix = source
        .get(..position)
        .ok_or("deletion prefix is outside baseline")?;
    let suffix = source
        .get(suffix_start..)
        .ok_or("deletion suffix is outside baseline")?;
    let capacity = source
        .len()
        .checked_sub(1)
        .ok_or("deletion capacity underflowed")?;
    let mut result = String::with_capacity(capacity);
    result.push_str(prefix);
    result.push_str(suffix);
    Ok(result)
}

fn observe_decode<T, DecodeError, D>(source: &str, decode: &D) -> DecodeObservation<T>
where
    D: Fn(&str) -> Result<T, DecodeError>,
{
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(value)) => DecodeObservation::Decoded(value),
        Ok(Err(_)) => DecodeObservation::Rejected,
        Err(payload) => DecodeObservation::Panicked(panic_message(payload)),
    }
}

fn decode_expect_ok<T, DecodeError, D>(
    codec: &'static str,
    stage: &'static str,
    source: &str,
    decode: &D,
) -> TestResult<T>
where
    DecodeError: Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
{
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(failure)) => Err(format!(
            "{codec} stage={stage} rejected required legal input len={} sha256={} failure={failure:?}",
            source.len(),
            sha256_hex(source)
        )
        .into()),
        Err(payload) => Err(format!(
            "{codec} stage={stage} panicked on required legal input len={} sha256={} panic={}",
            source.len(),
            sha256_hex(source),
            panic_message(payload)
        )
        .into()),
    }
}

fn encode_expect_ok<T, EncodeError, F>(
    codec: &'static str,
    stage: &'static str,
    source: &str,
    value: &T,
    encode: &F,
) -> TestResult<String>
where
    EncodeError: Debug,
    F: Fn(&T) -> Result<String, EncodeError>,
{
    match panic::catch_unwind(AssertUnwindSafe(|| encode(value))) {
        Ok(Ok(encoded)) => Ok(encoded),
        Ok(Err(failure)) => Err(format!(
            "{codec} stage={stage} rejected decoded legal value source_len={} failure={failure:?}",
            source.len()
        )
        .into()),
        Err(payload) => Err(format!(
            "{codec} stage={stage} panicked on decoded legal value source_len={} panic={}",
            source.len(),
            panic_message(payload)
        )
        .into()),
    }
}

fn matrix_stats(
    codec: &'static str,
    seed_baseline: &str,
    canonical_len: usize,
    counts: MutationCounts,
) -> CodecMatrixStats {
    CodecMatrixStats {
        codec,
        input_len: seed_baseline.len(),
        canonical_len,
        truncations: counts.truncations,
        bit_flips: counts.bit_flips,
        replacements: counts.replacements,
        insertions: counts.insertions,
        deletions: counts.deletions,
        stable_accepted: counts.stable_accepted,
    }
}

fn report_stats(stats: &CodecMatrixStats) {
    println!(
        "codec={} input_len={} canonical_len={} truncations={} bit_flips={} replacements={} insertions={} deletions={} stable_accepted={}",
        stats.codec,
        stats.input_len,
        stats.canonical_len,
        stats.truncations,
        stats.bit_flips,
        stats.replacements,
        stats.insertions,
        stats.deletions,
        stats.stable_accepted
    );
}

fn trial_error(
    codec: &'static str,
    seed: u64,
    canonical: &str,
    candidate: &str,
    descriptor: MutationDescriptor,
    detail: impl AsRef<str>,
) -> Box<dyn std::error::Error> {
    format!(
        "codec={} category={} seed={:#018x} position={} original_len={} candidate_len={} candidate_sha256={} variant={} detail={}",
        codec,
        descriptor.category,
        seed,
        descriptor.position,
        canonical.len(),
        candidate.len(),
        sha256_hex(candidate),
        descriptor_variant(descriptor),
        detail.as_ref()
    )
    .into()
}

fn descriptor_variant(descriptor: MutationDescriptor) -> String {
    match (descriptor.bit, descriptor.replacement) {
        (Some(bit), None) => format!("bit={bit}"),
        (None, Some(replacement)) => format!("replacement=0x{replacement:02x}"),
        _ => "none".to_owned(),
    }
}

fn codec_error(codec: &'static str, detail: impl AsRef<str>) -> String {
    format!("codec={codec} detail={}", detail.as_ref())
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

fn sha256_hex(source: &str) -> String {
    format!("{:x}", Sha256::digest(source.as_bytes()))
}

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LegacyMarketStateDocumentForTest {
    codec_version: u32,
    clock_json: String,
    impact_policy_json: String,
    ledger_tick: u64,
    receipts: Vec<LiveMarketAdvanceReceiptV1>,
    official_close_history_json: String,
    state_hash: String,
}

fn encode_legacy_live_market_state_v1(state: &LiveMarketStateV1) -> TestResult<String> {
    let document = LegacyMarketStateDocumentForTest {
        codec_version: 1,
        clock_json: encode_market_session_clock(state.clock())?,
        impact_policy_json: encode_market_impact_policy(state.impact_policy())?,
        ledger_tick: state.ledger_tick(),
        receipts: state.receipts().values().cloned().collect(),
        official_close_history_json: state
            .official_close_history()
            .encode_canonical()
            .map_err(|error| format!("legacy official-close encoding failed: {error:?}"))?,
        state_hash: legacy_live_market_state_hash_v1(state)?,
    };
    Ok(serde_json::to_string(&document)?)
}

fn legacy_live_market_state_hash_v1(state: &LiveMarketStateV1) -> TestResult<String> {
    let mut writer = CanonicalWriter::new("SECTOR_BOURSE_LIVE_MARKET_COMMIT_V1")
        .map_err(|error| format!("legacy market hash writer failed: {error}"))?;
    canonical_write(writer.unsigned_int("version", 1))?;
    canonical_write(writer.hash_reference("clock", state.clock().state_hash()))?;
    canonical_write(writer.hash_reference("impactPolicy", state.impact_policy().policy_hash()))?;
    canonical_write(writer.signed_long("ledgerTick", i64::try_from(state.ledger_tick())?))?;
    canonical_write(
        writer.hash_reference("officialClose", state.official_close_history().state_hash()),
    )?;
    canonical_write(writer.signed_long("receiptCount", i64::try_from(state.receipts().len())?))?;
    for receipt in state.receipts().values() {
        let request_id = receipt.request_id();
        let (from_day, from_tick, from_ledger) = receipt.from_position();
        let (to_day, to_tick, to_ledger) = receipt.to_position();
        canonical_write(writer.text("requestId"))?;
        canonical_write(writer.text(request_id))?;
        canonical_write(writer.hash_reference("requestHash", receipt.request_hash()))?;
        canonical_write(writer.signed_long("fromDay", i64::try_from(from_day)?))?;
        canonical_write(writer.unsigned_int("fromTick", from_tick))?;
        canonical_write(writer.signed_long("fromLedger", i64::try_from(from_ledger)?))?;
        canonical_write(writer.signed_long("toDay", i64::try_from(to_day)?))?;
        canonical_write(writer.unsigned_int("toTick", to_tick))?;
        canonical_write(writer.signed_long("toLedger", i64::try_from(to_ledger)?))?;
        canonical_write(writer.hash_reference("resultHash", receipt.result_hash()))?;
    }
    Ok(writer.finish_hex())
}

fn canonical_write<T>(result: Result<T, sxb_canonical::CanonicalError>) -> TestResult<T> {
    result.map_err(|error| format!("legacy market hash canonical write failed: {error}").into())
}

fn bootstrap_runtime() -> TestResult<HostRuntimeBootstrapResultV1> {
    let request = r#"{
        "schemaVersion": 1,
        "runtimeId": "runtime-codec-corruption-matrix",
        "generation": "0000000001",
        "dayId": 1,
        "tick": 0,
        "ticksPerDay": 2,
        "maxActiveOrders": 16,
        "primaryInstrumentId": "equity:aaa",
        "reservationPolicy": {
            "policyId": "cash-standard",
            "priceBufferBps": 0,
            "impactBufferBps": 0,
            "feeRateBps": 0,
            "minimumFeeMinorUnits": 0
        },
        "impactPolicy": {
            "pressureRetentionPpm": 1000000,
            "pressurePerTurnoverBps": 20,
            "playerPressureCapBps": 100,
            "regimePressureTargetBps": 0,
            "mathAlgorithmVersion": "market-math-liquidity-v2"
        },
        "marketConfiguration": {
            "multiInstrumentEnabled": false,
            "maximumInstrumentCount": 1,
            "synchronizedClockRequired": true,
            "dynamicInstrumentRegistrationEnabled": false
        },
        "markets": [{
            "instrumentId": "equity:aaa",
            "instrumentKind": "STOCK",
            "code": "AAA",
            "lotSizeUnits": 1,
            "tickSizeRaw": 1,
            "marginPolicyId": "margin-default-v1",
            "liquidityPolicyId": "liquidity-default-v1",
            "displayNameKey": "sxb.company.equity.aaa",
            "status": "ACTIVE",
            "terminationPolicyId": null,
            "frozenFallbackReferencePriceRaw": null,
            "volatilityState": "NORMAL",
            "eventTags": [],
            "instrumentAvailability": "TRADABLE"
        }],
        "firstDayObservation": {
            "dayId": 1,
            "lanes": [{
                "kind": "OBSERVED",
                "instrumentId": "equity:aaa",
                "externalReferencePriceRaw": 100000,
                "sharesOutstandingUnits": 1000000,
                "liquidityPolicy": {
                    "dailyLiquidityRatePpm": 10000,
                    "totalSpreadRatePpm": 10000,
                    "maximumDailyVolumeUnits": 1000000000
                },
                "tickAllocationPolicyVersion": 1,
                "tickShareFactorPpm": 1000000,
                "companyEvidenceHash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "valuationEvidenceHash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "participant": {
                    "expectedWarRiskBpsMinorUnits": 0,
                    "previousLiquiditySnapshotHash": "0000000000000000000000000000000000000000000000000000000000000000",
                    "open": {
                        "inputId": "participant-open-equity:aaa",
                        "configHash": "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                        "participantPolicyVersion": 1,
                        "instrumentStateVersion": 1,
                        "participantStateHash": "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                        "previousDaySummaryHash": null,
                        "retailActivityDeltaPpm": 0,
                        "institutionActivityDeltaPpm": 0,
                        "factionActivityDeltaPpm": 0,
                        "retailParticipationPpm": 250000,
                        "institutionParticipationPpm": 250000,
                        "factionParticipationPpm": 250000,
                        "externalFlowPressureBpsMinorUnits": 0,
                        "attentionPpm": 0,
                        "liquidityStressPpm": 0,
                        "borrowSupplyHintUnits": 0,
                        "dataQuality": "VALID"
                    },
                    "liquidity": {
                        "inputId": "participant-liquidity-equity:aaa",
                        "retailFlowPpm": 0,
                        "institutionFlowPpm": 0,
                        "factionFlowPpm": 0,
                        "retailParticipationPpm": 250000,
                        "institutionParticipationPpm": 250000,
                        "factionParticipationPpm": 250000,
                        "flowPressureBpsMinorUnits": 0
                    }
                }
            }]
        },
        "accounts": [{
            "accountId": "acct-alpha",
            "cashMinorUnits": 20000000,
            "positions": []
        }]
    }"#;
    Ok(decode_host_runtime_bootstrap_json(request)?)
}

fn authority_save_snapshot() -> TestResult<RustAuthoritySaveSnapshotV1> {
    let generation = GenerationId::parse("0000000001")?;
    let bootstrap = bootstrap_runtime()?;
    let live = bootstrap.runtime.capture_snapshot()?;
    let accounts = AccountsPartV1::new(
        "runtime-codec-corruption-matrix".to_owned(),
        generation,
        vec![
            "org.sectorbourse.ledger".to_owned(),
            "org.sectorbourse.orders".to_owned(),
            "org.sectorbourse.positions".to_owned(),
        ],
        "a".repeat(64),
        live.reservation_policy().clone(),
        live.positions().clone(),
        live.orders().clone(),
        live.ledger().clone(),
    )?;
    let opening_balance = decode_sector_bourse_journal(canonical_fixture(JOURNAL_JSON))?
        .opening_balance()
        .clone();
    let history = RustAuthorityHistoryOwnerV1::new(generation, live, None)?;
    let journal_owner = RustAuthorityJournalOwnerV1::new(generation, opening_balance)?;
    let company_lifecycle = decode_company_lifecycle_snapshot(canonical_fixture(COMPANY_JSON))?;
    let termination_events = TerminationEventSnapshotV1::empty()?;
    let termination_store = TerminationStoreSnapshotV1::empty()?;
    let market = decode_runtime_fill_portfolio_snapshot(canonical_fixture(FILL_PORTFOLIO_JSON))?;
    Ok(RustAuthoritySaveSnapshotV1::new(
        generation,
        history,
        journal_owner,
        accounts,
        company_lifecycle,
        termination_events,
        termination_store,
        market,
    )?)
}

fn verify_removed_live_runtime_decoders(canonical_snapshot: &str) -> TestResult<()> {
    let samples = ["", " ", "{}", "[]", canonical_snapshot];
    let consumed = BTreeMap::<String, u64>::new();
    for source in samples {
        assert_fail_closed_entry(
            "decode_live_cash_stock_initialize_json",
            source,
            panic::catch_unwind(AssertUnwindSafe(|| {
                decode_live_cash_stock_initialize_json(source)
            })),
        )?;
        assert_fail_closed_entry(
            "decode_live_quotes_array_json",
            source,
            panic::catch_unwind(AssertUnwindSafe(|| decode_live_quotes_array_json(source))),
        )?;
        assert_fail_closed_entry(
            "decode_live_external_quotes_array_json",
            source,
            panic::catch_unwind(AssertUnwindSafe(|| {
                decode_live_external_quotes_array_json(source, &consumed)
            })),
        )?;
    }
    Ok(())
}

fn assert_fail_closed_entry<T, E: Debug>(
    entry: &'static str,
    source: &str,
    result: Result<Result<T, E>, Box<dyn Any + Send>>,
) -> TestResult<()> {
    match result {
        Ok(Ok(_)) => Err(format!(
            "{entry} unexpectedly accepted removed-operation sample len={}",
            source.len()
        )
        .into()),
        Ok(Err(_)) => Ok(()),
        Err(payload) => Err(format!(
            "{entry} panicked on removed-operation sample len={} panic={}",
            source.len(),
            panic_message(payload)
        )
        .into()),
    }
}
