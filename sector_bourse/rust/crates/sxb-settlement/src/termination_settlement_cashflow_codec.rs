//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_settlement_cashflow_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码结算现金流的嵌套规范 JSON，并验证精确账本分录。
//!
//! 边界与不变量：
//!   只转换值，不提交账本、不修改队列，也不持久化。
//!
//! 已知风险：
//!   借贷方向、金额、批次引用和分录顺序漂移都必须失败。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
use sxb_ledger::{
    decode_transaction_binary, decode_transaction_json, encode_transaction_binary,
    encode_transaction_json, LedgerTransaction,
};
use sxb_types::{Money, Price, Quantity};

use super::{
    SettlementError, TerminationCashflowQuoteRefV1, TerminationExecutionPlanRefV1,
    TerminationPriceRecordV1, TerminationSettlementCashflowV1,
};

const MAX_CANONICAL_BYTES: usize = 16 * 1024 * 1024;

/// 把结算现金流编码为精确规范嵌套 JSON。
pub fn encode_termination_settlement_cashflow(
    cashflow: &TerminationSettlementCashflowV1,
) -> Result<String, SettlementError> {
    let ledger_transaction = encode_transaction_json(cashflow.ledger_transaction())
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    let dto = CashflowDto::<String>::from_parts(cashflow, ledger_transaction)?;
    let encoded = serde_json::to_string(&dto).map_err(|failure| {
        SettlementError::new(format!("settlement-cashflow encoding failed: {failure}"))
    })?;
    if encoded.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "settlement cashflow exceeds the 16 MiB canonical limit",
        ));
    }
    Ok(encoded)
}

/// 把结算现金流编码为版本化二进制快照。
pub fn encode_termination_settlement_cashflow_binary(
    cashflow: &TerminationSettlementCashflowV1,
) -> Result<Vec<u8>, SettlementError> {
    let ledger_transaction = encode_transaction_binary(cashflow.ledger_transaction())
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    let dto = CashflowDto::<Vec<u8>>::from_parts(cashflow, ledger_transaction)?;
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementCashflow,
        &dto,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-cashflow binary encoding failed: {failure}"
        ))
    })
}

/// 解码并验证一个嵌套规范结算现金流。
pub fn decode_termination_settlement_cashflow(
    source: &str,
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
    quote: &TerminationCashflowQuoteRefV1,
) -> Result<TerminationSettlementCashflowV1, SettlementError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "settlement cashflow exceeds the 16 MiB canonical limit",
        ));
    }
    let dto: CashflowDto<String> = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("settlement-cashflow decoding failed: {failure}"))
    })?;
    let ledger_transaction = decode_transaction_json(&dto.ledger_transaction)
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    let cashflow = decode_cashflow_dto(dto, plan, record, quote, ledger_transaction)?;
    if encode_termination_settlement_cashflow(&cashflow)? != source {
        return Err(SettlementError::new(
            "termination settlement cashflow is not canonical JSON",
        ));
    }
    Ok(cashflow)
}

/// 严格解码版本化二进制结算现金流并复核父引用、账本分录与载荷哈希。
pub fn decode_termination_settlement_cashflow_binary(
    source: &[u8],
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
    quote: &TerminationCashflowQuoteRefV1,
) -> Result<TerminationSettlementCashflowV1, SettlementError> {
    let dto: CashflowDto<Vec<u8>> = decode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementCashflow,
        source,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-cashflow binary decoding failed: {failure}"
        ))
    })?;
    let ledger_transaction = decode_transaction_binary(&dto.ledger_transaction)
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    decode_cashflow_dto(dto, plan, record, quote, ledger_transaction)
}

pub(crate) fn binary_reference(source: &[u8]) -> Result<(String, String, String), SettlementError> {
    let dto: CashflowDto<Vec<u8>> = decode_binary_snapshot(
        BinarySnapshotKind::TerminationSettlementCashflow,
        source,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "settlement-cashflow binary reference decoding failed: {failure}"
        ))
    })?;
    Ok((dto.plan_id, dto.termination_price_record_id, dto.quote_id))
}

fn decode_cashflow_dto<T>(
    dto: CashflowDto<T>,
    plan: &TerminationExecutionPlanRefV1,
    record: &TerminationPriceRecordV1,
    quote: &TerminationCashflowQuoteRefV1,
    ledger_transaction: LedgerTransaction,
) -> Result<TerminationSettlementCashflowV1, SettlementError> {
    if dto.plan_id != plan.plan_id()
        || dto.plan_hash != plan.plan_hash()
        || dto.quote_id != quote.quote_id()
        || dto.quote_hash != quote.quote_hash()
        || dto.termination_price_record_id != record.record_id()
    {
        return Err(SettlementError::new(
            "settlement cashflow references do not close",
        ));
    }
    let cashflow = TerminationSettlementCashflowV1::new(
        dto.cashflow_id,
        dto.idempotency_key,
        dto.termination_batch_identity_hash,
        plan,
        record,
        quote,
        dto.account_id,
        dto.batch_sequence,
        dto.cashflow_version,
        to_u64(dto.settlement_game_day, "settlement_game_day")?,
        to_u64(dto.state_generation, "state_generation")?,
        Quantity::from_units(dto.settled_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Price::from_raw(dto.reference_price_raw)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Money::from_minor_units(dto.gross_notional_minor_units),
        Money::from_minor_units(dto.explicit_haircut_minor_units),
        Money::from_minor_units(dto.gross_cashflow_minor_units),
        Money::from_minor_units(dto.carrying_amount_minor_units),
        Money::from_minor_units(dto.termination_fee_minor_units),
        Money::from_minor_units(dto.cash_decrease_minor_units),
        Money::from_minor_units(dto.debt_increase_minor_units),
        to_u64(dto.before_position_version, "before_position_version")?,
        dto.before_position_hash,
        to_u64(dto.after_position_version, "after_position_version")?,
        dto.after_position_hash,
        ledger_transaction,
    )?;
    if cashflow.cashflow_payload_hash() != dto.cashflow_payload_hash {
        return Err(SettlementError::new(
            "termination settlement cashflow hash mismatch",
        ));
    }
    Ok(cashflow)
}

fn to_u64(value: i64, label: &str) -> Result<u64, SettlementError> {
    u64::try_from(value)
        .map_err(|_| SettlementError::new(format!("{label} must be a non-negative Java long")))
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CashflowDto<T> {
    cashflow_id: String,
    idempotency_key: String,
    plan_id: String,
    quote_id: String,
    account_id: String,
    termination_price_record_id: String,
    plan_hash: String,
    quote_hash: String,
    termination_batch_identity_hash: String,
    batch_sequence: u32,
    cashflow_version: u32,
    settlement_game_day: i64,
    state_generation: i64,
    settled_quantity_units: i64,
    reference_price_raw: i64,
    gross_notional_minor_units: i64,
    explicit_haircut_minor_units: i64,
    gross_cashflow_minor_units: i64,
    carrying_amount_minor_units: i64,
    termination_fee_minor_units: i64,
    cash_decrease_minor_units: i64,
    debt_increase_minor_units: i64,
    before_position_version: i64,
    before_position_hash: String,
    after_position_version: i64,
    after_position_hash: String,
    ledger_transaction: T,
    cashflow_payload_hash: String,
}

impl<T> CashflowDto<T> {
    fn from_parts(
        value: &TerminationSettlementCashflowV1,
        ledger_transaction: T,
    ) -> Result<Self, SettlementError> {
        Ok(Self {
            cashflow_id: value.cashflow_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            plan_id: value.plan_id().to_owned(),
            quote_id: value.quote_id().to_owned(),
            account_id: value.account_id().to_owned(),
            termination_price_record_id: value.termination_price_record_id().to_owned(),
            plan_hash: value.plan_hash().to_owned(),
            quote_hash: value.quote_hash().to_owned(),
            termination_batch_identity_hash: value.termination_batch_identity_hash().to_owned(),
            batch_sequence: value.batch_sequence(),
            cashflow_version: value.cashflow_version(),
            settlement_game_day: to_i64(value.settlement_game_day(), "settlement_game_day")?,
            state_generation: to_i64(value.state_generation(), "state_generation")?,
            settled_quantity_units: value.settled_quantity().units(),
            reference_price_raw: value.reference_price().raw(),
            gross_notional_minor_units: value.gross_notional().minor_units(),
            explicit_haircut_minor_units: value.explicit_haircut().minor_units(),
            gross_cashflow_minor_units: value.gross_cashflow().minor_units(),
            carrying_amount_minor_units: value.carrying_amount().minor_units(),
            termination_fee_minor_units: value.termination_fee().minor_units(),
            cash_decrease_minor_units: value.cash_decrease().minor_units(),
            debt_increase_minor_units: value.debt_increase().minor_units(),
            before_position_version: to_i64(
                value.before_position_version(),
                "before_position_version",
            )?,
            before_position_hash: value.before_position_hash().to_owned(),
            after_position_version: to_i64(
                value.after_position_version(),
                "after_position_version",
            )?,
            after_position_hash: value.after_position_hash().to_owned(),
            ledger_transaction,
            cashflow_payload_hash: value.cashflow_payload_hash().to_owned(),
        })
    }
}

fn to_i64(value: u64, label: &str) -> Result<i64, SettlementError> {
    i64::try_from(value).map_err(|_| SettlementError::new(format!("{label} exceeds a Java long")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_termination_execution_plan, decode_termination_price_record,
        TerminationCashflowQuoteStatusV1,
    };
    use sxb_ledger::LedgerTransaction;

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
    const CASHFLOW_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-settlement-cashflow-v1.json");
    const BATCH_IDENTITY_HASH: &str =
        "c7b10f0c40bb3e3cebf50777072a6a830b0243313ef732ac87aeacbb4a2ad8f4";

    #[test]
    fn cashflow_json_matches_java_nested_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let quote = quote_ref(&record, &reference)?;
        let source = CASHFLOW_JSON.trim_end_matches(['\r', '\n']);
        let cashflow = decode_termination_settlement_cashflow(source, &reference, &record, &quote)?;
        assert_eq!(encode_termination_settlement_cashflow(&cashflow)?, source);
        assert_eq!(
            cashflow.cashflow_payload_hash(),
            "bfa72badd9ceeb0e98954d89be09f726d110a41d78d2d2e76a2a8a0db45444bf"
        );
        assert_eq!(
            cashflow.ledger_transaction(),
            &ledger_transaction().map_err(|failure| {
                std::io::Error::new(std::io::ErrorKind::InvalidData, failure.to_string())
            })?
        );
        Ok(())
    }

    #[test]
    fn cashflow_codec_rejects_nested_and_outer_tampering() -> Result<(), Box<dyn std::error::Error>>
    {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let quote = quote_ref(&record, &reference)?;
        let source = CASHFLOW_JSON.trim_end_matches(['\r', '\n']);
        let bad_hash = source.replacen(
            "bfa72badd9ceeb0e98954d89be09f726d110a41d78d2d2e76a2a8a0db45444bf",
            "0000000000000000000000000000000000000000000000000000000000000000",
            1,
        );
        assert!(
            decode_termination_settlement_cashflow(&bad_hash, &reference, &record, &quote).is_err()
        );
        let bad_ledger = source.replacen(
            "\\\"status\\\":\\\"COMMITTED\\\"",
            "\\\"status\\\":\\\"PREPARED\\\"",
            1,
        );
        assert!(
            decode_termination_settlement_cashflow(&bad_ledger, &reference, &record, &quote)
                .is_err()
        );
        assert!(decode_termination_settlement_cashflow(
            &source.replacen('{', "{ ", 1),
            &reference,
            &record,
            &quote
        )
        .is_err());
        Ok(())
    }

    fn quote_ref(
        record: &TerminationPriceRecordV1,
        plan: &TerminationExecutionPlanRefV1,
    ) -> Result<TerminationCashflowQuoteRefV1, SettlementError> {
        TerminationCashflowQuoteRefV1::new(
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
            TerminationCashflowQuoteStatusV1::Certified,
        )
    }

    fn ledger_transaction() -> Result<LedgerTransaction, Box<dyn std::error::Error>> {
        let postings = vec![
            sxb_ledger::LedgerPosting::new(
                sxb_ledger::AccountCode::CashFree,
                Money::from_minor_units(2_490_000),
                Money::zero(),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            sxb_ledger::LedgerPosting::new(
                sxb_ledger::AccountCode::FeeExpense,
                Money::from_minor_units(10_000),
                Money::zero(),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            sxb_ledger::LedgerPosting::new(
                sxb_ledger::AccountCode::LongPosition,
                Money::zero(),
                Money::from_minor_units(2_000_000),
                Some("equity:a".to_owned()),
                Some(25),
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            sxb_ledger::LedgerPosting::new(
                sxb_ledger::AccountCode::RealizedPnl,
                Money::zero(),
                Money::from_minor_units(500_000),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
        ];
        Ok(LedgerTransaction::new(
            "ledger-a".to_owned(),
            "account-a".to_owned(),
            "ledger-key-a".to_owned(),
            200,
            sxb_ledger::LedgerTransactionKind::TerminationSettlement,
            sxb_ledger::LedgerStatus::Committed,
            Some("termination-a".to_owned()),
            Some(format!(
                "sector_bourse.termination-batch/{}/v1",
                BATCH_IDENTITY_HASH
            )),
            Some(BATCH_IDENTITY_HASH.to_owned()),
            Some(1),
            postings,
        )?)
    }
}
