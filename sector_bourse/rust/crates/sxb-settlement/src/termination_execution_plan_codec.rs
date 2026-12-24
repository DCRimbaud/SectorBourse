//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_execution_plan_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码终止执行计划，并验证其认证价格、范围和状态引用。
//!
//! 边界与不变量：
//!   只转换值，不执行计划、不写 StateStore，也不访问游戏。
//!
//! 已知风险：
//!   计划字段和嵌套价格对象顺序必须固定为冻结规范顺序。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::{Money, RateBps, RatePpm};

use super::{
    SettlementError, TerminationExecutionPlanV1, TerminationFeePolicyV1, TerminationPriceRecordV1,
};

/// 把执行计划编码为精确嵌套规范 JSON 对象。
pub fn encode_termination_execution_plan(
    plan: &TerminationExecutionPlanV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&PlanDto::from(plan)).map_err(|failure| {
        SettlementError::new(format!("execution-plan encoding failed: {failure}"))
    })
}

/// 解码并验证一个嵌套执行计划对象及其已认证价格记录。
pub fn decode_termination_execution_plan(
    source: &str,
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionPlanV1, SettlementError> {
    let dto: PlanDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("execution-plan JSON decoding failed: {failure}"))
    })?;
    let plan = decode_execution_plan_dto(dto, record)?;
    if encode_termination_execution_plan(&plan)? != source {
        return Err(SettlementError::new(
            "termination execution plan is not canonical JSON",
        ));
    }
    Ok(plan)
}

/// 把终止执行计划编码为版本化二进制快照。
pub fn encode_termination_execution_plan_binary(
    plan: &TerminationExecutionPlanV1,
) -> Result<Vec<u8>, SettlementError> {
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionPlan,
        &PlanDto::from(plan),
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-plan binary encoding failed: {failure}"))
    })
}

/// 严格解码版本化二进制终止执行计划并验证其价格记录引用。
pub fn decode_termination_execution_plan_binary(
    source: &[u8],
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionPlanV1, SettlementError> {
    let dto: PlanDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionPlan,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!("execution-plan binary decoding failed: {failure}"))
    })?;
    decode_execution_plan_dto(dto, record)
}

pub(crate) fn binary_price_record_id(source: &[u8]) -> Result<String, SettlementError> {
    let dto: PlanDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationExecutionPlan,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "execution-plan binary reference decoding failed: {failure}"
        ))
    })?;
    Ok(dto.termination_price_record_id)
}

fn decode_execution_plan_dto(
    dto: PlanDto,
    record: &TerminationPriceRecordV1,
) -> Result<TerminationExecutionPlanV1, SettlementError> {
    if dto.termination_price_record_id != record.record_id() {
        return Err(SettlementError::new(
            "execution plan references another price record",
        ));
    }
    let fee_policy = TerminationFeePolicyV1::new(
        dto.fee_policy_id,
        dto.fee_policy_version,
        RatePpm::from_unit_interval(dto.settlement_fee_rate_ppm)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
        Money::from_minor_units(dto.fixed_fee_minor_units),
        RateBps::from_minor_units(dto.explicit_haircut_minor_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?,
    )?;
    if fee_policy.fee_policy_hash() != dto.fee_policy_hash {
        return Err(SettlementError::new("termination fee-policy hash mismatch"));
    }
    let plan = TerminationExecutionPlanV1::new(
        dto.plan_id,
        dto.idempotency_key,
        dto.plan_policy_version,
        record,
        &fee_policy,
        dto.settlement_budget_policy_id,
        dto.settlement_queue_policy_version,
        dto.settlement_budget_policy_hash,
        dto.issued_tick,
        dto.state_generation,
    )?;
    if plan.plan_hash() != dto.plan_hash {
        return Err(SettlementError::new(
            "termination execution-plan hash mismatch",
        ));
    }
    Ok(plan)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PlanDto {
    plan_id: String,
    idempotency_key: String,
    plan_policy_version: u32,
    termination_price_record_id: String,
    fee_policy_id: String,
    fee_policy_version: u32,
    fee_policy_hash: String,
    settlement_fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_minor_units: i64,
    settlement_budget_policy_id: String,
    settlement_queue_policy_version: u32,
    settlement_budget_policy_hash: String,
    issued_tick: u64,
    state_generation: u64,
    plan_hash: String,
}

impl From<&TerminationExecutionPlanV1> for PlanDto {
    fn from(value: &TerminationExecutionPlanV1) -> Self {
        Self {
            plan_id: value.plan_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            plan_policy_version: value.plan_policy_version(),
            termination_price_record_id: value.termination_price_record_id().to_owned(),
            fee_policy_id: value.fee_policy_id().to_owned(),
            fee_policy_version: value.fee_policy_version(),
            fee_policy_hash: value.fee_policy_hash().to_owned(),
            settlement_fee_rate_ppm: value.settlement_fee_rate().ppm(),
            fixed_fee_minor_units: value.fixed_fee().minor_units(),
            explicit_haircut_minor_units: value.explicit_termination_haircut().minor_units(),
            settlement_budget_policy_id: value.settlement_budget_policy_id().to_owned(),
            settlement_queue_policy_version: value.settlement_queue_policy_version(),
            settlement_budget_policy_hash: value.settlement_budget_policy_hash().to_owned(),
            issued_tick: value.issued_tick(),
            state_generation: value.state_generation(),
            plan_hash: value.plan_hash().to_owned(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::decode_termination_price_record;

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");

    #[test]
    fn plan_json_matches_java_nested_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let source = PLAN_JSON.trim_end_matches(['\r', '\n']);
        let plan = decode_termination_execution_plan(source, &record)?;
        assert_eq!(encode_termination_execution_plan(&plan)?, source);
        assert_eq!(
            plan.plan_hash(),
            "38974764c1beadf7dc61c6365ebd3bd50e89ac114ccfd10e4674fe8127c9f90e"
        );
        assert_eq!(
            plan.fee_policy_hash(),
            "f5b90d50e2c55fffbba107f919b0efd85953b9619e20d0ba934d93a38bd37efc"
        );
        let reference = plan.reference()?;
        assert_eq!(reference.plan_id(), plan.plan_id());
        assert_eq!(reference.plan_hash(), plan.plan_hash());
        assert_eq!(reference.record_hash(), plan.record_hash());
        assert_eq!(reference.instrument_id(), plan.instrument_id());
        assert_eq!(reference.game_day(), plan.game_day());
        assert_eq!(reference.state_generation(), plan.state_generation());
        assert_eq!(reference.fee_policy_version(), plan.fee_policy_version());
        Ok(())
    }

    #[test]
    fn plan_codec_rejects_hash_and_unknown_field_tampering(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let source = PLAN_JSON.trim_end_matches(['\r', '\n']);
        let bad_hash = source.replacen(
            "38974764c1beadf7dc61c6365ebd3bd50e89ac114ccfd10e4674fe8127c9f90e",
            "0000000000000000000000000000000000000000000000000000000000000000",
            1,
        );
        assert!(decode_termination_execution_plan(&bad_hash, &record).is_err());
        let unknown = source.replacen(
            "\"plan_id\":\"plan-a\"",
            "\"plan_id\":\"plan-a\",\"extra\":1",
            1,
        );
        assert!(decode_termination_execution_plan(&unknown, &record).is_err());
        Ok(())
    }
}
