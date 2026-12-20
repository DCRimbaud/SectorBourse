//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-positions/tests/position_codec_properties.rs
//! Crate：sxb-positions
//!
//! 职责：
//!   使用固定 seed 对公开持仓快照 codec 执行确定性损坏测试，并独立回归账户版本、
//!   身份、批次引用、哈希、数量、金额和跨账户状态闭合。
//!
//! 边界与不变量：
//!   测试只读取离线 fixture 并调用公开 API；合法快照必须精确往返，所有损坏输入必须返回
//!   `Err` 且不得 panic。闭合负例保持业务字段在正常小值范围，容量和表示范围边界单独验证。
//!
//! 失败语义：
//!   解码 panic 或损坏输入返回 `Ok` 时输出固定 seed、参数、原始字节数和 SHA-256；失败候选
//!   不得改变已提交存储，也不得产生无法恢复的部分快照。
//!
//! 已知风险：
//!   本测试只证明内存规范 codec 和 position-lot owner 的闭合，不替代真实文件持久化、
//!   跨进程恢复或完整覆盖引导 fuzz。
//!
//! 最近修改：2026-12-20 17:20:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::any::Any;
use std::collections::BTreeMap;
use std::panic::{self, AssertUnwindSafe};
use sxb_canonical::CanonicalWriter;
use sxb_orders::PositionLotV1;
use sxb_positions::{
    decode_position_snapshot, encode_position_snapshot, AccountPositionSnapshotV1,
    InMemoryPositionLotStore, PositionErrorCode, RuntimePositionSnapshotV1,
};
use sxb_types::Money;

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const FIXTURE_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
const EMPTY_JSON: &str =
    include_str!("../../../fixtures/position/position-fill-base-snapshot-v1.json");
const FIXED_SEED: u64 = 0x5358_4250_4f53_5057;
const RANDOM_CASES_PER_OPERATION: usize = 128;
const MAX_ACCOUNT_BYTES: usize = 64;
const MAX_IDENTIFIER_BYTES: usize = 128;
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
fn canonical_position_snapshots_round_trip_exactly() -> TestResult<()> {
    for source in [
        canonical_fixture(FIXTURE_JSON),
        canonical_fixture(EMPTY_JSON),
    ] {
        let decoded = decode_expect_ok("canonical", source)?;
        let encoded = encode_expect_ok("canonical", &decoded)?;
        assert_eq!(encoded, source);
        assert_eq!(decode_expect_ok("round-trip", &encoded)?, decoded);
    }
    Ok(())
}

#[test]
fn fixed_seed_position_snapshot_mutations_fail_closed_without_panicking() -> TestResult<()> {
    for (label, source, seed) in [
        (
            "position_fixture",
            canonical_fixture(FIXTURE_JSON),
            FIXED_SEED,
        ),
        (
            "position_empty",
            canonical_fixture(EMPTY_JSON),
            FIXED_SEED ^ 0x454d_5054_5953_4e31,
        ),
    ] {
        verify_random_truncations(label, source, seed)?;
        verify_random_bit_flips(label, source, seed ^ 0x4249_545f_464c_4950)?;
        verify_random_replacements(label, source, seed ^ 0x5245_504c_4143_4531)?;
        verify_random_insertions(label, source, seed ^ 0x494e_5345_5254_3031)?;
        verify_random_deletions(label, source, seed ^ 0x4445_4c45_5445_3031)?;
    }
    Ok(())
}

#[test]
fn targeted_schema_duplicate_and_noncanonical_forms_fail_closed() -> TestResult<()> {
    let source = canonical_fixture(FIXTURE_JSON);
    let state_hash = string_field(source, "state_hash")?;
    let payload_hash = string_at(source, "/accounts/0/payload_hash")?;
    let mut cases: Vec<(String, String)> = vec![
        ("empty".to_owned(), String::new()),
        ("whitespace-only".to_owned(), " \t\r\n".to_owned()),
        ("non-object-root".to_owned(), "[]".to_owned()),
        ("leading-whitespace".to_owned(), format!(" {source}")),
        ("trailing-newline".to_owned(), format!("{source}\n")),
        ("bom-prefix".to_owned(), format!("\u{feff}{source}")),
        ("trailing-document".to_owned(), format!("{source}{{}}")),
    ];
    cases.push((
        "duplicate-root-field".to_owned(),
        replace_once(
            source,
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            "schema version",
        )?,
    ));
    cases.push((
        "missing-root-field".to_owned(),
        replace_once(
            source,
            &format!(",\"state_hash\":\"{state_hash}\""),
            "",
            "state hash",
        )?,
    ));
    cases.push((
        "unknown-root-field".to_owned(),
        replace_once(source, "{", "{\"unexpected\":0,", "root start")?,
    ));
    cases.push((
        "unknown-schema-version".to_owned(),
        replace_once(
            source,
            "\"schema_version\":1",
            "\"schema_version\":2",
            "schema version",
        )?,
    ));
    cases.push((
        "zero-schema-version".to_owned(),
        replace_once(
            source,
            "\"schema_version\":1",
            "\"schema_version\":0",
            "schema version",
        )?,
    ));
    cases.push((
        "unknown-encoding-version".to_owned(),
        replace_once(
            source,
            "\"canonical_encoding_version\":1",
            "\"canonical_encoding_version\":2",
            "canonical encoding version",
        )?,
    ));
    cases.push((
        "duplicate-account-field".to_owned(),
        replace_once(
            source,
            "\"version\":1",
            "\"version\":1,\"version\":1",
            "account version",
        )?,
    ));
    cases.push((
        "missing-account-field".to_owned(),
        replace_once(source, "\"version\":1,", "", "account version")?,
    ));
    cases.push((
        "unknown-account-field".to_owned(),
        replace_once(
            source,
            "\"version\":1,",
            "\"unexpected\":0,\"version\":1,",
            "account version",
        )?,
    ));
    cases.push((
        "duplicate-lot-field".to_owned(),
        replace_once(
            source,
            "\"lot_id\":\"lot-1\"",
            "\"lot_id\":\"lot-1\",\"lot_id\":\"lot-1\"",
            "lot identity",
        )?,
    ));
    cases.push((
        "missing-lot-field".to_owned(),
        replace_once(
            source,
            ",\"source_fill_id\":\"fill-1\"",
            "",
            "source fill identity",
        )?,
    ));
    cases.push((
        "unknown-lot-field".to_owned(),
        replace_once(
            source,
            "\"source_fill_id\":\"fill-1\"",
            "\"unexpected\":null,\"source_fill_id\":\"fill-1\"",
            "source fill identity",
        )?,
    ));
    cases.push((
        "escaped-schema-key".to_owned(),
        replace_once(
            source,
            "\"schema_version\"",
            "\"\\u0073chema_version\"",
            "schema key",
        )?,
    ));
    cases.push((
        "escaped-instrument-value".to_owned(),
        replace_once(
            source,
            "\"equity:A\"",
            "\"equity:\\u0041\"",
            "instrument value",
        )?,
    ));
    cases.push((
        "whitespace-after-colon".to_owned(),
        replace_once(
            source,
            "\"schema_version\":1",
            "\"schema_version\": 1",
            "schema version",
        )?,
    ));
    cases.push((
        "reordered-root-fields".to_owned(),
        replace_once(
            source,
            "{\"schema_version\":1,\"canonical_encoding_version\":1,",
            "{\"canonical_encoding_version\":1,\"schema_version\":1,",
            "root field prefix",
        )?,
    ));
    cases.push((
        "reordered-lot-fields".to_owned(),
        replace_once(
            source,
            "\"lot_id\":\"lot-1\",\"instrument_id\":\"equity:A\"",
            "\"instrument_id\":\"equity:A\",\"lot_id\":\"lot-1\"",
            "lot field prefix",
        )?,
    ));
    cases.push((
        "reordered-accounts-array".to_owned(),
        swap_array_elements(source, "\"accounts\":[")?,
    ));
    cases.push((
        "duplicate-account-identity".to_owned(),
        replace_once(
            source,
            "\"account_id\":\"account-b\"",
            "\"account_id\":\"account-a\"",
            "second account identity",
        )?,
    ));
    cases.push((
        "payload-hash-wrong".to_owned(),
        replace_once(
            source,
            &payload_hash,
            &flip_hex(&payload_hash)?,
            "payload hash",
        )?,
    ));
    cases.push((
        "payload-hash-uppercase".to_owned(),
        replace_once(
            source,
            &payload_hash,
            &payload_hash.to_uppercase(),
            "payload hash",
        )?,
    ));
    cases.push((
        "state-hash-wrong".to_owned(),
        replace_once(source, &state_hash, &flip_hex(&state_hash)?, "state hash")?,
    ));
    cases.push((
        "state-hash-short".to_owned(),
        replace_once(
            source,
            &state_hash,
            &state_hash[..state_hash.len().saturating_sub(1)],
            "state hash",
        )?,
    ));

    for (label, corrupted) in cases {
        assert_rejected_without_panic(
            &format!("targeted/{label}/seed={FIXED_SEED:#018x}"),
            &corrupted,
        )?;
    }
    Ok(())
}

#[test]
fn identity_reference_quantity_amount_and_version_closure_fail_closed() -> TestResult<()> {
    let source = canonical_fixture(FIXTURE_JSON);
    let payload_hash = string_at(source, "/accounts/0/payload_hash")?;
    let state_hash = string_field(source, "state_hash")?;

    let zero_quantity = replace_once(
        source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":0",
        "signed quantity",
    )?;
    let negative_quantity = replace_once(
        source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":-1",
        "signed quantity",
    )?;
    let oversized_quantity = replace_once(
        source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":9223372036854775808",
        "signed quantity",
    )?;
    let fractional_quantity = replace_once(
        source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":5.0",
        "signed quantity",
    )?;
    let string_quantity = replace_once(
        source,
        "\"signed_quantity\":5",
        "\"signed_quantity\":\"5\"",
        "signed quantity",
    )?;
    for (label, corrupted) in [
        ("zero-quantity", &zero_quantity),
        ("negative-quantity", &negative_quantity),
        ("oversized-quantity", &oversized_quantity),
        ("fractional-quantity", &fractional_quantity),
        ("string-quantity", &string_quantity),
    ] {
        assert_rejected_without_panic(&format!("semantic/{label}"), corrupted)?;
    }

    for (label, replacement) in [
        ("zero-cost", "\"cost_per_unit\":0"),
        ("negative-cost", "\"cost_per_unit\":-1"),
        ("oversized-cost", "\"cost_per_unit\":9223372036854775808"),
        ("fractional-cost", "\"cost_per_unit\":100000.0"),
        ("string-cost", "\"cost_per_unit\":\"100000\""),
    ] {
        let corrupted = replace_once(
            source,
            "\"cost_per_unit\":100000",
            replacement,
            "cost per unit",
        )?;
        assert_rejected_without_panic(&format!("semantic/{label}"), &corrupted)?;
    }

    let overlong_account = "a".repeat(MAX_ACCOUNT_BYTES.saturating_add(1));
    let overlong_id = "x".repeat(MAX_IDENTIFIER_BYTES.saturating_add(1));
    let invalid_account = replace_once(
        source,
        "\"account_id\":\"account-a\"",
        &format!("\"account_id\":\"{overlong_account}\""),
        "account identity",
    )?;
    let invalid_lot = replace_once(
        source,
        "\"lot_id\":\"lot-1\"",
        &format!("\"lot_id\":\"{overlong_id}\""),
        "lot identity",
    )?;
    let invalid_instrument = replace_once(
        source,
        "\"instrument_id\":\"equity:A\"",
        &format!("\"instrument_id\":\"{overlong_id}\""),
        "instrument identity",
    )?;
    let invalid_source_fill = replace_once(
        source,
        "\"source_fill_id\":\"fill-1\"",
        &format!("\"source_fill_id\":\"{overlong_id}\""),
        "source fill identity",
    )?;
    let spaced_account = replace_once(
        source,
        "\"account_id\":\"account-a\"",
        "\"account_id\":\"account a\"",
        "account identity",
    )?;
    for (label, corrupted) in [
        ("overlong-account", &invalid_account),
        ("overlong-lot", &invalid_lot),
        ("overlong-instrument", &invalid_instrument),
        ("overlong-source-fill", &invalid_source_fill),
        ("spaced-account", &spaced_account),
    ] {
        assert_rejected_without_panic(&format!("identity/{label}"), corrupted)?;
    }

    let duplicate_cross_account = replace_once(
        source,
        "\"account_id\":\"account-b\",\"version\":1,\"payload_hash\":\"dbe98e5dd6bf7eab1a97356af320fddd806442a4460aec2a3f86d42a3f55f3b2\",\"lots\":[]",
        &format!(
            "\"account_id\":\"account-b\",\"version\":1,\"payload_hash\":\"{payload_hash}\",\"lots\":[{{\"lot_id\":\"lot-1\",\"instrument_id\":\"equity:A\",\"signed_quantity\":5,\"opened_tick\":1,\"cost_per_unit\":100000,\"source_fill_id\":\"fill-1\"}}]"
        ),
        "second account",
    )?;
    let duplicate_cross_account = rehash_position_snapshot(&duplicate_cross_account)?;
    assert_eq!(
        rejected_code(&duplicate_cross_account),
        Err(PositionErrorCode::DuplicateLot)
    );

    let zero_version_with_lots = replace_once(
        source,
        "\"account_id\":\"account-a\",\"version\":1",
        "\"account_id\":\"account-a\",\"version\":0",
        "account version",
    )?;
    let zero_version_with_lots = rehash_position_snapshot(&zero_version_with_lots)?;
    assert_eq!(
        rejected_code(&zero_version_with_lots),
        Err(PositionErrorCode::InvalidVersion)
    );

    let wrong_payload = replace_once(source, &payload_hash, &"a".repeat(64), "payload hash")?;
    let wrong_payload = rehash_position_snapshot(&wrong_payload)?;
    assert_eq!(
        rejected_code(&wrong_payload),
        Err(PositionErrorCode::InvalidHash)
    );

    let wrong_state = replace_once(source, &state_hash, &"b".repeat(64), "state hash")?;
    assert_eq!(
        rejected_code(&wrong_state),
        Err(PositionErrorCode::InvalidHash)
    );

    let valid_lot = lot("lot-1", 5, 100_000, 1)?;
    let wrong_contract_hash = "a".repeat(64);
    let invalid_payload_snapshot = snapshot_from_accounts([(
        "account-a",
        AccountPositionSnapshotV1::new(
            "account-a".to_owned(),
            1,
            wrong_contract_hash,
            vec![valid_lot.clone()],
        )?,
    )])?;
    let encoded = encode_position_snapshot(&invalid_payload_snapshot)?;
    assert_eq!(rejected_code(&encoded), Err(PositionErrorCode::InvalidHash));

    let duplicate_payload =
        compute_payload_hash("account-a", 1, &[valid_lot.clone(), valid_lot.clone()])?;
    let duplicate_snapshot = snapshot_from_accounts([(
        "account-a",
        AccountPositionSnapshotV1::new(
            "account-a".to_owned(),
            1,
            duplicate_payload,
            vec![valid_lot.clone(), valid_lot],
        )?,
    )])?;
    let encoded = encode_position_snapshot(&duplicate_snapshot)?;
    assert_eq!(
        rejected_code(&encoded),
        Err(PositionErrorCode::DuplicateLot)
    );

    let empty_payload = compute_payload_hash("account-a", 0, &[])?;
    let zero_version_snapshot = snapshot_from_accounts([(
        "account-a",
        AccountPositionSnapshotV1::new("account-a".to_owned(), 0, empty_payload, vec![])?,
    )])?;
    let encoded = encode_position_snapshot(&zero_version_snapshot)?;
    assert_eq!(
        decode_expect_ok("zero-version-empty", &encoded)?,
        zero_version_snapshot
    );

    let oversized_version = u64::try_from(i64::MAX)?
        .checked_add(1)
        .ok_or("version overflow")?;
    assert_eq!(
        AccountPositionSnapshotV1::new(
            "account-a".to_owned(),
            oversized_version,
            "a".repeat(64),
            vec![],
        )
        .map(|_| ())
        .map_err(|failure| failure.code()),
        Err(PositionErrorCode::InvalidVersion)
    );

    let maximum_version = u64::try_from(i64::MAX)?;
    let maximum = max_boundary_lot()?;
    let maximum_payload = compute_payload_hash("account-a", maximum_version, &[maximum])?;
    let maximum_snapshot = snapshot_from_accounts([(
        "account-a",
        AccountPositionSnapshotV1::new(
            "account-a".to_owned(),
            maximum_version,
            maximum_payload,
            vec![max_boundary_lot()?],
        )?,
    )])?;
    let encoded = encode_position_snapshot(&maximum_snapshot)?;
    assert_eq!(
        decode_expect_ok("maximum-boundary", &encoded)?,
        maximum_snapshot
    );
    Ok(())
}

#[test]
fn store_candidate_rejects_cross_account_duplicate_lot_closure() -> TestResult<()> {
    let shared = lot("lot-shared", 5, 100_000, 1)?;
    let mut store = InMemoryPositionLotStore::empty();
    let before = store.capture_snapshot()?;
    store.prepare_lots("account-b", 1, vec![shared.clone()])?;
    assert_eq!(store.capture_snapshot()?, before);

    store.commit("account-a", 1, vec![shared.clone()])?;
    let committed = store.capture_snapshot()?;
    assert_eq!(
        store
            .prepare_lots("account-b", 1, vec![shared.clone()])
            .map(|_| ())
            .map_err(|failure| failure.code()),
        Err(PositionErrorCode::DuplicateLot)
    );
    assert_eq!(store.capture_snapshot()?, committed);
    assert_eq!(store.committed_version("account-b"), 0);

    let mut delayed_store = InMemoryPositionLotStore::empty();
    let mut delayed = delayed_store.prepare_lots("account-b", 1, vec![shared.clone()])?;
    delayed_store.commit("account-a", 1, vec![shared])?;
    let before_publish = delayed_store.capture_snapshot()?;
    assert_eq!(
        delayed_store
            .publish_prepared(&mut delayed)
            .map_err(|failure| failure.code()),
        Err(PositionErrorCode::DuplicateLot)
    );
    assert_eq!(delayed_store.capture_snapshot()?, before_publish);
    assert_eq!(delayed_store.committed_version("account-b"), 0);
    Ok(())
}

fn max_boundary_lot() -> TestResult<PositionLotV1> {
    let account = "a".repeat(MAX_ACCOUNT_BYTES);
    assert_eq!(account.len(), MAX_ACCOUNT_BYTES);
    let identifier = "x".repeat(MAX_IDENTIFIER_BYTES);
    assert_eq!(identifier.len(), MAX_IDENTIFIER_BYTES);
    Ok(PositionLotV1::new(
        identifier.clone(),
        identifier.clone(),
        u64::try_from(i64::MAX)?,
        u64::try_from(i64::MAX)?,
        Money::from_minor_units(i64::MAX),
        identifier,
    )?)
}

fn snapshot_from_accounts<const N: usize>(
    accounts: [(&str, AccountPositionSnapshotV1); N],
) -> TestResult<RuntimePositionSnapshotV1> {
    let mut map = BTreeMap::new();
    for (key, account) in accounts {
        map.insert(key.to_owned(), account);
    }
    Ok(RuntimePositionSnapshotV1::new(map)?)
}

fn lot(id: &str, quantity: u64, cost: i64, opened_tick: u64) -> TestResult<PositionLotV1> {
    Ok(PositionLotV1::new(
        id.to_owned(),
        "equity:A".to_owned(),
        quantity,
        opened_tick,
        Money::from_minor_units(cost),
        format!("fill-{id}"),
    )?)
}

fn compute_payload_hash(
    account_id: &str,
    version: u64,
    lots: &[PositionLotV1],
) -> TestResult<String> {
    let mut digest = Sha256::new();
    update(&mut digest, account_id);
    update(&mut digest, &version.to_string());
    for lot in lots {
        update(&mut digest, lot.lot_id());
        update(&mut digest, lot.instrument_id());
        update(&mut digest, &lot.signed_quantity().to_string());
        update(&mut digest, &lot.opened_tick().to_string());
        update(&mut digest, &lot.cost_per_unit().minor_units().to_string());
        update(&mut digest, lot.source_fill_id());
    }
    Ok(format!("{:x}", digest.finalize()))
}

fn rehash_position_snapshot(source: &str) -> TestResult<String> {
    let value: serde_json::Value = serde_json::from_str(source)?;
    let accounts = value
        .get("accounts")
        .and_then(serde_json::Value::as_array)
        .ok_or("snapshot accounts are not an array")?;
    let mut accounts = accounts.iter().collect::<Vec<_>>();
    accounts.sort_by(|left, right| {
        left.get("account_id")
            .and_then(serde_json::Value::as_str)
            .cmp(&right.get("account_id").and_then(serde_json::Value::as_str))
    });
    let mut writer = CanonicalWriter::new("SECTOR_BOURSE_RUNTIME_POSITION_SNAPSHOT_V1")?;
    writer.text(&accounts.len().to_string())?;
    for account in accounts {
        writer.text(value_str(account, "account_id")?)?;
        writer.text(&value_number(account, "version")?)?;
        writer.text(value_str(account, "payload_hash")?)?;
        let lots = account
            .get("lots")
            .and_then(serde_json::Value::as_array)
            .ok_or("snapshot lots are not an array")?;
        writer.text(&lots.len().to_string())?;
        for lot in lots {
            writer.text(value_str(lot, "lot_id")?)?;
            writer.text(value_str(lot, "instrument_id")?)?;
            writer.text(&value_number(lot, "signed_quantity")?)?;
            writer.text(&value_number(lot, "opened_tick")?)?;
            writer.text(&value_number(lot, "cost_per_unit")?)?;
            writer.text(value_str(lot, "source_fill_id")?)?;
        }
    }
    let state_hash = writer.finish_hex();
    let old_hash = value_str(&value, "state_hash")?;
    replace_once(
        source,
        &format!("\"state_hash\":\"{old_hash}\""),
        &format!("\"state_hash\":\"{state_hash}\""),
        "snapshot state hash",
    )
}

fn value_str<'a>(value: &'a serde_json::Value, field: &str) -> TestResult<&'a str> {
    value
        .get(field)
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| format!("missing string field {field}").into())
}

fn value_number(value: &serde_json::Value, field: &str) -> TestResult<String> {
    value
        .get(field)
        .and_then(serde_json::Value::as_number)
        .map(ToString::to_string)
        .ok_or_else(|| format!("missing numeric field {field}").into())
}

fn update(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
    digest.update(length.to_be_bytes());
    digest.update(bytes);
}

fn verify_random_truncations(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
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
        )?;
    }
    Ok(())
}

fn verify_random_bit_flips(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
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
        )?;
    }
    Ok(())
}

fn verify_random_replacements(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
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
        )?;
    }
    Ok(())
}

fn verify_random_insertions(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let boundaries: Vec<usize> = canonical
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(canonical.len()))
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
        )?;
    }
    Ok(())
}

fn verify_random_deletions(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let characters: Vec<(usize, usize)> = canonical
        .char_indices()
        .map(|(index, character)| (index, character.len_utf8()))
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
        )?;
    }
    Ok(())
}

fn assert_rejected_without_panic(case: &str, source: &str) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode_position_snapshot(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(failure_context(
            case,
            "corrupted position snapshot unexpectedly decoded as Ok",
            source,
        )),
        Err(payload) => Err(failure_context(
            case,
            &format!("decoder panicked: {}", panic_message(payload)),
            source,
        )),
    }
}

fn decode_expect_ok(label: &str, source: &str) -> TestResult<RuntimePositionSnapshotV1> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode_position_snapshot(source))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(failure)) => Err(format!("{label}: decoder rejected legal input: {failure}").into()),
        Err(payload) => Err(format!(
            "{label}: decoder panicked for legal input: {}",
            panic_message(payload)
        )
        .into()),
    }
}

fn encode_expect_ok(label: &str, snapshot: &RuntimePositionSnapshotV1) -> TestResult<String> {
    match panic::catch_unwind(AssertUnwindSafe(|| encode_position_snapshot(snapshot))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(failure)) => Err(format!("{label}: encoder rejected legal value: {failure}").into()),
        Err(payload) => Err(format!(
            "{label}: encoder panicked for legal value: {}",
            panic_message(payload)
        )
        .into()),
    }
}

fn rejected_code(source: &str) -> Result<(), PositionErrorCode> {
    decode_position_snapshot(source)
        .map(|_| ())
        .map_err(|failure| failure.code())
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

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn string_field(source: &str, field: &str) -> TestResult<String> {
    let value: serde_json::Value = serde_json::from_str(source)?;
    value
        .get(field)
        .and_then(serde_json::Value::as_str)
        .map(str::to_owned)
        .ok_or_else(|| format!("missing string field {field}").into())
}

fn string_at(source: &str, pointer: &str) -> TestResult<String> {
    let value: serde_json::Value = serde_json::from_str(source)?;
    value
        .pointer(pointer)
        .and_then(serde_json::Value::as_str)
        .map(str::to_owned)
        .ok_or_else(|| format!("missing string value at {pointer}").into())
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let replaced = source.replacen(old, new, 1);
    if replaced == source {
        return Err(format!("fixture does not contain {label}").into());
    }
    Ok(replaced)
}

fn flip_hex(value: &str) -> TestResult<String> {
    let mut bytes = value.as_bytes().to_vec();
    let first = bytes.first_mut().ok_or("hash value is empty")?;
    *first = if *first == b'0' { b'1' } else { b'0' };
    Ok(String::from_utf8(bytes)?)
}

fn swap_array_elements(source: &str, marker: &str) -> TestResult<String> {
    let start = source
        .find(marker)
        .ok_or("array marker is missing")?
        .checked_add(marker.len())
        .ok_or("array marker overflow")?;
    let bytes = source.as_bytes();
    let mut depth = 0_usize;
    let mut in_string = false;
    let mut escaped = false;
    let mut first_end = None;
    let mut second_end = None;
    for (index, byte) in bytes.iter().copied().enumerate().skip(start) {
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
            b'[' | b'{' => depth = depth.checked_add(1).ok_or("depth overflow")?,
            b']' if depth == 0 => {
                second_end = Some(index);
                break;
            }
            b']' | b'}' => {
                depth = depth.checked_sub(1).ok_or("unbalanced JSON nesting")?;
            }
            b',' if depth == 0 && first_end.is_none() => first_end = Some(index),
            _ => {}
        }
    }
    let comma = first_end.ok_or("array does not contain two elements")?;
    let end = second_end.ok_or("array closing bracket is missing")?;
    let first = source
        .get(start..comma)
        .ok_or("first array element is invalid")?;
    let second_start = comma.checked_add(1).ok_or("array separator overflow")?;
    let second = source
        .get(second_start..end)
        .ok_or("second array element is invalid")?;
    let mut result = String::with_capacity(source.len());
    result.push_str(source.get(..start).ok_or("array prefix is invalid")?);
    result.push_str(second);
    result.push(',');
    result.push_str(first);
    result.push_str(source.get(end..).ok_or("array suffix is invalid")?);
    Ok(result)
}
