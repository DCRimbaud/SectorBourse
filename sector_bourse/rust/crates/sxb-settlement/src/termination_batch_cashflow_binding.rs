//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_batch_cashflow_binding.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   验证执行批次和结算现金流之间的账户、标的、队列、计划、报价、数量、费用和哈希闭合。
//!
//! 边界与不变量：
//!   只读校验，不生成对象、不修改账本，也不写持久化。
//!
//! 已知风险：
//!   任一共享字段或身份不一致都必须拒绝整个终止存储图。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use super::{SettlementError, TerminationExecutionBatchV1, TerminationSettlementCashflowV1};

/// 验证执行批次与结算现金流共同形成闭合的已提交结果。
pub fn validate_termination_batch_cashflow_closure(
    batch: &TerminationExecutionBatchV1,
    cashflow: &TerminationSettlementCashflowV1,
) -> Result<(), SettlementError> {
    if batch.account_id() != cashflow.account_id()
        || batch.plan().plan_id() != cashflow.plan_id()
        || batch.plan().plan_hash() != cashflow.plan_hash()
        || batch.quote_id() != cashflow.quote_id()
        || batch.quote_hash() != cashflow.quote_hash()
        || batch.settlement_game_day() != cashflow.settlement_game_day()
        || batch.state_generation() != cashflow.state_generation()
        || batch.settlement_cashflow_id() != cashflow.cashflow_id()
        || batch.batch_sequence() != cashflow.batch_sequence()
        || batch.cashflow_version() != cashflow.cashflow_version()
        || batch.cashflow_payload_hash() != cashflow.cashflow_payload_hash()
        || batch.termination_batch_identity_hash() != cashflow.termination_batch_identity_hash()
        || batch.ledger_transaction_id() != cashflow.ledger_transaction().transaction_id()
        || batch.batch_quantity() != cashflow.settled_quantity()
        || batch.batch_notional() != cashflow.gross_notional()
        || batch.reference_price() != cashflow.reference_price()
    {
        return Err(SettlementError::new(
            "termination batch and settlement cashflow do not close",
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_termination_execution_batch, decode_termination_execution_plan,
        decode_termination_price_record, decode_termination_settlement_cashflow,
        TerminationBatchQuoteRefV1, TerminationCashflowQuoteRefV1,
        TerminationCashflowQuoteStatusV1, TerminationExecutionBatchStatusV1,
    };

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
    const BATCH_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-batch-v1.json");
    const CASHFLOW_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-settlement-cashflow-v1.json");
    const BATCH_IDENTITY_HASH: &str =
        "c7b10f0c40bb3e3cebf50777072a6a830b0243313ef732ac87aeacbb4a2ad8f4";

    #[test]
    fn batch_and_cashflow_cross_object_closure_is_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let reference = plan.reference()?;
        let batch_quote = batch_quote_ref(&record, &reference)?;
        let cashflow_quote = cashflow_quote_ref(&record, &reference)?;
        let batch = decode_termination_execution_batch(
            BATCH_JSON.trim_end_matches(['\r', '\n']),
            &reference,
            &batch_quote,
        )?;
        let cashflow = decode_termination_settlement_cashflow(
            CASHFLOW_JSON.trim_end_matches(['\r', '\n']),
            &reference,
            &record,
            &cashflow_quote,
        )?;
        validate_termination_batch_cashflow_closure(&batch, &cashflow)?;

        let mismatched_batch = TerminationExecutionBatchV1::new(
            batch.batch_id().to_owned(),
            reference.clone(),
            batch_quote,
            batch.account_id().to_owned(),
            batch.batch_sequence(),
            batch.settlement_game_day(),
            batch.state_generation(),
            batch.market_evidence_hash().to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            batch.batch_quantity(),
            batch.batch_notional(),
            batch.reference_price(),
            batch.cashflow_version(),
            "0".repeat(64),
            batch.settlement_cashflow_id().to_owned(),
            batch.ledger_transaction_id().to_owned(),
            batch.idempotency_key().to_owned(),
            TerminationExecutionBatchStatusV1::Committed,
        )?;
        assert!(validate_termination_batch_cashflow_closure(&mismatched_batch, &cashflow).is_err());
        Ok(())
    }

    fn batch_quote_ref(
        record: &crate::TerminationPriceRecordV1,
        plan: &crate::TerminationExecutionPlanRefV1,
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

    fn cashflow_quote_ref(
        record: &crate::TerminationPriceRecordV1,
        plan: &crate::TerminationExecutionPlanRefV1,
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
}
