//! 严格规范 JSON decoder 用于完整现金-订单 owner 快照。

use crate::codec::encode_order_snapshot;
use crate::error::error;
use crate::{
    AdvancedOrderKindV1, AdvancedOrderSpecV1, AdvancedOrderStateV1, AdvancedOrderTermsV1,
    AdvancedSchedulerBoundaryCursorV1, AdvancedSchedulerStateV1, AdvancedSchedulerStreamCursorV1,
    AdvancedSchedulerTickReceiptV1, CashFillExecutionCommandV1, CashTradingTickCommandV1,
    ExecutionDayTickFenceV1, ExecutionProjectionReasonCode, FillProposalV1, OrderError,
    OrderErrorCode, OrderEventBucketV1, OrderEventV1, OrderFillPolicy, OrderReasonCode, OrderSide,
    OrderStatus, OrderSubmissionCommandV1, OrderType, OrderV2, PositionLotV1, RemainderAction,
    RemainderInstructionV1, ReservationKind, ReservationState, ReservationV1,
    RuntimeCashOrderSnapshotV1, RuntimeOrderFillEvidenceV1, RuntimeOrderSubmissionEvidenceV1,
    TimeInForce, TrailingStopParametersV1, TriggerLockV1,
};
use serde::de::Deserializer;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION_V1: u32 = 1;
const CANONICAL_ENCODING_VERSION_V2: u32 = 2;
const CANONICAL_ENCODING_VERSION_V3: u32 = 3;
const CANONICAL_ENCODING_VERSION_V4: u32 = 4;
const MAX_CANONICAL_BYTES: usize = 48 * 1024 * 1024;

/// 解码且 验证一个精确规范顺序快照。
pub fn decode_order_snapshot(source: &str) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(error(
            OrderErrorCode::Overflow,
            "order snapshot exceeds the 48 MiB canonical limit",
        ));
    }
    let document: SnapshotDocument = serde_json::from_str(source).map_err(|value| {
        error(
            OrderErrorCode::InvalidOrderShape,
            &format!("invalid canonical order JSON: {value}"),
        )
    })?;
    let snapshot = decode_snapshot_document(document)?;
    if encode_order_snapshot(&snapshot)? != source {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "order snapshot is not canonical",
        ));
    }
    Ok(snapshot)
}

/// 把完整现金订单快照编码为带版本与摘要的强类型二进制载荷。
pub fn encode_order_snapshot_binary(
    snapshot: &RuntimeCashOrderSnapshotV1,
) -> Result<Vec<u8>, OrderError> {
    let document = snapshot_document(snapshot)?;
    encode_binary_snapshot(BinarySnapshotKind::Orders, &document, MAX_CANONICAL_BYTES).map_err(
        |failure| {
            error(
                OrderErrorCode::InvalidOrderShape,
                &format!("order snapshot binary encode failed: {failure}"),
            )
        },
    )
}

/// 严格解码强类型二进制订单快照并重新验证全部派生哈希与所有者约束。
pub fn decode_order_snapshot_binary(
    source: &[u8],
) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
    let document: SnapshotDocument =
        decode_binary_snapshot(BinarySnapshotKind::Orders, source, MAX_CANONICAL_BYTES).map_err(
            |failure| {
                error(
                    OrderErrorCode::InvalidOrderShape,
                    &format!("order snapshot binary decode failed: {failure}"),
                )
            },
        )?;
    decode_snapshot_document(document)
}

fn decode_snapshot_document(
    document: SnapshotDocument,
) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
    if document.schema_version != SCHEMA_VERSION {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "schema_version mismatch",
        ));
    }
    if !matches!(
        document.canonical_encoding_version,
        CANONICAL_ENCODING_VERSION_V1
            | CANONICAL_ENCODING_VERSION_V2
            | CANONICAL_ENCODING_VERSION_V3
            | CANONICAL_ENCODING_VERSION_V4
    ) {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "canonical_encoding_version mismatch",
        ));
    }
    let version = document.canonical_encoding_version;
    let all_reservations_have_leverage = document
        .reservations
        .iter()
        .all(|reservation| reservation.margin_leverage_half_units.is_some());
    let no_reservations_have_leverage = document
        .reservations
        .iter()
        .all(|reservation| reservation.margin_leverage_half_units.is_none());
    let all_submissions_have_leverage = document
        .submissions
        .iter()
        .all(|submission| submission.command.margin_leverage_half_units.is_some());
    let no_submissions_have_leverage = document
        .submissions
        .iter()
        .all(|submission| submission.command.margin_leverage_half_units.is_none());
    if (version == CANONICAL_ENCODING_VERSION_V4
        && (!all_reservations_have_leverage || !all_submissions_have_leverage))
        || (version != CANONICAL_ENCODING_VERSION_V4
            && (!no_reservations_have_leverage || !no_submissions_have_leverage))
    {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "canonical_encoding_version and leverage fields disagree",
        ));
    }
    let orders = document
        .orders
        .into_iter()
        .map(decode_order)
        .collect::<Result<Vec<_>, _>>()?;
    let reservations = document
        .reservations
        .into_iter()
        .map(decode_reservation)
        .collect::<Result<Vec<_>, _>>()?;
    let has_margin_open = reservations
        .iter()
        .any(|reservation| reservation.kind().is_margin_open());
    let events = document
        .events
        .into_iter()
        .map(decode_event_bucket)
        .collect::<Result<Vec<_>, _>>()?;
    let submissions = document
        .submissions
        .into_iter()
        .map(decode_submission)
        .collect::<Result<Vec<_>, _>>()?;
    let fills = document
        .fills
        .into_iter()
        .map(decode_fill)
        .collect::<Result<Vec<_>, _>>()?;
    let mut observation_keys = BTreeSet::new();
    for value in document.observation_keys {
        if !observation_keys.insert(value) {
            return Err(error(
                OrderErrorCode::InvalidIdentifier,
                "duplicate observation key",
            ));
        }
    }
    let next_order_numbers = decode_counters(document.next_order_numbers, "next_order_numbers")?;
    let next_sequences = decode_counters(document.next_sequences, "next_sequences")?;
    let next_global_sequence = non_negative(document.next_global_sequence, "nextGlobalSequence")?;
    let advanced_clock_moment = document
        .advanced_clock_moment
        .map(|value| non_negative(value, "advancedClockMoment"))
        .transpose()?
        .unwrap_or(0);
    let advanced_scheduler_state = document
        .advanced_scheduler_state
        .map(decode_advanced_scheduler_state)
        .transpose()?;
    let has_advanced = orders.iter().any(|order| order.advanced_terms().is_some())
        || submissions
            .iter()
            .any(|evidence| evidence.command().advanced_spec().is_some())
        || advanced_scheduler_state.is_some()
        || advanced_clock_moment > 0;
    let has_custom_leverage = reservations
        .iter()
        .any(|reservation| !reservation.uses_legacy_default_leverage());
    let valid_margin_version = match version {
        CANONICAL_ENCODING_VERSION_V1 => !has_margin_open,
        CANONICAL_ENCODING_VERSION_V2 => has_margin_open && !has_advanced,
        CANONICAL_ENCODING_VERSION_V3 => has_advanced && !has_custom_leverage,
        CANONICAL_ENCODING_VERSION_V4 => has_margin_open && has_custom_leverage,
        _ => false,
    };
    if !valid_margin_version || has_advanced != document.advanced_clock_moment.is_some() {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "canonical_encoding_version 与高级订单载荷不一致",
        ));
    }
    let snapshot = RuntimeCashOrderSnapshotV1::new_with_advanced_state(
        orders,
        reservations,
        events,
        submissions,
        fills,
        observation_keys,
        next_order_numbers,
        next_sequences,
        next_global_sequence,
        advanced_clock_moment,
        advanced_scheduler_state,
    )?;
    if snapshot.state_hash() != document.state_hash {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "order snapshot hash mismatch",
        ));
    }
    Ok(snapshot)
}

fn snapshot_document(
    snapshot: &RuntimeCashOrderSnapshotV1,
) -> Result<SnapshotDocument, OrderError> {
    let advanced = crate::codec::has_advanced_payload(snapshot);
    let version = crate::codec::canonical_encoding_version(snapshot);
    let leverage = version == CANONICAL_ENCODING_VERSION_V4;
    Ok(SnapshotDocument {
        schema_version: SCHEMA_VERSION,
        canonical_encoding_version: version,
        orders: snapshot
            .orders()
            .iter()
            .map(|order| order_document(order, advanced))
            .collect::<Result<Vec<_>, _>>()?,
        reservations: snapshot
            .reservations()
            .iter()
            .map(|reservation| reservation_document(reservation, leverage))
            .collect::<Result<Vec<_>, _>>()?,
        events: snapshot
            .event_buckets()
            .iter()
            .map(|bucket| {
                bucket
                    .events()
                    .iter()
                    .map(|event| {
                        Ok::<EventDocument, OrderError>(EventDocument {
                            event_id: event.event_id().to_owned(),
                            order_id: event.order_id().to_owned(),
                            event_sequence: signed(event.event_sequence(), "eventSequence")?,
                            from_status: RequiredNullable(
                                event
                                    .from_status()
                                    .map(|status| status.persisted_name().to_owned()),
                            ),
                            to_status: event.to_status().persisted_name().to_owned(),
                            tick: signed(event.tick(), "tick")?,
                            attempt_id: RequiredNullable(event.attempt_id().map(str::to_owned)),
                            reservation_delta_minor_units: event.reservation_delta().minor_units(),
                            trade_id: RequiredNullable(event.trade_id().map(str::to_owned)),
                            reason_code: RequiredNullable(
                                event
                                    .reason_code()
                                    .map(|reason| reason.persisted_name().to_owned()),
                            ),
                            correlation_id: event.correlation_id().to_owned(),
                            snapshot_hash: RequiredNullable(
                                event.snapshot_hash().map(str::to_owned),
                            ),
                        })
                    })
                    .collect::<Result<Vec<_>, OrderError>>()
                    .map(|events| EventBucketDocument {
                        account_id: bucket.account_id().to_owned(),
                        order_id: bucket.order_id().to_owned(),
                        events,
                    })
            })
            .collect::<Result<Vec<_>, _>>()?,
        submissions: snapshot
            .submissions()
            .iter()
            .map(|evidence| {
                Ok(SubmissionDocument {
                    account_id: evidence.account_id().to_owned(),
                    order_id: evidence.order_id().to_owned(),
                    command: submission_command_document(evidence.command(), advanced, leverage)?,
                })
            })
            .collect::<Result<Vec<_>, OrderError>>()?,
        fills: snapshot
            .fills()
            .iter()
            .map(|evidence| {
                Ok(FillDocument {
                    command: fill_command_document(evidence.command())?,
                    tick_command: RequiredNullable(
                        evidence
                            .tick_command()
                            .map(tick_command_document)
                            .transpose()?,
                    ),
                    transaction: ledger_transaction_document(evidence.transaction())?,
                    resulting_order_version: signed(
                        evidence.resulting_order_version(),
                        "resultingOrderVersion",
                    )?,
                    resulting_order_status: evidence
                        .resulting_order_status()
                        .persisted_name()
                        .to_owned(),
                    resulting_lot_version: signed(
                        evidence.resulting_lot_version(),
                        "resultingLotVersion",
                    )?,
                    resulting_lots: evidence.resulting_lots().iter().map(lot_document).collect(),
                })
            })
            .collect::<Result<Vec<_>, OrderError>>()?,
        observation_keys: snapshot.observation_keys().iter().cloned().collect(),
        next_order_numbers: counter_documents(snapshot.next_order_numbers())?,
        next_sequences: counter_documents(snapshot.next_sequences())?,
        next_global_sequence: signed(snapshot.next_global_sequence(), "nextGlobalSequence")?,
        advanced_clock_moment: advanced
            .then(|| signed(snapshot.advanced_clock_moment(), "advancedClockMoment"))
            .transpose()?,
        advanced_scheduler_state: snapshot
            .advanced_scheduler_state()
            .map(scheduler_state_document)
            .transpose()?,
        state_hash: snapshot.state_hash().to_owned(),
    })
}

fn signed(value: u64, label: &str) -> Result<i64, OrderError> {
    i64::try_from(value).map_err(|_| {
        error(
            OrderErrorCode::Overflow,
            &format!("{label} exceeds signed 64-bit range"),
        )
    })
}

fn counter_documents(values: &BTreeMap<String, u64>) -> Result<Vec<CounterDocument>, OrderError> {
    values
        .iter()
        .map(|(account_id, value)| {
            Ok(CounterDocument {
                account_id: account_id.clone(),
                value: signed(*value, "counter")?,
            })
        })
        .collect()
}

fn order_document(order: &OrderV2, advanced: bool) -> Result<OrderDocument, OrderError> {
    Ok(OrderDocument {
        account_id: order.account_id().to_owned(),
        generation_id: order.generation_id().to_string(),
        order_id: order.order_id().to_owned(),
        instrument_id: order.instrument_id().to_owned(),
        order_type: order.order_type().persisted_name().to_owned(),
        side: order.side().persisted_name().to_owned(),
        requested_quantity_units: order.requested_quantity().units(),
        remaining_quantity_units: order.remaining_quantity().units(),
        limit_price_raw: RequiredNullable(order.limit_price().map(|value| value.raw())),
        trigger_price_raw: RequiredNullable(order.trigger_price().map(|value| value.raw())),
        protection_bps: RequiredNullable(order.protection_bps().map(|value| value.minor_units())),
        time_in_force: order.time_in_force().persisted_name().to_owned(),
        status: order.status().persisted_name().to_owned(),
        reservation_id: RequiredNullable(order.reservation_id().map(str::to_owned)),
        fill_policy: order.fill_policy().persisted_name().to_owned(),
        version: signed(order.version(), "version")?,
        idempotency_key: order.idempotency_key().to_owned(),
        created_moment: signed(order.created_moment(), "createdMoment")?,
        sequence_no: signed(order.sequence_no(), "sequenceNo")?,
        global_sequence_no: signed(order.global_sequence_no(), "globalSequenceNo")?,
        reason_code: RequiredNullable(
            order
                .reason_code()
                .map(|reason| reason.persisted_name().to_owned()),
        ),
        advanced_terms: if advanced {
            order
                .advanced_terms()
                .map(advanced_terms_document)
                .transpose()?
        } else {
            None
        },
    })
}

fn advanced_terms_document(
    terms: &AdvancedOrderTermsV1,
) -> Result<AdvancedTermsDocument, OrderError> {
    let spec = terms.spec();
    let state = terms.state();
    Ok(AdvancedTermsDocument {
        spec: AdvancedSpecDocument {
            kind: RequiredNullable(spec.kind().map(|value| value.persisted_name().to_owned())),
            expires_at_moment: RequiredNullable(
                spec.expires_at_moment()
                    .map(|value| signed(value, "expiresAtMoment"))
                    .transpose()?,
            ),
            oco_group_id: RequiredNullable(spec.oco_group_id().map(str::to_owned)),
            trailing: RequiredNullable(spec.trailing().map(|trailing| TrailingDocument {
                activation_price_raw: trailing.activation_price().raw(),
                trailing_distance_bps: trailing.trailing_distance_bps().minor_units(),
                minimum_step_bps: trailing.minimum_step_bps().minor_units(),
            })),
        },
        state: AdvancedStateDocument {
            trailing_extreme_price_raw: RequiredNullable(
                state.trailing_extreme_price().map(|price| price.raw()),
            ),
            trigger_lock: RequiredNullable(
                state
                    .trigger_lock()
                    .map(|lock| {
                        Ok::<TriggerLockDocument, OrderError>(TriggerLockDocument {
                            trigger_moment: signed(lock.trigger_moment(), "triggerMoment")?,
                            trigger_price_raw: lock.trigger_price().raw(),
                            snapshot_hash: lock.snapshot_hash().to_owned(),
                        })
                    })
                    .transpose()?,
            ),
            last_moment: signed(state.last_moment(), "lastMoment")?,
        },
    })
}

fn reservation_document(
    reservation: &ReservationV1,
    leverage: bool,
) -> Result<ReservationDocument, OrderError> {
    Ok(ReservationDocument {
        reservation_id: reservation.reservation_id().to_owned(),
        account_id: reservation.account_id().to_owned(),
        generation_id: reservation.generation_id().to_string(),
        order_id: reservation.order_id().to_owned(),
        instrument_id: reservation.instrument_id().to_owned(),
        kind: reservation.kind().persisted_name().to_owned(),
        reserved_quantity_units: reservation.reserved_quantity().units(),
        reference_price_raw: reservation.reference_price().raw(),
        margin_amount_minor_units: reservation.margin_amount().minor_units(),
        fee_buffer_minor_units: reservation.fee_buffer().minor_units(),
        impact_buffer_minor_units: reservation.impact_buffer().minor_units(),
        cash_buffer_minor_units: reservation.cash_buffer().minor_units(),
        margin_leverage_half_units: leverage.then(|| reservation.margin_leverage().half_units()),
        risk_policy_id: reservation.risk_policy_id().to_owned(),
        risk_policy_hash: reservation.risk_policy_hash().to_owned(),
        reservation_version: signed(reservation.reservation_version(), "reservationVersion")?,
        created_moment: signed(reservation.created_moment(), "createdMoment")?,
        state: reservation.state().persisted_name().to_owned(),
    })
}

fn submission_command_document(
    command: &OrderSubmissionCommandV1,
    advanced: bool,
    leverage: bool,
) -> Result<SubmissionCommandDocument, OrderError> {
    Ok(SubmissionCommandDocument {
        account_id: command.account_id().to_owned(),
        instrument_id: command.instrument_id().to_owned(),
        order_type: command.order_type().persisted_name().to_owned(),
        side: command.side().persisted_name().to_owned(),
        requested_quantity_units: command.requested_quantity().units(),
        limit_price_raw: RequiredNullable(command.limit_price().map(|value| value.raw())),
        trigger_price_raw: RequiredNullable(command.trigger_price().map(|value| value.raw())),
        protection_bps: RequiredNullable(command.protection_bps().map(|value| value.minor_units())),
        time_in_force: command.time_in_force().persisted_name().to_owned(),
        generation_id: command.generation_id().to_string(),
        idempotency_key: command.idempotency_key().to_owned(),
        created_moment: signed(command.created_moment(), "createdMoment")?,
        global_sequence_no: signed(command.global_sequence_no(), "globalSequenceNo")?,
        margin_leverage_half_units: leverage.then(|| command.margin_leverage().half_units()),
        advanced_spec: if advanced {
            command
                .advanced_spec()
                .map(advanced_spec_document)
                .transpose()?
        } else {
            None
        },
        fill_policy: (command.fill_policy() != crate::OrderFillPolicy::PartialCancel)
            .then(|| command.fill_policy().persisted_name().to_owned()),
    })
}

fn advanced_spec_document(spec: &AdvancedOrderSpecV1) -> Result<AdvancedSpecDocument, OrderError> {
    Ok(AdvancedSpecDocument {
        kind: RequiredNullable(spec.kind().map(|value| value.persisted_name().to_owned())),
        expires_at_moment: RequiredNullable(
            spec.expires_at_moment()
                .map(|value| signed(value, "expiresAtMoment"))
                .transpose()?,
        ),
        oco_group_id: RequiredNullable(spec.oco_group_id().map(str::to_owned)),
        trailing: RequiredNullable(spec.trailing().map(|trailing| TrailingDocument {
            activation_price_raw: trailing.activation_price().raw(),
            trailing_distance_bps: trailing.trailing_distance_bps().minor_units(),
            minimum_step_bps: trailing.minimum_step_bps().minor_units(),
        })),
    })
}

fn fill_command_document(
    command: &CashFillExecutionCommandV1,
) -> Result<FillCommandDocument, OrderError> {
    let proposal = command.proposal();
    Ok(FillCommandDocument {
        account_id: command.account_id().to_owned(),
        order_id: command.order_id().to_owned(),
        expected_order_version: signed(command.expected_order_version(), "expectedOrderVersion")?,
        generation_id: command.generation_id().to_string(),
        expected_ledger_version: signed(
            command.expected_ledger_version(),
            "expectedLedgerVersion",
        )?,
        proposal: ProposalDocument {
            proposal_id: proposal.proposal_id().to_owned(),
            intent_id: proposal.intent_id().to_owned(),
            generation_id: proposal.generation_id().to_string(),
            tick: signed(proposal.tick(), "proposalTick")?,
            executable_quantity_units: proposal.executable_quantity().units(),
            reference_price_raw: proposal.reference_price().raw(),
            fill_price_raw: proposal.fill_price().raw(),
            temporary_impact_bps: proposal.temporary_impact_bps().minor_units(),
            requested_permanent_impact_bps: proposal.requested_permanent_impact_bps().minor_units(),
            realized_permanent_impact_bps: proposal.realized_permanent_impact_bps().minor_units(),
            remainder_instruction_id: RequiredNullable(
                proposal.remainder_instruction_id().map(str::to_owned),
            ),
            participant_liquidity_input_hash: proposal
                .participant_liquidity_input_hash()
                .to_owned(),
            market_base_snapshot_hash: proposal.market_base_snapshot_hash().to_owned(),
        },
        transaction_tick: signed(command.transaction_tick(), "transactionTick")?,
        transaction_id: command.transaction_id().to_owned(),
        transaction_idempotency_key: command.transaction_idempotency_key().to_owned(),
        fill_id: command.fill_id().to_owned(),
        risk_policy_id: command.risk_policy_id().to_owned(),
        risk_policy_hash: command.risk_policy_hash().to_owned(),
        execution_snapshot_hash: command.execution_snapshot_hash().to_owned(),
        expire_remainder: command.expire_remainder(),
        remainder_instruction: RequiredNullable(command.remainder_instruction().map(|remainder| {
            RemainderDocument {
                remainder_instruction_id: remainder.remainder_instruction_id().to_owned(),
                intent_id: remainder.intent_id().to_owned(),
                remaining_quantity_units: remainder.remaining_quantity().units(),
                action: remainder.action().persisted_name().to_owned(),
                reason_code: remainder.reason_code().persisted_name().to_owned(),
            }
        })),
        global_sequence_no: signed(command.global_sequence_no(), "globalSequenceNo")?,
    })
}

fn tick_command_document(
    command: &CashTradingTickCommandV1,
) -> Result<TickCommandDocument, OrderError> {
    Ok(TickCommandDocument {
        account_id: command.account_id().to_owned(),
        order_id: command.order_id().to_owned(),
        expected_order_version: signed(command.expected_order_version(), "expectedOrderVersion")?,
        generation_id: command.generation_id().to_string(),
        expected_ledger_version: signed(
            command.expected_ledger_version(),
            "expectedLedgerVersion",
        )?,
        day_id: signed(command.day_id(), "dayId")?,
        tick: signed(command.tick(), "tick")?,
        day_tick_fence: command.day_tick_fence().persisted_name().to_owned(),
        tick_budget_units: command.tick_budget_remaining().units(),
        day_budget_units: command.day_budget_remaining().units(),
        lot_size_units: command.lot_size().units(),
        participant_liquidity_input_hash: command.participant_liquidity_input_hash().to_owned(),
        market_base_snapshot_hash: command.market_base_snapshot_hash().to_owned(),
        transaction_id: command.transaction_id().to_owned(),
        transaction_idempotency_key: command.transaction_idempotency_key().to_owned(),
        fill_id: command.fill_id().to_owned(),
        global_sequence_no: signed(command.global_sequence_no(), "globalSequenceNo")?,
    })
}

fn ledger_transaction_document(
    transaction: &LedgerTransaction,
) -> Result<LedgerTransactionDocument, OrderError> {
    Ok(LedgerTransactionDocument {
        transaction_id: transaction.transaction_id().to_owned(),
        account_id: transaction.account_id().to_owned(),
        idempotency_key: transaction.idempotency_key().to_owned(),
        tick: signed(transaction.tick(), "ledgerTick")?,
        kind: transaction.kind().persisted_name().to_owned(),
        status: transaction.status().persisted_name().to_owned(),
        source_event_id: RequiredNullable(transaction.source_event_id().map(str::to_owned)),
        source_business_key: RequiredNullable(transaction.source_business_key().map(str::to_owned)),
        termination_batch_identity_hash: RequiredNullable(
            transaction
                .termination_batch_identity_hash()
                .map(str::to_owned),
        ),
        settlement_cashflow_version: RequiredNullable(
            transaction
                .settlement_cashflow_version()
                .map(|value| i32::try_from(value).unwrap_or(i32::MAX)),
        ),
        postings: transaction
            .postings()
            .iter()
            .map(|posting| PostingDocument {
                account_code: posting.account_code().persisted_name().to_owned(),
                debit_minor_units: posting.debit_amount().minor_units(),
                credit_minor_units: posting.credit_amount().minor_units(),
                instrument_id: RequiredNullable(posting.instrument_id().map(str::to_owned)),
                quantity_units: RequiredNullable(posting.quantity()),
                termination_batch_identity_hash: RequiredNullable(
                    posting.termination_batch_identity_hash().map(str::to_owned),
                ),
                settlement_cashflow_version: RequiredNullable(
                    posting
                        .settlement_cashflow_version()
                        .map(|value| i32::try_from(value).unwrap_or(i32::MAX)),
                ),
                memo_key: RequiredNullable(posting.memo_key().map(str::to_owned)),
            })
            .collect(),
    })
}

fn lot_document(lot: &PositionLotV1) -> LotDocument {
    LotDocument {
        lot_id: lot.lot_id().to_owned(),
        instrument_id: lot.instrument_id().to_owned(),
        signed_quantity: lot.signed_quantity() as i64,
        opened_tick: lot.opened_tick() as i64,
        cost_per_unit_minor_units: lot.cost_per_unit().minor_units(),
        source_fill_id: lot.source_fill_id().to_owned(),
    }
}

fn scheduler_state_document(
    state: &AdvancedSchedulerStateV1,
) -> Result<AdvancedSchedulerStateDocument, OrderError> {
    Ok(AdvancedSchedulerStateDocument {
        last_observation_sequence: signed(
            state.last_observation_sequence(),
            "lastObservationSequence",
        )?,
        last_observation_moment: signed(state.last_observation_moment(), "lastObservationMoment")?,
        last_observation_hash: RequiredNullable(state.last_observation_hash().map(str::to_owned)),
        streams: state
            .streams()
            .iter()
            .map(|stream| {
                Ok(AdvancedSchedulerStreamDocument {
                    account_id: stream.account_id().to_owned(),
                    instrument_id: stream.instrument_id().to_owned(),
                    last_sequence: signed(stream.last_sequence(), "stream.lastSequence")?,
                    last_day_id: signed(stream.last_day_id(), "stream.lastDayId")?,
                    last_tick: signed(stream.last_tick(), "stream.lastTick")?,
                    last_moment: signed(stream.last_moment(), "stream.lastMoment")?,
                    last_observation_hash: stream.last_observation_hash().to_owned(),
                })
            })
            .collect::<Result<Vec<_>, OrderError>>()?,
        boundaries: state
            .boundaries()
            .iter()
            .map(|boundary| {
                Ok(AdvancedSchedulerBoundaryDocument {
                    account_id: boundary.account_id().to_owned(),
                    last_day_id: signed(boundary.last_day_id(), "boundary.lastDayId")?,
                    last_moment: signed(boundary.last_moment(), "boundary.lastMoment")?,
                    idempotency_key: boundary.idempotency_key().to_owned(),
                    input_hash: boundary.input_hash().to_owned(),
                })
            })
            .collect::<Result<Vec<_>, OrderError>>()?,
        last_tick: RequiredNullable(
            state
                .last_tick()
                .map(|tick| {
                    Ok::<AdvancedSchedulerTickDocument, OrderError>(AdvancedSchedulerTickDocument {
                        idempotency_key: tick.idempotency_key().to_owned(),
                        input_hash: tick.input_hash().to_owned(),
                        last_sequence: signed(tick.last_sequence(), "lastTick.lastSequence")?,
                        last_moment: signed(tick.last_moment(), "lastTick.lastMoment")?,
                    })
                })
                .transpose()?,
        ),
    })
}

fn decode_order(document: OrderDocument) -> Result<OrderV2, OrderError> {
    let advanced_terms = document
        .advanced_terms
        .map(decode_advanced_terms)
        .transpose()?;
    OrderV2::new_with_advanced_terms(
        document.account_id,
        parse_generation(&document.generation_id)?,
        document.order_id,
        document.instrument_id,
        required_order_type(&document.order_type)?,
        required_side(&document.side)?,
        Quantity::from_units(non_negative_i64(
            document.requested_quantity_units,
            "requested_quantity_units",
        )?)?,
        Quantity::from_units(non_negative_i64(
            document.remaining_quantity_units,
            "remaining_quantity_units",
        )?)?,
        document
            .limit_price_raw
            .0
            .map(Price::from_raw)
            .transpose()?,
        document
            .trigger_price_raw
            .0
            .map(Price::from_raw)
            .transpose()?,
        document
            .protection_bps
            .0
            .map(RateBps::from_minor_units)
            .transpose()?,
        required_time_in_force(&document.time_in_force)?,
        required_status(&document.status)?,
        document.reservation_id.0,
        required_fill_policy(&document.fill_policy)?,
        positive(document.version, "version")?,
        document.idempotency_key,
        non_negative(document.created_moment, "created_moment")?,
        non_negative(document.sequence_no, "sequence_no")?,
        non_negative(document.global_sequence_no, "global_sequence_no")?,
        optional_reason(document.reason_code)?,
        advanced_terms,
    )
}

fn decode_advanced_scheduler_state(
    document: AdvancedSchedulerStateDocument,
) -> Result<AdvancedSchedulerStateV1, OrderError> {
    let streams = document
        .streams
        .into_iter()
        .map(|stream| {
            AdvancedSchedulerStreamCursorV1::new(
                stream.account_id,
                stream.instrument_id,
                positive(stream.last_sequence, "last_sequence")?,
                non_negative(stream.last_day_id, "last_day_id")?,
                non_negative(stream.last_tick, "last_tick")?,
                non_negative(stream.last_moment, "last_moment")?,
                stream.last_observation_hash,
            )
        })
        .collect::<Result<Vec<_>, _>>()?;
    let boundaries = document
        .boundaries
        .into_iter()
        .map(|boundary| {
            AdvancedSchedulerBoundaryCursorV1::new(
                boundary.account_id,
                non_negative(boundary.last_day_id, "last_day_id")?,
                non_negative(boundary.last_moment, "last_moment")?,
                boundary.idempotency_key,
                boundary.input_hash,
            )
        })
        .collect::<Result<Vec<_>, _>>()?;
    let last_tick = document
        .last_tick
        .0
        .map(|tick| {
            AdvancedSchedulerTickReceiptV1::new(
                tick.idempotency_key,
                tick.input_hash,
                positive(tick.last_sequence, "last_sequence")?,
                non_negative(tick.last_moment, "last_moment")?,
            )
        })
        .transpose()?;
    AdvancedSchedulerStateV1::new(
        non_negative(
            document.last_observation_sequence,
            "last_observation_sequence",
        )?,
        non_negative(document.last_observation_moment, "last_observation_moment")?,
        document.last_observation_hash.0,
        streams,
        boundaries,
        last_tick,
    )
}

fn decode_advanced_terms(
    document: AdvancedTermsDocument,
) -> Result<AdvancedOrderTermsV1, OrderError> {
    let spec = decode_advanced_spec(document.spec)?;
    let state = decode_advanced_state(document.state)?;
    AdvancedOrderTermsV1::from_parts(spec, state)
}

fn decode_advanced_spec(document: AdvancedSpecDocument) -> Result<AdvancedOrderSpecV1, OrderError> {
    let kind = document
        .kind
        .0
        .map(|value| required_advanced_kind(&value))
        .transpose()?;
    let trailing = document
        .trailing
        .0
        .map(|value| {
            TrailingStopParametersV1::new(
                Price::from_raw(value.activation_price_raw)?,
                RateBps::from_minor_units(value.trailing_distance_bps)?,
                RateBps::from_minor_units(value.minimum_step_bps)?,
            )
        })
        .transpose()?;
    AdvancedOrderSpecV1::new(
        kind,
        document
            .expires_at_moment
            .0
            .map(|value| non_negative(value, "expires_at_moment"))
            .transpose()?,
        document.oco_group_id.0,
        trailing,
    )
}

fn decode_advanced_state(
    document: AdvancedStateDocument,
) -> Result<AdvancedOrderStateV1, OrderError> {
    let extreme = document
        .trailing_extreme_price_raw
        .0
        .map(Price::from_raw)
        .transpose()?;
    let trigger_lock = document
        .trigger_lock
        .0
        .map(|value| {
            TriggerLockV1::new(
                non_negative(value.trigger_moment, "trigger_moment")?,
                Price::from_raw(value.trigger_price_raw)?,
                value.snapshot_hash,
            )
        })
        .transpose()?;
    let last_moment = non_negative(document.last_moment, "last_moment")?;
    AdvancedOrderStateV1::new(extreme, trigger_lock, last_moment)
}

fn decode_reservation(document: ReservationDocument) -> Result<ReservationV1, OrderError> {
    let kind = required_reservation_kind(&document.kind)?;
    let leverage = document
        .margin_leverage_half_units
        .map(MarginLeverageV1::from_half_units)
        .transpose()?
        .unwrap_or_else(|| {
            if matches!(
                kind,
                ReservationKind::OpenMarginLong | ReservationKind::OpenShort
            ) {
                MarginLeverageV1::defaults()
            } else {
                MarginLeverageV1::cash()
            }
        });
    ReservationV1::new_with_leverage(
        document.reservation_id,
        document.account_id,
        parse_generation(&document.generation_id)?,
        document.order_id,
        document.instrument_id,
        kind,
        Quantity::from_units(non_negative_i64(
            document.reserved_quantity_units,
            "reserved_quantity_units",
        )?)?,
        Price::from_raw(document.reference_price_raw)?,
        Money::from_minor_units(document.margin_amount_minor_units),
        Money::from_minor_units(document.fee_buffer_minor_units),
        Money::from_minor_units(document.impact_buffer_minor_units),
        Money::from_minor_units(document.cash_buffer_minor_units),
        leverage,
        document.risk_policy_id,
        document.risk_policy_hash,
        positive(document.reservation_version, "reservation_version")?,
        non_negative(document.created_moment, "created_moment")?,
        required_reservation_state(&document.state)?,
    )
}

fn decode_event_bucket(document: EventBucketDocument) -> Result<OrderEventBucketV1, OrderError> {
    OrderEventBucketV1::new(
        document.account_id,
        document.order_id,
        document
            .events
            .into_iter()
            .map(decode_event)
            .collect::<Result<Vec<_>, _>>()?,
    )
}

fn decode_event(document: EventDocument) -> Result<OrderEventV1, OrderError> {
    OrderEventV1::new(
        document.event_id,
        document.order_id,
        positive(document.event_sequence, "event_sequence")?,
        optional_status(document.from_status)?,
        required_status(&document.to_status)?,
        non_negative(document.tick, "tick")?,
        document.attempt_id.0,
        Money::from_minor_units(document.reservation_delta_minor_units),
        document.trade_id.0,
        optional_reason(document.reason_code)?,
        document.correlation_id,
        document.snapshot_hash.0,
    )
}

fn decode_submission(
    document: SubmissionDocument,
) -> Result<RuntimeOrderSubmissionEvidenceV1, OrderError> {
    RuntimeOrderSubmissionEvidenceV1::new(
        decode_submission_command(document.command)?,
        document.account_id,
        document.order_id,
    )
}

fn decode_submission_command(
    document: SubmissionCommandDocument,
) -> Result<OrderSubmissionCommandV1, OrderError> {
    let advanced_spec = document
        .advanced_spec
        .map(decode_advanced_spec)
        .transpose()?;
    let margin_leverage = document
        .margin_leverage_half_units
        .map(MarginLeverageV1::from_half_units)
        .transpose()?
        .unwrap_or_else(MarginLeverageV1::defaults);
    let fill_policy = document
        .fill_policy
        .as_deref()
        .map(required_fill_policy)
        .transpose()?
        .unwrap_or(OrderFillPolicy::PartialCancel);
    OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        document.account_id,
        document.instrument_id,
        required_order_type(&document.order_type)?,
        required_side(&document.side)?,
        Quantity::from_units(non_negative_i64(
            document.requested_quantity_units,
            "requested_quantity_units",
        )?)?,
        document
            .limit_price_raw
            .0
            .map(Price::from_raw)
            .transpose()?,
        document
            .trigger_price_raw
            .0
            .map(Price::from_raw)
            .transpose()?,
        document
            .protection_bps
            .0
            .map(RateBps::from_minor_units)
            .transpose()?,
        required_time_in_force(&document.time_in_force)?,
        parse_generation(&document.generation_id)?,
        document.idempotency_key,
        non_negative(document.created_moment, "created_moment")?,
        non_negative(document.global_sequence_no, "global_sequence_no")?,
        advanced_spec,
        margin_leverage,
        fill_policy,
    )
}

fn decode_fill(document: FillDocument) -> Result<RuntimeOrderFillEvidenceV1, OrderError> {
    RuntimeOrderFillEvidenceV1::new(
        decode_fill_command(document.command)?,
        document
            .tick_command
            .0
            .map(decode_tick_command)
            .transpose()?,
        decode_ledger_transaction(document.transaction)?,
        positive(document.resulting_order_version, "resulting_order_version")?,
        required_status(&document.resulting_order_status)?,
        non_negative(document.resulting_lot_version, "resulting_lot_version")?,
        document
            .resulting_lots
            .into_iter()
            .map(decode_lot)
            .collect::<Result<Vec<_>, _>>()?,
    )
}

fn decode_fill_command(
    document: FillCommandDocument,
) -> Result<CashFillExecutionCommandV1, OrderError> {
    CashFillExecutionCommandV1::new(
        document.account_id,
        document.order_id,
        positive(document.expected_order_version, "expected_order_version")?,
        parse_generation(&document.generation_id)?,
        non_negative(document.expected_ledger_version, "expected_ledger_version")?,
        decode_proposal(document.proposal)?,
        non_negative(document.transaction_tick, "transaction_tick")?,
        document.transaction_id,
        document.transaction_idempotency_key,
        document.fill_id,
        document.risk_policy_id,
        document.risk_policy_hash,
        document.execution_snapshot_hash,
        document.expire_remainder,
        document
            .remainder_instruction
            .0
            .map(decode_remainder)
            .transpose()?,
        non_negative(document.global_sequence_no, "global_sequence_no")?,
    )
}

fn decode_proposal(document: ProposalDocument) -> Result<FillProposalV1, OrderError> {
    FillProposalV1::new(
        document.proposal_id,
        document.intent_id,
        parse_generation(&document.generation_id)?,
        non_negative(document.tick, "tick")?,
        Quantity::from_units(non_negative_i64(
            document.executable_quantity_units,
            "executable_quantity_units",
        )?)?,
        Price::from_raw(document.reference_price_raw)?,
        Price::from_raw(document.fill_price_raw)?,
        RateBps::from_minor_units(document.temporary_impact_bps)?,
        RateBps::from_minor_units(document.requested_permanent_impact_bps)?,
        RateBps::from_minor_units(document.realized_permanent_impact_bps)?,
        document.remainder_instruction_id.0,
        document.participant_liquidity_input_hash,
        document.market_base_snapshot_hash,
    )
}

fn decode_remainder(document: RemainderDocument) -> Result<RemainderInstructionV1, OrderError> {
    RemainderInstructionV1::new(
        document.remainder_instruction_id,
        document.intent_id,
        Quantity::from_units(non_negative_i64(
            document.remaining_quantity_units,
            "remaining_quantity_units",
        )?)?,
        required_remainder_action(&document.action)?,
        required_projection_reason(&document.reason_code)?,
    )
}

fn decode_tick_command(
    document: TickCommandDocument,
) -> Result<CashTradingTickCommandV1, OrderError> {
    CashTradingTickCommandV1::new(
        document.account_id,
        document.order_id,
        positive(document.expected_order_version, "expected_order_version")?,
        parse_generation(&document.generation_id)?,
        non_negative(document.expected_ledger_version, "expected_ledger_version")?,
        non_negative(document.day_id, "day_id")?,
        non_negative(document.tick, "tick")?,
        required_day_tick_fence(&document.day_tick_fence)?,
        Quantity::from_units(non_negative_i64(
            document.tick_budget_units,
            "tick_budget_units",
        )?)?,
        Quantity::from_units(non_negative_i64(
            document.day_budget_units,
            "day_budget_units",
        )?)?,
        Quantity::from_units(non_negative_i64(document.lot_size_units, "lot_size_units")?)?,
        document.participant_liquidity_input_hash,
        document.market_base_snapshot_hash,
        document.transaction_id,
        document.transaction_idempotency_key,
        document.fill_id,
        non_negative(document.global_sequence_no, "global_sequence_no")?,
    )
}

fn decode_ledger_transaction(
    document: LedgerTransactionDocument,
) -> Result<LedgerTransaction, OrderError> {
    let kind = LedgerTransactionKind::from_persisted_name(&document.kind).ok_or_else(|| {
        error(
            OrderErrorCode::InvalidStatus,
            "unknown ledger transaction kind",
        )
    })?;
    let status = LedgerStatus::from_persisted_name(&document.status).ok_or_else(|| {
        error(
            OrderErrorCode::InvalidStatus,
            "unknown ledger transaction status",
        )
    })?;
    let postings = document
        .postings
        .into_iter()
        .map(decode_posting)
        .collect::<Result<Vec<_>, _>>()?;
    LedgerTransaction::new(
        document.transaction_id,
        document.account_id,
        document.idempotency_key,
        non_negative(document.tick, "tick")?,
        kind,
        status,
        document.source_event_id.0,
        document.source_business_key.0,
        document.termination_batch_identity_hash.0,
        optional_positive_u32(document.settlement_cashflow_version.0)?,
        postings,
    )
    .map_err(|value| {
        error(
            OrderErrorCode::InvalidOrderShape,
            &format!("ledger transaction rejected: {value}"),
        )
    })
}

fn decode_posting(document: PostingDocument) -> Result<LedgerPosting, OrderError> {
    let account = AccountCode::from_persisted_name(&document.account_code).ok_or_else(|| {
        error(
            OrderErrorCode::InvalidIdentifier,
            "unknown ledger account code",
        )
    })?;
    LedgerPosting::new(
        account,
        Money::from_minor_units(document.debit_minor_units),
        Money::from_minor_units(document.credit_minor_units),
        document.instrument_id.0,
        document.quantity_units.0,
        document.termination_batch_identity_hash.0,
        optional_positive_u32(document.settlement_cashflow_version.0)?,
        document.memo_key.0,
    )
    .map_err(|value| {
        error(
            OrderErrorCode::InvalidOrderShape,
            &format!("ledger posting rejected: {value}"),
        )
    })
}

fn decode_lot(document: LotDocument) -> Result<PositionLotV1, OrderError> {
    PositionLotV1::new(
        document.lot_id,
        document.instrument_id,
        positive(document.signed_quantity, "signed_quantity")?,
        non_negative(document.opened_tick, "opened_tick")?,
        Money::from_minor_units(document.cost_per_unit_minor_units),
        document.source_fill_id,
    )
}

fn decode_counters(
    values: Vec<CounterDocument>,
    label: &str,
) -> Result<BTreeMap<String, u64>, OrderError> {
    let mut result = BTreeMap::new();
    for value in values {
        if result
            .insert(value.account_id, positive(value.value, label)?)
            .is_some()
        {
            return Err(error(
                OrderErrorCode::InvalidIdentifier,
                "duplicate counter account",
            ));
        }
    }
    Ok(result)
}

fn parse_generation(value: &str) -> Result<GenerationId, OrderError> {
    GenerationId::parse(value).map_err(|_| {
        error(
            OrderErrorCode::InvalidIdentifier,
            "generation id is invalid",
        )
    })
}

fn non_negative(value: i64, label: &str) -> Result<u64, OrderError> {
    u64::try_from(value).map_err(|_| {
        error(
            OrderErrorCode::InvalidQuantity,
            &format!("{label} must be non-negative"),
        )
    })
}

fn non_negative_i64(value: i64, label: &str) -> Result<i64, OrderError> {
    if value < 0 {
        return Err(error(
            OrderErrorCode::InvalidQuantity,
            &format!("{label} must be non-negative"),
        ));
    }
    Ok(value)
}

fn positive(value: i64, label: &str) -> Result<u64, OrderError> {
    if value <= 0 {
        return Err(error(
            OrderErrorCode::InvalidQuantity,
            &format!("{label} must be positive"),
        ));
    }
    Ok(value as u64)
}

fn optional_positive_u32(value: Option<i32>) -> Result<Option<u32>, OrderError> {
    value
        .map(|current| {
            u32::try_from(current)
                .ok()
                .filter(|converted| *converted > 0)
                .ok_or_else(|| {
                    error(
                        OrderErrorCode::InvalidStatus,
                        "settlement version must be positive",
                    )
                })
        })
        .transpose()
}

fn optional_status(value: RequiredNullable<String>) -> Result<Option<OrderStatus>, OrderError> {
    value.0.map(|current| required_status(&current)).transpose()
}

fn optional_reason(value: RequiredNullable<String>) -> Result<Option<OrderReasonCode>, OrderError> {
    value
        .0
        .map(|current| {
            reason_code(&current)
                .ok_or_else(|| error(OrderErrorCode::InvalidStatus, "unknown order reason code"))
        })
        .transpose()
}

fn required_order_type(value: &str) -> Result<OrderType, OrderError> {
    match value {
        "MARKET" => Ok(OrderType::Market),
        "LIMIT" => Ok(OrderType::Limit),
        "BASIC_STOP" => Ok(OrderType::BasicStop),
        _ => Err(error(OrderErrorCode::InvalidStatus, "unknown order type")),
    }
}

fn required_advanced_kind(value: &str) -> Result<AdvancedOrderKindV1, OrderError> {
    match value {
        "TAKE_PROFIT" => Ok(AdvancedOrderKindV1::TakeProfit),
        "TRAILING_STOP" => Ok(AdvancedOrderKindV1::TrailingStop),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown advanced order kind",
        )),
    }
}

fn required_side(value: &str) -> Result<OrderSide, OrderError> {
    match value {
        "BUY" => Ok(OrderSide::Buy),
        "SELL" => Ok(OrderSide::Sell),
        _ => Err(error(OrderErrorCode::InvalidStatus, "unknown order side")),
    }
}

fn required_fill_policy(value: &str) -> Result<OrderFillPolicy, OrderError> {
    match value {
        "PARTIAL_CANCEL" => Ok(OrderFillPolicy::PartialCancel),
        "REMAINING_ACTIVE" => Ok(OrderFillPolicy::RemainingActive),
        "DAY" => Ok(OrderFillPolicy::Day),
        _ => Err(error(OrderErrorCode::InvalidStatus, "unknown fill policy")),
    }
}

fn required_status(value: &str) -> Result<OrderStatus, OrderError> {
    match value {
        "PENDING_TRIGGER" => Ok(OrderStatus::PendingTrigger),
        "ACTIVE" => Ok(OrderStatus::Active),
        "PARTIALLY_FILLED" => Ok(OrderStatus::PartiallyFilled),
        "PENDING_PROTECTION" => Ok(OrderStatus::PendingProtection),
        "SUSPENDED" => Ok(OrderStatus::Suspended),
        "COMPLETED" => Ok(OrderStatus::Completed),
        "CANCELLED" => Ok(OrderStatus::Cancelled),
        "PARTIALLY_FILLED_CANCELLED" => Ok(OrderStatus::PartiallyFilledCancelled),
        "EXPIRED" => Ok(OrderStatus::Expired),
        "REJECTED" => Ok(OrderStatus::Rejected),
        _ => Err(error(OrderErrorCode::InvalidStatus, "unknown order status")),
    }
}

fn required_time_in_force(value: &str) -> Result<TimeInForce, OrderError> {
    match value {
        "DAY" => Ok(TimeInForce::Day),
        "GTC" => Ok(TimeInForce::Gtc),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown time in force",
        )),
    }
}

fn required_reservation_kind(value: &str) -> Result<ReservationKind, OrderError> {
    match value {
        "OPEN_CASH_BUY" => Ok(ReservationKind::OpenCashBuy),
        "OPEN_MARGIN_LONG" => Ok(ReservationKind::OpenMarginLong),
        "OPEN_SHORT" => Ok(ReservationKind::OpenShort),
        "CLOSE_LONG" => Ok(ReservationKind::CloseLong),
        "CLOSE_SHORT" => Ok(ReservationKind::CloseShort),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown reservation kind",
        )),
    }
}

fn required_reservation_state(value: &str) -> Result<ReservationState, OrderError> {
    match value {
        "HELD" => Ok(ReservationState::Held),
        "CONSUMED" => Ok(ReservationState::Consumed),
        "RELEASED" => Ok(ReservationState::Released),
        "QUARANTINED" => Ok(ReservationState::Quarantined),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown reservation state",
        )),
    }
}

fn reason_code(value: &str) -> Option<OrderReasonCode> {
    Some(match value {
        "ACCEPTED" => OrderReasonCode::Accepted,
        "INVALID_COMMAND" => OrderReasonCode::InvalidCommand,
        "IDEMPOTENCY_CONFLICT" => OrderReasonCode::IdempotencyConflict,
        "ACTIVE_ORDER_LIMIT" => OrderReasonCode::ActiveOrderLimit,
        "INSTRUMENT_NOT_TRADABLE" => OrderReasonCode::InstrumentNotTradable,
        "INSUFFICIENT_CASH" => OrderReasonCode::InsufficientCash,
        "INSUFFICIENT_POSITION" => OrderReasonCode::InsufficientPosition,
        "RESERVATION_REJECTED" => OrderReasonCode::ReservationRejected,
        "INSUFFICIENT_MARGIN" => OrderReasonCode::InsufficientMargin,
        "ACCOUNT_INDEBTED" => OrderReasonCode::AccountIndebted,
        "STALE_VERSION" => OrderReasonCode::StaleVersion,
        "ORDER_NOT_FOUND" => OrderReasonCode::OrderNotFound,
        "TERMINAL_ORDER" => OrderReasonCode::TerminalOrder,
        "PENDING_TRIGGER" => OrderReasonCode::PendingTrigger,
        "PENDING_PROTECTION" => OrderReasonCode::PendingProtection,
        "LIQUIDITY_STALL" => OrderReasonCode::LiquidityStall,
        "USER_CANCELLED" => OrderReasonCode::UserCancelled,
        "DAY_EXPIRED" => OrderReasonCode::DayExpired,
        "GTD_EXPIRED" => OrderReasonCode::GtdExpired,
        "TAKE_PROFIT_TRIGGERED" => OrderReasonCode::TakeProfitTriggered,
        "BASIC_STOP_TRIGGERED" => OrderReasonCode::BasicStopTriggered,
        "TRAILING_STOP_TRIGGERED" => OrderReasonCode::TrailingStopTriggered,
        "TRAILING_REFERENCE_UPDATED" => OrderReasonCode::TrailingReferenceUpdated,
        "OCO_SIBLING_TRIGGERED" => OrderReasonCode::OcoSiblingTriggered,
        "OCO_SIBLING_CANCELLED" => OrderReasonCode::OcoSiblingCancelled,
        "OCO_SIBLING_EXPIRED" => OrderReasonCode::OcoSiblingExpired,
        "OCO_SIBLING_FILLED" => OrderReasonCode::OcoSiblingFilled,
        "TIME_REGRESSION" => OrderReasonCode::TimeRegression,
        "OBSERVATION_REGRESSION" => OrderReasonCode::ObservationRegression,
        "OBSERVATION_CONFLICT" => OrderReasonCode::ObservationConflict,
        "SCHEDULER_STREAM_MISMATCH" => OrderReasonCode::SchedulerStreamMismatch,
        "DAY_BOUNDARY_CONFLICT" => OrderReasonCode::DayBoundaryConflict,
        "INSTRUMENT_SUSPENDED" => OrderReasonCode::InstrumentSuspended,
        "INSTRUMENT_DELISTED" => OrderReasonCode::InstrumentDelisted,
        "COMPLETED" => OrderReasonCode::Completed,
        "PARTIAL_CANCEL" => OrderReasonCode::PartialCancel,
        "FILL_REJECTED" => OrderReasonCode::FillRejected,
        "LEDGER_REJECTED" => OrderReasonCode::LedgerRejected,
        "FILL_REPLAYED" => OrderReasonCode::FillReplayed,
        "RECOVERY_REQUIRED" => OrderReasonCode::RecoveryRequired,
        _ => return None,
    })
}

fn required_day_tick_fence(value: &str) -> Result<ExecutionDayTickFenceV1, OrderError> {
    match value {
        "WITHIN_DAY" => Ok(ExecutionDayTickFenceV1::WithinDay),
        "FINAL_TICK_OF_DAY" => Ok(ExecutionDayTickFenceV1::FinalTickOfDay),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown day-tick fence",
        )),
    }
}

fn required_remainder_action(value: &str) -> Result<RemainderAction, OrderError> {
    match value {
        "CANCEL_REMAINDER" => Ok(RemainderAction::CancelRemainder),
        "REMAIN_ACTIVE" => Ok(RemainderAction::RemainActive),
        "EXPIRE" => Ok(RemainderAction::Expire),
        "WAIT" => Ok(RemainderAction::Wait),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown remainder action",
        )),
    }
}

fn required_projection_reason(value: &str) -> Result<ExecutionProjectionReasonCode, OrderError> {
    match value {
        "FILLED" => Ok(ExecutionProjectionReasonCode::Filled),
        "LIQUIDITY_STALL" => Ok(ExecutionProjectionReasonCode::LiquidityStall),
        "PENDING_TRIGGER" => Ok(ExecutionProjectionReasonCode::PendingTrigger),
        "PENDING_PROTECTION" => Ok(ExecutionProjectionReasonCode::PendingProtection),
        "REMAINDER_ACTIVE" => Ok(ExecutionProjectionReasonCode::RemainderActive),
        "REMAINDER_CANCELLED" => Ok(ExecutionProjectionReasonCode::RemainderCancelled),
        "DAY_EXPIRED" => Ok(ExecutionProjectionReasonCode::DayExpired),
        _ => Err(error(
            OrderErrorCode::InvalidStatus,
            "unknown execution projection reason",
        )),
    }
}

#[derive(Clone, Debug, Serialize)]
struct RequiredNullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for RequiredNullable<T>
where
    T: Deserialize<'de>,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    orders: Vec<OrderDocument>,
    reservations: Vec<ReservationDocument>,
    events: Vec<EventBucketDocument>,
    submissions: Vec<SubmissionDocument>,
    fills: Vec<FillDocument>,
    observation_keys: Vec<String>,
    next_order_numbers: Vec<CounterDocument>,
    next_sequences: Vec<CounterDocument>,
    next_global_sequence: i64,
    #[serde(default)]
    advanced_clock_moment: Option<i64>,
    #[serde(default)]
    advanced_scheduler_state: Option<AdvancedSchedulerStateDocument>,
    state_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedSchedulerStateDocument {
    last_observation_sequence: i64,
    last_observation_moment: i64,
    last_observation_hash: RequiredNullable<String>,
    streams: Vec<AdvancedSchedulerStreamDocument>,
    boundaries: Vec<AdvancedSchedulerBoundaryDocument>,
    last_tick: RequiredNullable<AdvancedSchedulerTickDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedSchedulerStreamDocument {
    account_id: String,
    instrument_id: String,
    last_sequence: i64,
    last_day_id: i64,
    last_tick: i64,
    last_moment: i64,
    last_observation_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedSchedulerBoundaryDocument {
    account_id: String,
    last_day_id: i64,
    last_moment: i64,
    idempotency_key: String,
    input_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedSchedulerTickDocument {
    idempotency_key: String,
    input_hash: String,
    last_sequence: i64,
    last_moment: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CounterDocument {
    account_id: String,
    value: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct OrderDocument {
    account_id: String,
    generation_id: String,
    order_id: String,
    instrument_id: String,
    order_type: String,
    side: String,
    requested_quantity_units: i64,
    remaining_quantity_units: i64,
    limit_price_raw: RequiredNullable<i64>,
    trigger_price_raw: RequiredNullable<i64>,
    protection_bps: RequiredNullable<i64>,
    time_in_force: String,
    status: String,
    reservation_id: RequiredNullable<String>,
    fill_policy: String,
    version: i64,
    idempotency_key: String,
    created_moment: i64,
    sequence_no: i64,
    global_sequence_no: i64,
    reason_code: RequiredNullable<String>,
    #[serde(default)]
    advanced_terms: Option<AdvancedTermsDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ReservationDocument {
    reservation_id: String,
    account_id: String,
    generation_id: String,
    order_id: String,
    instrument_id: String,
    kind: String,
    reserved_quantity_units: i64,
    reference_price_raw: i64,
    margin_amount_minor_units: i64,
    fee_buffer_minor_units: i64,
    impact_buffer_minor_units: i64,
    cash_buffer_minor_units: i64,
    #[serde(default)]
    margin_leverage_half_units: Option<i64>,
    risk_policy_id: String,
    risk_policy_hash: String,
    reservation_version: i64,
    created_moment: i64,
    state: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct EventBucketDocument {
    account_id: String,
    order_id: String,
    events: Vec<EventDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct EventDocument {
    event_id: String,
    order_id: String,
    event_sequence: i64,
    from_status: RequiredNullable<String>,
    to_status: String,
    tick: i64,
    attempt_id: RequiredNullable<String>,
    reservation_delta_minor_units: i64,
    trade_id: RequiredNullable<String>,
    reason_code: RequiredNullable<String>,
    correlation_id: String,
    snapshot_hash: RequiredNullable<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SubmissionDocument {
    account_id: String,
    order_id: String,
    command: SubmissionCommandDocument,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SubmissionCommandDocument {
    account_id: String,
    instrument_id: String,
    order_type: String,
    side: String,
    requested_quantity_units: i64,
    limit_price_raw: RequiredNullable<i64>,
    trigger_price_raw: RequiredNullable<i64>,
    protection_bps: RequiredNullable<i64>,
    time_in_force: String,
    generation_id: String,
    idempotency_key: String,
    created_moment: i64,
    global_sequence_no: i64,
    #[serde(default)]
    margin_leverage_half_units: Option<i64>,
    #[serde(default)]
    advanced_spec: Option<AdvancedSpecDocument>,
    #[serde(default)]
    fill_policy: Option<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedTermsDocument {
    spec: AdvancedSpecDocument,
    state: AdvancedStateDocument,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedSpecDocument {
    kind: RequiredNullable<String>,
    expires_at_moment: RequiredNullable<i64>,
    oco_group_id: RequiredNullable<String>,
    trailing: RequiredNullable<TrailingDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TrailingDocument {
    activation_price_raw: i64,
    trailing_distance_bps: i64,
    minimum_step_bps: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdvancedStateDocument {
    trailing_extreme_price_raw: RequiredNullable<i64>,
    trigger_lock: RequiredNullable<TriggerLockDocument>,
    last_moment: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TriggerLockDocument {
    trigger_moment: i64,
    trigger_price_raw: i64,
    snapshot_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct FillDocument {
    command: FillCommandDocument,
    tick_command: RequiredNullable<TickCommandDocument>,
    transaction: LedgerTransactionDocument,
    resulting_order_version: i64,
    resulting_order_status: String,
    resulting_lot_version: i64,
    resulting_lots: Vec<LotDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct FillCommandDocument {
    account_id: String,
    order_id: String,
    expected_order_version: i64,
    generation_id: String,
    expected_ledger_version: i64,
    proposal: ProposalDocument,
    transaction_tick: i64,
    transaction_id: String,
    transaction_idempotency_key: String,
    fill_id: String,
    risk_policy_id: String,
    risk_policy_hash: String,
    execution_snapshot_hash: String,
    expire_remainder: bool,
    remainder_instruction: RequiredNullable<RemainderDocument>,
    global_sequence_no: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ProposalDocument {
    proposal_id: String,
    intent_id: String,
    generation_id: String,
    tick: i64,
    executable_quantity_units: i64,
    reference_price_raw: i64,
    fill_price_raw: i64,
    temporary_impact_bps: i64,
    requested_permanent_impact_bps: i64,
    realized_permanent_impact_bps: i64,
    remainder_instruction_id: RequiredNullable<String>,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct RemainderDocument {
    remainder_instruction_id: String,
    intent_id: String,
    remaining_quantity_units: i64,
    action: String,
    reason_code: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TickCommandDocument {
    account_id: String,
    order_id: String,
    expected_order_version: i64,
    generation_id: String,
    expected_ledger_version: i64,
    day_id: i64,
    tick: i64,
    day_tick_fence: String,
    tick_budget_units: i64,
    day_budget_units: i64,
    lot_size_units: i64,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    transaction_id: String,
    transaction_idempotency_key: String,
    fill_id: String,
    global_sequence_no: i64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LedgerTransactionDocument {
    transaction_id: String,
    account_id: String,
    idempotency_key: String,
    tick: i64,
    kind: String,
    status: String,
    source_event_id: RequiredNullable<String>,
    source_business_key: RequiredNullable<String>,
    termination_batch_identity_hash: RequiredNullable<String>,
    settlement_cashflow_version: RequiredNullable<i32>,
    postings: Vec<PostingDocument>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PostingDocument {
    account_code: String,
    debit_minor_units: i64,
    credit_minor_units: i64,
    instrument_id: RequiredNullable<String>,
    quantity_units: RequiredNullable<i64>,
    termination_batch_identity_hash: RequiredNullable<String>,
    settlement_cashflow_version: RequiredNullable<i32>,
    memo_key: RequiredNullable<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LotDocument {
    lot_id: String,
    instrument_id: String,
    signed_quantity: i64,
    opened_tick: i64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}
