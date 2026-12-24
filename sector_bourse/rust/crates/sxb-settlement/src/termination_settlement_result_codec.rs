//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_settlement_result_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码终止结算结果，并保持状态、原因和恢复证据绑定。
//!
//! 边界与不变量：
//!   只保存结果值，不执行恢复或修改 owner。
//!
//! 已知风险：
//!   DEFERRED、REJECTED、CONFLICT 和 RECOVERY_REQUIRED 不得被解释为成功结算。
//!
//! 最近修改：2026-12-22 23:11:17 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

use super::{
    SettlementError, TerminationSettlementReasonCodeV1, TerminationSettlementResultV1,
    TerminationSettlementStatusV1,
};

/// 把结算结果编码为精确规范 JSON。
pub fn encode_termination_settlement_result(
    result: &TerminationSettlementResultV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&ResultDto::from(result)).map_err(|failure| {
        SettlementError::new(format!("settlement-result encoding failed: {failure}"))
    })
}

/// 解码并验证一份精确规范结算结果。
pub fn decode_termination_settlement_result(
    source: &str,
) -> Result<TerminationSettlementResultV1, SettlementError> {
    let dto: ResultDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("settlement-result JSON decoding failed: {failure}"))
    })?;
    let result = decode_result_dto(dto)?;
    if encode_termination_settlement_result(&result)? != source {
        return Err(SettlementError::new(
            "termination settlement result is not canonical JSON",
        ));
    }
    Ok(result)
}

/// 把终止结算结果编码为版本化二进制快照。
pub fn encode_termination_settlement_result_binary(
    result: &TerminationSettlementResultV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementResult,
        &ResultDto::from(result),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-result binary encoding failed: {failure}"
        ))
    })
}

/// 严格解码版本化二进制终止结算结果并验证状态与载荷闭合。
pub fn decode_termination_settlement_result_binary(
    source: &[u8],
) -> Result<TerminationSettlementResultV1, SettlementError> {
    let dto: ResultDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementResult,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-result binary decoding failed: {failure}"
        ))
    })?;
    decode_result_dto(dto)
}

fn decode_result_dto(dto: ResultDto) -> Result<TerminationSettlementResultV1, SettlementError> {
    let status = parse_status(&dto.status)?;
    let result = match status {
        TerminationSettlementStatusV1::Applied | TerminationSettlementStatusV1::Replayed => {
            if dto.reason_code.is_some() || dto.recovery_evidence.is_some() {
                return Err(SettlementError::new(
                    "successful settlement result contains failure payload",
                ));
            }
            let batch_id = dto
                .batch_id
                .ok_or_else(|| SettlementError::new("successful result batch_id is missing"))?;
            let cashflow_id = dto
                .cashflow_id
                .ok_or_else(|| SettlementError::new("successful result cashflow_id is missing"))?;
            let queue_id = dto
                .queue_id
                .ok_or_else(|| SettlementError::new("successful result queue_id is missing"))?;
            if status == TerminationSettlementStatusV1::Applied {
                TerminationSettlementResultV1::applied(batch_id, cashflow_id, queue_id)
            } else {
                TerminationSettlementResultV1::replayed(batch_id, cashflow_id, queue_id)
            }
        }
        TerminationSettlementStatusV1::Deferred
        | TerminationSettlementStatusV1::Rejected
        | TerminationSettlementStatusV1::Conflict
        | TerminationSettlementStatusV1::RecoveryRequired => {
            if dto.batch_id.is_some() || dto.cashflow_id.is_some() || dto.queue_id.is_some() {
                return Err(SettlementError::new(
                    "failed settlement result contains state references",
                ));
            }
            decode_failure(status, dto.reason_code, dto.recovery_evidence)?
        }
    };
    Ok(result)
}

fn decode_failure(
    status: TerminationSettlementStatusV1,
    reason: Option<String>,
    recovery_evidence: Option<String>,
) -> Result<TerminationSettlementResultV1, SettlementError> {
    let reason = reason.ok_or_else(|| SettlementError::new("settlement reason is missing"))?;
    match status {
        TerminationSettlementStatusV1::Deferred => {
            if recovery_evidence.is_some() {
                return Err(SettlementError::new(
                    "deferred result must not contain recovery evidence",
                ));
            }
            Ok(TerminationSettlementResultV1::deferred(parse_reason(
                &reason,
            )?))
        }
        TerminationSettlementStatusV1::Rejected => {
            if recovery_evidence.is_some() {
                return Err(SettlementError::new(
                    "rejected result must not contain recovery evidence",
                ));
            }
            Ok(TerminationSettlementResultV1::rejected(parse_reason(
                &reason,
            )?))
        }
        TerminationSettlementStatusV1::Conflict => {
            if reason != "IDEMPOTENCY_CONFLICT" || recovery_evidence.is_some() {
                return Err(SettlementError::new(
                    "conflict result payload is inconsistent",
                ));
            }
            Ok(TerminationSettlementResultV1::conflict())
        }
        TerminationSettlementStatusV1::RecoveryRequired => {
            if reason != "RECOVERY_REQUIRED" {
                return Err(SettlementError::new(
                    "recovery result reason is inconsistent",
                ));
            }
            TerminationSettlementResultV1::recovery_required(
                recovery_evidence
                    .ok_or_else(|| SettlementError::new("recovery evidence is missing"))?,
            )
        }
        TerminationSettlementStatusV1::Applied | TerminationSettlementStatusV1::Replayed => Err(
            SettlementError::new("successful status cannot use failure decoding"),
        ),
    }
}

fn parse_status(value: &str) -> Result<TerminationSettlementStatusV1, SettlementError> {
    match value {
        "APPLIED" => Ok(TerminationSettlementStatusV1::Applied),
        "REPLAYED" => Ok(TerminationSettlementStatusV1::Replayed),
        "DEFERRED" => Ok(TerminationSettlementStatusV1::Deferred),
        "REJECTED" => Ok(TerminationSettlementStatusV1::Rejected),
        "CONFLICT" => Ok(TerminationSettlementStatusV1::Conflict),
        "RECOVERY_REQUIRED" => Ok(TerminationSettlementStatusV1::RecoveryRequired),
        _ => Err(SettlementError::new(
            "unsupported termination settlement status",
        )),
    }
}

fn parse_reason(value: &str) -> Result<TerminationSettlementReasonCodeV1, SettlementError> {
    match value {
        "INVALID_COMMAND" => Ok(TerminationSettlementReasonCodeV1::InvalidCommand),
        "STALE_GENERATION" => Ok(TerminationSettlementReasonCodeV1::StaleGeneration),
        "COMPANY_UNAVAILABLE" => Ok(TerminationSettlementReasonCodeV1::CompanyUnavailable),
        "ILLEGAL_LIFECYCLE" => Ok(TerminationSettlementReasonCodeV1::IllegalLifecycle),
        "COMPANY_STATE_MISMATCH" => Ok(TerminationSettlementReasonCodeV1::CompanyStateMismatch),
        "TERMINATION_EVENT_UNAVAILABLE" => {
            Ok(TerminationSettlementReasonCodeV1::TerminationEventUnavailable)
        }
        "TERMINATION_EVENT_MISMATCH" => {
            Ok(TerminationSettlementReasonCodeV1::TerminationEventMismatch)
        }
        "PLAN_UNAVAILABLE" => Ok(TerminationSettlementReasonCodeV1::PlanUnavailable),
        "PLAN_NOT_ISSUED" => Ok(TerminationSettlementReasonCodeV1::PlanNotIssued),
        "PRICE_RECORD_MISMATCH" => Ok(TerminationSettlementReasonCodeV1::PriceRecordMismatch),
        "STALE_MARKET_CLOCK" => Ok(TerminationSettlementReasonCodeV1::StaleMarketClock),
        "TERMINATION_QUOTE_MISMATCH" => {
            Ok(TerminationSettlementReasonCodeV1::TerminationQuoteMismatch)
        }
        "STALE_TERMINATION_QUOTE" => Ok(TerminationSettlementReasonCodeV1::StaleTerminationQuote),
        "SETTLEMENT_DAY_MISMATCH" => Ok(TerminationSettlementReasonCodeV1::SettlementDayMismatch),
        "ACTIVE_ORDERS" => Ok(TerminationSettlementReasonCodeV1::ActiveOrders),
        "NO_POSITION" => Ok(TerminationSettlementReasonCodeV1::NoPosition),
        "POSITION_EVIDENCE_MISMATCH" => {
            Ok(TerminationSettlementReasonCodeV1::PositionEvidenceMismatch)
        }
        "CASH_EVIDENCE_MISMATCH" => Ok(TerminationSettlementReasonCodeV1::CashEvidenceMismatch),
        "QUEUE_MISMATCH" => Ok(TerminationSettlementReasonCodeV1::QueueMismatch),
        "NO_LIQUIDITY" => Ok(TerminationSettlementReasonCodeV1::NoLiquidity),
        "OVERFLOW" => Ok(TerminationSettlementReasonCodeV1::Overflow),
        "IDEMPOTENCY_CONFLICT" => Ok(TerminationSettlementReasonCodeV1::IdempotencyConflict),
        "LEDGER_REJECTED" => Ok(TerminationSettlementReasonCodeV1::LedgerRejected),
        "RECOVERY_REQUIRED" => Ok(TerminationSettlementReasonCodeV1::RecoveryRequired),
        _ => Err(SettlementError::new(
            "unsupported termination settlement reason",
        )),
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ResultDto {
    status: String,
    batch_id: Option<String>,
    cashflow_id: Option<String>,
    queue_id: Option<String>,
    reason_code: Option<String>,
    recovery_evidence: Option<String>,
}

impl From<&TerminationSettlementResultV1> for ResultDto {
    fn from(value: &TerminationSettlementResultV1) -> Self {
        Self {
            status: value.status().persisted_name().to_owned(),
            batch_id: value.batch_id().map(str::to_owned),
            cashflow_id: value.cashflow_id().map(str::to_owned),
            queue_id: value.queue_id().map(str::to_owned),
            reason_code: value
                .reason_code()
                .map(|reason| reason.persisted_name().to_owned()),
            recovery_evidence: value.recovery_evidence().map(str::to_owned),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settlement_codec_corruption_matrix::{canonical_round_trip, exercise_codec};

    #[test]
    fn all_result_outcomes_round_trip_exactly() -> Result<(), Box<dyn std::error::Error>> {
        let values = vec![
            TerminationSettlementResultV1::deferred(TerminationSettlementReasonCodeV1::NoLiquidity),
            TerminationSettlementResultV1::rejected(
                TerminationSettlementReasonCodeV1::ActiveOrders,
            ),
            TerminationSettlementResultV1::conflict(),
            TerminationSettlementResultV1::recovery_required(
                "ledger partial commit; rollback not proven".to_owned(),
            )?,
        ];
        for value in values {
            let encoded = encode_termination_settlement_result(&value)?;
            assert_eq!(decode_termination_settlement_result(&encoded)?, value);
        }
        Ok(())
    }

    #[test]
    fn failed_status_payload_coupling_is_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
        let recovery = TerminationSettlementResultV1::recovery_required(
            "owner evidence unavailable".to_owned(),
        )?;
        let encoded = encode_termination_settlement_result(&recovery)?;
        let removed = encoded.replacen(
            "\"recovery_evidence\":\"owner evidence unavailable\"",
            "\"recovery_evidence\":null",
            1,
        );
        assert!(decode_termination_settlement_result(&removed).is_err());

        let applied = TerminationSettlementResultV1::applied(
            "batch-a".to_owned(),
            "cashflow-a".to_owned(),
            "queue-a".to_owned(),
        );
        let applied = encode_termination_settlement_result(&applied)?;
        let missing_batch = applied.replacen("\"batch_id\":\"batch-a\"", "\"batch_id\":null", 1);
        assert!(decode_termination_settlement_result(&missing_batch).is_err());
        Ok(())
    }

    #[test]
    fn all_result_shapes_stay_canonical_or_reject_fixed_seed_corruption(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let outcomes = [
            (
                "settlement-result/applied",
                TerminationSettlementResultV1::applied(
                    "batch-a".to_owned(),
                    "cashflow-a".to_owned(),
                    "queue-a".to_owned(),
                ),
            ),
            (
                "settlement-result/replayed",
                TerminationSettlementResultV1::replayed(
                    "batch-a".to_owned(),
                    "cashflow-a".to_owned(),
                    "queue-a".to_owned(),
                ),
            ),
            (
                "settlement-result/deferred",
                TerminationSettlementResultV1::deferred(
                    TerminationSettlementReasonCodeV1::NoLiquidity,
                ),
            ),
            (
                "settlement-result/rejected",
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::ActiveOrders,
                ),
            ),
            (
                "settlement-result/conflict",
                TerminationSettlementResultV1::conflict(),
            ),
            (
                "settlement-result/recovery-required",
                TerminationSettlementResultV1::recovery_required(
                    "owner evidence unavailable".to_owned(),
                )?,
            ),
        ];
        for (name, outcome) in outcomes {
            let encoded = encode_termination_settlement_result(&outcome)?;
            exercise_codec(name, &encoded, |source| {
                canonical_round_trip(
                    decode_termination_settlement_result(source),
                    encode_termination_settlement_result,
                )
            })?;
        }
        Ok(())
    }
}
