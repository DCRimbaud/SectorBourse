//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/tests/codec_corruption_properties.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   通过公开快照与交易 codec 执行固定 seed 损坏变异，并回归已提交账本状态闭合。
//!
//! 边界与不变量：
//!   测试只使用仓库内小型规范夹具和内存强类型值，不读取存档、文件、Java 或共享文档；
//!   闭合负例使用可重算一致 state_hash 的快照，避免哈希失配掩盖真正缺失的状态校验。
//!
//! 失败语义：
//!   所有损坏输入必须由解码器返回 Err 且不得 panic；状态闭合负例必须返回对应稳定错误码，
//!   不得把超限或业务范围拒绝当作成功。
//!
//! 已知风险：
//!   固定 seed 性质样本只补充定向边界与闭合回归，不替代真实持久化介质或完整变异门禁。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use serde_json::Value;
use sha2::{Digest, Sha256};
use std::any::Any;
use std::collections::BTreeMap;
use std::fmt::Debug;
use std::panic::{self, AssertUnwindSafe};
use sxb_ledger::{
    decode_snapshot, decode_transaction_json, encode_snapshot, encode_transaction_json,
    AccountCode, LedgerError, LedgerErrorCode, LedgerPosting, LedgerSnapshot, LedgerStatus,
    LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::Money;

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const RICH_SNAPSHOT: &str = include_str!("../../../fixtures/ledger/rich-snapshot-v1.json");
const SNAPSHOT_SEED: u64 = 0x4c45_4447_4552_5037;
const TRANSACTION_SEED: u64 = 0x4c45_4454_5850_3707;
const CASES_PER_MUTATION: usize = 96;
const REPLACEMENTS: &[u8] = b"\"\\{}[]:,01x \t\n";

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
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
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

#[test]
fn public_codecs_roundtrip_canonical_fixtures() -> TestResult<()> {
    let snapshot_source = canonical_fixture(RICH_SNAPSHOT);
    let snapshot = decode_snapshot(snapshot_source)?;
    assert_eq!(encode_snapshot(&snapshot)?, snapshot_source);

    let transaction = snapshot
        .transactions_by_account()
        .get("account-rich")
        .and_then(|values| values.first())
        .ok_or("rich snapshot transaction is missing")?;
    let transaction_source = encode_transaction_json(transaction)?;
    assert_eq!(decode_transaction_json(&transaction_source)?, *transaction);
    Ok(())
}

#[test]
fn fixed_seed_mutations_reject_corruption_or_roundtrip_exactly() -> TestResult<()> {
    let snapshot_source = canonical_fixture(RICH_SNAPSHOT);
    let snapshot = decode_snapshot(snapshot_source)?;
    let transaction = snapshot
        .transactions_by_account()
        .get("account-rich")
        .and_then(|values| values.first())
        .ok_or("rich snapshot transaction is missing")?;
    let transaction_source = encode_transaction_json(transaction)?;

    verify_codec(
        "ledger-snapshot",
        SNAPSHOT_SEED,
        snapshot_source,
        decode_snapshot,
        encode_snapshot,
        false,
    )?;
    verify_codec(
        "ledger-transaction",
        TRANSACTION_SEED,
        &transaction_source,
        decode_transaction_json,
        encode_transaction_json,
        true,
    )?;
    Ok(())
}

#[test]
fn targeted_duplicate_missing_version_and_encoding_corruption_fail_closed() -> TestResult<()> {
    let snapshot = canonical_fixture(RICH_SNAPSHOT);
    let decoded = decode_snapshot(snapshot)?;
    let transaction = decoded
        .transactions_by_account()
        .get("account-rich")
        .and_then(|values| values.first())
        .ok_or("rich snapshot transaction is missing")?;
    let transaction = encode_transaction_json(transaction)?;

    let snapshot_cases = vec![
        ("empty", String::new()),
        ("whitespace-only", " \t\r\n".to_owned()),
        ("non-object-root", "[]".to_owned()),
        (
            "unknown-schema-version",
            replace_once(
                snapshot,
                "\"schema_version\":1",
                "\"schema_version\":2",
                "schema version",
            )?,
        ),
        (
            "unknown-canonical-version",
            replace_once(
                snapshot,
                "\"canonical_encoding_version\":1",
                "\"canonical_encoding_version\":2",
                "canonical version",
            )?,
        ),
        (
            "duplicate-version-field",
            replace_once(
                snapshot,
                "\"schema_version\":1",
                "\"schema_version\":1,\"schema_version\":1",
                "schema version",
            )?,
        ),
        (
            "unknown-field",
            replace_once(
                snapshot,
                "{\"schema_version\":1",
                "{\"unexpected\":0,\"schema_version\":1",
                "top-level object",
            )?,
        ),
        (
            "escaped-schema-key",
            replace_once(
                snapshot,
                "{\"schema_version\":1",
                "{\"\\u0073chema_version\":1",
                "top-level object",
            )?,
        ),
        (
            "missing-state-hash",
            json_remove_top_level_field(snapshot, "state_hash")?,
        ),
        (
            "missing-required-nullable",
            replace_once(
                snapshot,
                "\"source_event_id\":\"event-\\\"slash\\\\1\",",
                "",
                "nullable field",
            )?,
        ),
        (
            "noncanonical-whitespace",
            replace_once(snapshot, "{", "{ ", "top-level object opener")?,
        ),
        ("duplicate-posting", duplicate_first_posting(snapshot)?),
        ("duplicate-account", duplicate_first_account(snapshot)?),
    ];
    for (label, source) in snapshot_cases {
        assert_decode_rejected(&format!("snapshot/{label}"), &source, decode_snapshot)?;
    }

    let transaction_cases = vec![
        ("empty", String::new()),
        (
            "unknown-kind",
            replace_once(
                &transaction,
                "\"kind\":\"OPENING_BALANCE\"",
                "\"kind\":\"UNKNOWN_KIND\"",
                "transaction kind",
            )?,
        ),
        (
            "unknown-status",
            replace_once(
                &transaction,
                "\"status\":\"COMMITTED\"",
                "\"status\":\"UNKNOWN_STATUS\"",
                "transaction status",
            )?,
        ),
        (
            "duplicate-key",
            replace_once(
                &transaction,
                "\"transaction_id\":\"tx-rich-1\"",
                "\"transaction_id\":\"tx-rich-1\",\"transaction_id\":\"tx-rich-1\"",
                "transaction id",
            )?,
        ),
        (
            "missing-required-nullable",
            replace_once(
                &transaction,
                "\"source_event_id\":\"event-\\\"slash\\\\1\",",
                "",
                "nullable source event",
            )?,
        ),
        (
            "noncanonical-whitespace",
            replace_once(&transaction, "{", "{ ", "transaction object opener")?,
        ),
        (
            "duplicate-posting",
            duplicate_first_transaction_posting(&transaction)?,
        ),
        (
            "tick-declaration-overflow",
            replace_once(
                &transaction,
                "\"tick\":7",
                "\"tick\":9223372036854775808",
                "tick",
            )?,
        ),
        (
            "settlement-version-overflow",
            replace_once(
                &transaction,
                "\"settlement_cashflow_version\":1",
                "\"settlement_cashflow_version\":2147483648",
                "settlement version",
            )?,
        ),
    ];
    for (label, source) in transaction_cases {
        assert_decode_rejected(
            &format!("transaction/{label}"),
            &source,
            decode_transaction_json,
        )?;
    }
    Ok(())
}

#[test]
fn semantic_reference_amount_quantity_hash_and_fence_corruption_fail_closed() -> TestResult<()> {
    let snapshot = canonical_fixture(RICH_SNAPSHOT);
    let decoded = decode_snapshot(snapshot)?;
    let transaction = decoded
        .transactions_by_account()
        .get("account-rich")
        .and_then(|values| values.first())
        .ok_or("rich snapshot transaction is missing")?;
    let transaction_json = encode_transaction_json(transaction)?;

    let cases = vec![
        (
            "reference/account-mismatch",
            replace_once(
                snapshot,
                "\"account_id\":\"account-rich\"",
                "\"account_id\":\"account-other\"",
                "snapshot account id",
            )?,
            LedgerErrorCode::InvalidPosting,
        ),
        (
            "hash/state-hash",
            replace_once(
                snapshot,
                "4eff4c84dc6a158de2e848274f9bf781f8f46451fab07f3b430a30926fc46df3",
                &"0".repeat(64),
                "snapshot state hash",
            )?,
            LedgerErrorCode::InvalidPosting,
        ),
        (
            "amount/unbalanced",
            replace_once(
                snapshot,
                "\"debit_minor_units\":12345",
                "\"debit_minor_units\":12346",
                "posting debit amount",
            )?,
            LedgerErrorCode::UnbalancedTransaction,
        ),
        (
            "quantity/non-positive",
            replace_once(
                snapshot,
                "\"quantity_units\":5",
                "\"quantity_units\":0",
                "posting quantity",
            )?,
            LedgerErrorCode::InvalidPosting,
        ),
        (
            "fence/version-mismatch",
            replace_once(
                snapshot,
                "\"settlement_cashflow_version\":1",
                "\"settlement_cashflow_version\":2",
                "transaction settlement version",
            )?,
            LedgerErrorCode::InvalidAuditFence,
        ),
        (
            "posting/duplicate",
            duplicate_first_posting(snapshot)?,
            LedgerErrorCode::DuplicatePosting,
        ),
    ];
    for (label, source, expected) in cases {
        assert_error_code(
            &format!("snapshot/{label}"),
            &source,
            decode_snapshot,
            expected,
        )?;
    }

    let transaction_cases = vec![
        (
            "amount/unbalanced",
            replace_once(
                &transaction_json,
                "\"debit_minor_units\":12345",
                "\"debit_minor_units\":12346",
                "transaction debit amount",
            )?,
            LedgerErrorCode::UnbalancedTransaction,
        ),
        (
            "quantity/non-positive",
            replace_once(
                &transaction_json,
                "\"quantity_units\":5",
                "\"quantity_units\":0",
                "transaction quantity",
            )?,
            LedgerErrorCode::InvalidPosting,
        ),
        (
            "fence/version-mismatch",
            replace_once(
                &transaction_json,
                "\"settlement_cashflow_version\":1",
                "\"settlement_cashflow_version\":2",
                "transaction settlement version",
            )?,
            LedgerErrorCode::InvalidAuditFence,
        ),
        (
            "posting/duplicate",
            duplicate_first_transaction_posting(&transaction_json)?,
            LedgerErrorCode::DuplicatePosting,
        ),
    ];
    for (label, source, expected) in transaction_cases {
        assert_error_code(
            &format!("transaction/{label}"),
            &source,
            decode_transaction_json,
            expected,
        )?;
    }
    Ok(())
}

#[test]
fn state_closure_regressions_reject_self_consistent_but_unrestorable_snapshots() -> TestResult<()> {
    let prepared = opening(
        "account-a",
        "tx-prepared",
        "key-prepared",
        1,
        LedgerStatus::Prepared,
    )?;
    let source = encode_snapshot(&LedgerSnapshot::new(map_one("account-a", vec![prepared]))?)?;
    assert_error_code(
        "closure/non-committed",
        &source,
        decode_snapshot,
        LedgerErrorCode::InvalidTransactionStatus,
    )?;

    let source = encode_snapshot(&LedgerSnapshot::new(BTreeMap::from([(
        "account-empty".to_owned(),
        Vec::new(),
    )]))?)?;
    assert_error_code(
        "closure/empty-account-partition",
        &source,
        decode_snapshot,
        LedgerErrorCode::InvalidPosting,
    )?;

    let later = opening(
        "account-order",
        "tx-later",
        "key-later",
        2,
        LedgerStatus::Committed,
    )?;
    let earlier = opening(
        "account-order",
        "tx-earlier",
        "key-earlier",
        1,
        LedgerStatus::Committed,
    )?;
    let source = encode_snapshot(&LedgerSnapshot::new(map_one(
        "account-order",
        vec![later, earlier],
    ))?)?;
    assert_error_code(
        "closure/noncanonical-transaction-order",
        &source,
        decode_snapshot,
        LedgerErrorCode::InvalidPosting,
    )?;

    let duplicate_id = BTreeMap::from([
        (
            "account-a".to_owned(),
            vec![opening(
                "account-a",
                "tx-shared",
                "key-a",
                1,
                LedgerStatus::Committed,
            )?],
        ),
        (
            "account-b".to_owned(),
            vec![opening(
                "account-b",
                "tx-shared",
                "key-b",
                1,
                LedgerStatus::Committed,
            )?],
        ),
    ]);
    let source = encode_snapshot(&LedgerSnapshot::new(duplicate_id)?)?;
    assert_error_code(
        "closure/duplicate-transaction-id",
        &source,
        decode_snapshot,
        LedgerErrorCode::TransactionIdConflict,
    )?;

    let duplicate_key = BTreeMap::from([
        (
            "account-a".to_owned(),
            vec![opening(
                "account-a",
                "tx-a",
                "shared-key",
                1,
                LedgerStatus::Committed,
            )?],
        ),
        (
            "account-b".to_owned(),
            vec![opening(
                "account-b",
                "tx-b",
                "shared-key",
                1,
                LedgerStatus::Committed,
            )?],
        ),
    ]);
    let source = encode_snapshot(&LedgerSnapshot::new(duplicate_key)?)?;
    assert_error_code(
        "closure/duplicate-idempotency-key",
        &source,
        decode_snapshot,
        LedgerErrorCode::IdempotencyKeyConflict,
    )?;

    let cash_out =
        LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(10))?;
    let external_in =
        LedgerPosting::debit_posting(AccountCode::ExternalFleet, Money::from_minor_units(10))?;
    let withdrawal = LedgerTransaction::new(
        "tx-withdraw".to_owned(),
        "account-negative".to_owned(),
        "key-withdraw".to_owned(),
        1,
        LedgerTransactionKind::Withdrawal,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        vec![external_in, cash_out],
    )?;
    let source = encode_snapshot(&LedgerSnapshot::new(map_one(
        "account-negative",
        vec![withdrawal],
    ))?)?;
    assert_error_code(
        "closure/negative-cash",
        &source,
        decode_snapshot,
        LedgerErrorCode::NegativeCashSubaccount,
    )?;
    Ok(())
}

fn verify_codec<T>(
    name: &str,
    seed: u64,
    canonical: &str,
    decode: fn(&str) -> Result<T, LedgerError>,
    encode: fn(&T) -> Result<String, LedgerError>,
    allow_canonical_alternate: bool,
) -> TestResult<()>
where
    T: Debug + PartialEq,
{
    let decoded = decode_expect_ok(&format!("{name}/legal"), canonical, decode)?;
    assert_eq!(
        encode(&decoded)?,
        canonical,
        "{name}: canonical bytes changed"
    );
    assert_eq!(
        decode_expect_ok(&format!("{name}/roundtrip"), canonical, decode)?,
        decoded
    );

    let mut rng = DeterministicRng::new(seed);
    let mut rejected = 0_usize;
    for case_index in 0..CASES_PER_MUTATION {
        let end = rng.bounded(canonical.len());
        let source = canonical
            .get(..end)
            .ok_or("truncation boundary escaped canonical fixture")?;
        let accepted_alternate = assert_mutation_outcome(
            &format!("{name}/truncate/seed={seed:#018x}/case={case_index}/end={end}"),
            source,
            decode,
            encode,
            false,
        )?;
        assert!(!accepted_alternate);
        rejected = rejected.saturating_add(1);
    }
    if rejected == 0 {
        return Err(format!("{name}: truncation loop produced no rejected sample").into());
    }

    let mut rng = DeterministicRng::new(seed ^ 0x4249_545f_464c_4950);
    let mut rejected = 0_usize;
    for case_index in 0..CASES_PER_MUTATION {
        let offset = rng.bounded(canonical.len());
        let bit = rng.bounded(7);
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("bit flip offset escaped canonical fixture")?;
        *target ^= 1_u8 << bit;
        let source = String::from_utf8(bytes)?;
        let accepted_alternate = assert_mutation_outcome(
            &format!(
                "{name}/bit-flip/seed={seed:#018x}/case={case_index}/offset={offset}/bit={bit}"
            ),
            &source,
            decode,
            encode,
            allow_canonical_alternate,
        )?;
        if !accepted_alternate {
            rejected = rejected.saturating_add(1);
        }
    }
    if rejected == 0 {
        return Err(format!("{name}: bit-flip loop produced no rejected sample").into());
    }

    let mut rng = DeterministicRng::new(seed ^ 0x5245_504c_4143_4531);
    let mut rejected = 0_usize;
    for case_index in 0..CASES_PER_MUTATION {
        let offset = rng.bounded(canonical.len());
        let replacement_index = rng.bounded(REPLACEMENTS.len());
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("replacement offset escaped canonical fixture")?;
        let original = *target;
        let candidate = REPLACEMENTS
            .get(replacement_index)
            .copied()
            .ok_or("replacement index escaped table")?;
        let replacement = if candidate == original {
            if candidate == b'\n' {
                b' '
            } else {
                b'\n'
            }
        } else {
            candidate
        };
        *target = replacement;
        let source = String::from_utf8(bytes)?;
        let accepted_alternate = assert_mutation_outcome(
            &format!(
                "{name}/replace/seed={seed:#018x}/case={case_index}/offset={offset}/byte={:#04x}",
                replacement
            ),
            &source,
            decode,
            encode,
            allow_canonical_alternate,
        )?;
        if !accepted_alternate {
            rejected = rejected.saturating_add(1);
        }
    }
    if rejected == 0 {
        return Err(format!("{name}: replacement loop produced no rejected sample").into());
    }

    let mut rng = DeterministicRng::new(seed ^ 0x494e_5345_5254_3031);
    let mut rejected = 0_usize;
    for case_index in 0..CASES_PER_MUTATION {
        let position = rng.bounded(canonical.len().saturating_add(1));
        let inserted = REPLACEMENTS
            .get(rng.bounded(REPLACEMENTS.len()))
            .copied()
            .ok_or("inserted byte index escaped table")?;
        let mut bytes = canonical.as_bytes().to_vec();
        bytes.insert(position, inserted);
        let source = String::from_utf8(bytes)?;
        let accepted_alternate = assert_mutation_outcome(
            &format!(
                "{name}/insert/seed={seed:#018x}/case={case_index}/position={position}/byte={inserted:#04x}"
            ),
            &source,
            decode,
            encode,
            allow_canonical_alternate,
        )?;
        if !accepted_alternate {
            rejected = rejected.saturating_add(1);
        }
    }
    if rejected == 0 {
        return Err(format!("{name}: insertion loop produced no rejected sample").into());
    }

    let mut rng = DeterministicRng::new(seed ^ 0x4445_4c45_5445_3031);
    let mut rejected = 0_usize;
    for case_index in 0..CASES_PER_MUTATION {
        let position = rng.bounded(canonical.len());
        let mut bytes = canonical.as_bytes().to_vec();
        let removed = bytes.remove(position);
        let source = String::from_utf8(bytes)?;
        let accepted_alternate = assert_mutation_outcome(
            &format!(
                "{name}/delete/seed={seed:#018x}/case={case_index}/position={position}/byte={removed:#04x}"
            ),
            &source,
            decode,
            encode,
            allow_canonical_alternate,
        )?;
        if !accepted_alternate {
            rejected = rejected.saturating_add(1);
        }
    }
    if rejected == 0 {
        return Err(format!("{name}: deletion loop produced no rejected sample").into());
    }
    Ok(())
}

fn decode_expect_ok<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, LedgerError>,
) -> TestResult<T> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(error)) => Err(format!("{case}: legal input rejected: {error:?}").into()),
        Err(payload) => Err(format!("{case}: decoder panicked: {}", panic_message(payload)).into()),
    }
}

fn assert_decode_rejected<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, LedgerError>,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(format!(
            "{case}: corrupted input decoded successfully; bytes={}; sha256={:x}",
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{case}: decoder panicked: {}; bytes={}; sha256={:x}",
            panic_message(payload),
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
    }
}

fn assert_mutation_outcome<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, LedgerError>,
    encode: fn(&T) -> Result<String, LedgerError>,
    allow_canonical_alternate: bool,
) -> TestResult<bool> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(_)) => Ok(false),
        Ok(Ok(value)) if allow_canonical_alternate => {
            // 独立交易没有外部状态哈希；字符串值变化可能构成另一笔合法交易，但必须逐字节规范往返。
            let encoded = encode(&value)?;
            if encoded != source {
                return Err(format!(
                    "{case}: accepted mutation did not roundtrip canonically; bytes={}; sha256={:x}",
                    source.len(),
                    Sha256::digest(source.as_bytes())
                )
                .into());
            }
            Ok(true)
        }
        Ok(Ok(_)) => Err(format!(
            "{case}: corrupted input decoded successfully; bytes={}; sha256={:x}",
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{case}: decoder panicked: {}; bytes={}; sha256={:x}",
            panic_message(payload),
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
    }
}

fn assert_error_code<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, LedgerError>,
    expected: LedgerErrorCode,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(error)) if error.code() == expected => Ok(()),
        Ok(Err(error)) => Err(format!(
            "{case}: expected {expected:?}, got {:?}; sha256={:x}",
            error.code(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Ok(Ok(_)) => Err(format!(
            "{case}: corrupted input decoded successfully; sha256={:x}",
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{case}: decoder panicked: {}; sha256={:x}",
            panic_message(payload),
            Sha256::digest(source.as_bytes())
        )
        .into()),
    }
}

fn opening(
    account_id: &str,
    transaction_id: &str,
    idempotency_key: &str,
    tick: u64,
    status: LedgerStatus,
) -> Result<LedgerTransaction, LedgerError> {
    let debit = LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(100))?;
    let credit =
        LedgerPosting::credit_posting(AccountCode::ExternalFleet, Money::from_minor_units(100))?;
    LedgerTransaction::new(
        transaction_id.to_owned(),
        account_id.to_owned(),
        idempotency_key.to_owned(),
        tick,
        LedgerTransactionKind::OpeningBalance,
        status,
        None,
        None,
        None,
        None,
        vec![credit, debit],
    )
}

fn map_one(
    account_id: &str,
    transactions: Vec<LedgerTransaction>,
) -> BTreeMap<String, Vec<LedgerTransaction>> {
    BTreeMap::from([(account_id.to_owned(), transactions)])
}

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let changed = source.replacen(old, new, 1);
    if changed == source {
        return Err(format!("fixture is missing required {label}").into());
    }
    Ok(changed)
}

fn json_remove_top_level_field(source: &str, key: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value
        .as_object_mut()
        .ok_or("snapshot JSON root is not an object")?;
    if object.remove(key).is_none() {
        return Err(format!("snapshot field {key} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn duplicate_first_posting(source: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let postings = value
        .get_mut("accounts")
        .and_then(Value::as_array_mut)
        .and_then(|accounts| accounts.first_mut())
        .and_then(|account| account.get_mut("transactions"))
        .and_then(Value::as_array_mut)
        .and_then(|transactions| transactions.first_mut())
        .and_then(|transaction| transaction.get_mut("postings"))
        .and_then(Value::as_array_mut)
        .ok_or("snapshot postings array is missing")?;
    let posting = postings
        .first()
        .cloned()
        .ok_or("snapshot posting is missing")?;
    postings.push(posting);
    Ok(serde_json::to_string(&value)?)
}

fn duplicate_first_transaction_posting(source: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let postings = value
        .get_mut("postings")
        .and_then(Value::as_array_mut)
        .ok_or("transaction postings array is missing")?;
    let posting = postings
        .first()
        .cloned()
        .ok_or("transaction posting is missing")?;
    postings.push(posting);
    Ok(serde_json::to_string(&value)?)
}

fn duplicate_first_account(source: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let accounts = value
        .get_mut("accounts")
        .and_then(Value::as_array_mut)
        .ok_or("snapshot accounts array is missing")?;
    let account = accounts
        .first()
        .cloned()
        .ok_or("snapshot account is missing")?;
    accounts.push(account);
    Ok(serde_json::to_string(&value)?)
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
