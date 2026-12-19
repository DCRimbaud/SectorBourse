//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/fill_closure.rs
//! Crate：sxb-application
//!
//! 职责：
//!   只读校验已提交现金成交的市场哈希、上游引用、预算守恒、冲击迁移、FIFO 批次、剩余指令和账本经济闭包。
//!
//! 边界与不变量：
//!   不发布记录、不修改 owner、不访问文件，也不授予发布许可。
//!
//! 已知风险：
//!   公式和校验顺序必须符合冻结成交闭包合同，任何变化都需要共享 fixture 和完整存档重放。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::{ApplicationError, ApplicationErrorCode, FillStagedCommitRecordV1};
use sxb_market::FillStagedCommitMarketStateV1;
use sxb_math::checked_subtract;
use sxb_orders::{OrderSide, PositionLotV1};
use sxb_types::Money;

/// 校验一笔成交记录的全部经济与可重放不变量。
pub(crate) fn validate(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    validate_market_objects(record.before_market_state(), "before")?;
    validate_market_objects(record.after_market_state(), "after")?;
    validate_unchanged_upstream(record)?;
    validate_budget_fences(record)?;
    validate_impact_transition(record)?;
    validate_stage3_evidence(record)?;
    record.validate_ledger_economics()
}

fn validate_market_objects(
    state: &FillStagedCommitMarketStateV1,
    label: &str,
) -> Result<(), ApplicationError> {
    let snapshot = state.snapshot();
    let day = state.day_state();
    let impact = state.impact_state();
    require(
        snapshot
            .recompute_hash()
            .map_err(|error| failure(format!("{label} snapshot hash failed: {error}")))?
            == snapshot.snapshot_hash(),
        "snapshot hash does not re-derive",
    )?;
    require(
        day.recompute_hash()
            .map_err(|error| failure(format!("{label} day-state hash failed: {error}")))?
            == day.liquidity_day_state_hash(),
        "day-state hash does not re-derive",
    )?;
    require(
        impact
            .recompute_hash()
            .map_err(|error| failure(format!("{label} impact hash failed: {error}")))?
            == impact.impact_state_hash(),
        "impact-state hash does not re-derive",
    )?;
    require(
        snapshot.instrument_id() == day.instrument_id()
            && snapshot.instrument_id() == impact.instrument_id()
            && snapshot.day_id() == day.day_id()
            && snapshot.generation_id() == day.generation_id()
            && snapshot.impact_state_hash() == impact.impact_state_hash()
            && snapshot.impact_state_version() == impact.state_version(),
        "market-state composite identities disagree",
    )?;
    require(
        snapshot.permanent_impact() == impact.permanent_impact()
            && snapshot.permanent_impact_cap_bps() == impact.permanent_impact_cap_bps()
            && snapshot.inventory_pressure_bps() == impact.inventory_pressure_bps()
            && snapshot.inventory_pressure_cap_bps() == impact.inventory_pressure_cap_bps(),
        "snapshot impact projection is inconsistent",
    )?;
    let tick_index = usize::try_from(snapshot.tick())
        .map_err(|_| failure("snapshot tick is outside addressable range"))?;
    require(
        snapshot.tick() < u64::from(day.ticks_per_day())
            && snapshot.instrument_id() == day.instrument_id()
            && snapshot.day_id() == day.day_id()
            && snapshot.generation_id() == day.generation_id()
            && snapshot.liquidity_policy_version() == day.liquidity_policy_version()
            && snapshot.liquidity_policy_hash() == day.liquidity_policy_hash()
            && snapshot.participant_open_input_id() == day.participant_open_input_id()
            && snapshot.participant_open_input_hash() == day.participant_open_input_hash()
            && snapshot.base_volume_at_open() == day.base_volume_at_open()
            && snapshot.lot_size_units().units() > 0
            && snapshot.daily_player_budget() == day.daily_player_budget()
            && snapshot.daily_player_consumed() == day.daily_player_consumed()
            && day
                .tick_budget()
                .get(tick_index)
                .is_some_and(|value| *value == snapshot.tick_budget()),
        "snapshot/day-state upstream references disagree",
    )?;
    Ok(())
}

fn validate_unchanged_upstream(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    let before = record.before_market_state().snapshot();
    let after = record.after_market_state().snapshot();
    let before_day = record.before_market_state().day_state();
    let after_day = record.after_market_state().day_state();
    require(
        before.instrument_id() == after.instrument_id()
            && before.day_id() == after.day_id()
            && before.generation_id() == after.generation_id()
            && before.clean_mark() == after.clean_mark()
            && before.liquidity_policy_hash() == after.liquidity_policy_hash()
            && before.liquidity_policy_version() == after.liquidity_policy_version()
            && before.market_base_snapshot_hash() == after.market_base_snapshot_hash()
            && before.participant_open_input_id() == after.participant_open_input_id()
            && before.participant_open_input_hash() == after.participant_open_input_hash()
            && before.participant_liquidity_input_id() == after.participant_liquidity_input_id()
            && before.participant_liquidity_input_hash()
                == after.participant_liquidity_input_hash()
            && before.base_volume_at_open() == after.base_volume_at_open()
            && before.tick_budget().units() == after.tick_budget().units()
            && before.daily_player_budget().units() == after.daily_player_budget().units(),
        "before/after snapshot upstream references disagree",
    )?;
    require(
        before_day.instrument_id() == after_day.instrument_id()
            && before_day.day_id() == after_day.day_id()
            && before_day.generation_id() == after_day.generation_id()
            && before_day.liquidity_policy_version() == after_day.liquidity_policy_version()
            && before_day.liquidity_policy_hash() == after_day.liquidity_policy_hash()
            && before_day.participant_open_input_id() == after_day.participant_open_input_id()
            && before_day.participant_open_input_hash() == after_day.participant_open_input_hash()
            && before_day.base_volume_at_open() == after_day.base_volume_at_open()
            && before_day.ticks_per_day() == after_day.ticks_per_day()
            && before_day.tick_allocation_policy_version()
                == after_day.tick_allocation_policy_version()
            && before_day.tick_allocation_policy_hash() == after_day.tick_allocation_policy_hash()
            && before_day.tick_cumulative_budget() == after_day.tick_cumulative_budget()
            && before_day.tick_budget() == after_day.tick_budget()
            && before_day.tick_allocation_curve_hash() == after_day.tick_allocation_curve_hash()
            && before_day.effective_player_participation_ppm()
                == after_day.effective_player_participation_ppm()
            && before_day.daily_player_budget().units() == after_day.daily_player_budget().units(),
        "before/after day-state upstream references disagree",
    )
}

fn validate_budget_fences(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    let before = record.before_market_state();
    let after = record.after_market_state();
    let before_snapshot = before.snapshot();
    let before_day = before.day_state();
    let before_impact = before.impact_state();
    let attribution = record.attribution_record();
    let tick = attribution.tick();
    let day_id = attribution.day_id();
    let tick_index =
        usize::try_from(tick).map_err(|_| failure("fill tick is outside addressable range"))?;
    require(
        tick == before_snapshot.tick()
            && day_id == before_snapshot.day_id()
            && day_id == before_day.day_id()
            && tick >= before_impact.last_decay_tick()
            && tick < u64::from(before_day.ticks_per_day()),
        "fill budget identity or decay fence is inconsistent",
    )?;
    let tick_budget = before_day
        .tick_budget()
        .get(tick_index)
        .ok_or_else(|| failure("fill tick budget is missing"))?;
    let tick_consumed = before_day
        .tick_consumed()
        .get(tick_index)
        .ok_or_else(|| failure("fill tick consumption is missing"))?;
    let tick_remaining =
        checked_subtract(tick_budget.units(), tick_consumed.units()).map_err(math_failure)?;
    let day_remaining = checked_subtract(
        before_day.daily_player_budget().units(),
        before_day.daily_player_consumed().units(),
    )
    .map_err(math_failure)?;
    let fill_quantity = record.proposal().executable_quantity().units();
    let lot_size = before_snapshot.lot_size_units().units();
    let lot_aligned = fill_quantity
        .checked_rem(lot_size)
        .is_some_and(|remainder| remainder == 0);
    require(
        attribution.tick_consumed_before() == *tick_consumed
            && attribution.day_consumed_before() == before_day.daily_player_consumed()
            && attribution.day_consumed_before() == before_snapshot.daily_player_consumed()
            && before_snapshot.tick_budget() == *tick_budget
            && before_day.last_committed_fill_seq() == before_impact.last_fill_seq()
            && fill_quantity > 0
            && lot_size > 0
            && lot_aligned
            && fill_quantity <= record.intent().quantity().units()
            && fill_quantity <= tick_remaining
            && fill_quantity <= day_remaining,
        "fill quantity exceeds or does not align with the committed budget",
    )?;
    let tick_delta = checked_subtract(
        attribution.tick_consumed_after().units(),
        attribution.tick_consumed_before().units(),
    )
    .map_err(math_failure)?;
    let day_delta = checked_subtract(
        attribution.day_consumed_after().units(),
        attribution.day_consumed_before().units(),
    )
    .map_err(math_failure)?;
    require(
        tick_delta == fill_quantity
            && day_delta == fill_quantity
            && after.impact_state().last_fill_seq()
                == before_impact
                    .last_fill_seq()
                    .checked_add(1)
                    .ok_or_else(|| failure("fill sequence overflow"))?
            && attribution.tick_consumed_after().units() <= tick_budget.units()
            && attribution.day_consumed_after().units() <= before_day.daily_player_budget().units(),
        "fill budget conservation is inconsistent",
    )?;
    let after_snapshot = after.snapshot();
    let after_day = after.day_state();
    let expected_cursor = before_day.tick_cursor().max(
        tick.checked_add(1)
            .ok_or_else(|| failure("tick cursor overflow"))?,
    );
    require(
        after_day.tick_cursor() == expected_cursor
            && after_day
                .tick_consumed()
                .get(tick_index)
                .is_some_and(|value| *value == attribution.tick_consumed_after())
            && after_day.daily_player_consumed() == attribution.day_consumed_after()
            && after_snapshot.daily_player_consumed() == attribution.day_consumed_after()
            && after_snapshot.tick() == before_snapshot.tick()
            && after_day.last_committed_fill_seq() == after.impact_state().last_fill_seq()
            && after_day.base_volume_at_open().units() > 0,
        "after market-state budget projection is inconsistent",
    )
}

fn validate_impact_transition(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    let before = record.before_market_state();
    let after = record.after_market_state();
    let expected = record
        .impact_transition_policy()
        .transition(
            before.impact_state(),
            record.intent().side(),
            record.proposal().executable_quantity(),
            before.snapshot().base_volume_at_open(),
            record
                .journal_entry()
                .participant_liquidity_input_hash()
                .to_owned(),
            record.fill_id().to_owned(),
            record.attribution_record().tick(),
            after.impact_state().last_fill_seq(),
            record.proposal().realized_permanent_impact_bps(),
            after.impact_state().state_version(),
        )
        .map_err(|error| failure(format!("impact transition proof is invalid: {error}")))?;
    require(
        expected == *after.impact_state(),
        "impact transition proof does not match the after state",
    )
}

fn validate_stage3_evidence(record: &FillStagedCommitRecordV1) -> Result<(), ApplicationError> {
    let Some(evidence) = record.stage3_evidence() else {
        return Ok(());
    };
    if record.intent().side() == OrderSide::Buy {
        return Ok(());
    }
    let expected = fifo_consumed_lots(
        evidence.committed_lots(),
        evidence.instrument_id(),
        record.proposal().executable_quantity().units(),
    )?;
    require(
        expected == evidence.consumed_lots(),
        "sell FIFO lot evidence is inconsistent",
    )?;
    let carrying = carrying_amount(evidence.consumed_lots())?;
    require(
        carrying == evidence.carrying_amount(),
        "sell carrying amount is inconsistent",
    )
}

fn fifo_consumed_lots(
    committed_lots: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Vec<PositionLotV1>, ApplicationError> {
    let mut ordered = committed_lots.to_vec();
    ordered.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    let mut remaining = quantity;
    let mut consumed = Vec::new();
    for lot in ordered {
        if remaining == 0 {
            break;
        }
        if lot.instrument_id() != instrument_id {
            continue;
        }
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure("committed lot quantity exceeds signed 64-bit range"))?;
        let quantity_to_consume = remaining.min(lot_quantity);
        remaining = checked_subtract(remaining, quantity_to_consume).map_err(math_failure)?;
        consumed.push(
            PositionLotV1::new(
                lot.lot_id().to_owned(),
                lot.instrument_id().to_owned(),
                u64::try_from(quantity_to_consume)
                    .map_err(|_| failure("consumed lot quantity must be positive"))?,
                lot.opened_tick(),
                lot.cost_per_unit(),
                lot.source_fill_id().to_owned(),
            )
            .map_err(|error| failure(format!("consumed lot is invalid: {error}")))?,
        );
    }
    require(
        remaining == 0,
        "committed lots do not cover the sell quantity",
    )?;
    Ok(consumed)
}

fn carrying_amount(consumed: &[PositionLotV1]) -> Result<Money, ApplicationError> {
    let mut total = Money::zero();
    for lot in consumed {
        let quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure("consumed lot quantity exceeds signed 64-bit range"))?;
        let cost = lot
            .cost_per_unit()
            .minor_units()
            .checked_mul(quantity)
            .ok_or_else(|| failure("carrying amount multiplication overflow"))?;
        total = total
            .checked_add(Money::from_minor_units(cost))
            .map_err(|error| failure(format!("carrying amount addition failed: {error}")))?;
    }
    Ok(total)
}

fn require(condition: bool, message: &str) -> Result<(), ApplicationError> {
    if condition {
        Ok(())
    } else {
        Err(failure(message))
    }
}

fn math_failure(error: sxb_math::MathError) -> ApplicationError {
    failure(format!("fill closure arithmetic failed: {error}"))
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
