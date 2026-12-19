//! 订单策略、生命周期、预占、成交证据和快照的跨语言共享 fixture 测试。
//!
//! 覆盖真实活动订单与成交快照恢复、提交/撤单/观察重放、版本和全局序列推进、可见观察键绑定，
//! 以及规范 JSON 和非规范/篡改快照拒绝。失败恢复不得暴露部分索引。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use std::collections::{BTreeMap, BTreeSet};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_orders::{
    decode_order_snapshot, encode_order_snapshot, CashFillExecutionCommandV1,
    CashTradingTickCommandV1, ExecutionDayTickFenceV1, FillProposalV1, InMemoryOrderOwner,
    ObservationKeyV1, OrderCancelCommandV1, OrderCommandStatus, OrderErrorCode, OrderEventBucketV1,
    OrderEventV1, OrderFillPolicy, OrderObservationCommandV1, OrderReasonCode,
    OrderReservationPolicyV1, OrderSide, OrderStatus, OrderSubmissionCommandV1, OrderType, OrderV2,
    PositionLotV1, ReservationKind, ReservationState, ReservationV1, RuntimeCashOrderSnapshotV1,
    RuntimeOrderFillEvidenceV1, RuntimeOrderSubmissionEvidenceV1, TimeInForce,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps};

const FIXTURE: &str = include_str!("../../../fixtures/order/order-v1.properties");
const SNAPSHOT_JSON: &str = include_str!("../../../fixtures/order/order-snapshot-v1.json");
const FILLED_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-snapshot-v1.json");
const RESTORE_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/order-restore-snapshot-v1.json");
const CANCEL_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/order-cancel-snapshot-v1.json");
const OBSERVE_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/order-observe-snapshot-v1.json");
const FILL_RESTORE_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const MARGIN_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/order/margin-order-snapshot-v2.json");

fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
    FIXTURE
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}

fn number<T: std::str::FromStr>(key: &str) -> Result<T, Box<dyn std::error::Error>>
where
    T::Err: std::error::Error + 'static,
{
    Ok(value(key)?.parse()?)
}

#[test]
fn shared_policy_order_and_reservation_values_match_java() -> Result<(), Box<dyn std::error::Error>>
{
    let generation = GenerationId::parse(value("generation")?)?;
    let policy = OrderReservationPolicyV1::new(
        value("policyId")?.to_owned(),
        RateBps::from_minor_units(number("priceBufferBpsMinor")?)?,
        RateBps::from_minor_units(number("impactBufferBpsMinor")?)?,
        RateBps::from_minor_units(number("feeRateBpsMinor")?)?,
        Money::from_minor_units(number("minimumFeeMinor")?),
    )?;
    assert_eq!(policy.policy_hash(), value("expectedPolicyHash")?);
    let non_zero_policy = OrderReservationPolicyV1::new(
        value("policyId")?.to_owned(),
        RateBps::from_minor_units(number("nonZeroPriceBufferBpsMinor")?)?,
        RateBps::from_minor_units(number("nonZeroImpactBufferBpsMinor")?)?,
        RateBps::from_minor_units(number("nonZeroFeeRateBpsMinor")?)?,
        Money::from_minor_units(number("nonZeroMinimumFeeMinor")?),
    )?;
    assert_eq!(
        non_zero_policy.policy_hash(),
        value("expectedNonZeroPolicyHash")?
    );

    let order = OrderV2::new(
        value("accountId")?.to_owned(),
        generation,
        value("orderId")?.to_owned(),
        value("instrumentId")?.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(number("requestedQuantity")?)?,
        Quantity::from_units(number("remainingQuantity")?)?,
        None,
        None,
        None,
        TimeInForce::Day,
        OrderStatus::Active,
        Some(value("reservationId")?.to_owned()),
        OrderFillPolicy::PartialCancel,
        number("version")?,
        value("idempotencyKey")?.to_owned(),
        number("createdMoment")?,
        number("sequenceNo")?,
        number("globalSequenceNo")?,
        Some(OrderReasonCode::Accepted),
    )?;
    let observed = order.observe(OrderReasonCode::LiquidityStall)?;
    assert_eq!(observed.version(), order.version() + 1);
    let partial = observed.transition(
        Quantity::from_units(1)?,
        OrderStatus::PartiallyFilled,
        order.reservation_id().map(str::to_owned),
        Some(OrderReasonCode::Accepted),
    )?;
    let completed = partial.transition(
        Quantity::from_units(0)?,
        OrderStatus::Completed,
        None,
        Some(OrderReasonCode::Completed),
    )?;
    assert_eq!(completed.version(), order.version() + 3);
    assert_eq!(
        completed
            .transition(Quantity::from_units(0)?, OrderStatus::Cancelled, None, None)
            .map_err(|error| error.code()),
        Err(OrderErrorCode::TerminalOrder)
    );

    let reservation = ReservationV1::new(
        value("reservationId")?.to_owned(),
        value("accountId")?.to_owned(),
        generation,
        value("orderId")?.to_owned(),
        value("instrumentId")?.to_owned(),
        ReservationKind::OpenCashBuy,
        Quantity::from_units(number("reservationQuantity")?)?,
        Price::from_raw(number("referencePriceRaw")?)?,
        Money::from_minor_units(number("marginMinor")?),
        Money::from_minor_units(number("feeBufferMinor")?),
        Money::from_minor_units(number("impactBufferMinor")?),
        Money::from_minor_units(number("cashBufferMinor")?),
        policy.policy_id().to_owned(),
        policy.policy_hash().to_owned(),
        number("version")?,
        number("createdMoment")?,
        ReservationState::Held,
    )?;
    assert_eq!(
        reservation.total_cash_reservation()?,
        Money::from_minor_units(number("expectedReservationTotalMinor")?)
    );
    let released = reservation.with_state(ReservationState::Released)?;
    assert_eq!(
        released.reservation_version(),
        reservation.reservation_version() + 1
    );

    let command = OrderSubmissionCommandV1::new(
        value("accountId")?.to_owned(),
        value("instrumentId")?.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(number("requestedQuantity")?)?,
        None,
        None,
        None,
        TimeInForce::Day,
        generation,
        value("idempotencyKey")?.to_owned(),
        number("createdMoment")?,
        number("globalSequenceNo")?,
    )?;
    let event = OrderEventV1::new(
        value("eventId")?.to_owned(),
        value("orderId")?.to_owned(),
        number("eventSequence")?,
        None,
        OrderStatus::Active,
        number("createdMoment")?,
        Some(value("attemptId")?.to_owned()),
        Money::from_minor_units(number("reservationDeltaMinor")?),
        None,
        Some(OrderReasonCode::Accepted),
        value("correlationId")?.to_owned(),
        Some(value("snapshotHash")?.to_owned()),
    )?;
    let bucket = OrderEventBucketV1::new(
        value("accountId")?.to_owned(),
        value("orderId")?.to_owned(),
        vec![event],
    )?;
    let submission = RuntimeOrderSubmissionEvidenceV1::new(
        command.clone(),
        value("accountId")?.to_owned(),
        value("orderId")?.to_owned(),
    )?;
    let mut observation_keys = BTreeSet::new();
    observation_keys.insert(value("observationKey")?.to_owned());
    let mut counters = BTreeMap::new();
    counters.insert(value("accountId")?.to_owned(), number("nextCounter")?);
    let snapshot = RuntimeCashOrderSnapshotV1::new(
        vec![order.clone()],
        vec![reservation.clone()],
        vec![bucket],
        vec![submission],
        Vec::new(),
        observation_keys,
        counters.clone(),
        counters,
        number("nextGlobalSequence")?,
    )?;
    assert_eq!(snapshot.state_hash(), value("expectedSnapshotHash")?);
    assert_eq!(
        encode_order_snapshot(&snapshot)?,
        SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        decode_order_snapshot(SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?,
        snapshot
    );

    let zero_rate = RateBps::from_minor_units(0)?;
    let completed_order = OrderV2::new(
        value("accountId")?.to_owned(),
        generation,
        value("orderId")?.to_owned(),
        value("instrumentId")?.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(number("requestedQuantity")?)?,
        Quantity::from_units(0)?,
        None,
        None,
        None,
        TimeInForce::Day,
        OrderStatus::Completed,
        Some(value("reservationId")?.to_owned()),
        OrderFillPolicy::PartialCancel,
        2,
        value("idempotencyKey")?.to_owned(),
        number("createdMoment")?,
        number("sequenceNo")?,
        number("globalSequenceNo")?,
        Some(OrderReasonCode::Completed),
    )?;
    let consumed_reservation = ReservationV1::new(
        value("reservationId")?.to_owned(),
        value("accountId")?.to_owned(),
        generation,
        value("orderId")?.to_owned(),
        value("instrumentId")?.to_owned(),
        ReservationKind::OpenCashBuy,
        Quantity::from_units(number("reservationQuantity")?)?,
        Price::from_raw(number("referencePriceRaw")?)?,
        Money::from_minor_units(number("marginMinor")?),
        Money::from_minor_units(number("feeBufferMinor")?),
        Money::from_minor_units(number("impactBufferMinor")?),
        Money::from_minor_units(number("cashBufferMinor")?),
        policy.policy_id().to_owned(),
        policy.policy_hash().to_owned(),
        2,
        number("createdMoment")?,
        ReservationState::Consumed,
    )?;
    let participant_hash = "b".repeat(64);
    let market_hash = "c".repeat(64);
    let execution_hash = "d".repeat(64);
    let accepted_event = OrderEventV1::new(
        value("eventId")?.to_owned(),
        value("orderId")?.to_owned(),
        1,
        None,
        OrderStatus::Active,
        number("createdMoment")?,
        Some(value("attemptId")?.to_owned()),
        Money::from_minor_units(number("reservationDeltaMinor")?),
        None,
        Some(OrderReasonCode::Accepted),
        value("correlationId")?.to_owned(),
        Some(value("snapshotHash")?.to_owned()),
    )?;
    let completed_event = OrderEventV1::new(
        "event-2".to_owned(),
        value("orderId")?.to_owned(),
        2,
        Some(OrderStatus::Active),
        OrderStatus::Completed,
        2,
        Some("attempt-2".to_owned()),
        Money::zero(),
        Some("fill-1".to_owned()),
        Some(OrderReasonCode::Completed),
        value("correlationId")?.to_owned(),
        Some(execution_hash.clone()),
    )?;
    let proposal = FillProposalV1::new(
        "proposal-1".to_owned(),
        "intent-1".to_owned(),
        generation,
        2,
        Quantity::from_units(number("requestedQuantity")?)?,
        Price::from_raw(number("referencePriceRaw")?)?,
        Price::from_raw(number("referencePriceRaw")?)?,
        zero_rate,
        zero_rate,
        zero_rate,
        None,
        participant_hash.clone(),
        market_hash.clone(),
    )?;
    let fill_command = CashFillExecutionCommandV1::new(
        value("accountId")?.to_owned(),
        value("orderId")?.to_owned(),
        1,
        generation,
        0,
        proposal,
        2,
        "tx-fill-1".to_owned(),
        "idem-tx-fill-1".to_owned(),
        "fill-1".to_owned(),
        policy.policy_id().to_owned(),
        policy.policy_hash().to_owned(),
        execution_hash.clone(),
        false,
        None,
        2,
    )?;
    let tick_command = CashTradingTickCommandV1::new(
        value("accountId")?.to_owned(),
        value("orderId")?.to_owned(),
        1,
        generation,
        0,
        1,
        2,
        ExecutionDayTickFenceV1::WithinDay,
        Quantity::from_units(10)?,
        Quantity::from_units(10)?,
        Quantity::from_units(1)?,
        participant_hash,
        market_hash,
        "tx-fill-1".to_owned(),
        "idem-tx-fill-1".to_owned(),
        "fill-1".to_owned(),
        2,
    )?;
    let transaction = LedgerTransaction::new(
        "tx-fill-1".to_owned(),
        value("accountId")?.to_owned(),
        "idem-tx-fill-1".to_owned(),
        2,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some("event-2".to_owned()),
        Some("cash-order/fill-1".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::credit_posting(
                AccountCode::ExternalFleet,
                Money::from_minor_units(number("marginMinor")?),
            )?,
            LedgerPosting::debit_posting(
                AccountCode::CashFree,
                Money::from_minor_units(number("marginMinor")?),
            )?,
        ],
    )?;
    let lot = PositionLotV1::new(
        "lot-1".to_owned(),
        value("instrumentId")?.to_owned(),
        number("reservationQuantity")?,
        2,
        Money::from_minor_units(number("referencePriceRaw")?),
        "fill-1".to_owned(),
    )?;
    let fill = RuntimeOrderFillEvidenceV1::new(
        fill_command,
        Some(tick_command),
        transaction,
        2,
        OrderStatus::Completed,
        1,
        vec![lot],
    )?;
    let mut filled_observations = BTreeSet::new();
    filled_observations.insert(value("observationKey")?.to_owned());
    let mut filled_counters = BTreeMap::new();
    filled_counters.insert(value("accountId")?.to_owned(), number("nextCounter")?);
    let filled_snapshot = RuntimeCashOrderSnapshotV1::new(
        vec![completed_order],
        vec![consumed_reservation],
        vec![OrderEventBucketV1::new(
            value("accountId")?.to_owned(),
            value("orderId")?.to_owned(),
            vec![accepted_event, completed_event],
        )?],
        vec![RuntimeOrderSubmissionEvidenceV1::new(
            command,
            value("accountId")?.to_owned(),
            value("orderId")?.to_owned(),
        )?],
        vec![fill],
        filled_observations,
        filled_counters.clone(),
        filled_counters,
        number("nextGlobalSequence")?,
    )?;
    assert_eq!(
        filled_snapshot.state_hash(),
        value("expectedFillSnapshotHash")?
    );
    assert_eq!(
        encode_order_snapshot(&filled_snapshot)?,
        FILLED_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        decode_order_snapshot(FILLED_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?,
        filled_snapshot
    );
    Ok(())
}

#[test]
fn order_codec_rejects_tampered_or_noncanonical_documents() {
    let source = SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
    let hash = "5a7f96abe0c438ac0eccbffee5c1e54741afe6d9b3fe698912b36285546d81f7";
    assert!(decode_order_snapshot(&source.replace(hash, &"0".repeat(64))).is_err());
    assert!(decode_order_snapshot(&source.replacen('{', "{ ", 1)).is_err());
    assert!(decode_order_snapshot(&source.replacen(
        "\"schema_version\":1",
        "\"schema_version\":1,\"unexpected\":0",
        1
    ))
    .is_err());
    assert!(decode_order_snapshot(&source.replacen(
        "\"schema_version\":1",
        "\"schema_version\":1,\"schema_version\":1",
        1
    ))
    .is_err());
    assert!(decode_order_snapshot(&source.replacen("\"limit_price_raw\":null,", "", 1)).is_err());
}

#[test]
fn real_active_order_snapshot_restores_core_indexes() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())?;
    assert_eq!(owner.capture_snapshot(), snapshot);
    let order = owner
        .order("acct-cash-1", "ord-acct-cash-1-1")
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing order"))?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(order.remaining_quantity().units(), 2);
    assert_eq!(owner.events("acct-cash-1", order.order_id()).len(), 1);
    assert!(owner.submission("acct-cash-1", "restore-1").is_some());
    Ok(())
}

#[test]
fn real_fill_snapshot_restores_order_reservation_and_lot_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot =
        decode_order_snapshot(FILL_RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())?;
    let order = owner
        .order("acct-cash-1", "ord-acct-cash-1-1")
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing order"))?;
    assert_eq!(order.status(), OrderStatus::Completed);
    assert_eq!(order.remaining_quantity().units(), 0);
    assert_eq!(
        owner
            .reservation("res-ord-acct-cash-1-1")
            .ok_or_else(|| std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "missing reservation"
            ))?
            .state(),
        ReservationState::Consumed
    );
    let fill = owner
        .fill("acct-cash-1", "tx-idem-fill-restore")
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing fill"))?;
    assert_eq!(fill.resulting_order_status(), OrderStatus::Completed);
    assert_eq!(fill.resulting_lots().len(), 1);
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        FILL_RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );
    Ok(())
}

#[test]
fn real_fill_snapshot_is_reproduced_from_active_base_and_replays(
) -> Result<(), Box<dyn std::error::Error>> {
    let base = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let expected =
        decode_order_snapshot(FILL_RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let fill = expected
        .fills()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing fill"))?;
    let command = fill.command().clone();
    let mut owner = InMemoryOrderOwner::restore_snapshot(base)?;

    let accepted = owner.apply_fill(
        &command,
        fill.tick_command().cloned(),
        fill.transaction().clone(),
        command.expected_ledger_version(),
        fill.resulting_lot_version(),
        fill.resulting_lots().to_vec(),
    )?;
    assert_eq!(accepted.status(), OrderCommandStatus::Updated);
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        FILL_RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );

    let before_replay = owner.capture_snapshot();
    let replay = owner.apply_fill(
        &command,
        fill.tick_command().cloned(),
        fill.transaction().clone(),
        command.expected_ledger_version(),
        fill.resulting_lot_version(),
        fill.resulting_lots().to_vec(),
    )?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before_replay);
    Ok(())
}

#[test]
fn store_restore_rejects_tampered_cross_owner_evidence() -> Result<(), Box<dyn std::error::Error>> {
    let source = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let evidence = source
        .submissions()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing evidence"))?;
    let wrong_submission = RuntimeOrderSubmissionEvidenceV1::new(
        evidence.command().clone(),
        evidence.account_id().to_owned(),
        "ord-acct-cash-1-999".to_owned(),
    )?;
    let snapshot = rebuild_restore_snapshot(
        &source,
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        vec![wrong_submission],
        source.observation_keys().clone(),
        source.next_global_sequence(),
    )?;
    assert!(InMemoryOrderOwner::restore_snapshot(snapshot).is_err());
    Ok(())
}

#[test]
fn store_restore_accepts_visible_observation_key_and_binds_it_to_order(
) -> Result<(), Box<dyn std::error::Error>> {
    let source = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let mut observation_keys = source.observation_keys().clone();
    observation_keys.insert(ObservationKeyV1::encode(
        "acct-cash-1".to_owned(),
        "ord-acct-cash-1-1".to_owned(),
        "attempt%|1".to_owned(),
    )?);
    let snapshot = rebuild_restore_snapshot(
        &source,
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        observation_keys.clone(),
        source.next_global_sequence(),
    )?;
    let owner = InMemoryOrderOwner::restore_snapshot(snapshot)?;
    assert!(owner.capture_snapshot().observation_keys().contains(
        observation_keys
            .iter()
            .find(|key| key.starts_with("obs1|"))
            .ok_or_else(|| std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "missing encoded observation key"
            ))?
    ));

    let mut wrong_keys = BTreeSet::new();
    wrong_keys.insert(ObservationKeyV1::encode(
        "acct-cash-1".to_owned(),
        "ord-acct-cash-1-999".to_owned(),
        "attempt".to_owned(),
    )?);
    let bad_snapshot = rebuild_restore_snapshot(
        &source,
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        wrong_keys,
        source.next_global_sequence(),
    )?;
    assert!(InMemoryOrderOwner::restore_snapshot(bad_snapshot).is_err());
    Ok(())
}

#[test]
fn cancel_releases_reservation_and_advances_global_sequence(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let mut owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())?;
    let generation = GenerationId::parse("0000000001")?;
    let command = OrderCancelCommandV1::new(
        "acct-cash-1".to_owned(),
        "ord-acct-cash-1-1".to_owned(),
        1,
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        1,
        generation,
        "cancel-probe".to_owned(),
        0,
    )?;

    let result = owner.cancel(&command)?;
    assert_eq!(result.status(), OrderCommandStatus::Cancelled);
    let order = owner
        .order("acct-cash-1", "ord-acct-cash-1-1")
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing order"))?;
    assert_eq!(order.status(), OrderStatus::Cancelled);
    let reservation = owner.reservation("res-ord-acct-cash-1-1").ok_or_else(|| {
        std::io::Error::new(std::io::ErrorKind::InvalidData, "missing reservation")
    })?;
    assert_eq!(reservation.state(), ReservationState::Released);
    assert_eq!(owner.events("acct-cash-1", order.order_id()).len(), 2);
    assert_eq!(owner.snapshot().next_global_sequence(), 3);
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        CANCEL_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );

    let stale = OrderCancelCommandV1::new(
        "acct-cash-1".to_owned(),
        "ord-acct-cash-1-1".to_owned(),
        99,
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        2,
        generation,
        "cancel-2".to_owned(),
        0,
    )?;
    let before = owner.capture_snapshot();
    let rejected = owner.cancel(&stale)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Cancelled);
    assert_eq!(owner.capture_snapshot(), before);
    Ok(())
}

#[test]
fn submit_matches_real_java_snapshot_and_replays() -> Result<(), Box<dyn std::error::Error>> {
    let source = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let reservation = source
        .reservations()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing reservation"))?
        .clone();
    let generation = GenerationId::parse("0000000001")?;
    let command = OrderSubmissionCommandV1::new(
        "acct-cash-1".to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(2)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        generation,
        "restore-1".to_owned(),
        0,
        0,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;

    let accepted = owner.submit(&command, &reservation, generation, 20)?;
    assert_eq!(accepted.status(), OrderCommandStatus::Accepted);
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );

    let before_replay = owner.capture_snapshot();
    let replay = owner.submit(&command, &reservation, generation, 20)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before_replay);
    Ok(())
}

#[test]
fn margin_long_reservation_uses_cash_buffers_only_and_snapshot_v2(
) -> Result<(), Box<dyn std::error::Error>> {
    let source = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let cash_reservation = source
        .reservations()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing reservation"))?
        .clone();
    let generation = GenerationId::parse("0000000001")?;
    let margin_reservation = ReservationV1::new(
        cash_reservation.reservation_id().to_owned(),
        cash_reservation.account_id().to_owned(),
        cash_reservation.generation_id(),
        cash_reservation.order_id().to_owned(),
        cash_reservation.instrument_id().to_owned(),
        ReservationKind::OpenMarginLong,
        cash_reservation.reserved_quantity(),
        cash_reservation.reference_price(),
        cash_reservation.margin_amount(),
        cash_reservation.fee_buffer(),
        cash_reservation.impact_buffer(),
        cash_reservation.cash_buffer(),
        cash_reservation.risk_policy_id().to_owned(),
        cash_reservation.risk_policy_hash().to_owned(),
        cash_reservation.reservation_version(),
        cash_reservation.created_moment(),
        ReservationState::Held,
    )?;
    assert_eq!(
        margin_reservation.margin_capacity_amount(),
        cash_reservation.margin_amount()
    );
    assert_eq!(
        margin_reservation.total_cash_reservation()?,
        cash_reservation
            .fee_buffer()
            .checked_add(cash_reservation.impact_buffer())?
            .checked_add(cash_reservation.cash_buffer())?
    );
    let command = OrderSubmissionCommandV1::new(
        "acct-cash-1".to_owned(),
        "equity:aaa".to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(2)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        generation,
        "margin-long-1".to_owned(),
        0,
        0,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    assert_eq!(
        owner
            .submit(&command, &margin_reservation, generation, 20)?
            .status(),
        OrderCommandStatus::Rejected
    );
    owner.submit_margin_long(&command, &margin_reservation, generation, 20)?;
    let snapshot = owner.capture_snapshot();
    let encoded = encode_order_snapshot(&snapshot)?;
    assert_eq!(encoded, MARGIN_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']));
    assert_eq!(decode_order_snapshot(&encoded)?, snapshot);
    assert!(decode_order_snapshot(&encoded.replacen(
        "\"canonical_encoding_version\":2",
        "\"canonical_encoding_version\":1",
        1
    ))
    .is_err());
    Ok(())
}

#[test]
fn observe_appends_one_event_and_replays_by_observation_key(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let mut owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())?;
    let generation = GenerationId::parse("0000000001")?;
    let command = OrderObservationCommandV1::new(
        "acct-cash-1".to_owned(),
        "ord-acct-cash-1-1".to_owned(),
        1,
        generation,
        OrderStatus::Active,
        OrderReasonCode::LiquidityStall,
        1,
        "observe-attempt".to_owned(),
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned(),
        0,
    )?;

    let first = owner.observe(&command)?;
    assert_eq!(first.status(), OrderCommandStatus::Updated);
    let order = owner
        .order("acct-cash-1", "ord-acct-cash-1-1")
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing order"))?;
    assert_eq!(order.version(), 2);
    assert_eq!(owner.events("acct-cash-1", order.order_id()).len(), 2);
    assert!(owner
        .snapshot()
        .observation_keys()
        .contains(&ObservationKeyV1::encode(
            "acct-cash-1".to_owned(),
            "ord-acct-cash-1-1".to_owned(),
            "observe-attempt".to_owned(),
        )?));
    assert_eq!(owner.snapshot().next_global_sequence(), 3);
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        OBSERVE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n'])
    );

    let before_replay = owner.capture_snapshot();
    let replay = owner.observe(&command)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before_replay);
    Ok(())
}

#[test]
fn store_restore_rejects_counter_and_event_history_damage() -> Result<(), Box<dyn std::error::Error>>
{
    let source = decode_order_snapshot(RESTORE_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
    let snapshot = rebuild_restore_snapshot(
        &source,
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.observation_keys().clone(),
        1,
    )?;
    assert!(InMemoryOrderOwner::restore_snapshot(snapshot).is_err());

    let bucket = source
        .event_buckets()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing bucket"))?;
    let empty_bucket = OrderEventBucketV1::new(
        bucket.account_id().to_owned(),
        bucket.order_id().to_owned(),
        Vec::new(),
    )?;
    let snapshot = rebuild_restore_snapshot(
        &source,
        source.reservations().to_vec(),
        vec![empty_bucket],
        source.submissions().to_vec(),
        source.observation_keys().clone(),
        source.next_global_sequence(),
    )?;
    assert!(InMemoryOrderOwner::restore_snapshot(snapshot).is_err());

    let released = source
        .reservations()
        .first()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::InvalidData, "missing reservation"))?
        .with_state(ReservationState::Released)?;
    let snapshot = rebuild_restore_snapshot(
        &source,
        vec![released],
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.observation_keys().clone(),
        source.next_global_sequence(),
    )?;
    assert!(InMemoryOrderOwner::restore_snapshot(snapshot).is_err());
    Ok(())
}

fn rebuild_restore_snapshot(
    source: &RuntimeCashOrderSnapshotV1,
    reservations: Vec<ReservationV1>,
    event_buckets: Vec<OrderEventBucketV1>,
    submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
    observation_keys: BTreeSet<String>,
    next_global_sequence: u64,
) -> Result<RuntimeCashOrderSnapshotV1, Box<dyn std::error::Error>> {
    Ok(RuntimeCashOrderSnapshotV1::new(
        source.orders().to_vec(),
        reservations,
        event_buckets,
        submissions,
        Vec::new(),
        observation_keys,
        source.next_order_numbers().clone(),
        source.next_sequences().clone(),
        next_global_sequence,
    )?)
}
