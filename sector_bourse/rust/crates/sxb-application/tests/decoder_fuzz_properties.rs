//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/decoder_fuzz_properties.rs
//! Crate：sxb-application
//!
//! 职责：
//!   使用固定 seed 对组合账本、公司生命周期和 ACCOUNTS 公共 codec 执行确定性损坏与性质测试，
//!   并对哈希、固定长度、版本、重复字段和非规范编码提供独立定向样本。
//!
//! 边界与不变量：
//!   测试只读取离线 fixture 并通过公共 API 验证；合法样本必须往返且规范重编码一致，
//!   损坏输入必须返回 Err 且不得 panic，失败时必须给出可复现输入和 SHA-256。
//!
//! 已知风险：
//!   本测试集只覆盖解码鲁棒性，不替代跨 owner 状态转移、持久化恢复或长稳仿真测试。
//!
//! 最近修改：2026-12-29
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::any::Any;
use std::fmt::Debug;
use std::panic::{self, AssertUnwindSafe};
use sxb_application::{decode_sector_bourse_journal, encode_sector_bourse_journal};
use sxb_corporate::{decode_company_lifecycle_snapshot, encode_company_lifecycle_snapshot};
use sxb_ledger::decode_snapshot as decode_ledger_snapshot;
use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
use sxb_positions::decode_position_snapshot;
use sxb_statestore::{decode_accounts_part, encode_accounts_part, AccountsPartV1};
use sxb_types::{GenerationId, Money, RateBps};

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const JOURNAL_JSON: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-v2-bindings.json");
const COMPANY_JSON: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const POSITIONS_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
const ORDERS_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const LEDGER_JSON: &str = include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");

const JOURNAL_SEED: u64 = 0x4a4f_5552_4e41_4c32;
const COMPANY_SEED: u64 = 0x434f_4d50_414e_5931;
const ACCOUNTS_SEED: u64 = 0x4143_434f_554e_5453;
const RANDOM_TRUNCATIONS_PER_CODEC: usize = 128;
const RANDOM_BIT_FLIPS_PER_CODEC: usize = 128;
const RANDOM_BYTE_MUTATIONS_PER_CODEC: usize = 128;
const BYTE_MUTATIONS: &[u8] = b"\"\\{}[]:,01x \t\n";

struct CodecConfig<'a> {
    name: &'static str,
    seed: u64,
    canonical: &'a str,
    schema_marker: &'static str,
    unknown_schema: &'static str,
    array_field_marker: &'static str,
    hash_field: &'static str,
}

enum DecodeOutcome {
    Decoded,
    Rejected,
    Panicked(String),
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
        let remainder = match self.next_u64().checked_rem(upper as u64) {
            Some(value) => value,
            None => return 0,
        };
        let Ok(value) = usize::try_from(remainder) else {
            return 0;
        };
        value
    }
}

#[test]
fn sector_bourse_journal_decoder_obeys_corruption_properties() -> TestResult<()> {
    let canonical = canonical_fixture(JOURNAL_JSON);
    verify_codec(
        CodecConfig {
            name: "sector_bourse_journal",
            seed: JOURNAL_SEED,
            canonical,
            schema_marker: "\"schema\":\"sector_bourse.journal.v2\"",
            unknown_schema: "\"schema\":\"sector_bourse.journal.v999\"",
            array_field_marker: "\"company_catalog_bindings\":[",
            hash_field: "snapshot_hash",
        },
        decode_sector_bourse_journal,
        encode_sector_bourse_journal,
    )
}

#[test]
fn company_lifecycle_snapshot_decoder_obeys_corruption_properties() -> TestResult<()> {
    // 旧 V1 fixture 仍必须可读，但代码只写出当前 V2 规范编码；先验证迁移后的
    // 合法样本严格往返，再分别对 V1 旧输入和 V2 canonical 输入做损坏性质测试。
    let decoded_legacy = decode_expect_ok(
        "company_lifecycle_snapshot/legacy-decode",
        COMPANY_JSON,
        decode_company_lifecycle_snapshot,
    )?;
    let canonical = encode_expect_ok(
        "company_lifecycle_snapshot/legacy-migration-encode",
        COMPANY_JSON,
        &decoded_legacy,
        encode_company_lifecycle_snapshot,
    )?;
    if canonical == COMPANY_JSON {
        return Err(input_error(
            "company_lifecycle_snapshot/legacy-migration-bytes",
            "legacy V1 fixture was not rewritten to V2 canonical bytes",
            COMPANY_JSON,
        ));
    }
    if !canonical.contains("\"canonical_encoding_version\":2") {
        return Err(input_error(
            "company_lifecycle_snapshot/legacy-migration-version",
            "migrated fixture does not declare canonical_encoding_version=2",
            &canonical,
        ));
    }
    let migrated_roundtrip = decode_expect_ok(
        "company_lifecycle_snapshot/legacy-migration-roundtrip",
        &canonical,
        decode_company_lifecycle_snapshot,
    )?;
    if migrated_roundtrip != decoded_legacy {
        return Err(input_error(
            "company_lifecycle_snapshot/legacy-migration-mismatch",
            "migrated V2 canonical bytes did not preserve the decoded snapshot",
            &canonical,
        ));
    }

    let current = CodecConfig {
        name: "company_lifecycle_snapshot",
        seed: COMPANY_SEED,
        canonical: &canonical,
        schema_marker: "\"schema_version\":1",
        unknown_schema: "\"schema_version\":999",
        array_field_marker: "\"states\":[",
        hash_field: "state_hash",
    };
    verify_legal_roundtrip(
        &current,
        decode_company_lifecycle_snapshot,
        encode_company_lifecycle_snapshot,
    )?;
    verify_corruption_properties(&current, decode_company_lifecycle_snapshot)?;

    let legacy = CodecConfig {
        canonical: COMPANY_JSON,
        ..current
    };
    verify_corruption_properties(&legacy, decode_company_lifecycle_snapshot)
}

#[test]
fn accounts_part_decoder_obeys_corruption_properties() -> TestResult<()> {
    let canonical = accounts_part_canonical()?;
    verify_codec(
        CodecConfig {
            name: "accounts_part",
            seed: ACCOUNTS_SEED,
            canonical: &canonical,
            schema_marker: "\"schema_version\":1",
            unknown_schema: "\"schema_version\":999",
            array_field_marker: "\"component_ids\":[",
            hash_field: "state_hash",
        },
        decode_accounts_part,
        encode_accounts_part,
    )
}

fn verify_codec<T, E>(
    config: CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
    encode: fn(&T) -> Result<String, E>,
) -> TestResult<()>
where
    T: Debug + PartialEq,
    E: Debug,
{
    verify_legal_roundtrip(&config, decode, encode)?;
    verify_corruption_properties(&config, decode)
}

fn verify_corruption_properties<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    verify_targeted_corruption(&config, decode)?;
    verify_random_truncations(&config, decode)?;
    verify_random_bit_flips(&config, decode)?;
    verify_random_byte_mutations(&config, decode)?;
    Ok(())
}

fn verify_legal_roundtrip<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
    encode: fn(&T) -> Result<String, E>,
) -> TestResult<()>
where
    T: Debug + PartialEq,
    E: Debug,
{
    let case = format!("{}/legal-canonical-decode", config.name);
    let decoded = decode_expect_ok(&case, config.canonical, decode)?;
    let encoded = encode_expect_ok(
        &format!("{}/legal-canonical-reencode", config.name),
        config.canonical,
        &decoded,
        encode,
    )?;
    if encoded != config.canonical {
        return Err(input_error(
            &format!("{}/canonical-reencode-mismatch", config.name),
            "canonical re-encoding changed legal fixture bytes",
            config.canonical,
        ));
    }

    let roundtripped = decode_expect_ok(
        &format!("{}/legal-roundtrip-decode", config.name),
        &encoded,
        decode,
    )?;
    if roundtripped != decoded {
        return Err(input_error(
            &format!("{}/legal-roundtrip-mismatch", config.name),
            "decode(encode(value)) did not preserve the snapshot value",
            &encoded,
        ));
    }

    let reencoded = encode_expect_ok(
        &format!("{}/legal-roundtrip-reencode", config.name),
        &encoded,
        &roundtripped,
        encode,
    )?;
    if reencoded != encoded {
        return Err(input_error(
            &format!("{}/roundtrip-canonical-mismatch", config.name),
            "re-encoding the roundtripped value changed canonical bytes",
            &encoded,
        ));
    }
    Ok(())
}

fn verify_targeted_corruption<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let canonical = config.canonical;
    let unknown_schema = replace_once(
        canonical,
        config.schema_marker,
        config.unknown_schema,
        "unknown-schema marker",
    )?;
    let duplicate_scalar = replace_once(
        canonical,
        config.schema_marker,
        &format!("{marker},{marker}", marker = config.schema_marker),
        "duplicate-scalar marker",
    )?;
    let unknown_field = replace_once(
        canonical,
        "{",
        "{\"unexpected\":0,",
        "top-level object marker",
    )?;
    let duplicate_array_field = duplicate_array_field(canonical, config.array_field_marker)?;
    let duplicate_array_entry = duplicate_array_entry(canonical, config.array_field_marker)?;
    let mutated_hash = mutate_hash_hex_digit(canonical, config.hash_field)?;
    let non_hex_hash = replace_hash_character(canonical, config.hash_field, b'g')?;
    let shortened_hash = shorten_hash_value(canonical, config.hash_field)?;
    let lengthened_hash = lengthen_hash_value(canonical, config.hash_field)?;
    let escaped_schema_key = replace_once(
        canonical,
        "{\"schema",
        "{\"\\u0073chema",
        "top-level schema key",
    )?;
    let raw_nul = replace_once(canonical, "\"", "\"\u{0000}", "first JSON string")?;
    let raw_unit_separator = replace_once(canonical, "\"", "\"\u{001f}", "first JSON string")?;
    let escaped_nul = replace_once(canonical, "\"", "\"\\u0000", "first JSON string")?;
    let escaped_unit_separator = replace_once(canonical, "\"", "\"\\u001f", "first JSON string")?;

    let cases = vec![
        ("empty-input", String::new()),
        ("whitespace-only", " \t\r\n".to_owned()),
        ("non-object-root", "[]".to_owned()),
        ("unknown-schema", unknown_schema),
        ("unknown-field", unknown_field),
        ("duplicate-scalar-field", duplicate_scalar),
        ("duplicate-array-field", duplicate_array_field),
        ("duplicate-array-entry", duplicate_array_entry),
        ("mutated-hash-hex-digit", mutated_hash),
        ("non-hex-hash-character", non_hex_hash),
        ("hash-too-short", shortened_hash),
        ("hash-too-long", lengthened_hash),
        ("noncanonical-escaped-schema-key", escaped_schema_key),
        ("raw-nul-control", raw_nul),
        ("raw-unit-separator-control", raw_unit_separator),
        ("escaped-nul-control", escaped_nul),
        ("escaped-unit-separator-control", escaped_unit_separator),
        ("leading-whitespace", format!(" {canonical}")),
        ("trailing-newline", format!("{canonical}\n")),
        ("duplicated-document", format!("{canonical}{canonical}")),
    ];

    for (label, source) in cases {
        assert_rejected_without_panic(
            &format!(
                "{}/targeted/{label}/seed={:#018x}",
                config.name, config.seed
            ),
            &source,
            decode,
        )?;
    }

    for end in [
        0,
        1,
        2,
        canonical.len() / 2,
        canonical.len().saturating_sub(2),
        canonical.len().saturating_sub(1),
    ] {
        if let Some(prefix) = canonical.get(..end) {
            assert_rejected_without_panic(
                &format!(
                    "{}/targeted/boundary-prefix-{end}/seed={:#018x}",
                    config.name, config.seed
                ),
                prefix,
                decode,
            )?;
        }
    }
    Ok(())
}

fn verify_random_truncations<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let boundaries: Vec<usize> = config
        .canonical
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(config.canonical.len()))
        .collect();
    let truncation_boundaries = boundaries
        .get(..boundaries.len().saturating_sub(1))
        .ok_or("canonical sample has no character boundaries")?;
    let mut rng = DeterministicRng::new(config.seed);
    for case_index in 0..RANDOM_TRUNCATIONS_PER_CODEC {
        let boundary_index = rng.bounded(truncation_boundaries.len());
        let end = truncation_boundaries[boundary_index];
        let source = config
            .canonical
            .get(..end)
            .ok_or("random truncation did not land on a character boundary")?;
        assert_rejected_without_panic(
            &format!(
                "{}/random-truncation/seed={:#018x}/case={case_index}/end={end}",
                config.name, config.seed
            ),
            source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_bit_flips<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let ascii_positions: Vec<usize> = config
        .canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
        .collect();
    if ascii_positions.is_empty() {
        return Err("canonical sample has no ASCII byte to mutate".into());
    }

    let mut rng = DeterministicRng::new(config.seed ^ 0x4251_5446_4c49_5031);
    for case_index in 0..RANDOM_BIT_FLIPS_PER_CODEC {
        let offset = ascii_positions[rng.bounded(ascii_positions.len())];
        // 公共入口只接受 &str，仅翻转 ASCII 低 7 位以保持变异结果仍是合法 UTF-8。
        let bit = rng.bounded(7);
        let mut mutated = config.canonical.as_bytes().to_vec();
        let target = mutated
            .get_mut(offset)
            .ok_or("random bit flip offset is outside canonical bytes")?;
        *target ^= 1_u8 << bit;
        let source = String::from_utf8(mutated)?;
        assert_rejected_without_panic(
            &format!(
                "{}/random-bit-flip/seed={:#018x}/case={case_index}/offset={offset}/bit={bit}",
                config.name, config.seed
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn verify_random_byte_mutations<T, E>(
    config: &CodecConfig<'_>,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    let ascii_positions: Vec<usize> = config
        .canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
        .collect();
    if ascii_positions.is_empty() {
        return Err("canonical sample has no ASCII byte to mutate".into());
    }

    let mut rng = DeterministicRng::new(config.seed ^ 0x4251_5445_4d55_5431);
    for case_index in 0..RANDOM_BYTE_MUTATIONS_PER_CODEC {
        let offset = ascii_positions[rng.bounded(ascii_positions.len())];
        let replacement_index = rng.bounded(BYTE_MUTATIONS.len());
        let mut mutated = config.canonical.as_bytes().to_vec();
        let target = mutated
            .get_mut(offset)
            .ok_or("random byte mutation offset is outside canonical bytes")?;
        let original = *target;
        let mut replacement = BYTE_MUTATIONS
            .get(replacement_index)
            .copied()
            .ok_or("random byte mutation index is outside replacement table")?;
        if replacement == original {
            let next_index = match replacement_index.checked_add(1) {
                Some(next) if next < BYTE_MUTATIONS.len() => next,
                _ => 0,
            };
            replacement = BYTE_MUTATIONS
                .get(next_index)
                .copied()
                .ok_or("next byte mutation replacement is missing")?;
        }
        *target = replacement;
        let source = String::from_utf8(mutated)?;
        assert_rejected_without_panic(
            &format!(
                "{}/random-byte-mutation/seed={:#018x}/case={case_index}/offset={offset}/replacement={replacement:#04x}",
                config.name, config.seed
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn assert_rejected_without_panic<T, E>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<()> {
    match observe_decode(source, decode) {
        DecodeOutcome::Rejected => Ok(()),
        DecodeOutcome::Decoded => {
            let minimized = minimize(source, |candidate| {
                matches!(observe_decode(candidate, decode), DecodeOutcome::Decoded)
            });
            Err(minimized_error(
                case,
                "corrupted input unexpectedly decoded as Ok",
                source,
                &minimized,
            ))
        }
        DecodeOutcome::Panicked(message) => {
            let minimized = minimize(source, |candidate| {
                matches!(
                    observe_decode(candidate, decode),
                    DecodeOutcome::Panicked(_)
                )
            });
            Err(minimized_error(
                case,
                format!("decoder panicked instead of returning Err: {message}"),
                source,
                &minimized,
            ))
        }
    }
}

fn decode_expect_ok<T, E>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, E>,
) -> TestResult<T>
where
    E: Debug,
{
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(failure)) => Err(input_error(
            case,
            format!("decoder returned Err for required legal input: {failure:?}"),
            source,
        )),
        Err(payload) => Err(input_error(
            case,
            format!(
                "decoder panicked for required legal input: {}",
                panic_message(payload)
            ),
            source,
        )),
    }
}

fn encode_expect_ok<T, E>(
    case: &str,
    source: &str,
    value: &T,
    encode: fn(&T) -> Result<String, E>,
) -> TestResult<String>
where
    E: Debug,
{
    match panic::catch_unwind(AssertUnwindSafe(|| encode(value))) {
        Ok(Ok(encoded)) => Ok(encoded),
        Ok(Err(failure)) => Err(input_error(
            case,
            format!("encoder returned Err for decoded legal value: {failure:?}"),
            source,
        )),
        Err(payload) => Err(input_error(
            case,
            format!(
                "encoder panicked for decoded legal value: {}",
                panic_message(payload)
            ),
            source,
        )),
    }
}

fn observe_decode<T, E>(source: &str, decode: fn(&str) -> Result<T, E>) -> DecodeOutcome {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(_)) => DecodeOutcome::Decoded,
        Ok(Err(_)) => DecodeOutcome::Rejected,
        Err(payload) => DecodeOutcome::Panicked(panic_message(payload)),
    }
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

fn minimize(source: &str, still_fails: impl Fn(&str) -> bool) -> String {
    let mut characters: Vec<char> = source.chars().collect();
    let mut chunk = characters.len().div_ceil(2).max(1);
    while !characters.is_empty() {
        let mut removed = false;
        let mut start = 0;
        while start < characters.len() {
            let end = start.saturating_add(chunk).min(characters.len());
            let mut candidate = String::with_capacity(source.len());
            candidate.extend(characters.iter().take(start).copied());
            candidate.extend(characters.iter().skip(end).copied());
            if still_fails(&candidate) {
                characters = candidate.chars().collect();
                chunk = chunk.min(characters.len().div_ceil(2).max(1)).max(1);
                removed = true;
                break;
            }
            start = end;
        }
        if !removed {
            if chunk == 1 {
                break;
            }
            chunk = (chunk / 2).max(1);
        }
    }
    characters.into_iter().collect()
}

fn duplicate_array_field(source: &str, marker: &str) -> TestResult<String> {
    let field_prefix = marker
        .strip_suffix('[')
        .ok_or("array field marker does not end with '['")?;
    let replacement = format!("{field_prefix}[],{marker}");
    replace_once(source, marker, &replacement, "duplicate-array-field marker")
}

fn duplicate_array_entry(source: &str, marker: &str) -> TestResult<String> {
    let marker_start = source
        .find(marker)
        .ok_or("array entry marker is absent from canonical sample")?;
    let array_start = marker_start
        .checked_add(marker.len())
        .ok_or("array marker offset overflowed")?;
    let bytes = source.as_bytes();
    let mut depth = 0_usize;
    let mut in_string = false;
    let mut escaped = false;
    let mut element_end = None;

    for (index, byte) in bytes.iter().copied().enumerate().skip(array_start) {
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
            b'[' | b'{' => {
                depth = depth
                    .checked_add(1)
                    .ok_or("JSON nesting depth overflowed")?;
            }
            b']' | b'}' => {
                if depth == 0 && byte == b']' {
                    element_end = Some(index);
                    break;
                }
                depth = depth.saturating_sub(1);
            }
            b',' if depth == 0 => {
                element_end = Some(index);
                break;
            }
            _ => {}
        }
    }

    let end = element_end.ok_or("array closing boundary was not found")?;
    let element = source
        .get(array_start..end)
        .ok_or("first array element is not valid UTF-8")?;
    if element.is_empty() {
        return Err("first array element is empty".into());
    }

    let capacity = source
        .len()
        .checked_add(element.len())
        .and_then(|value| value.checked_add(1))
        .ok_or("duplicate array entry capacity overflowed")?;
    let mut result = String::with_capacity(capacity);
    result.push_str(&source[..end]);
    result.push(',');
    result.push_str(element);
    result.push_str(&source[end..]);
    Ok(result)
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let changed = source.replacen(old, new, 1);
    if changed == source {
        return Err(format!("fixture does not contain required {label}").into());
    }
    Ok(changed)
}

fn hash_value_span(source: &str, field: &str) -> TestResult<(usize, usize)> {
    let marker = format!("\"{field}\":\"");
    let marker_start = source
        .rfind(&marker)
        .ok_or_else(|| format!("fixture does not contain required {field} field"))?;
    let encoded_start = marker_start
        .checked_add(marker.len())
        .ok_or("hash field offset overflowed")?;
    let digest_start = if source
        .get(encoded_start..)
        .is_some_and(|value| value.starts_with("sha256:"))
    {
        encoded_start
            .checked_add("sha256:".len())
            .ok_or("hash prefix length overflowed")?
    } else {
        encoded_start
    };
    let bytes = source.as_bytes();
    let mut value_end = digest_start;
    while bytes
        .get(value_end)
        .is_some_and(|byte| byte.is_ascii_hexdigit())
    {
        value_end = value_end
            .checked_add(1)
            .ok_or("hash value offset overflowed")?;
    }
    if value_end.saturating_sub(digest_start) != 64 {
        return Err(format!("fixture {field} is not a 64-character hexadecimal value").into());
    }
    Ok((digest_start, value_end))
}

fn mutate_hash_hex_digit(source: &str, field: &str) -> TestResult<String> {
    let (value_start, _) = hash_value_span(source, field)?;
    let original = source
        .as_bytes()
        .get(value_start)
        .copied()
        .ok_or("hash value start is outside fixture bytes")?;
    let replacement = if original == b'0' { b'1' } else { b'0' };
    replace_hash_character(source, field, replacement)
}

fn replace_hash_character(source: &str, field: &str, replacement: u8) -> TestResult<String> {
    let (value_start, _) = hash_value_span(source, field)?;
    let mut mutated = source.as_bytes().to_vec();
    let target = mutated
        .get_mut(value_start)
        .ok_or("hash value start is outside fixture bytes")?;
    if *target == replacement {
        return Err(format!("{field} already starts with replacement byte").into());
    }
    *target = replacement;
    Ok(String::from_utf8(mutated)?)
}

fn shorten_hash_value(source: &str, field: &str) -> TestResult<String> {
    let (_, value_end) = hash_value_span(source, field)?;
    let short_end = value_end.checked_sub(1).ok_or("hash value is empty")?;
    let prefix = source
        .get(..short_end)
        .ok_or("short hash prefix is invalid")?;
    let suffix = source
        .get(value_end..)
        .ok_or("short hash suffix is invalid")?;
    Ok(format!("{prefix}{suffix}"))
}

fn lengthen_hash_value(source: &str, field: &str) -> TestResult<String> {
    let (_, value_end) = hash_value_span(source, field)?;
    let prefix = source
        .get(..value_end)
        .ok_or("long hash prefix is invalid")?;
    let suffix = source
        .get(value_end..)
        .ok_or("long hash suffix is invalid")?;
    Ok(format!("{prefix}0{suffix}"))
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
    let part = AccountsPartV1::new(
        "runtime-property-test".to_owned(),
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
    Ok(encode_accounts_part(&part)?)
}

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn input_error(case: &str, detail: impl AsRef<str>, source: &str) -> Box<dyn std::error::Error> {
    format!(
        "{case}: {}\nreproduction input ({} bytes): {source:?}\ninput sha256: {}",
        detail.as_ref(),
        source.len(),
        input_hash(source)
    )
    .into()
}

fn minimized_error(
    case: &str,
    detail: impl AsRef<str>,
    original: &str,
    minimal: &str,
) -> Box<dyn std::error::Error> {
    let mut message = format!(
        "{case}: {}\nminimal reproduction input ({} bytes): {minimal:?}\nminimal sha256: {}",
        detail.as_ref(),
        minimal.len(),
        input_hash(minimal)
    );
    if minimal != original {
        message.push_str(&format!(
            "\noriginal input ({} bytes) sha256: {}",
            original.len(),
            input_hash(original)
        ));
    }
    message.into()
}

fn input_hash(source: &str) -> String {
    format!("sha256:{:x}", Sha256::digest(source.as_bytes()))
}
