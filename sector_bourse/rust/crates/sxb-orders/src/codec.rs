//! 严格规范 JSON encoder 用于完整现金-订单 owner 快照。

use crate::error::error;
use crate::snapshot::{OrderEventBucketV1, RuntimeCashOrderSnapshotV1};
use crate::{
    AdvancedOrderSpecV1, AdvancedOrderTermsV1, AdvancedSchedulerStateV1,
    CashFillExecutionCommandV1, CashTradingTickCommandV1, FillProposalV1, OrderError,
    OrderErrorCode, OrderEventV1, OrderSubmissionCommandV1, OrderV2, PositionLotV1,
    RemainderInstructionV1, ReservationV1, RuntimeOrderFillEvidenceV1,
};
use std::collections::BTreeMap;
use sxb_ledger::{LedgerPosting, LedgerTransaction};

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION_V1: u32 = 1;
const CANONICAL_ENCODING_VERSION_V2: u32 = 2;
const CANONICAL_ENCODING_VERSION_V3: u32 = 3;
const CANONICAL_ENCODING_VERSION_V4: u32 = 4;
const MAX_CANONICAL_BYTES: usize = 48 * 1024 * 1024;

/// 编码一个完整订单快照为精确规范 JSON。
pub fn encode_order_snapshot(snapshot: &RuntimeCashOrderSnapshotV1) -> Result<String, OrderError> {
    let canonical_version = canonical_encoding_version(snapshot);
    let advanced = has_advanced_payload(snapshot);
    let leverage = canonical_version == CANONICAL_ENCODING_VERSION_V4;
    let mut result = String::with_capacity(4096);
    result.push('{');
    append_number(&mut result, "schema_version", SCHEMA_VERSION, true)?;
    append_number(
        &mut result,
        "canonical_encoding_version",
        canonical_version,
        false,
    )?;
    append_orders(&mut result, snapshot.orders(), advanced)?;
    append_reservations(&mut result, snapshot.reservations(), leverage)?;
    append_event_buckets(&mut result, snapshot.event_buckets())?;
    append_submissions(&mut result, snapshot.submissions(), advanced, leverage)?;
    append_fills(&mut result, snapshot.fills())?;
    append_key(&mut result, "observation_keys", false)?;
    result.push('[');
    for (index, value) in snapshot.observation_keys().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_string_value(&mut result, value)?;
    }
    result.push(']');
    append_counters(
        &mut result,
        "next_order_numbers",
        snapshot.next_order_numbers(),
    )?;
    append_counters(&mut result, "next_sequences", snapshot.next_sequences())?;
    append_number(
        &mut result,
        "next_global_sequence",
        snapshot.next_global_sequence(),
        false,
    )?;
    if advanced {
        append_number(
            &mut result,
            "advanced_clock_moment",
            snapshot.advanced_clock_moment(),
            false,
        )?;
        if let Some(state) = snapshot.advanced_scheduler_state() {
            append_key(&mut result, "advanced_scheduler_state", false)?;
            append_scheduler_state(&mut result, state)?;
        }
    }
    append_string(&mut result, "state_hash", snapshot.state_hash(), false)?;
    result.push('}');
    if result.len() > MAX_CANONICAL_BYTES {
        return Err(error(
            OrderErrorCode::Overflow,
            "order snapshot exceeds the 48 MiB canonical limit",
        ));
    }
    Ok(result)
}

pub(crate) fn canonical_encoding_version(snapshot: &RuntimeCashOrderSnapshotV1) -> u32 {
    if snapshot
        .reservations()
        .iter()
        .any(|reservation| !reservation.uses_legacy_default_leverage())
    {
        CANONICAL_ENCODING_VERSION_V4
    } else if has_advanced_payload(snapshot) {
        CANONICAL_ENCODING_VERSION_V3
    } else if snapshot
        .reservations()
        .iter()
        .any(|reservation| reservation.kind().is_margin_open())
    {
        CANONICAL_ENCODING_VERSION_V2
    } else {
        CANONICAL_ENCODING_VERSION_V1
    }
}

pub(crate) fn has_advanced_payload(snapshot: &RuntimeCashOrderSnapshotV1) -> bool {
    snapshot.advanced_clock_moment() > 0
        || snapshot.advanced_scheduler_state().is_some()
        || snapshot
            .orders()
            .iter()
            .any(|order| order.advanced_terms().is_some())
        || snapshot
            .submissions()
            .iter()
            .any(|evidence| evidence.command().advanced_spec().is_some())
}

fn append_scheduler_state(
    result: &mut String,
    state: &AdvancedSchedulerStateV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_number(
        result,
        "last_observation_sequence",
        state.last_observation_sequence(),
        true,
    )?;
    append_number(
        result,
        "last_observation_moment",
        state.last_observation_moment(),
        false,
    )?;
    append_nullable_string(
        result,
        "last_observation_hash",
        state.last_observation_hash(),
        false,
    )?;
    append_key(result, "streams", false)?;
    result.push('[');
    for (index, stream) in state.streams().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_string(result, "account_id", stream.account_id(), true)?;
        append_string(result, "instrument_id", stream.instrument_id(), false)?;
        append_number(result, "last_sequence", stream.last_sequence(), false)?;
        append_number(result, "last_day_id", stream.last_day_id(), false)?;
        append_number(result, "last_tick", stream.last_tick(), false)?;
        append_number(result, "last_moment", stream.last_moment(), false)?;
        append_string(
            result,
            "last_observation_hash",
            stream.last_observation_hash(),
            false,
        )?;
        result.push('}');
    }
    result.push(']');
    append_key(result, "boundaries", false)?;
    result.push('[');
    for (index, boundary) in state.boundaries().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_string(result, "account_id", boundary.account_id(), true)?;
        append_number(result, "last_day_id", boundary.last_day_id(), false)?;
        append_number(result, "last_moment", boundary.last_moment(), false)?;
        append_string(result, "idempotency_key", boundary.idempotency_key(), false)?;
        append_string(result, "input_hash", boundary.input_hash(), false)?;
        result.push('}');
    }
    result.push(']');
    append_key(result, "last_tick", false)?;
    match state.last_tick() {
        Some(tick) => {
            result.push('{');
            append_string(result, "idempotency_key", tick.idempotency_key(), true)?;
            append_string(result, "input_hash", tick.input_hash(), false)?;
            append_number(result, "last_sequence", tick.last_sequence(), false)?;
            append_number(result, "last_moment", tick.last_moment(), false)?;
            result.push('}');
        }
        None => result.push_str("null"),
    }
    result.push('}');
    Ok(())
}

fn append_array<T>(
    result: &mut String,
    name: &str,
    values: &[T],
    append: fn(&mut String, &T) -> Result<(), OrderError>,
) -> Result<(), OrderError> {
    append_key(result, name, false)?;
    result.push('[');
    for (index, value) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append(result, value)?;
    }
    result.push(']');
    Ok(())
}

fn append_orders(
    result: &mut String,
    values: &[OrderV2],
    advanced: bool,
) -> Result<(), OrderError> {
    append_key(result, "orders", false)?;
    result.push('[');
    for (index, value) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_order(result, value, advanced)?;
    }
    result.push(']');
    Ok(())
}

fn append_order(result: &mut String, order: &OrderV2, advanced: bool) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "account_id", order.account_id(), true)?;
    append_string(
        result,
        "generation_id",
        &order.generation_id().to_string(),
        false,
    )?;
    append_string(result, "order_id", order.order_id(), false)?;
    append_string(result, "instrument_id", order.instrument_id(), false)?;
    append_string(
        result,
        "order_type",
        order.order_type().persisted_name(),
        false,
    )?;
    append_string(result, "side", order.side().persisted_name(), false)?;
    append_number(
        result,
        "requested_quantity_units",
        order.requested_quantity().units(),
        false,
    )?;
    append_number(
        result,
        "remaining_quantity_units",
        order.remaining_quantity().units(),
        false,
    )?;
    append_nullable_number(
        result,
        "limit_price_raw",
        order.limit_price().map(|value| value.raw()),
        false,
    )?;
    append_nullable_number(
        result,
        "trigger_price_raw",
        order.trigger_price().map(|value| value.raw()),
        false,
    )?;
    append_nullable_number(
        result,
        "protection_bps",
        order.protection_bps().map(|value| value.minor_units()),
        false,
    )?;
    append_string(
        result,
        "time_in_force",
        order.time_in_force().persisted_name(),
        false,
    )?;
    append_string(result, "status", order.status().persisted_name(), false)?;
    append_nullable_string(result, "reservation_id", order.reservation_id(), false)?;
    append_string(
        result,
        "fill_policy",
        order.fill_policy().persisted_name(),
        false,
    )?;
    append_number(result, "version", order.version(), false)?;
    append_string(result, "idempotency_key", order.idempotency_key(), false)?;
    append_number(result, "created_moment", order.created_moment(), false)?;
    append_number(result, "sequence_no", order.sequence_no(), false)?;
    append_number(
        result,
        "global_sequence_no",
        order.global_sequence_no(),
        false,
    )?;
    append_nullable_string(
        result,
        "reason_code",
        order
            .reason_code()
            .map(crate::OrderReasonCode::persisted_name),
        false,
    )?;
    if advanced {
        append_key(result, "advanced_terms", false)?;
        match order.advanced_terms() {
            Some(value) => append_advanced_terms(result, value)?,
            None => result.push_str("null"),
        }
    }
    result.push('}');
    Ok(())
}

fn append_advanced_terms(
    result: &mut String,
    value: &AdvancedOrderTermsV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_key(result, "spec", true)?;
    append_advanced_spec(result, value.spec())?;
    append_key(result, "state", false)?;
    append_advanced_state(result, value.state())?;
    result.push('}');
    Ok(())
}

fn append_advanced_spec(
    result: &mut String,
    value: &AdvancedOrderSpecV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_nullable_string(
        result,
        "kind",
        value.kind().map(crate::AdvancedOrderKindV1::persisted_name),
        true,
    )?;
    append_nullable_u64_number(
        result,
        "expires_at_moment",
        value.expires_at_moment(),
        false,
    )?;
    append_nullable_string(result, "oco_group_id", value.oco_group_id(), false)?;
    append_key(result, "trailing", false)?;
    match value.trailing() {
        Some(trailing) => {
            result.push('{');
            append_number(
                result,
                "activation_price_raw",
                trailing.activation_price().raw(),
                true,
            )?;
            append_number(
                result,
                "trailing_distance_bps",
                trailing.trailing_distance_bps().minor_units(),
                false,
            )?;
            append_number(
                result,
                "minimum_step_bps",
                trailing.minimum_step_bps().minor_units(),
                false,
            )?;
            result.push('}');
        }
        None => result.push_str("null"),
    }
    result.push('}');
    Ok(())
}

fn append_advanced_state(
    result: &mut String,
    value: &crate::AdvancedOrderStateV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_nullable_number(
        result,
        "trailing_extreme_price_raw",
        value.trailing_extreme_price().map(|price| price.raw()),
        true,
    )?;
    append_key(result, "trigger_lock", false)?;
    match value.trigger_lock() {
        Some(lock) => {
            result.push('{');
            append_number(result, "trigger_moment", lock.trigger_moment(), true)?;
            append_number(
                result,
                "trigger_price_raw",
                lock.trigger_price().raw(),
                false,
            )?;
            append_string(result, "snapshot_hash", lock.snapshot_hash(), false)?;
            result.push('}');
        }
        None => result.push_str("null"),
    }
    append_number(result, "last_moment", value.last_moment(), false)?;
    result.push('}');
    Ok(())
}

fn append_reservations(
    result: &mut String,
    values: &[ReservationV1],
    leverage: bool,
) -> Result<(), OrderError> {
    append_key(result, "reservations", false)?;
    result.push('[');
    for (index, value) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        append_reservation_with_leverage(result, value, leverage)?;
    }
    result.push(']');
    Ok(())
}

fn append_reservation_with_leverage(
    result: &mut String,
    value: &ReservationV1,
    leverage: bool,
) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "reservation_id", value.reservation_id(), true)?;
    append_string(result, "account_id", value.account_id(), false)?;
    append_string(
        result,
        "generation_id",
        &value.generation_id().to_string(),
        false,
    )?;
    append_string(result, "order_id", value.order_id(), false)?;
    append_string(result, "instrument_id", value.instrument_id(), false)?;
    append_string(result, "kind", value.kind().persisted_name(), false)?;
    append_number(
        result,
        "reserved_quantity_units",
        value.reserved_quantity().units(),
        false,
    )?;
    append_number(
        result,
        "reference_price_raw",
        value.reference_price().raw(),
        false,
    )?;
    append_number(
        result,
        "margin_amount_minor_units",
        value.margin_amount().minor_units(),
        false,
    )?;
    append_number(
        result,
        "fee_buffer_minor_units",
        value.fee_buffer().minor_units(),
        false,
    )?;
    append_number(
        result,
        "impact_buffer_minor_units",
        value.impact_buffer().minor_units(),
        false,
    )?;
    append_number(
        result,
        "cash_buffer_minor_units",
        value.cash_buffer().minor_units(),
        false,
    )?;
    if leverage {
        append_number(
            result,
            "margin_leverage_half_units",
            value.margin_leverage().half_units(),
            false,
        )?;
    }
    append_string(result, "risk_policy_id", value.risk_policy_id(), false)?;
    append_string(result, "risk_policy_hash", value.risk_policy_hash(), false)?;
    append_number(
        result,
        "reservation_version",
        value.reservation_version(),
        false,
    )?;
    append_number(result, "created_moment", value.created_moment(), false)?;
    append_string(result, "state", value.state().persisted_name(), false)?;
    result.push('}');
    Ok(())
}

fn append_event_buckets(
    result: &mut String,
    buckets: &[OrderEventBucketV1],
) -> Result<(), OrderError> {
    append_key(result, "events", false)?;
    result.push('[');
    for (index, bucket) in buckets.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_string(result, "account_id", bucket.account_id(), true)?;
        append_string(result, "order_id", bucket.order_id(), false)?;
        append_array(result, "events", bucket.events(), append_event)?;
        result.push('}');
    }
    result.push(']');
    Ok(())
}

fn append_event(result: &mut String, event: &OrderEventV1) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "event_id", event.event_id(), true)?;
    append_string(result, "order_id", event.order_id(), false)?;
    append_number(result, "event_sequence", event.event_sequence(), false)?;
    append_nullable_string(
        result,
        "from_status",
        event.from_status().map(crate::OrderStatus::persisted_name),
        false,
    )?;
    append_string(
        result,
        "to_status",
        event.to_status().persisted_name(),
        false,
    )?;
    append_number(result, "tick", event.tick(), false)?;
    append_nullable_string(result, "attempt_id", event.attempt_id(), false)?;
    append_number(
        result,
        "reservation_delta_minor_units",
        event.reservation_delta().minor_units(),
        false,
    )?;
    append_nullable_string(result, "trade_id", event.trade_id(), false)?;
    append_nullable_string(
        result,
        "reason_code",
        event
            .reason_code()
            .map(crate::OrderReasonCode::persisted_name),
        false,
    )?;
    append_string(result, "correlation_id", event.correlation_id(), false)?;
    append_nullable_string(result, "snapshot_hash", event.snapshot_hash(), false)?;
    result.push('}');
    Ok(())
}

fn append_submissions(
    result: &mut String,
    values: &[crate::RuntimeOrderSubmissionEvidenceV1],
    advanced: bool,
    leverage: bool,
) -> Result<(), OrderError> {
    append_key(result, "submissions", false)?;
    result.push('[');
    for (index, value) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_string(result, "account_id", value.account_id(), true)?;
        append_string(result, "order_id", value.order_id(), false)?;
        append_key(result, "command", false)?;
        append_submission_command(result, value.command(), advanced, leverage)?;
        result.push('}');
    }
    result.push(']');
    Ok(())
}

fn append_submission_command(
    result: &mut String,
    command: &OrderSubmissionCommandV1,
    advanced: bool,
    leverage: bool,
) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "account_id", command.account_id(), true)?;
    append_string(result, "instrument_id", command.instrument_id(), false)?;
    append_string(
        result,
        "order_type",
        command.order_type().persisted_name(),
        false,
    )?;
    append_string(result, "side", command.side().persisted_name(), false)?;
    append_number(
        result,
        "requested_quantity_units",
        command.requested_quantity().units(),
        false,
    )?;
    append_nullable_number(
        result,
        "limit_price_raw",
        command.limit_price().map(|value| value.raw()),
        false,
    )?;
    append_nullable_number(
        result,
        "trigger_price_raw",
        command.trigger_price().map(|value| value.raw()),
        false,
    )?;
    append_nullable_number(
        result,
        "protection_bps",
        command.protection_bps().map(|value| value.minor_units()),
        false,
    )?;
    append_string(
        result,
        "time_in_force",
        command.time_in_force().persisted_name(),
        false,
    )?;
    append_string(
        result,
        "generation_id",
        &command.generation_id().to_string(),
        false,
    )?;
    append_string(result, "idempotency_key", command.idempotency_key(), false)?;
    append_number(result, "created_moment", command.created_moment(), false)?;
    append_number(
        result,
        "global_sequence_no",
        command.global_sequence_no(),
        false,
    )?;
    if leverage {
        append_number(
            result,
            "margin_leverage_half_units",
            command.margin_leverage().half_units(),
            false,
        )?;
    }
    if command.fill_policy() != crate::OrderFillPolicy::PartialCancel {
        append_string(
            result,
            "fill_policy",
            command.fill_policy().persisted_name(),
            false,
        )?;
    }
    if advanced {
        append_key(result, "advanced_spec", false)?;
        match command.advanced_spec() {
            Some(value) => append_advanced_spec(result, value)?,
            None => result.push_str("null"),
        }
    }
    result.push('}');
    Ok(())
}

fn append_fills(
    result: &mut String,
    values: &[RuntimeOrderFillEvidenceV1],
) -> Result<(), OrderError> {
    append_key(result, "fills", false)?;
    result.push('[');
    for (index, value) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_key(result, "command", true)?;
        append_fill_command(result, value.command())?;
        append_key(result, "tick_command", false)?;
        match value.tick_command() {
            Some(command) => append_tick_command(result, command)?,
            None => result.push_str("null"),
        }
        append_key(result, "transaction", false)?;
        append_ledger_transaction(result, value.transaction())?;
        append_number(
            result,
            "resulting_order_version",
            value.resulting_order_version(),
            false,
        )?;
        append_string(
            result,
            "resulting_order_status",
            value.resulting_order_status().persisted_name(),
            false,
        )?;
        append_number(
            result,
            "resulting_lot_version",
            value.resulting_lot_version(),
            false,
        )?;
        append_array(result, "resulting_lots", value.resulting_lots(), append_lot)?;
        result.push('}');
    }
    result.push(']');
    Ok(())
}

fn append_fill_command(
    result: &mut String,
    command: &CashFillExecutionCommandV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "account_id", command.account_id(), true)?;
    append_string(result, "order_id", command.order_id(), false)?;
    append_number(
        result,
        "expected_order_version",
        command.expected_order_version(),
        false,
    )?;
    append_string(
        result,
        "generation_id",
        &command.generation_id().to_string(),
        false,
    )?;
    append_number(
        result,
        "expected_ledger_version",
        command.expected_ledger_version(),
        false,
    )?;
    append_key(result, "proposal", false)?;
    append_proposal(result, command.proposal())?;
    append_number(
        result,
        "transaction_tick",
        command.transaction_tick(),
        false,
    )?;
    append_string(result, "transaction_id", command.transaction_id(), false)?;
    append_string(
        result,
        "transaction_idempotency_key",
        command.transaction_idempotency_key(),
        false,
    )?;
    append_string(result, "fill_id", command.fill_id(), false)?;
    append_string(result, "risk_policy_id", command.risk_policy_id(), false)?;
    append_string(
        result,
        "risk_policy_hash",
        command.risk_policy_hash(),
        false,
    )?;
    append_string(
        result,
        "execution_snapshot_hash",
        command.execution_snapshot_hash(),
        false,
    )?;
    append_key(result, "expire_remainder", false)?;
    result.push_str(if command.expire_remainder() {
        "true"
    } else {
        "false"
    });
    append_key(result, "remainder_instruction", false)?;
    match command.remainder_instruction() {
        Some(value) => append_remainder(result, value)?,
        None => result.push_str("null"),
    }
    append_number(
        result,
        "global_sequence_no",
        command.global_sequence_no(),
        false,
    )?;
    result.push('}');
    Ok(())
}

fn append_proposal(result: &mut String, value: &FillProposalV1) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "proposal_id", value.proposal_id(), true)?;
    append_string(result, "intent_id", value.intent_id(), false)?;
    append_string(
        result,
        "generation_id",
        &value.generation_id().to_string(),
        false,
    )?;
    append_number(result, "tick", value.tick(), false)?;
    append_number(
        result,
        "executable_quantity_units",
        value.executable_quantity().units(),
        false,
    )?;
    append_number(
        result,
        "reference_price_raw",
        value.reference_price().raw(),
        false,
    )?;
    append_number(result, "fill_price_raw", value.fill_price().raw(), false)?;
    append_number(
        result,
        "temporary_impact_bps",
        value.temporary_impact_bps().minor_units(),
        false,
    )?;
    append_number(
        result,
        "requested_permanent_impact_bps",
        value.requested_permanent_impact_bps().minor_units(),
        false,
    )?;
    append_number(
        result,
        "realized_permanent_impact_bps",
        value.realized_permanent_impact_bps().minor_units(),
        false,
    )?;
    append_nullable_string(
        result,
        "remainder_instruction_id",
        value.remainder_instruction_id(),
        false,
    )?;
    append_string(
        result,
        "participant_liquidity_input_hash",
        value.participant_liquidity_input_hash(),
        false,
    )?;
    append_string(
        result,
        "market_base_snapshot_hash",
        value.market_base_snapshot_hash(),
        false,
    )?;
    result.push('}');
    Ok(())
}

fn append_remainder(result: &mut String, value: &RemainderInstructionV1) -> Result<(), OrderError> {
    result.push('{');
    append_string(
        result,
        "remainder_instruction_id",
        value.remainder_instruction_id(),
        true,
    )?;
    append_string(result, "intent_id", value.intent_id(), false)?;
    append_number(
        result,
        "remaining_quantity_units",
        value.remaining_quantity().units(),
        false,
    )?;
    append_string(result, "action", value.action().persisted_name(), false)?;
    append_string(
        result,
        "reason_code",
        value.reason_code().persisted_name(),
        false,
    )?;
    result.push('}');
    Ok(())
}

fn append_tick_command(
    result: &mut String,
    command: &CashTradingTickCommandV1,
) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "account_id", command.account_id(), true)?;
    append_string(result, "order_id", command.order_id(), false)?;
    append_number(
        result,
        "expected_order_version",
        command.expected_order_version(),
        false,
    )?;
    append_string(
        result,
        "generation_id",
        &command.generation_id().to_string(),
        false,
    )?;
    append_number(
        result,
        "expected_ledger_version",
        command.expected_ledger_version(),
        false,
    )?;
    append_number(result, "day_id", command.day_id(), false)?;
    append_number(result, "tick", command.tick(), false)?;
    append_string(
        result,
        "day_tick_fence",
        command.day_tick_fence().persisted_name(),
        false,
    )?;
    append_number(
        result,
        "tick_budget_units",
        command.tick_budget_remaining().units(),
        false,
    )?;
    append_number(
        result,
        "day_budget_units",
        command.day_budget_remaining().units(),
        false,
    )?;
    append_number(result, "lot_size_units", command.lot_size().units(), false)?;
    append_string(
        result,
        "participant_liquidity_input_hash",
        command.participant_liquidity_input_hash(),
        false,
    )?;
    append_string(
        result,
        "market_base_snapshot_hash",
        command.market_base_snapshot_hash(),
        false,
    )?;
    append_string(result, "transaction_id", command.transaction_id(), false)?;
    append_string(
        result,
        "transaction_idempotency_key",
        command.transaction_idempotency_key(),
        false,
    )?;
    append_string(result, "fill_id", command.fill_id(), false)?;
    append_number(
        result,
        "global_sequence_no",
        command.global_sequence_no(),
        false,
    )?;
    result.push('}');
    Ok(())
}

fn append_ledger_transaction(
    result: &mut String,
    transaction: &LedgerTransaction,
) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "transaction_id", transaction.transaction_id(), true)?;
    append_string(result, "account_id", transaction.account_id(), false)?;
    append_string(
        result,
        "idempotency_key",
        transaction.idempotency_key(),
        false,
    )?;
    append_number(result, "tick", transaction.tick(), false)?;
    append_string(result, "kind", transaction.kind().persisted_name(), false)?;
    append_string(
        result,
        "status",
        transaction.status().persisted_name(),
        false,
    )?;
    append_nullable_string(
        result,
        "source_event_id",
        transaction.source_event_id(),
        false,
    )?;
    append_nullable_string(
        result,
        "source_business_key",
        transaction.source_business_key(),
        false,
    )?;
    append_nullable_string(
        result,
        "termination_batch_identity_hash",
        transaction.termination_batch_identity_hash(),
        false,
    )?;
    append_nullable_number(
        result,
        "settlement_cashflow_version",
        transaction.settlement_cashflow_version().map(i64::from),
        false,
    )?;
    append_array(result, "postings", transaction.postings(), append_posting)?;
    result.push('}');
    Ok(())
}

fn append_posting(result: &mut String, posting: &LedgerPosting) -> Result<(), OrderError> {
    result.push('{');
    append_string(
        result,
        "account_code",
        posting.account_code().persisted_name(),
        true,
    )?;
    append_number(
        result,
        "debit_minor_units",
        posting.debit_amount().minor_units(),
        false,
    )?;
    append_number(
        result,
        "credit_minor_units",
        posting.credit_amount().minor_units(),
        false,
    )?;
    append_nullable_string(result, "instrument_id", posting.instrument_id(), false)?;
    append_nullable_number(result, "quantity_units", posting.quantity(), false)?;
    append_nullable_string(
        result,
        "termination_batch_identity_hash",
        posting.termination_batch_identity_hash(),
        false,
    )?;
    append_nullable_number(
        result,
        "settlement_cashflow_version",
        posting.settlement_cashflow_version().map(i64::from),
        false,
    )?;
    append_nullable_string(result, "memo_key", posting.memo_key(), false)?;
    result.push('}');
    Ok(())
}

fn append_lot(result: &mut String, lot: &PositionLotV1) -> Result<(), OrderError> {
    result.push('{');
    append_string(result, "lot_id", lot.lot_id(), true)?;
    append_string(result, "instrument_id", lot.instrument_id(), false)?;
    append_number(result, "signed_quantity", lot.signed_quantity(), false)?;
    append_number(result, "opened_tick", lot.opened_tick(), false)?;
    append_number(
        result,
        "cost_per_unit_minor_units",
        lot.cost_per_unit().minor_units(),
        false,
    )?;
    append_string(result, "source_fill_id", lot.source_fill_id(), false)?;
    result.push('}');
    Ok(())
}

fn append_counters(
    result: &mut String,
    name: &str,
    values: &BTreeMap<String, u64>,
) -> Result<(), OrderError> {
    append_key(result, name, false)?;
    result.push('[');
    for (index, (account, value)) in values.iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push('{');
        append_string(result, "account_id", account, true)?;
        append_number(result, "value", *value, false)?;
        result.push('}');
    }
    result.push(']');
    Ok(())
}

fn append_key(result: &mut String, key: &str, first: bool) -> Result<(), OrderError> {
    if !first {
        result.push(',');
    }
    append_string_value(result, key)?;
    result.push(':');
    Ok(())
}

fn append_string(
    result: &mut String,
    key: &str,
    value: &str,
    first: bool,
) -> Result<(), OrderError> {
    append_key(result, key, first)?;
    append_string_value(result, value)
}

fn append_nullable_string(
    result: &mut String,
    key: &str,
    value: Option<&str>,
    first: bool,
) -> Result<(), OrderError> {
    append_key(result, key, first)?;
    match value {
        Some(current) => append_string_value(result, current),
        None => {
            result.push_str("null");
            Ok(())
        }
    }
}

fn append_number<T: ToString>(
    result: &mut String,
    key: &str,
    value: T,
    first: bool,
) -> Result<(), OrderError> {
    append_key(result, key, first)?;
    result.push_str(&value.to_string());
    Ok(())
}

fn append_nullable_number(
    result: &mut String,
    key: &str,
    value: Option<i64>,
    first: bool,
) -> Result<(), OrderError> {
    append_key(result, key, first)?;
    match value {
        Some(current) => result.push_str(&current.to_string()),
        None => result.push_str("null"),
    }
    Ok(())
}

fn append_nullable_u64_number(
    result: &mut String,
    key: &str,
    value: Option<u64>,
    first: bool,
) -> Result<(), OrderError> {
    let converted = value
        .map(|current| {
            i64::try_from(current).map_err(|_| {
                error(
                    OrderErrorCode::Overflow,
                    "高级订单时刻超出 JSON 有符号整数范围",
                )
            })
        })
        .transpose()?;
    append_nullable_number(result, key, converted, first)
}

fn append_string_value(result: &mut String, value: &str) -> Result<(), OrderError> {
    result.push('"');
    for character in value.chars() {
        if !(' '..='~').contains(&character) {
            return Err(error(
                OrderErrorCode::InvalidIdentifier,
                "snapshot strings must be visible ASCII",
            ));
        }
        if character == '"' || character == '\\' {
            result.push('\\');
        }
        result.push(character);
    }
    result.push('"');
    Ok(())
}
