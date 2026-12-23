//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/codec.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   为完整账本快照和嵌套账本交易提供严格规范 JSON V1 编解码。
//!
//! 边界与不变量：
//!   只接受规范领域文本，不访问文件、StateStore generation、游戏、UI 或 JNI。
//!
//! 已知风险：
//!   未知或缺失字段、重复键、范围错误、哈希不符、非规范 round-trip 和超限输入都必须失败。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END
use crate::contracts::{AccountCode, LedgerStatus, LedgerTransactionKind};
use crate::{
    InMemoryLedger, LedgerError, LedgerErrorCode, LedgerPosting, LedgerSnapshot, LedgerTransaction,
};
use serde::de::Deserializer;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
use sxb_types::Money;

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_BYTES: usize = 16 * 1024 * 1024;

/// 把完整快照编码为精确规范 JSON V1 文档。
pub fn encode_snapshot(snapshot: &LedgerSnapshot) -> Result<String, LedgerError> {
    let mut result = String::with_capacity(2048);
    result.push('{');
    append_u32(&mut result, "schema_version", SCHEMA_VERSION, true)?;
    append_u32(
        &mut result,
        "canonical_encoding_version",
        CANONICAL_ENCODING_VERSION,
        false,
    )?;
    append_key(&mut result, "accounts", false)?;
    result.push('[');
    for (index, (account_id, transactions)) in snapshot.transactions_by_account().iter().enumerate()
    {
        if index > 0 {
            result.push(',');
        }
        append_account(&mut result, account_id, transactions)?;
    }
    result.push(']');
    append_string(&mut result, "state_hash", snapshot.state_hash(), false)?;
    result.push('}');
    if result.len() > MAX_CANONICAL_BYTES {
        return Err(codec_error(
            "ledger snapshot exceeds the 16 MiB canonical limit",
        ));
    }
    Ok(result)
}

/// 解码并验证一份精确规范 JSON V1 账本快照。
pub fn decode_snapshot(source: &str) -> Result<LedgerSnapshot, LedgerError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_error(
            "ledger snapshot exceeds the 16 MiB canonical limit",
        ));
    }
    let document: SnapshotDocument = serde_json::from_str(source)
        .map_err(|error| codec_error(format!("invalid canonical ledger JSON: {error}")))?;
    let snapshot = decode_snapshot_document(document)?;
    if encode_snapshot(&snapshot)? != source {
        return Err(codec_error("ledger snapshot is not canonical"));
    }
    Ok(snapshot)
}

/// 把完整账本快照编码为版本化二进制快照。
pub fn encode_snapshot_binary(snapshot: &LedgerSnapshot) -> Result<Vec<u8>, LedgerError> {
    let document = snapshot_document(snapshot)?;
    encode_binary_snapshot(BinarySnapshotKind::Ledger, &document, MAX_CANONICAL_BYTES).map_err(
        |failure| codec_error(format!("ledger snapshot binary encoding failed: {failure}")),
    )
}

/// 严格解码版本化二进制账本快照并重算全部身份和状态哈希。
pub fn decode_snapshot_binary(source: &[u8]) -> Result<LedgerSnapshot, LedgerError> {
    let document: SnapshotDocument =
        decode_binary_snapshot(BinarySnapshotKind::Ledger, source, MAX_CANONICAL_BYTES).map_err(
            |failure| codec_error(format!("ledger snapshot binary decoding failed: {failure}")),
        )?;
    decode_snapshot_document(document)
}

fn decode_snapshot_document(document: SnapshotDocument) -> Result<LedgerSnapshot, LedgerError> {
    if document.schema_version != SCHEMA_VERSION {
        return Err(codec_error("schema_version mismatch"));
    }
    if document.canonical_encoding_version != CANONICAL_ENCODING_VERSION {
        return Err(codec_error("canonical_encoding_version mismatch"));
    }

    let mut accounts = BTreeMap::new();
    for account in document.accounts {
        let mut transactions = Vec::with_capacity(account.transactions.len());
        for transaction in account.transactions {
            transactions.push(decode_transaction_document(transaction)?);
        }
        if accounts.insert(account.account_id, transactions).is_some() {
            return Err(codec_error("duplicate ledger account"));
        }
    }
    let snapshot = LedgerSnapshot::new(accounts)?;
    if snapshot.state_hash() != document.state_hash {
        return Err(codec_error("ledger snapshot hash mismatch"));
    }
    // 快照是已提交账本的状态载体，必须同时满足恢复入口的全部闭合条件。
    InMemoryLedger::restore_snapshot(&snapshot)?;
    Ok(snapshot)
}

/// 把一笔账本交易编码为精确嵌套规范 JSON 对象。
pub fn encode_transaction_json(transaction: &LedgerTransaction) -> Result<String, LedgerError> {
    let mut result = String::with_capacity(2048);
    append_transaction(&mut result, transaction)?;
    if result.len() > MAX_CANONICAL_BYTES {
        return Err(codec_error(
            "ledger transaction exceeds the 16 MiB canonical limit",
        ));
    }
    Ok(result)
}

/// 解码并验证一份精确嵌套规范账本交易。
pub fn decode_transaction_json(source: &str) -> Result<LedgerTransaction, LedgerError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_error(
            "ledger transaction exceeds the 16 MiB canonical limit",
        ));
    }
    let document: TransactionDocument = serde_json::from_str(source).map_err(|error| {
        codec_error(format!(
            "invalid canonical ledger transaction JSON: {error}"
        ))
    })?;
    let transaction = decode_transaction_document(document)?;
    if encode_transaction_json(&transaction)? != source {
        return Err(codec_error("ledger transaction is not canonical JSON"));
    }
    Ok(transaction)
}

/// 把单笔账本交易编码为版本化二进制快照。
pub fn encode_transaction_binary(transaction: &LedgerTransaction) -> Result<Vec<u8>, LedgerError> {
    encode_binary_snapshot(
        BinarySnapshotKind::Ledger,
        &transaction_document(transaction)?,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        codec_error(format!(
            "ledger transaction binary encoding failed: {failure}"
        ))
    })
}

/// 严格解码版本化二进制账本交易并验证平衡与身份。
pub fn decode_transaction_binary(source: &[u8]) -> Result<LedgerTransaction, LedgerError> {
    let document: TransactionDocument =
        decode_binary_snapshot(BinarySnapshotKind::Ledger, source, MAX_CANONICAL_BYTES).map_err(
            |failure| {
                codec_error(format!(
                    "ledger transaction binary decoding failed: {failure}"
                ))
            },
        )?;
    decode_transaction_document(document)
}

fn snapshot_document(snapshot: &LedgerSnapshot) -> Result<SnapshotDocument, LedgerError> {
    let mut accounts = Vec::with_capacity(snapshot.transactions_by_account().len());
    for (account_id, transactions) in snapshot.transactions_by_account() {
        accounts.push(AccountDocument {
            account_id: account_id.clone(),
            transactions: transactions
                .iter()
                .map(transaction_document)
                .collect::<Result<Vec<_>, _>>()?,
        });
    }
    Ok(SnapshotDocument {
        schema_version: SCHEMA_VERSION,
        canonical_encoding_version: CANONICAL_ENCODING_VERSION,
        accounts,
        state_hash: snapshot.state_hash().to_owned(),
    })
}

fn transaction_document(
    transaction: &LedgerTransaction,
) -> Result<TransactionDocument, LedgerError> {
    let tick = i64::try_from(transaction.tick())
        .map_err(|_| codec_error("transaction tick exceeds signed long"))?;
    let settlement_cashflow_version = transaction
        .settlement_cashflow_version()
        .map(|value| {
            i32::try_from(value)
                .map_err(|_| codec_error("transaction settlement cashflow version exceeds int"))
        })
        .transpose()?;
    Ok(TransactionDocument {
        transaction_id: transaction.transaction_id().to_owned(),
        account_id: transaction.account_id().to_owned(),
        idempotency_key: transaction.idempotency_key().to_owned(),
        tick,
        kind: transaction.kind().persisted_name().to_owned(),
        status: transaction.status().persisted_name().to_owned(),
        source_event_id: RequiredNullable(transaction.source_event_id().map(str::to_owned)),
        source_business_key: RequiredNullable(transaction.source_business_key().map(str::to_owned)),
        termination_batch_identity_hash: RequiredNullable(
            transaction
                .termination_batch_identity_hash()
                .map(str::to_owned),
        ),
        settlement_cashflow_version: RequiredNullable(settlement_cashflow_version),
        postings: transaction
            .postings()
            .iter()
            .map(posting_document)
            .collect::<Result<Vec<_>, _>>()?,
    })
}

fn posting_document(posting: &LedgerPosting) -> Result<PostingDocument, LedgerError> {
    let settlement_cashflow_version = posting
        .settlement_cashflow_version()
        .map(|value| {
            i32::try_from(value)
                .map_err(|_| codec_error("posting settlement cashflow version exceeds int"))
        })
        .transpose()?;
    Ok(PostingDocument {
        account_code: posting.account_code().persisted_name().to_owned(),
        debit_minor_units: posting.debit_amount().minor_units(),
        credit_minor_units: posting.credit_amount().minor_units(),
        instrument_id: RequiredNullable(posting.instrument_id().map(str::to_owned)),
        quantity_units: RequiredNullable(posting.quantity()),
        termination_batch_identity_hash: RequiredNullable(
            posting.termination_batch_identity_hash().map(str::to_owned),
        ),
        settlement_cashflow_version: RequiredNullable(settlement_cashflow_version),
        memo_key: RequiredNullable(posting.memo_key().map(str::to_owned)),
    })
}

fn decode_transaction_document(
    document: TransactionDocument,
) -> Result<LedgerTransaction, LedgerError> {
    let tick = u64::try_from(document.tick)
        .map_err(|_| codec_error("transaction tick must be non-negative"))?;
    let kind = LedgerTransactionKind::from_persisted_name(&document.kind)
        .ok_or_else(|| codec_error("unknown ledger transaction kind"))?;
    let status = LedgerStatus::from_persisted_name(&document.status)
        .ok_or_else(|| codec_error("unknown ledger transaction status"))?;
    let settlement_cashflow_version = optional_positive_u32(
        document.settlement_cashflow_version.0,
        "transaction settlement_cashflow_version",
    )?;
    let mut postings = Vec::with_capacity(document.postings.len());
    for posting in document.postings {
        postings.push(decode_posting(posting)?);
    }
    LedgerTransaction::new(
        document.transaction_id,
        document.account_id,
        document.idempotency_key,
        tick,
        kind,
        status,
        document.source_event_id.0,
        document.source_business_key.0,
        document.termination_batch_identity_hash.0,
        settlement_cashflow_version,
        postings,
    )
}

fn decode_posting(document: PostingDocument) -> Result<LedgerPosting, LedgerError> {
    let account_code = AccountCode::from_persisted_name(&document.account_code)
        .ok_or_else(|| codec_error("unknown ledger account code"))?;
    let settlement_cashflow_version = optional_positive_u32(
        document.settlement_cashflow_version.0,
        "posting settlement_cashflow_version",
    )?;
    LedgerPosting::new(
        account_code,
        Money::from_minor_units(document.debit_minor_units),
        Money::from_minor_units(document.credit_minor_units),
        document.instrument_id.0,
        document.quantity_units.0,
        document.termination_batch_identity_hash.0,
        settlement_cashflow_version,
        document.memo_key.0,
    )
}

fn optional_positive_u32(value: Option<i32>, label: &str) -> Result<Option<u32>, LedgerError> {
    value
        .map(|current| {
            u32::try_from(current)
                .ok()
                .filter(|converted| *converted > 0)
                .ok_or_else(|| codec_error(format!("{label} must be positive")))
        })
        .transpose()
}

fn append_account(
    result: &mut String,
    account_id: &str,
    transactions: &[LedgerTransaction],
) -> Result<(), LedgerError> {
    result.push('{');
    append_string(result, "account_id", account_id, true)?;
    append_key(result, "transactions", false)?;
    result.push('[');
    for (index, transaction) in transactions.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_transaction(result, transaction)?;
    }
    result.push_str("]}");
    Ok(())
}

fn append_transaction(
    result: &mut String,
    transaction: &LedgerTransaction,
) -> Result<(), LedgerError> {
    result.push('{');
    append_string(result, "transaction_id", transaction.transaction_id(), true)?;
    append_string(result, "account_id", transaction.account_id(), false)?;
    append_string(
        result,
        "idempotency_key",
        transaction.idempotency_key(),
        false,
    )?;
    append_u64(result, "tick", transaction.tick(), false)?;
    append_string(result, "kind", transaction.kind().persisted_name(), false)?;
    append_string(
        result,
        "status",
        transaction.status().persisted_name(),
        false,
    )?;
    append_nullable_string(
        result,
        "source_event_id",
        transaction.source_event_id(),
        false,
    )?;
    append_nullable_string(
        result,
        "source_business_key",
        transaction.source_business_key(),
        false,
    )?;
    append_nullable_string(
        result,
        "termination_batch_identity_hash",
        transaction.termination_batch_identity_hash(),
        false,
    )?;
    append_nullable_u32(
        result,
        "settlement_cashflow_version",
        transaction.settlement_cashflow_version(),
        false,
    )?;
    append_key(result, "postings", false)?;
    result.push('[');
    for (index, posting) in transaction.postings().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_posting(result, posting)?;
    }
    result.push_str("]}");
    Ok(())
}

fn append_posting(result: &mut String, posting: &LedgerPosting) -> Result<(), LedgerError> {
    result.push('{');
    append_string(
        result,
        "account_code",
        posting.account_code().persisted_name(),
        true,
    )?;
    append_i64(
        result,
        "debit_minor_units",
        posting.debit_amount().minor_units(),
        false,
    )?;
    append_i64(
        result,
        "credit_minor_units",
        posting.credit_amount().minor_units(),
        false,
    )?;
    append_nullable_string(result, "instrument_id", posting.instrument_id(), false)?;
    append_nullable_i64(result, "quantity_units", posting.quantity(), false)?;
    append_nullable_string(
        result,
        "termination_batch_identity_hash",
        posting.termination_batch_identity_hash(),
        false,
    )?;
    append_nullable_u32(
        result,
        "settlement_cashflow_version",
        posting.settlement_cashflow_version(),
        false,
    )?;
    append_nullable_string(result, "memo_key", posting.memo_key(), false)?;
    result.push('}');
    Ok(())
}

fn append_key(result: &mut String, key: &str, first: bool) -> Result<(), LedgerError> {
    if !first {
        result.push(',');
    }
    append_string_value(result, key)?;
    result.push(':');
    Ok(())
}

fn append_string(
    result: &mut String,
    key: &str,
    value: &str,
    first: bool,
) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    append_string_value(result, value)
}

fn append_nullable_string(
    result: &mut String,
    key: &str,
    value: Option<&str>,
    first: bool,
) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    match value {
        Some(current) => append_string_value(result, current),
        None => {
            result.push_str("null");
            Ok(())
        }
    }
}

fn append_u32(result: &mut String, key: &str, value: u32, first: bool) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    result.push_str(&value.to_string());
    Ok(())
}

fn append_u64(result: &mut String, key: &str, value: u64, first: bool) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    result.push_str(&value.to_string());
    Ok(())
}

fn append_i64(result: &mut String, key: &str, value: i64, first: bool) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    result.push_str(&value.to_string());
    Ok(())
}

fn append_nullable_i64(
    result: &mut String,
    key: &str,
    value: Option<i64>,
    first: bool,
) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    match value {
        Some(current) => result.push_str(&current.to_string()),
        None => result.push_str("null"),
    }
    Ok(())
}

fn append_nullable_u32(
    result: &mut String,
    key: &str,
    value: Option<u32>,
    first: bool,
) -> Result<(), LedgerError> {
    append_key(result, key, first)?;
    match value {
        Some(current) => result.push_str(&current.to_string()),
        None => result.push_str("null"),
    }
    Ok(())
}

fn append_string_value(result: &mut String, value: &str) -> Result<(), LedgerError> {
    result.push('"');
    for character in value.chars() {
        if !(' '..='~').contains(&character) {
            return Err(codec_error("snapshot strings must be visible ASCII"));
        }
        if character == '"' || character == '\\' {
            result.push('\\');
        }
        result.push(character);
    }
    result.push('"');
    Ok(())
}

fn codec_error(message: impl Into<String>) -> LedgerError {
    LedgerError::new(LedgerErrorCode::InvalidPosting, Some(message.into()))
}

#[derive(Clone, Debug, Serialize)]
struct RequiredNullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for RequiredNullable<T>
where
    T: Deserialize<'de>,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    accounts: Vec<AccountDocument>,
    state_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AccountDocument {
    account_id: String,
    transactions: Vec<TransactionDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TransactionDocument {
    transaction_id: String,
    account_id: String,
    idempotency_key: String,
    tick: i64,
    kind: String,
    status: String,
    source_event_id: RequiredNullable<String>,
    source_business_key: RequiredNullable<String>,
    termination_batch_identity_hash: RequiredNullable<String>,
    settlement_cashflow_version: RequiredNullable<i32>,
    postings: Vec<PostingDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PostingDocument {
    account_code: String,
    debit_minor_units: i64,
    credit_minor_units: i64,
    instrument_id: RequiredNullable<String>,
    quantity_units: RequiredNullable<i64>,
    termination_batch_identity_hash: RequiredNullable<String>,
    settlement_cashflow_version: RequiredNullable<i32>,
    memo_key: RequiredNullable<String>,
}

#[cfg(test)]
mod tests {
    use super::{
        decode_snapshot, decode_transaction_json, encode_snapshot, encode_transaction_json,
    };
    use crate::InMemoryLedger;

    const SNAPSHOT_JSON_WITH_EOL: &str =
        include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
    const RICH_SNAPSHOT_JSON_WITH_EOL: &str =
        include_str!("../../../fixtures/ledger/rich-snapshot-v1.json");
    const STATE_HASH: &str = "6ca57a85a7bd4eedbf857dcf3d2f0217a84302e6f3cd6ffb39a76ba2bb0f6f06";
    const RICH_STATE_HASH: &str =
        "4eff4c84dc6a158de2e848274f9bf781f8f46451fab07f3b430a30926fc46df3";

    fn snapshot_json() -> &'static str {
        SNAPSHOT_JSON_WITH_EOL.trim_end_matches(['\r', '\n'])
    }

    fn rich_snapshot_json() -> &'static str {
        RICH_SNAPSHOT_JSON_WITH_EOL.trim_end_matches(['\r', '\n'])
    }

    #[test]
    fn canonical_fixture_round_trips_and_restores() -> Result<(), Box<dyn std::error::Error>> {
        let source = snapshot_json();
        let snapshot = decode_snapshot(source)?;
        assert_eq!(snapshot.state_hash(), STATE_HASH);
        assert_eq!(encode_snapshot(&snapshot)?, source);
        assert_eq!(
            InMemoryLedger::restore_snapshot(&snapshot)?.capture_snapshot()?,
            snapshot
        );
        Ok(())
    }

    #[test]
    fn rich_fixture_preserves_nullable_fields_and_json_escapes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = rich_snapshot_json();
        let snapshot = decode_snapshot(source)?;
        assert_eq!(snapshot.state_hash(), RICH_STATE_HASH);
        assert_eq!(encode_snapshot(&snapshot)?, source);
        let transaction = snapshot
            .transactions_by_account()
            .get("account-rich")
            .and_then(|transactions| transactions.first())
            .ok_or_else(|| {
                std::io::Error::new(std::io::ErrorKind::InvalidData, "missing rich transaction")
            })?;
        assert_eq!(transaction.source_event_id(), Some("event-\"slash\\1"));
        assert_eq!(
            transaction.postings()[0].termination_batch_identity_hash(),
            Some("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
        );
        assert_eq!(
            transaction.postings()[0].settlement_cashflow_version(),
            Some(1)
        );
        assert_eq!(
            transaction.postings()[1].instrument_id(),
            Some("equity:test")
        );
        assert_eq!(transaction.postings()[1].quantity(), Some(5));
        assert_eq!(
            transaction.postings()[1].memo_key(),
            Some("memo-\"slash\\1")
        );
        Ok(())
    }

    #[test]
    fn hash_tamper_is_rejected() {
        let tampered = snapshot_json().replace(STATE_HASH, &"0".repeat(64));
        assert!(decode_snapshot(&tampered).is_err());
    }

    #[test]
    fn noncanonical_whitespace_is_rejected() {
        let tampered = snapshot_json().replacen('{', "{ ", 1);
        assert!(decode_snapshot(&tampered).is_err());
    }

    #[test]
    fn duplicate_and_unknown_keys_are_rejected() {
        let source = snapshot_json();
        let duplicate = source.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            1,
        );
        assert!(decode_snapshot(&duplicate).is_err());
        let unknown = source.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"unexpected\":0",
            1,
        );
        assert!(decode_snapshot(&unknown).is_err());
    }

    #[test]
    fn missing_required_nullable_key_is_rejected() {
        let missing = snapshot_json().replacen("\"source_event_id\":null,", "", 1);
        assert!(decode_snapshot(&missing).is_err());
    }

    #[test]
    fn oversized_document_is_rejected() {
        let oversized = " ".repeat(super::MAX_CANONICAL_BYTES + 1);
        assert!(decode_snapshot(&oversized).is_err());
        assert!(decode_transaction_json(&oversized).is_err());
    }

    #[test]
    fn standalone_transaction_codec_round_trips_and_rejects_noncanonical_text(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = decode_snapshot(rich_snapshot_json())?;
        let transaction = snapshot
            .transactions_by_account()
            .get("account-rich")
            .and_then(|transactions| transactions.first())
            .ok_or_else(|| {
                std::io::Error::new(std::io::ErrorKind::InvalidData, "missing rich transaction")
            })?;
        let encoded = encode_transaction_json(transaction)?;
        assert_eq!(decode_transaction_json(&encoded)?, *transaction);
        assert!(decode_transaction_json(&encoded.replacen('{', "{ ", 1)).is_err());
        Ok(())
    }
}
