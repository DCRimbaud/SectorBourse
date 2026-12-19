//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_identity.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   集中计算终止事件、批次和相关稳定规范身份哈希。
//!
//! 边界与不变量：
//!   纯确定性哈希函数，不执行 I/O，也不依赖平台状态。
//!
//! 已知风险：
//!   参与字段、排序或领域标签变化会使现有 settlement fixture 失配。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use sxb_canonical::CanonicalWriter;

use super::SettlementError;

pub(crate) struct TerminationBatchIdentityPartsV1<'a> {
    pub(crate) plan_id: &'a str,
    pub(crate) plan_hash: &'a str,
    pub(crate) account_id: &'a str,
    pub(crate) batch_sequence: u32,
    pub(crate) record_id: &'a str,
    pub(crate) record_series_id: &'a str,
    pub(crate) record_version: u32,
    pub(crate) record_hash: &'a str,
    pub(crate) game_day: u64,
    pub(crate) collection_end_game_day: u64,
    pub(crate) sample_window_hash: &'a str,
    pub(crate) record_state_generation: u64,
    pub(crate) state_generation: u64,
    pub(crate) market_evidence_hash: &'a str,
}

pub(crate) fn termination_batch_identity_hash(
    parts: &TerminationBatchIdentityPartsV1<'_>,
) -> Result<String, SettlementError> {
    let mut writer = CanonicalWriter::new("sector_bourse.termination-batch-identity/v1")
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    for value in [
        "1".to_owned(),
        parts.plan_id.to_owned(),
        parts.plan_hash.to_owned(),
        parts.account_id.to_owned(),
        parts.batch_sequence.to_string(),
        parts.record_id.to_owned(),
        parts.record_series_id.to_owned(),
        parts.record_version.to_string(),
        parts.record_hash.to_owned(),
        parts.game_day.to_string(),
        parts.collection_end_game_day.to_string(),
        parts.sample_window_hash.to_owned(),
        parts.record_state_generation.to_string(),
        parts.state_generation.to_string(),
        parts.market_evidence_hash.to_owned(),
    ] {
        writer
            .text(&value)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
    }
    Ok(writer.finish_hex())
}
