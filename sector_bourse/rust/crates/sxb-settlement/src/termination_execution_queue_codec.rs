//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_execution_queue_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码账户终止执行队列，并依据计划和认证价格验证进度与状态。
//!
//! 边界与不变量：
//!   只处理不可变队列值和 JSON，不推进队列或提交批次。
//!
//! 已知风险：
//!   累计数量、父引用和状态必须保持闭合。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::Quantity;

use super::{
    SettlementError, TerminationExecutionPlanRefV1, TerminationExecutionQueueV1,
    TerminationPriceRecordV1, TerminationQueueStatusV1,
};

/// 把执行队列编码为精确嵌套规范 JSON 对象。
pub fn encode_termination_execution_queue(
    queue: &TerminationExecutionQueueV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&QueueDto::from(queue)).map_err(|failure| {
        SettlementError::new(format!("execution-queue encoding failed: {failure}"))
    })
}

/// 解码并验证一个嵌套执行队列及其计划和已认证价格记录。
pub fn decode_termination_execution_queue(
    source: &str,
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionQueueV1, SettlementError> {
    let dto: QueueDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("execution-queue JSON decoding failed: {failure}"))
    })?;
    let queue = decode_queue_dto(dto, plan, record)?;
    if encode_termination_execution_queue(&queue)? != source {
        return Err(SettlementError::new(
            "termination execution queue is not canonical JSON",
        ));
    }
    Ok(queue)
}

/// 把终止执行队列编码为版本化二进制快照。
pub fn encode_termination_execution_queue_binary(
    queue: &TerminationExecutionQueueV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionQueue,
        &QueueDto::from(queue),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-queue binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制终止执行队列并复核计划、价格记录与队列哈希。
pub fn decode_termination_execution_queue_binary(
    source: &[u8],
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionQueueV1, SettlementError> {
    let dto: QueueDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionQueue,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-queue binary decoding failed: {failure}"))
    })?;
    decode_queue_dto(dto, plan, record)
}

pub(crate) fn binary_reference(source: &[u8]) -> Result<(String, String), SettlementError> {
    let dto: QueueDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionQueue,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "execution-queue binary reference decoding failed: {failure}"
        ))
    })?;
    Ok((dto.plan_id, dto.price_record_id))
}

fn decode_queue_dto(
    dto: QueueDto,
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionQueueV1, SettlementError> {
    if dto.plan_id != plan.plan_id() || dto.price_record_id != record.record_id() {
        return Err(SettlementError::new(
            "execution queue references do not close",
        ));
    }
    let queue = TerminationExecutionQueueV1::new(
        dto.queue_id,
        plan.clone(),
        dto.account_id,
        record,
        dto.last_quote_state_generation,
        dto.last_committed_state_generation,
        Quantity::from_units(dto.pre_settlement_remaining_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Quantity::from_units(dto.settled_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Quantity::from_units(dto.remaining_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        dto.next_batch_sequence,
        dto.last_committed_batch_sequence,
        dto.last_quote_id,
        parse_status(&dto.status)?,
    )?;
    if queue.queue_hash() != dto.queue_hash {
        return Err(SettlementError::new("termination queue hash mismatch"));
    }
    Ok(queue)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct QueueDto {
    queue_id: String,
    plan_id: String,
    account_id: String,
    price_record_id: String,
    last_quote_state_generation: u64,
    last_committed_state_generation: u64,
    pre_settlement_remaining_units: i64,
    settled_quantity_units: i64,
    remaining_quantity_units: i64,
    next_batch_sequence: u32,
    last_committed_batch_sequence: u32,
    last_quote_id: Option<String>,
    status: String,
    queue_hash: String,
}

impl From<&TerminationExecutionQueueV1> for QueueDto {
    fn from(value: &TerminationExecutionQueueV1) -> Self {
        Self {
            queue_id: value.queue_id().to_owned(),
            plan_id: value.plan().plan_id().to_owned(),
            account_id: value.account_id().to_owned(),
            price_record_id: value.price_record_id().to_owned(),
            last_quote_state_generation: value.last_quote_state_generation(),
            last_committed_state_generation: value.last_committed_state_generation(),
            pre_settlement_remaining_units: value.pre_settlement_remaining().units(),
            settled_quantity_units: value.settled_quantity().units(),
            remaining_quantity_units: value.remaining_quantity().units(),
            next_batch_sequence: value.next_batch_sequence(),
            last_committed_batch_sequence: value.last_committed_batch_sequence(),
            last_quote_id: value.last_quote_id().map(str::to_owned),
            status: value.status().persisted_name().to_owned(),
            queue_hash: value.queue_hash().to_owned(),
        }
    }
}

fn parse_status(value: &str) -> Result<TerminationQueueStatusV1, SettlementError> {
    match value {
        "QUEUED" => Ok(TerminationQueueStatusV1::Queued),
        "PARTIALLY_SETTLED" => Ok(TerminationQueueStatusV1::PartiallySettled),
        "SETTLED" => Ok(TerminationQueueStatusV1::Settled),
        "DEFERRED" => Ok(TerminationQueueStatusV1::Deferred),
        "FENCED" => Ok(TerminationQueueStatusV1::Fenced),
        _ => Err(SettlementError::new("unsupported queue status")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_termination_execution_plan, decode_termination_execution_queue,
        decode_termination_price_record,
    };

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
    const QUEUE_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-queue-v1.json");

    #[test]
    fn queue_json_matches_java_nested_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let source = QUEUE_JSON.trim_end_matches(['\r', '\n']);
        let queue = decode_termination_execution_queue(source, &plan.reference()?, &record)?;
        assert_eq!(encode_termination_execution_queue(&queue)?, source);
        assert_eq!(
            queue.queue_hash(),
            "3ad4c6413a169fc4ab089b106f0e5db1ea16f1359012e1a63176e7d564a0b410"
        );
        assert_eq!(queue.remaining_quantity().units(), 75);
        Ok(())
    }

    #[test]
    fn queue_codec_rejects_hash_and_status_tampering() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let source = QUEUE_JSON.trim_end_matches(['\r', '\n']);
        let bad_hash = source.replacen(
            "3ad4c6413a169fc4ab089b106f0e5db1ea16f1359012e1a63176e7d564a0b410",
            "0000000000000000000000000000000000000000000000000000000000000000",
            1,
        );
        assert!(decode_termination_execution_queue(&bad_hash, &reference, &record).is_err());
        let bad_status = source.replacen(
            "\"status\":\"PARTIALLY_SETTLED\"",
            "\"status\":\"QUEUED\"",
            1,
        );
        assert!(decode_termination_execution_queue(&bad_status, &reference, &record).is_err());
        Ok(())
    }
}
