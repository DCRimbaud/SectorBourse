//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-funds/src/runtime_codec.rs
//! Crate：sxb-funds
//!
//! 职责：
//!   严格编解码基金运行时 owner 快照，保存服务时钟、NAV 游标、嵌套状态书和两级哈希。
//!
//! 边界与不变量：
//!   只处理不可变规范 JSON；解码必须关闭未知字段、重复身份、旧 schema、损坏书哈希和非规范字节。
//!
//! 已知风险：
//!   嵌套 `FundBook` JSON 会使快照体积随订单历史增长，后续需要分片或压缩策略但不得改变语义哈希。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00
//! SXB-RUST-FILE-HEADER:END
//!
//! 基金运行时 owner 的严格规范化快照编解码。
//!
//! 外层快照只保存服务时钟、NAV 发布游标、嵌套 `FundBook` 规范 JSON 和两级状态哈希。
//! 解码会先恢复并验证完整基金状态书，再校验固定双产品、NAV 历史/游标闭合和外层哈希；
//! 未知字段、非规范字节、重复游标和旧 schema 均 fail closed。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};

use crate::codec::{
    decode_fund_book, decode_fund_book_binary, encode_fund_book, encode_fund_book_binary,
};
use crate::runtime::{FundNavCursorV1, FundRuntimeOwnerV1, FUND_RUNTIME_SCHEMA_VERSION};
use crate::{FundError, FundErrorCodeV1};

/// 编码运行时 owner 快照。
pub fn encode_fund_runtime_snapshot(owner: &FundRuntimeOwnerV1) -> Result<String, FundError> {
    owner.validate()?;
    let book_json = encode_fund_book(owner.book())?;
    let document = RuntimeSnapshotDocument {
        schema_version: owner.schema_version(),
        runtime_id: owner.runtime_id(),
        service_tick: owner.service_tick(),
        service_day: owner.service_day(),
        nav_cursors: owner
            .nav_cursors()
            .values()
            .map(NavCursorDocument::from)
            .collect(),
        book_json: &book_json,
        book_state_hash: owner.book().state_hash(),
        state_hash: owner.state_hash(),
    };
    serde_json::to_string(&document).map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::CanonicalEncoding,
            "fundRuntimeSnapshot",
            format!("fund runtime snapshot encoding failed: {failure}"),
        )
    })
}

/// 从严格规范化 JSON 恢复运行时 owner 快照。
pub fn decode_fund_runtime_snapshot(source: &str) -> Result<FundRuntimeOwnerV1, FundError> {
    if source.is_empty() || source.len() > FundRuntimeOwnerV1::snapshot_size_limit() {
        return Err(non_canonical(
            "fund runtime snapshot is empty or exceeds the configured bound",
        ));
    }
    let document: RuntimeSnapshotDecodeDto = serde_json::from_str(source).map_err(|failure| {
        non_canonical(format!(
            "fund runtime snapshot JSON decoding failed: {failure}"
        ))
    })?;
    if document.schema_version != FUND_RUNTIME_SCHEMA_VERSION {
        return Err(FundError::new(
            FundErrorCodeV1::UnsupportedVersion,
            "fundRuntimeSnapshot.schemaVersion",
            "fund runtime snapshot schema is not supported",
        ));
    }
    let book = decode_fund_book(&document.book_json)?;
    if book.state_hash() != document.book_state_hash {
        return Err(non_canonical(
            "embedded fund book state hash does not match the outer snapshot",
        ));
    }
    let mut nav_cursors = BTreeMap::new();
    for cursor in document.nav_cursors {
        let value = FundNavCursorV1::from_parts(
            cursor.fund_id.clone(),
            cursor.last_cutoff_tick,
            cursor.last_published_tick,
            cursor.last_snapshot_id,
            cursor.last_snapshot_hash,
            cursor.cursor_hash,
        )?;
        if nav_cursors.insert(cursor.fund_id, value).is_some() {
            return Err(non_canonical(
                "fund runtime snapshot contains duplicate NAV cursor identities",
            ));
        }
    }
    let owner = FundRuntimeOwnerV1::from_parts(
        document.schema_version,
        document.runtime_id,
        book,
        document.service_tick,
        document.service_day,
        nav_cursors,
        document.state_hash,
    )?;
    if encode_fund_runtime_snapshot(&owner)? != source {
        return Err(non_canonical(
            "fund runtime snapshot JSON is not in the canonical byte form",
        ));
    }
    Ok(owner)
}

/// 把基金运行时编码为版本化二进制快照。
pub fn encode_fund_runtime_snapshot_binary(
    owner: &FundRuntimeOwnerV1,
) -> Result<Vec<u8>, FundError> {
    owner.validate()?;
    let book_snapshot = encode_fund_book_binary(owner.book())?;
    let document = RuntimeSnapshotBinaryDto {
        schema_version: owner.schema_version(),
        runtime_id: owner.runtime_id().to_owned(),
        service_tick: owner.service_tick(),
        service_day: owner.service_day(),
        nav_cursors: owner
            .nav_cursors()
            .values()
            .map(|value| NavCursorBinaryDto {
                fund_id: value.fund_id().to_owned(),
                last_cutoff_tick: value.last_cutoff_tick(),
                last_published_tick: value.last_published_tick(),
                last_snapshot_id: value.last_snapshot_id().to_owned(),
                last_snapshot_hash: value.last_snapshot_hash().to_owned(),
                cursor_hash: value.cursor_hash().to_owned(),
            })
            .collect(),
        book_snapshot,
        book_state_hash: owner.book().state_hash().to_owned(),
        state_hash: owner.state_hash().to_owned(),
    };
    encode_binary_snapshot(
        BinarySnapshotKind::FundRuntime,
        &document,
        FundRuntimeOwnerV1::snapshot_size_limit(),
    )
    .map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::CanonicalEncoding,
            "fundRuntimeSnapshot",
            format!("fund runtime binary snapshot encoding failed: {failure}"),
        )
    })
}

/// 从版本化二进制快照恢复并校验基金运行时 owner。
pub fn decode_fund_runtime_snapshot_binary(source: &[u8]) -> Result<FundRuntimeOwnerV1, FundError> {
    let document: RuntimeSnapshotBinaryDto = decode_binary_snapshot(
        BinarySnapshotKind::FundRuntime,
        source,
        FundRuntimeOwnerV1::snapshot_size_limit(),
    )
    .map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundRuntimeSnapshot",
            format!("fund runtime binary snapshot decoding failed: {failure}"),
        )
    })?;
    if document.schema_version != FUND_RUNTIME_SCHEMA_VERSION {
        return Err(FundError::new(
            FundErrorCodeV1::UnsupportedVersion,
            "fundRuntimeSnapshot.schemaVersion",
            "fund runtime snapshot schema is not supported",
        ));
    }
    let book = decode_fund_book_binary(&document.book_snapshot)?;
    if book.state_hash() != document.book_state_hash {
        return Err(non_canonical(
            "embedded fund book state hash does not match the outer snapshot",
        ));
    }
    let mut nav_cursors = BTreeMap::new();
    for cursor in document.nav_cursors {
        let value = FundNavCursorV1::from_parts(
            cursor.fund_id.clone(),
            cursor.last_cutoff_tick,
            cursor.last_published_tick,
            cursor.last_snapshot_id,
            cursor.last_snapshot_hash,
            cursor.cursor_hash,
        )?;
        if nav_cursors.insert(cursor.fund_id, value).is_some() {
            return Err(non_canonical(
                "fund runtime snapshot contains duplicate NAV cursor identities",
            ));
        }
    }
    FundRuntimeOwnerV1::from_parts(
        document.schema_version,
        document.runtime_id,
        book,
        document.service_tick,
        document.service_day,
        nav_cursors,
        document.state_hash,
    )
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeSnapshotDocument<'a> {
    schema_version: u32,
    runtime_id: &'a str,
    service_tick: Option<i64>,
    service_day: Option<u64>,
    nav_cursors: Vec<NavCursorDocument<'a>>,
    book_json: &'a str,
    book_state_hash: &'a str,
    state_hash: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct NavCursorDocument<'a> {
    fund_id: &'a str,
    last_cutoff_tick: i64,
    last_published_tick: i64,
    last_snapshot_id: &'a str,
    last_snapshot_hash: &'a str,
    cursor_hash: &'a str,
}

impl<'a> From<&'a FundNavCursorV1> for NavCursorDocument<'a> {
    fn from(value: &'a FundNavCursorV1) -> Self {
        Self {
            fund_id: value.fund_id(),
            last_cutoff_tick: value.last_cutoff_tick(),
            last_published_tick: value.last_published_tick(),
            last_snapshot_id: value.last_snapshot_id(),
            last_snapshot_hash: value.last_snapshot_hash(),
            cursor_hash: value.cursor_hash(),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RuntimeSnapshotDecodeDto {
    schema_version: u32,
    runtime_id: String,
    service_tick: Option<i64>,
    service_day: Option<u64>,
    nav_cursors: Vec<NavCursorDecodeDto>,
    book_json: String,
    book_state_hash: String,
    state_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct NavCursorDecodeDto {
    fund_id: String,
    last_cutoff_tick: i64,
    last_published_tick: i64,
    last_snapshot_id: String,
    last_snapshot_hash: String,
    cursor_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct RuntimeSnapshotBinaryDto {
    schema_version: u32,
    runtime_id: String,
    service_tick: Option<i64>,
    service_day: Option<u64>,
    nav_cursors: Vec<NavCursorBinaryDto>,
    book_snapshot: Vec<u8>,
    book_state_hash: String,
    state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct NavCursorBinaryDto {
    fund_id: String,
    last_cutoff_tick: i64,
    last_published_tick: i64,
    last_snapshot_id: String,
    last_snapshot_hash: String,
    cursor_hash: String,
}

fn non_canonical(diagnostic: impl Into<String>) -> FundError {
    FundError::new(
        FundErrorCodeV1::NonCanonicalJson,
        "fundRuntimeSnapshot",
        diagnostic,
    )
}
