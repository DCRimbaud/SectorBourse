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

use super::{SettlementError, TerminationExecutionPlanRefV1, TerminationPriceRecordV1};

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

/// 从计划引用与价格记录重新计算终止批次身份哈希。
pub fn termination_batch_identity_hash_v1(
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
    account_id: &str,
    batch_sequence: u32,
    market_evidence_hash: &str,
    state_generation: u64,
) -> Result<String, SettlementError> {
    termination_batch_identity_hash_fields_v1(
        plan.plan_id(),
        plan.plan_hash(),
        account_id,
        batch_sequence,
        record.record_id(),
        record.record_series_id(),
        record.record_version(),
        record.record_hash(),
        record.game_day(),
        record.collection_end_game_day(),
        record.sample_window_hash(),
        record.state_generation(),
        state_generation,
        market_evidence_hash,
    )
}

/// 从计划摘要、价格记录摘要和批次栅栏重新计算终止批次身份哈希。
#[allow(clippy::too_many_arguments)]
pub fn termination_batch_identity_hash_fields_v1(
    plan_id: &str,
    plan_hash: &str,
    account_id: &str,
    batch_sequence: u32,
    record_id: &str,
    record_series_id: &str,
    record_version: u32,
    record_hash: &str,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: &str,
    record_state_generation: u64,
    state_generation: u64,
    market_evidence_hash: &str,
) -> Result<String, SettlementError> {
    if batch_sequence == 0 || batch_sequence > i32::MAX as u32 {
        return Err(SettlementError::new(
            "termination batch sequence must be positive signed 32-bit",
        ));
    }
    let plan_id = require_identifier_text(plan_id, "plan_id", 160)?;
    let plan_hash = require_hash_text(plan_hash, "plan_hash")?;
    let account_id = require_identifier_text(account_id, "account_id", 64)?;
    let record_id = require_identifier_text(record_id, "record_id", 160)?;
    let record_series_id = require_identifier_text(record_series_id, "record_series_id", 160)?;
    let record_hash = require_hash_text(record_hash, "record_hash")?;
    let sample_window_hash = require_hash_text(sample_window_hash, "sample_window_hash")?;
    let market_evidence_hash = require_hash_text(market_evidence_hash, "market_evidence_hash")?;
    termination_batch_identity_hash(&TerminationBatchIdentityPartsV1 {
        plan_id: &plan_id,
        plan_hash: &plan_hash,
        account_id: &account_id,
        batch_sequence,
        record_id: &record_id,
        record_series_id: &record_series_id,
        record_version,
        record_hash: &record_hash,
        game_day,
        collection_end_game_day,
        sample_window_hash: &sample_window_hash,
        record_state_generation,
        state_generation,
        market_evidence_hash: &market_evidence_hash,
    })
}

fn require_identifier_text(
    value: &str,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value.to_owned())
}

fn require_hash_text(value: &str, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value.to_owned())
}
