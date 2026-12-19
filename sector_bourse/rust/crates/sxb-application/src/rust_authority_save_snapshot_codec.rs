//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/rust_authority_save_snapshot_codec.rs
//! Crate：sxb-application
//!
//! 职责：
//!   严格编解码 Rust 权威六域存档快照，通过现有 owner codec 重建 HISTORY、JOURNAL、ACCOUNTS、公司、终止和 MARKET 值。
//!
//! 边界与不变量：
//!   只做内存 JSON 转换，不写物理 StateStore、不访问 JNI 或根发布路径。
//!
//! 已知风险：
//!   聚合上限只保护 envelope；嵌套规范字符串的转义会放大大体量 live 状态。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::rust_authority_save_snapshot::{
    SAVE_SNAPSHOT_CANONICAL_ENCODING_VERSION_V1, SAVE_SNAPSHOT_SCHEMA_VERSION_V1,
};
use crate::{
    decode_runtime_fill_portfolio_snapshot, RustAuthorityHistoryOwnerV1,
    RustAuthorityJournalOwnerV1, RustAuthoritySaveErrorCodeV1, RustAuthoritySaveErrorV1,
    RustAuthoritySaveSnapshotV1,
};
use serde::{Deserialize, Serialize};
use sxb_corporate::decode_company_lifecycle_snapshot;
use sxb_settlement::{decode_termination_event_snapshot, decode_termination_store_snapshot};
use sxb_statestore::decode_accounts_part;
use sxb_types::GenerationId;

/// 单个复合存档快照允许接收的最大精确 UTF-8 字节数。
pub const MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1: usize = 1024 * 1024 * 1024;

/// 把一个完整复合存档快照编码为精确规范 JSON。
pub fn encode_rust_authority_save_snapshot(
    snapshot: &RustAuthoritySaveSnapshotV1,
) -> Result<String, RustAuthoritySaveErrorV1> {
    let owners = snapshot.encoded_owners()?;
    let document = SaveSnapshotDto {
        schema_version: snapshot.schema_version(),
        canonical_encoding_version: snapshot.canonical_encoding_version(),
        generation_id: snapshot.generation_id().to_string(),
        history_owner: owners.history,
        journal_owner: owners.journal,
        accounts: owners.accounts,
        company_lifecycle: owners.company_lifecycle,
        termination_events: owners.termination_events,
        termination_store: owners.termination_store,
        market: owners.market,
        snapshot_hash: snapshot.state_hash().to_owned(),
    };
    let encoded = serde_json::to_string(&document).map_err(|failure| {
        RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            format!("save snapshot JSON encoding failed: {failure}"),
        )
    })?;
    validate_source_size(encoded.len())?;
    Ok(encoded)
}

/// 解码、重建并验证一份完整规范复合存档快照。
pub fn decode_rust_authority_save_snapshot(
    source: &str,
) -> Result<RustAuthoritySaveSnapshotV1, RustAuthoritySaveErrorV1> {
    validate_source_size(source.len())?;
    let document: SaveSnapshotDto = serde_json::from_str(source).map_err(|failure| {
        RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            format!("save snapshot JSON decoding failed: {failure}"),
        )
    })?;
    if document.schema_version != SAVE_SNAPSHOT_SCHEMA_VERSION_V1
        || document.canonical_encoding_version != SAVE_SNAPSHOT_CANONICAL_ENCODING_VERSION_V1
    {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            "save snapshot schema or canonical encoding version mismatch",
        ));
    }
    let generation_id = GenerationId::parse(&document.generation_id).map_err(|failure| {
        RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            format!("save snapshot generation id is invalid: {failure}"),
        )
    })?;
    let history = RustAuthorityHistoryOwnerV1::decode(&document.history_owner, generation_id)
        .map_err(|failure| owner_decode_error("HISTORY", failure))?;
    let journal = RustAuthorityJournalOwnerV1::decode(&document.journal_owner, generation_id)
        .map_err(|failure| owner_decode_error("JOURNAL", failure))?;
    let accounts = decode_accounts_part(&document.accounts)
        .map_err(|failure| owner_decode_error("ACCOUNTS", failure))?;
    let company_lifecycle = decode_company_lifecycle_snapshot(&document.company_lifecycle)
        .map_err(|failure| owner_decode_error("company lifecycle", failure))?;
    let termination_events = decode_termination_event_snapshot(&document.termination_events)
        .map_err(|failure| owner_decode_error("termination events", failure))?;
    let termination_store = decode_termination_store_snapshot(&document.termination_store)
        .map_err(|failure| owner_decode_error("termination store", failure))?;
    let market = decode_runtime_fill_portfolio_snapshot(&document.market)
        .map_err(|failure| owner_decode_error("runtime market", failure))?;
    let snapshot = RustAuthoritySaveSnapshotV1::new(
        generation_id,
        history,
        journal,
        accounts,
        company_lifecycle,
        termination_events,
        termination_store,
        market,
    )?;
    if document.snapshot_hash != snapshot.state_hash() {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            "save snapshot aggregate hash mismatch",
        ));
    }
    if encode_rust_authority_save_snapshot(&snapshot)? != source {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
            "save snapshot text is not the exact canonical encoding",
        ));
    }
    Ok(snapshot)
}

fn validate_source_size(length: usize) -> Result<(), RustAuthoritySaveErrorV1> {
    if length > MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1 {
        return Err(RustAuthoritySaveErrorV1::new(
            RustAuthoritySaveErrorCodeV1::CanonicalLimit,
            format!(
                "save snapshot exceeds the {MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1}-byte limit"
            ),
        ));
    }
    Ok(())
}

fn owner_decode_error(label: &str, failure: impl std::fmt::Display) -> RustAuthoritySaveErrorV1 {
    RustAuthoritySaveErrorV1::new(
        RustAuthoritySaveErrorCodeV1::InvalidCanonicalJson,
        format!("save snapshot {label} owner decoding failed: {failure}"),
    )
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SaveSnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    history_owner: String,
    journal_owner: String,
    accounts: String,
    company_lifecycle: String,
    termination_events: String,
    termination_store: String,
    market: String,
    snapshot_hash: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn aggregate_size_limit_rejects_one_past_boundary() {
        assert!(validate_source_size(MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1).is_ok());
        assert_eq!(
            validate_source_size(MAX_RUST_AUTHORITY_SAVE_SNAPSHOT_BYTES_V1.saturating_add(1))
                .map_err(|failure| failure.code()),
            Err(RustAuthoritySaveErrorCodeV1::CanonicalLimit)
        );
    }
}
