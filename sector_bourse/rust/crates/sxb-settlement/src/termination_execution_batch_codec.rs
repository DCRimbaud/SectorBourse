//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_execution_batch_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码终止执行批次的冻结规范嵌套 JSON，并复核父计划、报价和身份。
//!
//! 边界与不变量：
//!   只处理内存 JSON 和不可变值，不执行批次或持久化。
//!
//! 已知风险：
//!   字段顺序、状态枚举和父引用任一漂移都会破坏冻结跨语言兼容向量。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::{Money, Price, Quantity};

use super::{
    SettlementError, TerminationBatchQuoteRefV1, TerminationExecutionBatchStatusV1,
    TerminationExecutionBatchV1, TerminationExecutionPlanRefV1,
};

/// 把执行批次编码为精确规范嵌套 JSON。
pub fn encode_termination_execution_batch(
    batch: &TerminationExecutionBatchV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&BatchDto::from(batch)).map_err(|failure| {
        SettlementError::new(format!("execution-batch encoding failed: {failure}"))
    })
}

/// 解码并验证一个嵌套执行批次对象。
pub fn decode_termination_execution_batch(
    source: &str,
    plan: &TerminationExecutionPlanRefV1,
    quote: &TerminationBatchQuoteRefV1,
) -> Result<TerminationExecutionBatchV1, SettlementError> {
    let dto: BatchDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("execution-batch JSON decoding failed: {failure}"))
    })?;
    let batch = decode_batch_dto(dto, plan, quote)?;
    if encode_termination_execution_batch(&batch)? != source {
        return Err(SettlementError::new(
            "termination execution batch is not canonical JSON",
        ));
    }
    Ok(batch)
}

/// 把终止执行批次编码为版本化二进制快照。
pub fn encode_termination_execution_batch_binary(
    batch: &TerminationExecutionBatchV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionBatch,
        &BatchDto::from(batch),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-batch binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制终止执行批次并复核父计划、报价引用与批次哈希。
pub fn decode_termination_execution_batch_binary(
    source: &[u8],
    plan: &TerminationExecutionPlanRefV1,
    quote: &TerminationBatchQuoteRefV1,
) -> Result<TerminationExecutionBatchV1, SettlementError> {
    let dto: BatchDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionBatch,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-batch binary decoding failed: {failure}"))
    })?;
    decode_batch_dto(dto, plan, quote)
}

pub(crate) fn binary_reference(source: &[u8]) -> Result<(String, String), SettlementError> {
    let dto: BatchDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionBatch,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "execution-batch binary reference decoding failed: {failure}"
        ))
    })?;
    Ok((dto.plan_id, dto.quote_id))
}

fn decode_batch_dto(
    dto: BatchDto,
    plan: &TerminationExecutionPlanRefV1,
    quote: &TerminationBatchQuoteRefV1,
) -> Result<TerminationExecutionBatchV1, SettlementError> {
    if dto.plan_id != plan.plan_id() || dto.quote_id != quote.quote_id() {
        return Err(SettlementError::new(
            "execution batch references do not close",
        ));
    }
    let batch = TerminationExecutionBatchV1::new(
        dto.batch_id,
        plan.clone(),
        quote.clone(),
        dto.account_id,
        dto.batch_sequence,
        dto.settlement_game_day,
        dto.state_generation,
        dto.market_evidence_hash,
        dto.termination_batch_identity_hash,
        Quantity::from_units(dto.batch_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Money::from_minor_units(dto.batch_notional_minor_units),
        Price::from_raw(dto.reference_price_raw)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        dto.cashflow_version,
        dto.cashflow_payload_hash,
        dto.settlement_cashflow_id,
        dto.ledger_transaction_id,
        dto.idempotency_key,
        parse_status(&dto.status)?,
    )?;
    if batch.batch_hash() != dto.batch_hash {
        return Err(SettlementError::new("termination batch hash mismatch"));
    }
    Ok(batch)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BatchDto {
    batch_id: String,
    plan_id: String,
    quote_id: String,
    quote_hash: String,
    account_id: String,
    batch_sequence: u32,
    settlement_game_day: u64,
    state_generation: u64,
    market_evidence_hash: String,
    termination_batch_identity_hash: String,
    batch_quantity_units: i64,
    batch_notional_minor_units: i64,
    reference_price_raw: i64,
    cashflow_version: u32,
    cashflow_payload_hash: String,
    settlement_cashflow_id: String,
    ledger_transaction_id: String,
    idempotency_key: String,
    status: String,
    batch_hash: String,
}

impl From<&TerminationExecutionBatchV1> for BatchDto {
    fn from(value: &TerminationExecutionBatchV1) -> Self {
        Self {
            batch_id: value.batch_id().to_owned(),
            plan_id: value.plan().plan_id().to_owned(),
            quote_id: value.quote_id().to_owned(),
            quote_hash: value.quote_hash().to_owned(),
            account_id: value.account_id().to_owned(),
            batch_sequence: value.batch_sequence(),
            settlement_game_day: value.settlement_game_day(),
            state_generation: value.state_generation(),
            market_evidence_hash: value.market_evidence_hash().to_owned(),
            termination_batch_identity_hash: value.termination_batch_identity_hash().to_owned(),
            batch_quantity_units: value.batch_quantity().units(),
            batch_notional_minor_units: value.batch_notional().minor_units(),
            reference_price_raw: value.reference_price().raw(),
            cashflow_version: value.cashflow_version(),
            cashflow_payload_hash: value.cashflow_payload_hash().to_owned(),
            settlement_cashflow_id: value.settlement_cashflow_id().to_owned(),
            ledger_transaction_id: value.ledger_transaction_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            status: value.status().persisted_name().to_owned(),
            batch_hash: value.batch_hash().to_owned(),
        }
    }
}

fn parse_status(value: &str) -> Result<TerminationExecutionBatchStatusV1, SettlementError> {
    match value {
        "COMMITTED" => Ok(TerminationExecutionBatchStatusV1::Committed),
        _ => Err(SettlementError::new("unsupported execution-batch status")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{decode_termination_execution_plan, decode_termination_price_record};

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
    const BATCH_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-batch-v1.json");

    #[test]
    fn batch_json_matches_java_nested_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let quote = quote_ref(&record, &reference)?;
        let source = BATCH_JSON.trim_end_matches(['\r', '\n']);
        let batch = decode_termination_execution_batch(source, &reference, &quote)?;
        assert_eq!(encode_termination_execution_batch(&batch)?, source);
        assert_eq!(
            batch.batch_hash(),
            "702fb9c474cbe5ce0b7516fe4aca081dcb370a7fa29cf1905b0597aea1fdfa06"
        );
        assert_eq!(
            batch.quote_hash(),
            "d5097448e47fd80ef73bc62814722764100aaf7e5203577148231c9539902c15"
        );
        Ok(())
    }

    #[test]
    fn batch_codec_rejects_hash_and_status_tampering() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let quote = quote_ref(&record, &reference)?;
        let source = BATCH_JSON.trim_end_matches(['\r', '\n']);
        let bad_hash = source.replacen(
            "702fb9c474cbe5ce0b7516fe4aca081dcb370a7fa29cf1905b0597aea1fdfa06",
            "0000000000000000000000000000000000000000000000000000000000000000",
            1,
        );
        assert!(decode_termination_execution_batch(&bad_hash, &reference, &quote).is_err());
        let bad_status = source.replacen("\"status\":\"COMMITTED\"", "\"status\":\"QUEUED\"", 1);
        assert!(decode_termination_execution_batch(&bad_status, &reference, &quote).is_err());
        Ok(())
    }

    #[test]
    fn batch_rejects_forged_identity_and_java_range_overflow(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let quote = quote_ref(&record, &reference)?;
        let batch = decode_termination_execution_batch(
            BATCH_JSON.trim_end_matches(['\r', '\n']),
            &reference,
            &quote,
        )?;
        assert!(TerminationExecutionBatchV1::new(
            batch.batch_id().to_owned(),
            reference.clone(),
            quote.clone(),
            batch.account_id().to_owned(),
            batch.batch_sequence(),
            batch.settlement_game_day(),
            batch.state_generation(),
            batch.market_evidence_hash().to_owned(),
            "0".repeat(64),
            batch.batch_quantity(),
            batch.batch_notional(),
            batch.reference_price(),
            batch.cashflow_version(),
            batch.cashflow_payload_hash().to_owned(),
            batch.settlement_cashflow_id().to_owned(),
            batch.ledger_transaction_id().to_owned(),
            batch.idempotency_key().to_owned(),
            TerminationExecutionBatchStatusV1::Committed,
        )
        .is_err());
        assert!(TerminationExecutionBatchV1::new(
            batch.batch_id().to_owned(),
            reference,
            quote,
            batch.account_id().to_owned(),
            0x8000_0000_u32,
            batch.settlement_game_day(),
            batch.state_generation(),
            batch.market_evidence_hash().to_owned(),
            batch.termination_batch_identity_hash().to_owned(),
            batch.batch_quantity(),
            batch.batch_notional(),
            batch.reference_price(),
            batch.cashflow_version(),
            batch.cashflow_payload_hash().to_owned(),
            batch.settlement_cashflow_id().to_owned(),
            batch.ledger_transaction_id().to_owned(),
            batch.idempotency_key().to_owned(),
            TerminationExecutionBatchStatusV1::Committed,
        )
        .is_err());
        Ok(())
    }

    fn quote_ref(
        record: &crate::TerminationPriceRecordV1,
        plan: &TerminationExecutionPlanRefV1,
    ) -> Result<TerminationBatchQuoteRefV1, SettlementError> {
        TerminationBatchQuoteRefV1::new(
            "quote-a".to_owned(),
            "d5097448e47fd80ef73bc62814722764100aaf7e5203577148231c9539902c15".to_owned(),
            plan.plan_id().to_owned(),
            plan.plan_hash().to_owned(),
            "account-a".to_owned(),
            plan.instrument_id().to_owned(),
            plan.termination_event_id().to_owned(),
            record.record_id().to_owned(),
            record.record_series_id().to_owned(),
            record.record_version(),
            record.record_hash().to_owned(),
            record.game_day(),
            record.collection_end_game_day(),
            record.sample_window_hash().to_owned(),
            record.state_generation(),
            12,
            2,
            "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee".to_owned(),
        )
    }
}
