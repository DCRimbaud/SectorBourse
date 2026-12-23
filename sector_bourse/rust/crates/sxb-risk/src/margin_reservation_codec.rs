//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/src/margin_reservation_codec.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   为影子保证金容量快照提供严格 canonical JSON 编码和解码，固定 snake_case 字段、nullable 键、
//!   有符号 64 位整数范围、32 MiB 输入上限和逐字重编码校验。
//!
//! 边界与不变量：
//!   编解码不访问文件、存档、游戏或账本；解码结果必须经过 journal 的总量、身份、状态和 stateHash
//!   校验后才能返回。任何未知/缺失/重复字段、空白、键序或转义漂移均 fail closed。
//!
//! 已知风险：
//!   编码大小上限在完整 String 生成后检查，超限输入会先产生临时字符串；当前尚无正式持久化
//!   编解码器或物理 Save 接线，wire 字段一旦进入存档即构成 ABI。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
//! `MarginCapacitySnapshotV1` 的严格 canonical JSON 编解码边界。
//!
//! 编码固定使用 snake_case、紧凑 UTF-8、字段声明顺序和 JSON null；解码先限制输入大小，再由
//! `serde` 拒绝未知、缺失、重复和错误类型字段，重建不可信快照后交给 journal 校验 held 总量、
//! 身份唯一性和 stateHash。最后重新编码并与原文逐字比较，因此空白、键序、转义、非固定 schema
//! 或未按 reservationId 排序的 entries 都不能作为合法持久化输入。

use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
use sxb_types::{GenerationId, Money};

use crate::margin_reservation::{
    MarginCapacityEntryPartsV1, MarginCapacityEntryStatusV1, MarginCapacityJournalError,
    MarginCapacityJournalErrorCode, MarginCapacityJournalV1, MarginCapacitySnapshotPartsV1,
    MarginCapacitySnapshotV1, MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION,
    MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION,
};

const MAX_MARGIN_CAPACITY_SNAPSHOT_JSON_BYTES: usize = 33_554_432;

/// 将不可变 journal 快照编码为精确、紧凑的规范 JSON。
///
/// 输出固定为 snake_case 字段顺序，并显式写出 nullable settlement 字段的 `null`。编码结果超过
/// 32 MiB 时拒绝；该函数不执行文件、存档或账本 I/O。
pub fn encode_margin_capacity_snapshot(
    snapshot: &MarginCapacitySnapshotV1,
) -> Result<String, MarginCapacityJournalError> {
    if snapshot.schema_version() != MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION
        || snapshot.canonical_encoding_version()
            != MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION
    {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion,
            "snapshot.version",
        ));
    }
    let wire = SnapshotWire::from_snapshot(snapshot);
    let encoded = serde_json::to_string(&wire).map_err(|_| {
        MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::CanonicalEncoding,
            "snapshot_json",
        )
    })?;
    require_size(encoded.len())?;
    Ok(encoded)
}

/// 解码并验证一个 canonical journal JSON，返回可继续执行 reserve/settle 的 journal。
///
/// 解码只接受实现生成过的逐字 canonical 表示；任何非规范排版、字段顺序、转义、缺失 nullable
/// 键或篡改后的 total/stateHash 都 fail closed，不返回部分状态。
pub fn decode_margin_capacity_snapshot(
    source: &str,
) -> Result<MarginCapacityJournalV1, MarginCapacityJournalError> {
    require_size(source.len())?;
    let wire: SnapshotWire = serde_json::from_str(source).map_err(invalid_json)?;
    let snapshot = wire.into_snapshot()?;
    let journal = MarginCapacityJournalV1::from_snapshot(snapshot)?;
    let canonical = encode_margin_capacity_snapshot(&journal.snapshot())?;
    if canonical != source {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::NonCanonicalSnapshot,
            "snapshot_json",
        ));
    }
    Ok(journal)
}

/// 将保证金容量快照编码为版本化强类型二进制载荷。
pub fn encode_margin_capacity_snapshot_binary(
    snapshot: &MarginCapacitySnapshotV1,
) -> Result<Vec<u8>, MarginCapacityJournalError> {
    if snapshot.schema_version() != MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION
        || snapshot.canonical_encoding_version()
            != MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION
    {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion,
            "snapshot.version",
        ));
    }
    encode_binary_snapshot(
        BinarySnapshotKind::MarginCapacity,
        &SnapshotWire::from_snapshot(snapshot),
        MAX_MARGIN_CAPACITY_SNAPSHOT_JSON_BYTES,
    )
    .map_err(|_| {
        MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::CanonicalEncoding,
            "snapshot_binary",
        )
    })
}

/// 解码版本化强类型二进制保证金容量快照并重建 journal。
pub fn decode_margin_capacity_snapshot_binary(
    source: &[u8],
) -> Result<MarginCapacityJournalV1, MarginCapacityJournalError> {
    let wire: SnapshotWire = decode_binary_snapshot(
        BinarySnapshotKind::MarginCapacity,
        source,
        MAX_MARGIN_CAPACITY_SNAPSHOT_JSON_BYTES,
    )
    .map_err(|_| {
        MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidSnapshotJson,
            "snapshot_binary",
        )
    })?;
    let snapshot = wire.into_snapshot()?;
    MarginCapacityJournalV1::from_snapshot(snapshot)
}

fn require_size(length: usize) -> Result<(), MarginCapacityJournalError> {
    if length > MAX_MARGIN_CAPACITY_SNAPSHOT_JSON_BYTES {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::SnapshotTooLarge,
            "snapshot_json.length",
        ));
    }
    Ok(())
}

fn invalid_json(_: serde_json::Error) -> MarginCapacityJournalError {
    MarginCapacityJournalError::new(
        MarginCapacityJournalErrorCode::InvalidSnapshotJson,
        "snapshot_json",
    )
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SnapshotWire {
    schema_version: u32,
    canonical_encoding_version: u32,
    account_id: String,
    generation_id: String,
    risk_policy_id: String,
    risk_policy_hash: String,
    entries: Vec<EntryWire>,
    total_held_minor_units: i64,
    state_hash: String,
}

impl SnapshotWire {
    fn from_snapshot(snapshot: &MarginCapacitySnapshotV1) -> Self {
        Self {
            schema_version: snapshot.schema_version(),
            canonical_encoding_version: snapshot.canonical_encoding_version(),
            account_id: snapshot.account_id().to_owned(),
            generation_id: snapshot.generation_id().to_string(),
            risk_policy_id: snapshot.risk_policy_id().to_owned(),
            risk_policy_hash: snapshot.risk_policy_hash().to_owned(),
            entries: snapshot
                .entries()
                .iter()
                .map(EntryWire::from_entry)
                .collect(),
            total_held_minor_units: snapshot.total_held().minor_units(),
            state_hash: snapshot.state_hash().to_owned(),
        }
    }

    fn into_snapshot(self) -> Result<MarginCapacitySnapshotV1, MarginCapacityJournalError> {
        if self.schema_version != MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION
            || self.canonical_encoding_version != MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION
        {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion,
                "snapshot.version",
            ));
        }
        let generation_id = GenerationId::parse(&self.generation_id).map_err(|_| {
            MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidIdentifier,
                "generation_id",
            )
        })?;
        let entries = self
            .entries
            .into_iter()
            .map(|entry| entry.into_entry().into_entry())
            .collect();
        Ok(MarginCapacitySnapshotPartsV1 {
            schema_version: self.schema_version,
            canonical_encoding_version: self.canonical_encoding_version,
            account_id: self.account_id,
            generation_id,
            risk_policy_id: self.risk_policy_id,
            risk_policy_hash: self.risk_policy_hash,
            entries,
            total_held: Money::from_minor_units(self.total_held_minor_units),
            state_hash: self.state_hash,
        }
        .into_snapshot())
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct EntryWire {
    reservation_id: String,
    order_id: String,
    instrument_id: String,
    amount_minor_units: i64,
    account_ledger_version: i64,
    created_tick: i64,
    status: EntryStatusWire,
    consumed_amount_minor_units: i64,
    released_amount_minor_units: i64,
    settlement_tick: NullableLong,
    version: i64,
    reserve_command_id: String,
    settle_command_id: NullableText,
}

impl EntryWire {
    fn from_entry(entry: &crate::margin_reservation::MarginCapacityEntryV1) -> Self {
        Self {
            reservation_id: entry.reservation_id().to_owned(),
            order_id: entry.order_id().to_owned(),
            instrument_id: entry.instrument_id().to_owned(),
            amount_minor_units: entry.amount().minor_units(),
            account_ledger_version: entry.account_ledger_version(),
            created_tick: entry.created_tick(),
            status: EntryStatusWire::from_status(entry.status()),
            consumed_amount_minor_units: entry.consumed_amount().minor_units(),
            released_amount_minor_units: entry.released_amount().minor_units(),
            settlement_tick: NullableLong(entry.settlement_tick()),
            version: entry.version(),
            reserve_command_id: entry.reserve_command_id().to_owned(),
            settle_command_id: NullableText(entry.settle_command_id().map(str::to_owned)),
        }
    }

    fn into_entry(self) -> MarginCapacityEntryPartsV1 {
        MarginCapacityEntryPartsV1 {
            reservation_id: self.reservation_id,
            order_id: self.order_id,
            instrument_id: self.instrument_id,
            amount: Money::from_minor_units(self.amount_minor_units),
            account_ledger_version: self.account_ledger_version,
            created_tick: self.created_tick,
            status: self.status.into_status(),
            consumed_amount: Money::from_minor_units(self.consumed_amount_minor_units),
            released_amount: Money::from_minor_units(self.released_amount_minor_units),
            settlement_tick: self.settlement_tick.0,
            version: self.version,
            reserve_command_id: self.reserve_command_id,
            settle_command_id: self.settle_command_id.0,
        }
    }
}

#[derive(Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum EntryStatusWire {
    Held,
    Released,
    Consumed,
}

impl EntryStatusWire {
    const fn from_status(status: MarginCapacityEntryStatusV1) -> Self {
        match status {
            MarginCapacityEntryStatusV1::Held => Self::Held,
            MarginCapacityEntryStatusV1::Released => Self::Released,
            MarginCapacityEntryStatusV1::Consumed => Self::Consumed,
        }
    }

    const fn into_status(self) -> MarginCapacityEntryStatusV1 {
        match self {
            Self::Held => MarginCapacityEntryStatusV1::Held,
            Self::Released => MarginCapacityEntryStatusV1::Released,
            Self::Consumed => MarginCapacityEntryStatusV1::Consumed,
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(transparent)]
struct NullableLong(Option<i64>);

#[derive(Serialize, Deserialize)]
#[serde(transparent)]
struct NullableText(Option<String>);
