//! 强平计划状态机的离线行为测试。
//!
//! 测试固定风险快照、持仓批次、风险证据、预算和成交回报，验证排序、批次上限、未提交批次替换、
//! 同一订单多次部分成交及幂等重放、已提交余量关闭、旧快照拒绝、同 tick 新证据续批、目标停止、
//! 跨标的空缺预算跳过、流动性停滞与缺口审计证据，以及计划快照对未提交批次、部分成交、余量闭包
//! 和终态证据的严格恢复。测试不访问游戏、UI 或账本。
//!
//! 最近修改：2026-12-08 13:57:45 +08:00

use sxb_risk::{
    decode_liquidation_plan_snapshot, encode_liquidation_plan_snapshot, LiquidationBatchDecisionV1,
    LiquidationBudgetSnapshotV1, LiquidationCandidateV1, LiquidationFillStatusV1,
    LiquidationInstrumentBudgetV1, LiquidationPlanCauseV1, LiquidationPlanErrorCode,
    LiquidationPlanPolicyV1, LiquidationPlanSnapshotV1, LiquidationPlanStatusV1, LiquidationPlanV1,
    LiquidationRemainderCloseReasonV1, LiquidationRemainderCloseStatusV1,
    LiquidationRiskEvidenceV1, LiquidationRiskMetricsV1, LiquidationSideV1,
    LiquidationStallReasonV1, StockRiskCalculator, StockRiskInputV1, StockRiskMarkV1,
    StockRiskPolicyV1, StockRiskPositionV1, StockRiskResultV1, StockRiskSnapshotV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, PRICE_SCALE};

const ACCOUNT: &str = "acct-liquidation";
const LONG: &str = "eq.long";
const SHORT: &str = "eq.short";

fn credits(value: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(value)?)
}

fn quantity(value: i64) -> Result<Quantity, Box<dyn std::error::Error>> {
    Ok(Quantity::from_units(value)?)
}

fn policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    Ok(StockRiskPolicyV1::current_retail_default()?)
}

fn position(
    instrument: &str,
    units: i64,
    price_credits: i64,
    tick: i64,
) -> Result<StockRiskPositionV1, Box<dyn std::error::Error>> {
    let raw = price_credits
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(StockRiskPositionV1::new(
        instrument.to_owned(),
        units,
        StockRiskMarkV1::available(Price::from_raw(raw)?, tick, "a".repeat(64))?,
    )?)
}

fn snapshot(
    tick: i64,
    cash: i64,
    loan: i64,
    positions: Vec<StockRiskPositionV1>,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    let input = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        tick,
        credits(cash)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        credits(loan)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        positions,
    )?;
    match StockRiskCalculator.evaluate(&input) {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable risk: {}", reason.as_str()).into())
        }
    }
}

fn metrics(
    gap_loss: i64,
    margin_deficit: i64,
    exit_cost_bps: i64,
) -> Result<LiquidationRiskMetricsV1, Box<dyn std::error::Error>> {
    Ok(LiquidationRiskMetricsV1::new(
        credits(1)?,
        credits(2)?,
        credits(3)?,
        credits(4)?,
        credits(5)?,
        credits(gap_loss)?,
        credits(margin_deficit)?,
        RateBps::from_minor_units(exit_cost_bps)?,
    )?)
}

#[allow(clippy::too_many_arguments)]
fn candidate(
    instrument: &str,
    lot: &str,
    units: i64,
    initial_margin: i64,
    maintenance_margin: i64,
    gap_loss: i64,
    margin_deficit: i64,
    recalled: bool,
) -> Result<LiquidationCandidateV1, Box<dyn std::error::Error>> {
    Ok(LiquidationCandidateV1::new(
        instrument.to_owned(),
        lot.to_owned(),
        units,
        credits(initial_margin)?,
        credits(maintenance_margin)?,
        metrics(gap_loss, margin_deficit, 12_500)?,
        recalled,
        format!("{:064x}", instrument.len().saturating_add(lot.len())),
    )?)
}

fn evidence(
    tick: i64,
    generation: u64,
    hash_byte: char,
) -> Result<LiquidationRiskEvidenceV1, Box<dyn std::error::Error>> {
    Ok(LiquidationRiskEvidenceV1::new(
        tick,
        GenerationId::from_numeric(generation)?,
        hash_byte.to_string().repeat(64),
    )?)
}

fn plan_policy() -> Result<LiquidationPlanPolicyV1, Box<dyn std::error::Error>> {
    Ok(LiquidationPlanPolicyV1::new(quantity(120)?, 2)?)
}

fn budget(
    tick: i64,
    hash_byte: char,
    lot: i64,
    tick_quantity: i64,
    day_quantity: i64,
) -> Result<LiquidationBudgetSnapshotV1, Box<dyn std::error::Error>> {
    Ok(LiquidationBudgetSnapshotV1::new(
        tick,
        hash_byte.to_string().repeat(64),
        vec![(
            LONG.to_owned(),
            LiquidationInstrumentBudgetV1::new(
                quantity(lot)?,
                quantity(tick_quantity)?,
                quantity(day_quantity)?,
            )?,
        )],
    )?)
}

fn batch(
    decision: LiquidationBatchDecisionV1,
) -> Result<sxb_risk::LiquidationBatchV1, Box<dyn std::error::Error>> {
    match decision {
        LiquidationBatchDecisionV1::Execute(batch) => Ok(*batch),
        other => Err(format!("expected execute decision, got {other:?}").into()),
    }
}

#[test]
fn recalled_short_is_prioritized_with_stable_multi_direction_batches(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(
        10,
        10,
        120_000,
        vec![
            position(LONG, 1_000, 100, 10)?,
            position(SHORT, -500, 100, 10)?,
        ],
    )?;
    assert!(risk.requires_liquidation());
    let candidates = vec![
        candidate(LONG, "lot-long", 1_000, 50_000, 30_000, 30, 10, false)?,
        candidate(SHORT, "lot-short", -500, 25_000, 15_000, 0, 0, true)?,
    ];
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-recalled".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        candidates,
        plan_policy()?,
    )?;
    plan.approve()?;
    let budget = LiquidationBudgetSnapshotV1::new(
        10,
        "b".repeat(64),
        vec![
            (
                LONG.to_owned(),
                LiquidationInstrumentBudgetV1::new(quantity(10)?, quantity(100)?, quantity(100)?)?,
            ),
            (
                SHORT.to_owned(),
                LiquidationInstrumentBudgetV1::new(quantity(10)?, quantity(100)?, quantity(100)?)?,
            ),
        ],
    )?;
    let first = batch(plan.prepare_batch(&risk, &budget, &risk_evidence)?)?;
    assert_eq!(first.instrument_id(), SHORT);
    assert_eq!(first.side(), LiquidationSideV1::BuyToCover);
    assert_eq!(first.quantity().units(), 100);
    assert_eq!(first.priority_rank(), 0);
    assert_eq!(first.batch_sequence(), 0);
    Ok(())
}

#[test]
fn batch_obeys_lot_tick_day_and_plan_limits_and_replays_pending_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-bounds".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let first_budget = budget(10, 'b', 10, 95, 80)?;
    let first = batch(plan.prepare_batch(&risk, &first_budget, &risk_evidence)?)?;
    assert_eq!(first.quantity().units(), 80);
    let replay = batch(plan.prepare_batch(&risk, &first_budget, &risk_evidence)?)?;
    assert_eq!(replay, first);

    plan.discard_pending_batch(0)?;
    let refreshed_budget = budget(10, 'c', 10, 65, 70)?;
    let refreshed = batch(plan.prepare_batch(&risk, &refreshed_budget, &risk_evidence)?)?;
    assert_eq!(refreshed.batch_sequence(), 0);
    assert_eq!(refreshed.quantity().units(), 60);
    assert_eq!(
        refreshed.budget_snapshot_hash(),
        refreshed_budget.snapshot_hash()
    );
    let first_fill = plan.record_fill(0, "fill-1".to_owned(), quantity(20)?)?;
    assert_eq!(first_fill.status(), LiquidationFillStatusV1::Applied);
    assert_eq!(first_fill.batch_remaining_quantity(), 40);
    let replayed = plan.record_fill(0, "fill-1".to_owned(), quantity(20)?)?;
    assert_eq!(replayed.status(), LiquidationFillStatusV1::Replayed);
    assert_eq!(
        plan.pending_batch().map(|batch| batch.batch_sequence()),
        Some(0)
    );
    let second_fill = plan.record_fill(0, "fill-2".to_owned(), quantity(40)?)?;
    assert_eq!(second_fill.batch_remaining_quantity(), 0);
    assert_eq!(plan.status(), LiquidationPlanStatusV1::PartiallyFilled);
    assert_eq!(plan.remaining_units_for_instrument(LONG)?.units(), 940);
    assert_eq!(
        plan.prepare_batch(&risk, &refreshed_budget, &risk_evidence)
            .err()
            .map(|error| error.code()),
        Some(LiquidationPlanErrorCode::StaleRiskSnapshot)
    );

    let refreshed_risk = snapshot(11, 10, 100_000, vec![position(LONG, 940, 100, 10)?])?;
    let refreshed_evidence = evidence(11, 2, 'd')?;
    let second = batch(plan.prepare_batch(
        &refreshed_risk,
        &budget(11, 'e', 10, 65, 70)?,
        &refreshed_evidence,
    )?)?;
    assert_eq!(second.batch_sequence(), 1);
    assert_eq!(second.quantity().units(), 60);
    assert_eq!(plan.status(), LiquidationPlanStatusV1::PartiallyFilled);
    LiquidationPlanSnapshotV1::new(plan)?;
    Ok(())
}

#[test]
fn refreshed_snapshot_at_target_stops_recovery_plan() -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-target".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence,
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let recovered = snapshot(11, 100_000, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let decision = plan.prepare_batch(
        &recovered,
        &budget(11, 'd', 10, 100, 100)?,
        &evidence(11, 2, 'b')?,
    )?;
    assert_eq!(decision, LiquidationBatchDecisionV1::TargetReached);
    assert_eq!(plan.status(), LiquidationPlanStatusV1::Completed);
    Ok(())
}

#[test]
fn repeated_same_tick_stall_is_counted_once_and_deficit_requires_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-stall".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let exhausted = budget(10, 'e', 10, 9, 9)?;
    let first = match plan.prepare_batch(&risk, &exhausted, &risk_evidence)? {
        LiquidationBatchDecisionV1::LiquidityStall(stall) => stall,
        other => return Err(format!("expected stall, got {other:?}").into()),
    };
    assert_eq!(
        first.reason(),
        LiquidationStallReasonV1::TickBudgetExhausted
    );
    assert_eq!(first.consecutive_stalls(), 1);
    let repeated = match plan.prepare_batch(&risk, &exhausted, &risk_evidence)? {
        LiquidationBatchDecisionV1::LiquidityStall(stall) => stall,
        other => return Err(format!("expected repeated stall, got {other:?}").into()),
    };
    assert_eq!(repeated.consecutive_stalls(), 1);
    assert_eq!(
        plan.conclude_deficit("f".repeat(64))
            .err()
            .map(|error| error.code()),
        Some(LiquidationPlanErrorCode::StallsNotExhausted)
    );

    let later = snapshot(11, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let second =
        match plan.prepare_batch(&later, &budget(11, 'f', 10, 9, 9)?, &evidence(11, 2, 'b')?)? {
            LiquidationBatchDecisionV1::LiquidityStall(stall) => stall,
            other => return Err(format!("expected second stall, got {other:?}").into()),
        };
    assert_eq!(second.consecutive_stalls(), 2);
    assert!(second.manual_review_required());
    plan.conclude_deficit("1".repeat(64))?;
    assert_eq!(plan.status(), LiquidationPlanStatusV1::Deficit);
    assert_eq!(plan.terminal_evidence_hash(), Some("1".repeat(64).as_str()));
    Ok(())
}

#[test]
fn candidate_totals_and_direction_must_match_risk_snapshot(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 50_000, vec![position(LONG, 500, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mismatch = LiquidationPlanV1::new(
        "plan-mismatch".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 499, 25_000, 15_000, 0, 0, false,
        )?],
        plan_policy()?,
    );
    assert_eq!(
        mismatch.err().map(|error| error.code()),
        Some(LiquidationPlanErrorCode::CandidatePositionMismatch)
    );

    let conflict = LiquidationPlanV1::new(
        "plan-conflict".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence,
        vec![
            candidate(LONG, "lot-a", 1_000, 20_000, 20_000, 0, 0, false)?,
            candidate(LONG, "lot-b", -500, 10_000, 10_000, 0, 0, false)?,
        ],
        plan_policy()?,
    );
    assert_eq!(
        conflict.err().map(|error| error.code()),
        Some(LiquidationPlanErrorCode::ConflictingCandidateDirection)
    );
    Ok(())
}

#[test]
fn missing_top_priority_budget_skips_to_next_executable_candidate(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(
        10,
        10,
        120_000,
        vec![
            position(LONG, 1_000, 100, 10)?,
            position(SHORT, -500, 100, 10)?,
        ],
    )?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-skip-stall".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![
            candidate(LONG, "lot-long", 1_000, 50_000, 30_000, 30, 10, true)?,
            candidate(SHORT, "lot-short", -500, 25_000, 15_000, 0, 0, false)?,
        ],
        plan_policy()?,
    )?;
    plan.approve()?;
    let short_only_budget = LiquidationBudgetSnapshotV1::new(
        10,
        "b".repeat(64),
        vec![(
            SHORT.to_owned(),
            LiquidationInstrumentBudgetV1::new(quantity(10)?, quantity(100)?, quantity(100)?)?,
        )],
    )?;
    let selected = batch(plan.prepare_batch(&risk, &short_only_budget, &risk_evidence)?)?;
    assert_eq!(selected.instrument_id(), SHORT);
    assert_eq!(selected.priority_rank(), 1);
    assert_eq!(plan.consecutive_stalls(), 0);
    Ok(())
}

#[test]
fn same_tick_stalls_across_instruments_are_counted_once() -> Result<(), Box<dyn std::error::Error>>
{
    let risk = snapshot(
        10,
        10,
        120_000,
        vec![
            position(LONG, 1_000, 100, 10)?,
            position(SHORT, -500, 100, 10)?,
        ],
    )?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-stall-tick".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![
            candidate(LONG, "lot-long", 1_000, 50_000, 30_000, 30, 10, false)?,
            candidate(SHORT, "lot-short", -500, 25_000, 15_000, 0, 0, false)?,
        ],
        plan_policy()?,
    )?;
    plan.approve()?;
    let exhausted_long = budget(10, 'e', 10, 9, 9)?;
    let first = match plan.prepare_batch(&risk, &exhausted_long, &risk_evidence)? {
        LiquidationBatchDecisionV1::LiquidityStall(stall) => stall,
        other => return Err(format!("expected stall, got {other:?}").into()),
    };
    assert_eq!(first.consecutive_stalls(), 1);
    let repeated = match plan.prepare_batch(&risk, &exhausted_long, &risk_evidence)? {
        LiquidationBatchDecisionV1::LiquidityStall(stall) => stall,
        other => return Err(format!("expected repeated stall, got {other:?}").into()),
    };
    assert_eq!(repeated.consecutive_stalls(), 1);
    Ok(())
}

#[test]
fn partial_fill_can_close_remainder_and_stop_at_recovered_target(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-close".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let current_budget = budget(10, 'b', 10, 60, 60)?;
    let pending = batch(plan.prepare_batch(&risk, &current_budget, &risk_evidence)?)?;
    assert_eq!(pending.batch_sequence(), 0);
    plan.record_fill(0, "fill-partial".to_owned(), quantity(20)?)?;
    let closed = plan.close_pending_remainder(
        0,
        "close-target".to_owned(),
        LiquidationRemainderCloseReasonV1::TargetReached,
    )?;
    assert_eq!(closed.status(), LiquidationRemainderCloseStatusV1::Closed);
    assert_eq!(closed.cancelled_quantity(), 40);
    assert!(plan.pending_batch().is_none());
    let replay = plan.close_pending_remainder(
        0,
        "close-target".to_owned(),
        LiquidationRemainderCloseReasonV1::TargetReached,
    )?;
    assert_eq!(replay.status(), LiquidationRemainderCloseStatusV1::Replayed);

    let recovered = snapshot(11, 100_000, 0, vec![position(LONG, 980, 100, 10)?])?;
    let decision = plan.prepare_batch(
        &recovered,
        &budget(11, 'c', 10, 100, 100)?,
        &evidence(11, 2, 'd')?,
    )?;
    assert_eq!(decision, LiquidationBatchDecisionV1::TargetReached);
    assert_eq!(plan.status(), LiquidationPlanStatusV1::Completed);
    Ok(())
}

#[test]
fn zero_fill_remainder_close_consumes_sequence_and_counts_one_stall(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-zero-fill".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let first = batch(plan.prepare_batch(&risk, &budget(10, 'b', 10, 60, 60)?, &risk_evidence)?)?;
    assert_eq!(first.batch_sequence(), 0);
    let closed = plan.close_pending_remainder(
        0,
        "close-stall".to_owned(),
        LiquidationRemainderCloseReasonV1::LiquidityStall,
    )?;
    assert_eq!(closed.batch_sequence(), 0);
    assert_eq!(closed.cancelled_quantity(), 60);
    assert_eq!(closed.consecutive_stalls(), 1);

    let later = snapshot(11, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let next = batch(plan.prepare_batch(
        &later,
        &budget(11, 'c', 10, 60, 60)?,
        &evidence(11, 2, 'd')?,
    )?)?;
    assert_eq!(next.batch_sequence(), 1);
    assert_eq!(
        plan.close_pending_remainder(
            1,
            "close-stall".to_owned(),
            LiquidationRemainderCloseReasonV1::LiquidityStall,
        )
        .err()
        .map(|error| error.code()),
        Some(LiquidationPlanErrorCode::RemainderIdentityConflict)
    );
    Ok(())
}

#[test]
fn same_tick_changed_evidence_can_start_next_batch_after_fill(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-same-tick".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let first = batch(plan.prepare_batch(&risk, &budget(10, 'b', 10, 60, 60)?, &risk_evidence)?)?;
    assert_eq!(first.batch_sequence(), 0);
    plan.record_fill(0, "fill-same-tick".to_owned(), quantity(60)?)?;

    let updated = snapshot(10, 10, 100_000, vec![position(LONG, 940, 100, 10)?])?;
    let second = batch(plan.prepare_batch(
        &updated,
        &budget(10, 'c', 10, 60, 60)?,
        &evidence(10, 1, 'd')?,
    )?)?;
    assert_eq!(second.batch_sequence(), 1);
    assert_eq!(second.quantity().units(), 60);
    Ok(())
}

#[test]
fn plan_snapshot_round_trips_pending_fill_and_closed_batch_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-snapshot".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let first = batch(plan.prepare_batch(&risk, &budget(10, 'b', 10, 60, 60)?, &risk_evidence)?)?;
    assert_eq!(first.batch_sequence(), 0);
    plan.record_fill(0, "fill-snapshot-1".to_owned(), quantity(20)?)?;
    assert!(plan.has_applied_fill("fill-snapshot-1"));
    assert!(!plan.has_applied_fill("fill-snapshot-missing"));

    let pending_snapshot = LiquidationPlanSnapshotV1::new(plan.clone())?;
    assert_eq!(pending_snapshot.plan(), &plan);
    assert_eq!(pending_snapshot.state_hash().len(), 64);
    let encoded_pending = encode_liquidation_plan_snapshot(&plan)?;
    let decoded_pending = decode_liquidation_plan_snapshot(&encoded_pending)?;
    assert_eq!(decoded_pending.plan(), &plan);
    assert_eq!(
        encode_liquidation_plan_snapshot(decoded_pending.plan())?,
        encoded_pending
    );

    let mut restored = decoded_pending.plan().clone();
    restored.record_fill(0, "fill-snapshot-2".to_owned(), quantity(40)?)?;
    assert_eq!(restored.next_batch_sequence(), 1);
    let updated = snapshot(10, 10, 100_000, vec![position(LONG, 940, 100, 10)?])?;
    let second = batch(restored.prepare_batch(
        &updated,
        &budget(10, 'c', 10, 60, 60)?,
        &evidence(10, 1, 'd')?,
    )?)?;
    assert_eq!(second.batch_sequence(), 1);
    restored.record_fill(1, "fill-snapshot-3".to_owned(), quantity(10)?)?;
    restored.close_pending_remainder(
        1,
        "close-snapshot".to_owned(),
        LiquidationRemainderCloseReasonV1::TargetReached,
    )?;

    let closed_snapshot = LiquidationPlanSnapshotV1::new(restored.clone())?;
    let encoded_closed = closed_snapshot.canonical_json();
    let decoded_closed = decode_liquidation_plan_snapshot(encoded_closed)?;
    assert_eq!(decoded_closed.plan(), &restored);
    assert_eq!(decoded_closed.state_hash(), closed_snapshot.state_hash());
    assert_ne!(closed_snapshot.state_hash(), pending_snapshot.state_hash());
    Ok(())
}

#[test]
fn latest_recovery_evidence_completes_plan_without_preparing_another_batch(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let mut plan = LiquidationPlanV1::new(
        "plan-direct-target".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        evidence(10, 1, 'a')?,
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    let recovered = snapshot(11, 100_000, 0, vec![position(LONG, 1_000, 100, 10)?])?;
    assert!(plan.complete_if_target_reached(&recovered, &evidence(11, 2, 'b')?)?);
    assert_eq!(plan.status(), LiquidationPlanStatusV1::Completed);
    Ok(())
}

#[test]
fn plan_snapshot_rejects_unknown_noncanonical_and_tampered_fields(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut plan = LiquidationPlanV1::new(
        "plan-snapshot-tamper".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    plan.approve()?;
    plan.prepare_batch(&risk, &budget(10, 'b', 10, 60, 60)?, &risk_evidence)?;
    let encoded = encode_liquidation_plan_snapshot(&plan)?;

    for source in [
        format!(" {encoded}"),
        encoded.replacen('{', "{\"unknown\":1,", 1),
        encoded.replacen(
            "\"planId\":\"plan-snapshot-tamper\"",
            "\"planId\":\"plan-snapshot-other\"",
            1,
        ),
    ] {
        assert_eq!(
            decode_liquidation_plan_snapshot(&source)
                .err()
                .map(|error| error.code()),
            Some(LiquidationPlanErrorCode::InvalidSnapshot)
        );
    }

    let mut value: serde_json::Value = serde_json::from_str(&encoded)?;
    value["stateHash"] = serde_json::Value::String("0".repeat(64));
    let hash_tampered = serde_json::to_string(&value)?;
    assert_eq!(
        decode_liquidation_plan_snapshot(&hash_tampered)
            .err()
            .map(|error| error.code()),
        Some(LiquidationPlanErrorCode::InvalidSnapshot)
    );
    Ok(())
}

#[test]
fn plan_snapshot_round_trips_deficit_and_aborted_terminal_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let risk = snapshot(10, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
    let risk_evidence = evidence(10, 1, 'a')?;
    let mut deficit = LiquidationPlanV1::new(
        "plan-snapshot-deficit".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence.clone(),
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    deficit.approve()?;
    for (tick, evidence_byte) in [(10, 'b'), (11, 'c')] {
        let current = snapshot(tick, 10, 100_000, vec![position(LONG, 1_000, 100, 10)?])?;
        let decision = deficit.prepare_batch(
            &current,
            &budget(tick, evidence_byte, 10, 9, 9)?,
            &evidence(tick, u64::try_from(tick - 9)?, evidence_byte)?,
        )?;
        assert!(matches!(
            decision,
            LiquidationBatchDecisionV1::LiquidityStall(_)
        ));
    }
    deficit.conclude_deficit("d".repeat(64))?;
    let encoded_deficit = encode_liquidation_plan_snapshot(&deficit)?;
    let decoded_deficit = decode_liquidation_plan_snapshot(&encoded_deficit)?;
    assert_eq!(decoded_deficit.plan(), &deficit);
    assert_eq!(
        decoded_deficit.plan().status(),
        LiquidationPlanStatusV1::Deficit
    );

    let mut aborted = LiquidationPlanV1::new(
        "plan-snapshot-aborted".to_owned(),
        ACCOUNT.to_owned(),
        LiquidationPlanCauseV1::MarginCall,
        &risk,
        risk_evidence,
        vec![candidate(
            LONG, "lot-long", 1_000, 50_000, 30_000, 0, 0, false,
        )?],
        plan_policy()?,
    )?;
    aborted.abort_for_audit("e".repeat(64))?;
    let encoded_aborted = encode_liquidation_plan_snapshot(&aborted)?;
    let decoded_aborted = decode_liquidation_plan_snapshot(&encoded_aborted)?;
    assert_eq!(decoded_aborted.plan(), &aborted);
    assert_eq!(
        decoded_aborted.plan().status(),
        LiquidationPlanStatusV1::AbortedForAudit
    );
    Ok(())
}
