//! 为强平计划状态机提供严格 canonical 快照，保存批次、成交、停滞和终态证据。
//!
//! 本模块只编解码内存计划并验证内部耦合，不执行订单、不修改账本，也不决定是否需要强平。
//! 未知字段、非规范文本、重复身份、伪造派生字段或状态耦合错误全部 fail closed。
//!
//! 已知风险：本快照只保证计划内部耦合；计划与 live runtime 的活动批次、订单和风险确认
//! 仍由上层组合根校验，计划真实性与保存代绑定仍由 HISTORY 根哈希负责。
//!
//! 最近修改：2026-12-08 13:22:49 +08:00

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_types::{GenerationId, Money, Quantity, RateBps, RatePpm, RATE_PPM_UNIT_DENOMINATOR};

use super::{
    risk_score_ppm, LiquidationAppliedFillV1, LiquidationBatchClosureV1, LiquidationBatchV1,
    LiquidationCandidateV1, LiquidationEntryV1, LiquidationFillResultV1, LiquidationFillStatusV1,
    LiquidationPlanCauseV1, LiquidationPlanError, LiquidationPlanErrorCode,
    LiquidationPlanPolicyV1, LiquidationPlanStatusV1, LiquidationPlanV1,
    LiquidationRemainderCloseReasonV1, LiquidationRemainderCloseResultV1,
    LiquidationRemainderCloseStatusV1, LiquidationRiskEvidenceV1, LiquidationRiskMetricsV1,
    LiquidationSideV1, LIQUIDATION_PLAN_SCHEMA_VERSION,
};

/// 强平计划快照的当前 schema 版本。
pub const LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION: u32 = 1;

const LIQUIDATION_PLAN_SNAPSHOT_HASH_DOMAIN: &str = "SXB_LIQUIDATION_PLAN_SNAPSHOT_V1";
const MAX_LIQUIDATION_PLAN_SNAPSHOT_BYTES: usize = 16 * 1024 * 1024;

/// 带有独立状态哈希的不可变强平计划快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationPlanSnapshotV1 {
    canonical_json: String,
    state_hash: String,
    plan: LiquidationPlanV1,
}

impl LiquidationPlanSnapshotV1 {
    /// 从当前计划创建并冻结一份规范快照。
    pub fn new(plan: LiquidationPlanV1) -> Result<Self, LiquidationPlanError> {
        validate_plan_snapshot(&plan)?;
        let payload_json = plan_payload_json(&plan)?;
        let state_hash = plan_snapshot_hash(&payload_json)?;
        let canonical_json = serde_json::to_string(&LiquidationPlanSnapshotDto {
            schema_version: LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION,
            plan: plan_to_dto(&plan),
            state_hash: state_hash.clone(),
        })
        .map_err(|_| snapshot_error("snapshot.encode"))?;
        check_snapshot_size(canonical_json.len())?;
        Ok(Self {
            canonical_json,
            state_hash,
            plan,
        })
    }

    /// 返回不可变计划。
    #[must_use]
    pub const fn plan(&self) -> &LiquidationPlanV1 {
        &self.plan
    }

    /// 返回精确 canonical JSON。
    #[must_use]
    pub fn canonical_json(&self) -> &str {
        &self.canonical_json
    }

    /// 返回计划快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 将一个强平计划编码为精确 canonical 快照。
pub fn encode_liquidation_plan_snapshot(
    plan: &LiquidationPlanV1,
) -> Result<String, LiquidationPlanError> {
    Ok(LiquidationPlanSnapshotV1::new(plan.clone())?
        .canonical_json
        .to_owned())
}

/// 从严格 canonical 快照恢复强平计划并验证全部派生字段。
pub fn decode_liquidation_plan_snapshot(
    source: &str,
) -> Result<LiquidationPlanSnapshotV1, LiquidationPlanError> {
    check_snapshot_size(source.len())?;
    let document: LiquidationPlanSnapshotDto =
        serde_json::from_str(source).map_err(|_| snapshot_error("snapshot.json"))?;
    if document.schema_version != LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.schemaVersion"));
    }
    let plan = plan_from_dto(document.plan)?;
    validate_plan_snapshot(&plan)?;
    let payload_json = plan_payload_json(&plan)?;
    let derived_hash = plan_snapshot_hash(&payload_json)?;
    if derived_hash != document.state_hash {
        return Err(snapshot_error("snapshot.stateHash"));
    }
    let snapshot = LiquidationPlanSnapshotV1 {
        canonical_json: source.to_owned(),
        state_hash: document.state_hash,
        plan,
    };
    if snapshot.canonical_json != encode_liquidation_plan_snapshot(&snapshot.plan)? {
        return Err(snapshot_error("snapshot.nonCanonical"));
    }
    Ok(snapshot)
}

/// 将强平计划快照编码为版本化强类型二进制载荷。
pub fn encode_liquidation_plan_snapshot_binary(
    snapshot: &LiquidationPlanSnapshotV1,
) -> Result<Vec<u8>, LiquidationPlanError> {
    encode_binary_snapshot(
        BinarySnapshotKind::LiquidationPlan,
        &LiquidationPlanSnapshotDto {
            schema_version: LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION,
            plan: plan_to_dto(&snapshot.plan),
            state_hash: snapshot.state_hash.clone(),
        },
        MAX_LIQUIDATION_PLAN_SNAPSHOT_BYTES,
    )
    .map_err(|_| snapshot_error("snapshot.binaryEncode"))
}

/// 解码版本化强类型二进制强平计划快照并复核所有派生字段。
pub fn decode_liquidation_plan_snapshot_binary(
    source: &[u8],
) -> Result<LiquidationPlanSnapshotV1, LiquidationPlanError> {
    let document: LiquidationPlanSnapshotDto = decode_binary_snapshot(
        BinarySnapshotKind::LiquidationPlan,
        source,
        MAX_LIQUIDATION_PLAN_SNAPSHOT_BYTES,
    )
    .map_err(|_| snapshot_error("snapshot.binaryDecode"))?;
    if document.schema_version != LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.schemaVersion"));
    }
    let plan = plan_from_dto(document.plan)?;
    validate_plan_snapshot(&plan)?;
    let derived_hash = plan_snapshot_hash(&plan_payload_json(&plan)?)?;
    if derived_hash != document.state_hash {
        return Err(snapshot_error("snapshot.stateHash"));
    }
    LiquidationPlanSnapshotV1::new(plan)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationPlanSnapshotDto {
    schema_version: u32,
    plan: LiquidationPlanDto,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationPlanDto {
    schema_version: u32,
    plan_id: String,
    account_id: String,
    trigger_tick: i64,
    cause: String,
    target_margin_ratio_ppm: i64,
    risk_policy_id: String,
    policy: LiquidationPlanPolicyDto,
    status: String,
    last_risk_evidence: LiquidationRiskEvidenceDto,
    entries: Vec<LiquidationEntryDto>,
    pending_batch: Option<LiquidationBatchDto>,
    applied_fills: Vec<LiquidationAppliedFillDto>,
    closed_batches: Vec<LiquidationBatchClosureDto>,
    next_batch_sequence: u64,
    consecutive_stalls: u32,
    last_stall_tick: Option<i64>,
    last_fill_tick: Option<i64>,
    has_committed_fill: bool,
    fill_evidence_refresh_required: bool,
    terminal_evidence_hash: Option<String>,
}

#[derive(Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationPlanPolicyDto {
    schema_version: u32,
    maximum_batch_quantity_units: i64,
    maximum_consecutive_stalls: u32,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationRiskEvidenceDto {
    as_of_tick: i64,
    state_generation: String,
    snapshot_hash: String,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationEntryDto {
    candidate: LiquidationCandidateDto,
    remaining_units: i64,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationCandidateDto {
    instrument_id: String,
    lot_id: String,
    position_evidence_hash: String,
    signed_units: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    metrics: LiquidationRiskMetricsDto,
    recalled_buy_in: bool,
    risk_score_ppm: i64,
}

#[derive(Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationRiskMetricsDto {
    unrealized_loss_minor_units: i64,
    stress_loss_minor_units: i64,
    estimated_exit_cost_minor_units: i64,
    accrued_borrow_fee_minor_units: i64,
    recall_penalty_minor_units: i64,
    gap_loss_minor_units: i64,
    margin_deficit_minor_units: i64,
    exit_cost_bps: i64,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationBatchDto {
    plan_id: String,
    account_id: String,
    batch_sequence: u64,
    tick: i64,
    instrument_id: String,
    lot_id: String,
    candidate_evidence_hash: String,
    side: String,
    quantity_units: i64,
    filled_quantity_units: i64,
    lot_size_units: i64,
    budget_snapshot_hash: String,
    risk_snapshot_hash: String,
    state_generation: String,
    priority_rank: u32,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationAppliedFillDto {
    fill_id: String,
    batch_sequence: u64,
    quantity_units: i64,
    result: LiquidationFillResultDto,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationFillResultDto {
    status: String,
    batch_sequence: u64,
    applied_quantity_units: i64,
    batch_remaining_quantity: i64,
    plan_completed: bool,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationBatchClosureDto {
    closure_id: String,
    batch_sequence: u64,
    reason: String,
    cancelled_quantity: i64,
    result: LiquidationRemainderCloseResultDto,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidationRemainderCloseResultDto {
    status: String,
    batch_sequence: u64,
    reason: String,
    cancelled_quantity: i64,
    consecutive_stalls: u32,
    manual_review_required: bool,
}

fn plan_payload_json(plan: &LiquidationPlanV1) -> Result<String, LiquidationPlanError> {
    serde_json::to_string(&plan_to_dto(plan)).map_err(|_| snapshot_error("snapshot.plan"))
}

fn plan_snapshot_hash(payload_json: &str) -> Result<String, LiquidationPlanError> {
    let mut writer = CanonicalWriter::new(LIQUIDATION_PLAN_SNAPSHOT_HASH_DOMAIN)
        .map_err(|_| snapshot_error("snapshot.hashDomain"))?;
    writer
        .text("plan")
        .and_then(|()| writer.text(payload_json))
        .map_err(|_| snapshot_error("snapshot.hashPayload"))?;
    Ok(writer.finish_hex())
}

fn plan_to_dto(plan: &LiquidationPlanV1) -> LiquidationPlanDto {
    LiquidationPlanDto {
        schema_version: plan.schema_version,
        plan_id: plan.plan_id.clone(),
        account_id: plan.account_id.clone(),
        trigger_tick: plan.trigger_tick,
        cause: plan.cause.persisted_name().to_owned(),
        target_margin_ratio_ppm: plan.target_margin_ratio.ppm(),
        risk_policy_id: plan.risk_policy_id.clone(),
        policy: LiquidationPlanPolicyDto {
            schema_version: plan.policy.schema_version,
            maximum_batch_quantity_units: plan.policy.maximum_batch_quantity.units(),
            maximum_consecutive_stalls: plan.policy.maximum_consecutive_stalls,
        },
        status: plan.status.persisted_name().to_owned(),
        last_risk_evidence: risk_evidence_to_dto(&plan.last_risk_evidence),
        entries: plan.entries.iter().map(entry_to_dto).collect(),
        pending_batch: plan.pending_batch.as_ref().map(batch_to_dto),
        applied_fills: plan
            .applied_fills
            .iter()
            .map(|(fill_id, fill)| LiquidationAppliedFillDto {
                fill_id: fill_id.clone(),
                batch_sequence: fill.batch_sequence,
                quantity_units: fill.quantity.units(),
                result: fill_result_to_dto(&fill.result),
            })
            .collect(),
        closed_batches: plan
            .closed_batches
            .iter()
            .map(|(closure_id, closure)| LiquidationBatchClosureDto {
                closure_id: closure_id.clone(),
                batch_sequence: closure.batch_sequence,
                reason: closure.reason.persisted_name().to_owned(),
                cancelled_quantity: closure.cancelled_quantity,
                result: close_result_to_dto(&closure.result),
            })
            .collect(),
        next_batch_sequence: plan.next_batch_sequence,
        consecutive_stalls: plan.consecutive_stalls,
        last_stall_tick: plan.last_stall_tick,
        last_fill_tick: plan.last_fill_tick,
        has_committed_fill: plan.has_committed_fill,
        fill_evidence_refresh_required: plan.fill_evidence_refresh_required,
        terminal_evidence_hash: plan.terminal_evidence_hash.clone(),
    }
}

fn entry_to_dto(entry: &LiquidationEntryV1) -> LiquidationEntryDto {
    LiquidationEntryDto {
        candidate: LiquidationCandidateDto {
            instrument_id: entry.candidate.instrument_id.clone(),
            lot_id: entry.candidate.lot_id.clone(),
            position_evidence_hash: entry.candidate.position_evidence_hash.clone(),
            signed_units: entry.candidate.signed_units,
            initial_margin_minor_units: entry.candidate.initial_margin.minor_units(),
            maintenance_margin_minor_units: entry.candidate.maintenance_margin.minor_units(),
            metrics: metrics_to_dto(entry.candidate.metrics),
            recalled_buy_in: entry.candidate.recalled_buy_in,
            risk_score_ppm: entry.candidate.risk_score_ppm,
        },
        remaining_units: entry.remaining_units,
    }
}

const fn metrics_to_dto(metrics: LiquidationRiskMetricsV1) -> LiquidationRiskMetricsDto {
    LiquidationRiskMetricsDto {
        unrealized_loss_minor_units: metrics.unrealized_loss.minor_units(),
        stress_loss_minor_units: metrics.stress_loss.minor_units(),
        estimated_exit_cost_minor_units: metrics.estimated_exit_cost.minor_units(),
        accrued_borrow_fee_minor_units: metrics.accrued_borrow_fee.minor_units(),
        recall_penalty_minor_units: metrics.recall_penalty.minor_units(),
        gap_loss_minor_units: metrics.gap_loss.minor_units(),
        margin_deficit_minor_units: metrics.margin_deficit.minor_units(),
        exit_cost_bps: metrics.exit_cost_bps.minor_units(),
    }
}

fn risk_evidence_to_dto(evidence: &LiquidationRiskEvidenceV1) -> LiquidationRiskEvidenceDto {
    LiquidationRiskEvidenceDto {
        as_of_tick: evidence.as_of_tick(),
        state_generation: evidence.state_generation().to_string(),
        snapshot_hash: evidence.snapshot_hash().to_owned(),
    }
}

fn batch_to_dto(batch: &LiquidationBatchV1) -> LiquidationBatchDto {
    LiquidationBatchDto {
        plan_id: batch.plan_id.clone(),
        account_id: batch.account_id.clone(),
        batch_sequence: batch.batch_sequence,
        tick: batch.tick,
        instrument_id: batch.instrument_id.clone(),
        lot_id: batch.lot_id.clone(),
        candidate_evidence_hash: batch.candidate_evidence_hash.clone(),
        side: batch.side.persisted_name().to_owned(),
        quantity_units: batch.quantity.units(),
        filled_quantity_units: batch.filled_quantity,
        lot_size_units: batch.lot_size.units(),
        budget_snapshot_hash: batch.budget_snapshot_hash.clone(),
        risk_snapshot_hash: batch.risk_snapshot_hash.clone(),
        state_generation: batch.state_generation.to_string(),
        priority_rank: batch.priority_rank,
    }
}

fn fill_result_to_dto(result: &LiquidationFillResultV1) -> LiquidationFillResultDto {
    LiquidationFillResultDto {
        status: match result.status {
            LiquidationFillStatusV1::Applied => "APPLIED".to_owned(),
            LiquidationFillStatusV1::Replayed => "REPLAYED".to_owned(),
        },
        batch_sequence: result.batch_sequence,
        applied_quantity_units: result.applied_quantity.units(),
        batch_remaining_quantity: result.batch_remaining_quantity,
        plan_completed: result.plan_completed,
    }
}

fn close_result_to_dto(
    result: &LiquidationRemainderCloseResultV1,
) -> LiquidationRemainderCloseResultDto {
    LiquidationRemainderCloseResultDto {
        status: match result.status {
            LiquidationRemainderCloseStatusV1::Closed => "CLOSED".to_owned(),
            LiquidationRemainderCloseStatusV1::Replayed => "REPLAYED".to_owned(),
        },
        batch_sequence: result.batch_sequence,
        reason: result.reason.persisted_name().to_owned(),
        cancelled_quantity: result.cancelled_quantity,
        consecutive_stalls: result.consecutive_stalls,
        manual_review_required: result.manual_review_required,
    }
}

fn plan_from_dto(dto: LiquidationPlanDto) -> Result<LiquidationPlanV1, LiquidationPlanError> {
    if dto.schema_version != LIQUIDATION_PLAN_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.plan.schemaVersion"));
    }
    let policy = LiquidationPlanPolicyV1::new(
        quantity(
            dto.policy.maximum_batch_quantity_units,
            "snapshot.policy.quantity",
        )?,
        dto.policy.maximum_consecutive_stalls,
    )
    .map_err(|_| snapshot_error("snapshot.policy"))?;
    if dto.policy.schema_version != LIQUIDATION_PLAN_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.policy.schemaVersion"));
    }
    let last_risk_evidence = risk_evidence_from_dto(dto.last_risk_evidence)?;
    let mut entries = Vec::with_capacity(dto.entries.len());
    for entry in dto.entries {
        let metrics = metrics_from_dto(entry.candidate.metrics)?;
        let candidate = LiquidationCandidateV1::new(
            entry.candidate.instrument_id,
            entry.candidate.lot_id,
            entry.candidate.signed_units,
            money(entry.candidate.initial_margin_minor_units),
            money(entry.candidate.maintenance_margin_minor_units),
            metrics,
            entry.candidate.recalled_buy_in,
            entry.candidate.position_evidence_hash,
        )
        .map_err(|_| snapshot_error("snapshot.candidate"))?;
        if candidate.risk_score_ppm() != entry.candidate.risk_score_ppm {
            return Err(snapshot_error("snapshot.candidate.riskScore"));
        }
        entries.push(LiquidationEntryV1 {
            candidate: candidate.entry,
            remaining_units: entry.remaining_units,
        });
    }
    let pending_batch = dto.pending_batch.map(batch_from_dto).transpose()?;

    let mut applied_fills = BTreeMap::new();
    for fill in dto.applied_fills {
        let fill_id = fill.fill_id;
        if !valid_identifier(&fill_id, 128) {
            return Err(snapshot_error("snapshot.appliedFill.fillId"));
        }
        let result = fill_result_from_dto(fill.result)?;
        if applied_fills
            .insert(
                fill_id,
                LiquidationAppliedFillV1 {
                    batch_sequence: fill.batch_sequence,
                    quantity: quantity(fill.quantity_units, "snapshot.appliedFill.quantity")?,
                    result,
                },
            )
            .is_some()
        {
            return Err(snapshot_error("snapshot.appliedFill.identity"));
        }
    }

    let mut closed_batches = BTreeMap::new();
    for closure in dto.closed_batches {
        let closure_id = closure.closure_id;
        if !valid_identifier(&closure_id, 128) {
            return Err(snapshot_error("snapshot.closedBatch.closureId"));
        }
        let reason = parse_close_reason(&closure.reason)?;
        let result = close_result_from_dto(closure.result)?;
        if closed_batches
            .insert(
                closure_id,
                LiquidationBatchClosureV1 {
                    batch_sequence: closure.batch_sequence,
                    reason,
                    cancelled_quantity: closure.cancelled_quantity,
                    result,
                },
            )
            .is_some()
        {
            return Err(snapshot_error("snapshot.closedBatch.identity"));
        }
    }

    let plan = LiquidationPlanV1 {
        schema_version: dto.schema_version,
        plan_id: dto.plan_id,
        account_id: dto.account_id,
        trigger_tick: dto.trigger_tick,
        cause: parse_plan_cause(&dto.cause)?,
        target_margin_ratio: RatePpm::from_ppm(dto.target_margin_ratio_ppm)
            .map_err(|_| snapshot_error("snapshot.targetMarginRatio"))?,
        risk_policy_id: dto.risk_policy_id,
        policy,
        status: parse_plan_status(&dto.status)?,
        last_risk_evidence,
        entries,
        pending_batch,
        applied_fills,
        closed_batches,
        next_batch_sequence: dto.next_batch_sequence,
        consecutive_stalls: dto.consecutive_stalls,
        last_stall_tick: dto.last_stall_tick,
        last_fill_tick: dto.last_fill_tick,
        has_committed_fill: dto.has_committed_fill,
        fill_evidence_refresh_required: dto.fill_evidence_refresh_required,
        terminal_evidence_hash: dto.terminal_evidence_hash,
    };
    validate_plan_snapshot(&plan)?;
    Ok(plan)
}

fn risk_evidence_from_dto(
    dto: LiquidationRiskEvidenceDto,
) -> Result<LiquidationRiskEvidenceV1, LiquidationPlanError> {
    let generation = GenerationId::parse(&dto.state_generation)
        .map_err(|_| snapshot_error("snapshot.riskEvidence.stateGeneration"))?;
    LiquidationRiskEvidenceV1::new(dto.as_of_tick, generation, dto.snapshot_hash)
        .map_err(|_| snapshot_error("snapshot.riskEvidence"))
}

fn metrics_from_dto(
    dto: LiquidationRiskMetricsDto,
) -> Result<LiquidationRiskMetricsV1, LiquidationPlanError> {
    LiquidationRiskMetricsV1::new(
        money(dto.unrealized_loss_minor_units),
        money(dto.stress_loss_minor_units),
        money(dto.estimated_exit_cost_minor_units),
        money(dto.accrued_borrow_fee_minor_units),
        money(dto.recall_penalty_minor_units),
        money(dto.gap_loss_minor_units),
        money(dto.margin_deficit_minor_units),
        RateBps::from_minor_units(dto.exit_cost_bps)
            .map_err(|_| snapshot_error("snapshot.metrics.exitCostBps"))?,
    )
    .map_err(|_| snapshot_error("snapshot.metrics"))
}

fn batch_from_dto(dto: LiquidationBatchDto) -> Result<LiquidationBatchV1, LiquidationPlanError> {
    Ok(LiquidationBatchV1 {
        plan_id: dto.plan_id,
        account_id: dto.account_id,
        batch_sequence: dto.batch_sequence,
        tick: dto.tick,
        instrument_id: dto.instrument_id,
        lot_id: dto.lot_id,
        candidate_evidence_hash: dto.candidate_evidence_hash,
        side: parse_side(&dto.side)?,
        quantity: quantity(dto.quantity_units, "snapshot.batch.quantity")?,
        filled_quantity: dto.filled_quantity_units,
        lot_size: quantity(dto.lot_size_units, "snapshot.batch.lotSize")?,
        budget_snapshot_hash: dto.budget_snapshot_hash,
        risk_snapshot_hash: dto.risk_snapshot_hash,
        state_generation: GenerationId::parse(&dto.state_generation)
            .map_err(|_| snapshot_error("snapshot.batch.stateGeneration"))?,
        priority_rank: dto.priority_rank,
    })
}

fn fill_result_from_dto(
    dto: LiquidationFillResultDto,
) -> Result<LiquidationFillResultV1, LiquidationPlanError> {
    let status = match dto.status.as_str() {
        "APPLIED" => LiquidationFillStatusV1::Applied,
        "REPLAYED" => LiquidationFillStatusV1::Replayed,
        _ => return Err(snapshot_error("snapshot.appliedFill.result.status")),
    };
    Ok(LiquidationFillResultV1 {
        status,
        batch_sequence: dto.batch_sequence,
        applied_quantity: quantity(
            dto.applied_quantity_units,
            "snapshot.appliedFill.result.quantity",
        )?,
        batch_remaining_quantity: dto.batch_remaining_quantity,
        plan_completed: dto.plan_completed,
    })
}

fn close_result_from_dto(
    dto: LiquidationRemainderCloseResultDto,
) -> Result<LiquidationRemainderCloseResultV1, LiquidationPlanError> {
    let status = match dto.status.as_str() {
        "CLOSED" => LiquidationRemainderCloseStatusV1::Closed,
        "REPLAYED" => LiquidationRemainderCloseStatusV1::Replayed,
        _ => return Err(snapshot_error("snapshot.closedBatch.result.status")),
    };
    Ok(LiquidationRemainderCloseResultV1 {
        status,
        batch_sequence: dto.batch_sequence,
        reason: parse_close_reason(&dto.reason)?,
        cancelled_quantity: dto.cancelled_quantity,
        consecutive_stalls: dto.consecutive_stalls,
        manual_review_required: dto.manual_review_required,
    })
}

fn validate_plan_snapshot(plan: &LiquidationPlanV1) -> Result<(), LiquidationPlanError> {
    ensure(
        plan.schema_version == LIQUIDATION_PLAN_SCHEMA_VERSION,
        "snapshot.plan.schemaVersion",
    )?;
    ensure(valid_identifier(&plan.plan_id, 96), "snapshot.planId")?;
    ensure(valid_identifier(&plan.account_id, 64), "snapshot.accountId")?;
    ensure(
        valid_identifier(&plan.risk_policy_id, 96),
        "snapshot.riskPolicyId",
    )?;
    ensure(plan.trigger_tick >= 0, "snapshot.triggerTick")?;
    ensure(
        plan.target_margin_ratio.ppm() > 0
            && plan.target_margin_ratio.ppm() <= RATE_PPM_UNIT_DENOMINATOR,
        "snapshot.targetMarginRatio",
    )?;
    ensure(
        plan.policy.schema_version == LIQUIDATION_PLAN_SCHEMA_VERSION
            && plan.policy.maximum_batch_quantity.units() > 0
            && plan.policy.maximum_consecutive_stalls > 0,
        "snapshot.policy",
    )?;
    ensure(
        plan.last_risk_evidence.as_of_tick() >= plan.trigger_tick,
        "snapshot.riskEvidence.tick",
    )?;
    ensure(!plan.entries.is_empty(), "snapshot.entries")?;

    let mut identities = BTreeSet::new();
    let mut directions = BTreeMap::<&str, bool>::new();
    let mut initial_position_units = 0_i64;
    let mut remaining_position_units = 0_i64;
    let mut initial_margin = Money::zero();
    let mut maintenance_margin = Money::zero();
    let mut previous_priority = None;
    for entry in &plan.entries {
        let candidate = &entry.candidate;
        ensure(
            valid_identifier(&candidate.instrument_id, 128)
                && valid_identifier(&candidate.lot_id, 128)
                && valid_sha256(&candidate.position_evidence_hash),
            "snapshot.entry.identity",
        )?;
        ensure(candidate.signed_units != 0, "snapshot.entry.signedUnits")?;
        ensure(
            candidate.initial_margin.minor_units() > 0
                && candidate.maintenance_margin.minor_units() >= 0
                && candidate.maintenance_margin.minor_units()
                    <= candidate.initial_margin.minor_units(),
            "snapshot.entry.margin",
        )?;
        ensure(
            entry.remaining_units >= 0
                && entry.remaining_units
                    <= i64::try_from(candidate.signed_units.unsigned_abs())
                        .map_err(|_| snapshot_error("snapshot.entry.remainingUnits"))?,
            "snapshot.entry.remainingUnits",
        )?;
        let positive = candidate.signed_units > 0;
        if let Some(previous) = directions.insert(candidate.instrument_id.as_str(), positive) {
            ensure(previous == positive, "snapshot.entry.direction")?;
        }
        ensure(
            identities.insert((&candidate.instrument_id, &candidate.lot_id)),
            "snapshot.entry.identity",
        )?;
        let key = candidate.priority_key();
        if let Some(previous) = &previous_priority {
            ensure(previous <= &key, "snapshot.entry.order")?;
        }
        previous_priority = Some(key);
        initial_position_units = initial_position_units
            .checked_add(
                i64::try_from(candidate.signed_units.unsigned_abs())
                    .map_err(|_| snapshot_error("snapshot.entry.units"))?,
            )
            .ok_or_else(|| snapshot_error("snapshot.entry.units"))?;
        remaining_position_units = remaining_position_units
            .checked_add(entry.remaining_units)
            .ok_or_else(|| snapshot_error("snapshot.entry.remainingUnits"))?;
        initial_margin = checked_money_add(initial_margin, candidate.initial_margin)?;
        maintenance_margin = checked_money_add(maintenance_margin, candidate.maintenance_margin)?;
        let risk_numerator = candidate
            .metrics
            .risk_numerator()
            .map_err(|_| snapshot_error("snapshot.entry.riskNumerator"))?;
        let derived_risk_score = risk_score_ppm(
            risk_numerator.minor_units(),
            candidate.initial_margin.minor_units(),
        )
        .map_err(|_| snapshot_error("snapshot.entry.riskScore"))?;
        ensure(
            derived_risk_score == candidate.risk_score_ppm,
            "snapshot.entry.riskScore",
        )?;
    }
    ensure(
        initial_margin.minor_units() >= maintenance_margin.minor_units(),
        "snapshot.entry.marginTotals",
    )?;

    let mut applied_by_batch = BTreeMap::<u64, i64>::new();
    let mut original_by_batch = BTreeMap::<u64, i64>::new();
    let mut applied_total = 0_i64;
    let mut has_plan_completed_fill = false;
    for (fill_id, fill) in &plan.applied_fills {
        ensure(
            valid_identifier(fill_id, 128),
            "snapshot.appliedFill.fillId",
        )?;
        ensure(fill.quantity.units() > 0, "snapshot.appliedFill.quantity")?;
        ensure(
            fill.result.status == LiquidationFillStatusV1::Applied
                && fill.result.batch_sequence == fill.batch_sequence
                && fill.result.applied_quantity == fill.quantity
                && fill.result.batch_remaining_quantity >= 0,
            "snapshot.appliedFill.result",
        )?;
        ensure(
            fill.batch_sequence <= plan.next_batch_sequence,
            "snapshot.appliedFill.batchSequence",
        )?;
        let original_quantity = fill
            .quantity
            .units()
            .checked_add(fill.result.batch_remaining_quantity)
            .ok_or_else(|| snapshot_error("snapshot.appliedFill.batchQuantity"))?;
        ensure(
            original_quantity > 0
                && (!fill.result.plan_completed || fill.result.batch_remaining_quantity == 0),
            "snapshot.appliedFill.batchQuantity",
        )?;
        has_plan_completed_fill |= fill.result.plan_completed;
        let observed_original = original_by_batch.entry(fill.batch_sequence).or_insert(0);
        *observed_original = (*observed_original).max(original_quantity);
        let total = applied_by_batch.entry(fill.batch_sequence).or_insert(0);
        *total = total
            .checked_add(fill.quantity.units())
            .ok_or_else(|| snapshot_error("snapshot.appliedFill.total"))?;
        applied_total = applied_total
            .checked_add(fill.quantity.units())
            .ok_or_else(|| snapshot_error("snapshot.appliedFill.total"))?;
    }
    ensure(
        initial_position_units
            .checked_sub(applied_total)
            .is_some_and(|expected| expected == remaining_position_units),
        "snapshot.remainingClosure",
    )?;
    ensure(
        !has_plan_completed_fill || plan.status == LiquidationPlanStatusV1::Completed,
        "snapshot.appliedFill.planCompleted",
    )?;
    ensure(
        plan.has_committed_fill == !plan.applied_fills.is_empty(),
        "snapshot.hasCommittedFill",
    )?;
    ensure(
        plan.last_fill_tick.is_some() == plan.has_committed_fill,
        "snapshot.lastFillTick",
    )?;
    ensure(
        (plan.consecutive_stalls == 0) == plan.last_stall_tick.is_none(),
        "snapshot.stallCoupling",
    )?;
    if let (Some(stall_tick), Some(fill_tick)) = (plan.last_stall_tick, plan.last_fill_tick) {
        ensure(stall_tick >= plan.trigger_tick, "snapshot.lastStallTick")?;
        ensure(stall_tick >= fill_tick, "snapshot.lastStallTick")?;
    }

    let pending_sequence = plan
        .pending_batch
        .as_ref()
        .map(LiquidationBatchV1::batch_sequence);
    let mut consumed = BTreeSet::<u64>::new();
    consumed.extend(
        applied_by_batch
            .keys()
            .copied()
            .filter(|sequence| Some(*sequence) != pending_sequence),
    );
    let mut cancelled_by_batch = BTreeMap::<u64, i64>::new();
    for (closure_id, closure) in &plan.closed_batches {
        ensure(
            valid_identifier(closure_id, 128),
            "snapshot.closedBatch.closureId",
        )?;
        ensure(
            closure.batch_sequence < plan.next_batch_sequence
                && closure.cancelled_quantity > 0
                && closure.result.status == LiquidationRemainderCloseStatusV1::Closed
                && closure.result.batch_sequence == closure.batch_sequence
                && closure.result.reason == closure.reason
                && closure.result.cancelled_quantity == closure.cancelled_quantity
                && closure.result.manual_review_required
                    == (closure.result.consecutive_stalls
                        >= plan.policy.maximum_consecutive_stalls),
            "snapshot.closedBatch",
        )?;
        ensure(
            cancelled_by_batch
                .insert(closure.batch_sequence, closure.cancelled_quantity)
                .is_none(),
            "snapshot.closedBatch.sequence",
        )?;
        consumed.insert(closure.batch_sequence);
    }
    ensure(
        consumed.len() as u64 == plan.next_batch_sequence
            && consumed
                .iter()
                .all(|sequence| *sequence < plan.next_batch_sequence),
        "snapshot.batchSequenceGap",
    )?;
    for (batch_sequence, filled_quantity) in &applied_by_batch {
        let original_quantity = original_by_batch
            .get(batch_sequence)
            .copied()
            .ok_or_else(|| snapshot_error("snapshot.appliedFill.batchQuantity"))?;
        if Some(*batch_sequence) == pending_sequence {
            let pending = plan
                .pending_batch
                .as_ref()
                .ok_or_else(|| snapshot_error("snapshot.pendingBatch"))?;
            ensure(
                original_quantity == pending.quantity.units()
                    && *filled_quantity == pending.filled_quantity,
                "snapshot.pendingBatch.fillClosure",
            )?;
        } else if let Some(cancelled_quantity) = cancelled_by_batch.get(batch_sequence) {
            ensure(
                filled_quantity
                    .checked_add(*cancelled_quantity)
                    .is_some_and(|quantity| quantity == original_quantity),
                "snapshot.closedBatch.quantityClosure",
            )?;
        } else {
            ensure(
                *filled_quantity == original_quantity,
                "snapshot.appliedFill.incompleteSequence",
            )?;
        }
    }

    if let Some(batch) = &plan.pending_batch {
        ensure(
            batch.plan_id == plan.plan_id
                && batch.account_id == plan.account_id
                && batch.batch_sequence == plan.next_batch_sequence,
            "snapshot.pendingBatch.identity",
        )?;
        ensure(
            batch.tick >= plan.trigger_tick
                && batch.tick == plan.last_risk_evidence.as_of_tick()
                && batch.quantity.units() > 0
                && batch.lot_size.units() > 0
                && batch.filled_quantity >= 0
                && batch.filled_quantity < batch.quantity.units()
                && batch.quantity.units().checked_rem(batch.lot_size.units()) == Some(0)
                && batch.filled_quantity.checked_rem(batch.lot_size.units()) == Some(0),
            "snapshot.pendingBatch.quantity",
        )?;
        ensure(
            valid_sha256(&batch.candidate_evidence_hash)
                && valid_sha256(&batch.budget_snapshot_hash)
                && valid_sha256(&batch.risk_snapshot_hash)
                && batch.risk_snapshot_hash == plan.last_risk_evidence.snapshot_hash()
                && batch.state_generation == plan.last_risk_evidence.state_generation(),
            "snapshot.pendingBatch.evidence",
        )?;
        let priority_rank = usize::try_from(batch.priority_rank)
            .map_err(|_| snapshot_error("snapshot.pendingBatch.priorityRank"))?;
        let entry = plan
            .entries
            .get(priority_rank)
            .ok_or_else(|| snapshot_error("snapshot.pendingBatch.priorityRank"))?;
        ensure(
            entry.candidate.instrument_id == batch.instrument_id
                && entry.candidate.lot_id == batch.lot_id
                && entry.candidate.position_evidence_hash == batch.candidate_evidence_hash
                && entry.candidate.side() == batch.side,
            "snapshot.pendingBatch.entry",
        )?;
        ensure(
            applied_by_batch
                .get(&batch.batch_sequence)
                .copied()
                .unwrap_or(0)
                == batch.filled_quantity,
            "snapshot.pendingBatch.fillClosure",
        )?;
        ensure(
            matches!(
                plan.status,
                LiquidationPlanStatusV1::Executing | LiquidationPlanStatusV1::PartiallyFilled
            ),
            "snapshot.pendingBatch.status",
        )?;
    }

    match plan.status {
        LiquidationPlanStatusV1::Planned => ensure(
            plan.pending_batch.is_none()
                && plan.applied_fills.is_empty()
                && plan.closed_batches.is_empty()
                && plan.next_batch_sequence == 0
                && plan.consecutive_stalls == 0
                && plan.last_stall_tick.is_none()
                && plan.last_fill_tick.is_none()
                && !plan.has_committed_fill
                && plan.terminal_evidence_hash.is_none(),
            "snapshot.status.planned",
        )?,
        LiquidationPlanStatusV1::Approved => ensure(
            plan.pending_batch.is_none()
                && plan.applied_fills.is_empty()
                && plan.closed_batches.is_empty()
                && plan.next_batch_sequence == 0
                && plan.consecutive_stalls == 0
                && plan.last_stall_tick.is_none()
                && plan.last_fill_tick.is_none()
                && !plan.has_committed_fill
                && plan.terminal_evidence_hash.is_none(),
            "snapshot.status.approved",
        )?,
        LiquidationPlanStatusV1::Executing => ensure(
            !plan.has_committed_fill && plan.terminal_evidence_hash.is_none(),
            "snapshot.status.executing",
        )?,
        LiquidationPlanStatusV1::PartiallyFilled => ensure(
            plan.has_committed_fill && plan.terminal_evidence_hash.is_none(),
            "snapshot.status.partiallyFilled",
        )?,
        LiquidationPlanStatusV1::Completed => ensure(
            plan.pending_batch.is_none() && plan.terminal_evidence_hash.is_none(),
            "snapshot.status.completed",
        )?,
        LiquidationPlanStatusV1::Deficit => ensure(
            plan.pending_batch.is_none()
                && plan.manual_review_required()
                && plan.has_remaining_positions()
                && plan.terminal_evidence_hash.is_some(),
            "snapshot.status.deficit",
        )?,
        LiquidationPlanStatusV1::AbortedForAudit => ensure(
            plan.pending_batch.is_none() && plan.terminal_evidence_hash.is_some(),
            "snapshot.status.aborted",
        )?,
    }
    if let Some(hash) = &plan.terminal_evidence_hash {
        ensure(valid_sha256(hash), "snapshot.terminalEvidenceHash")?;
    }
    ensure(
        plan.terminal_evidence_hash.is_some()
            == matches!(
                plan.status,
                LiquidationPlanStatusV1::Deficit | LiquidationPlanStatusV1::AbortedForAudit
            ),
        "snapshot.terminalEvidenceCoupling",
    )?;
    Ok(())
}

fn parse_plan_cause(value: &str) -> Result<LiquidationPlanCauseV1, LiquidationPlanError> {
    match value {
        "MARGIN_CALL" => Ok(LiquidationPlanCauseV1::MarginCall),
        "USER_FULL_LIQUIDATION" => Ok(LiquidationPlanCauseV1::UserFullLiquidation),
        "SAFETY_UNLOAD" => Ok(LiquidationPlanCauseV1::SafetyUnload),
        _ => Err(snapshot_error("snapshot.cause")),
    }
}

fn parse_plan_status(value: &str) -> Result<LiquidationPlanStatusV1, LiquidationPlanError> {
    match value {
        "PLANNED" => Ok(LiquidationPlanStatusV1::Planned),
        "APPROVED" => Ok(LiquidationPlanStatusV1::Approved),
        "EXECUTING" => Ok(LiquidationPlanStatusV1::Executing),
        "PARTIALLY_FILLED" => Ok(LiquidationPlanStatusV1::PartiallyFilled),
        "COMPLETED" => Ok(LiquidationPlanStatusV1::Completed),
        "DEFICIT" => Ok(LiquidationPlanStatusV1::Deficit),
        "ABORTED_FOR_AUDIT" => Ok(LiquidationPlanStatusV1::AbortedForAudit),
        _ => Err(snapshot_error("snapshot.status")),
    }
}

fn parse_side(value: &str) -> Result<LiquidationSideV1, LiquidationPlanError> {
    match value {
        "SELL_LONG" => Ok(LiquidationSideV1::SellLong),
        "BUY_TO_COVER" => Ok(LiquidationSideV1::BuyToCover),
        _ => Err(snapshot_error("snapshot.pendingBatch.side")),
    }
}

fn parse_close_reason(
    value: &str,
) -> Result<LiquidationRemainderCloseReasonV1, LiquidationPlanError> {
    match value {
        "TARGET_REACHED" => Ok(LiquidationRemainderCloseReasonV1::TargetReached),
        "LIQUIDITY_STALL" => Ok(LiquidationRemainderCloseReasonV1::LiquidityStall),
        "EXPIRED" => Ok(LiquidationRemainderCloseReasonV1::Expired),
        "USER_CANCELLED" => Ok(LiquidationRemainderCloseReasonV1::UserCancelled),
        "RISK_GATE" => Ok(LiquidationRemainderCloseReasonV1::RiskGate),
        _ => Err(snapshot_error("snapshot.closedBatch.reason")),
    }
}

fn quantity(value: i64, field: &'static str) -> Result<Quantity, LiquidationPlanError> {
    Quantity::from_units(value).map_err(|_| snapshot_error(field))
}

const fn money(value: i64) -> Money {
    Money::from_minor_units(value)
}

fn checked_money_add(left: Money, right: Money) -> Result<Money, LiquidationPlanError> {
    left.checked_add(right)
        .map_err(|_| snapshot_error("snapshot.money"))
}

fn valid_identifier(value: &str, maximum_length: usize) -> bool {
    !value.is_empty()
        && value.len() <= maximum_length
        && value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}

fn valid_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn check_snapshot_size(length: usize) -> Result<(), LiquidationPlanError> {
    ensure(
        length > 0 && length <= MAX_LIQUIDATION_PLAN_SNAPSHOT_BYTES,
        "snapshot.size",
    )
}

fn ensure(condition: bool, field: &'static str) -> Result<(), LiquidationPlanError> {
    if condition {
        Ok(())
    } else {
        Err(snapshot_error(field))
    }
}

const fn snapshot_error(field: &'static str) -> LiquidationPlanError {
    LiquidationPlanError::new(LiquidationPlanErrorCode::InvalidSnapshot, field)
}
