//! 高级订单调度 facade 的 tick、日切、OCO 和恢复测试。

use sxb_orders::{
    decode_order_snapshot, encode_order_snapshot, AdvancedOrderSchedulerV1, AdvancedOrderSpecV1,
    AdvancedSchedulerDayBoundaryCommandV1, AdvancedSchedulerTickCommandV1, InMemoryOrderOwner,
    MarketObservationV1, OrderCancelCommandV1, OrderCommandStatus, OrderReasonCode,
    OrderReservationPolicyV1, OrderSide, OrderStatus, OrderSubmissionCommandV1, OrderType,
    ReservationKind, ReservationV1, ScheduledMarketObservationV1, TimeInForce,
    TrailingStopParametersV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps};

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000001")?)
}

fn policy() -> Result<OrderReservationPolicyV1, Box<dyn std::error::Error>> {
    Ok(OrderReservationPolicyV1::new(
        "scheduler-policy".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )?)
}

fn reservation(
    order_id: &str,
    command: &OrderSubmissionCommandV1,
    kind: ReservationKind,
    reference_price: Price,
) -> Result<ReservationV1, Box<dyn std::error::Error>> {
    let margin = if kind == ReservationKind::CloseShort {
        Money::from_minor_units(100)
    } else {
        Money::zero()
    };
    Ok(ReservationV1::new(
        format!("res-{order_id}"),
        command.account_id().to_owned(),
        command.generation_id(),
        order_id.to_owned(),
        command.instrument_id().to_owned(),
        kind,
        command.requested_quantity(),
        reference_price,
        margin,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        policy()?.policy_id().to_owned(),
        policy()?.policy_hash().to_owned(),
        1,
        command.created_moment(),
        sxb_orders::ReservationState::Held,
    )?)
}

fn advanced_command(
    account_id: &str,
    instrument_id: &str,
    key: &str,
    side: OrderSide,
    spec: AdvancedOrderSpecV1,
    trigger: Price,
    created_moment: u64,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new_with_advanced_spec(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::BasicStop,
        side,
        Quantity::from_units(10)?,
        None,
        Some(trigger),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation()?,
        key.to_owned(),
        created_moment,
        0,
        Some(spec),
    )?)
}

fn market(
    moment: u64,
    bid: i64,
    ask: i64,
    high: i64,
    low: i64,
    hash_byte: char,
) -> Result<MarketObservationV1, Box<dyn std::error::Error>> {
    Ok(MarketObservationV1::new(
        moment,
        Price::from_raw(bid)?,
        Price::from_raw(ask)?,
        Price::from_raw(high)?,
        Price::from_raw(low)?,
        hash_byte.to_string().repeat(64),
    )?)
}

fn scheduled(
    account_id: &str,
    instrument_id: &str,
    sequence: u64,
    day_id: u64,
    tick: u64,
    observation: MarketObservationV1,
) -> Result<ScheduledMarketObservationV1, Box<dyn std::error::Error>> {
    Ok(ScheduledMarketObservationV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        sequence,
        day_id,
        tick,
        observation,
    )?)
}

#[test]
fn scheduler_tick_latches_take_profit_and_replays_exact_input(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-scheduler";
    let instrument = "equity:test";
    let command = advanced_command(
        account,
        instrument,
        "scheduler-tp",
        OrderSide::Sell,
        AdvancedOrderSpecV1::take_profit(None, None)?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let tick = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "scheduler-tick-1".to_owned(),
        vec![scheduled(
            account,
            instrument,
            1,
            1,
            1,
            market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'a')?,
        )?],
    )?;
    let first = scheduler.process_tick(&mut owner, &tick)?;
    assert_eq!(first.status(), OrderCommandStatus::Accepted);
    let order = owner
        .order(account, &order_id)
        .ok_or("missing scheduler take-profit order")?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(
        order.reason_code(),
        Some(OrderReasonCode::TakeProfitTriggered)
    );
    let state = owner
        .snapshot()
        .advanced_scheduler_state()
        .ok_or("missing scheduler state")?;
    assert_eq!(state.last_observation_sequence(), 1);
    assert_eq!(state.streams().len(), 1);

    let before = owner.capture_snapshot();
    let replay = scheduler.process_tick(&mut owner, &tick)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before);

    let conflict = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "scheduler-tick-1".to_owned(),
        vec![scheduled(
            account,
            instrument,
            1,
            1,
            1,
            market(3, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'b')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &conflict)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::IdempotencyConflict)
    );
    Ok(())
}

#[test]
fn scheduler_trailing_cursor_recovers_and_continues() -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-trailing";
    let instrument = "equity:test";
    let parameters = TrailingStopParametersV1::new(
        Price::from_raw(1_000_000)?,
        RateBps::from_minor_units(10_000_000)?,
        RateBps::from_minor_units(1_000_000)?,
    )?;
    let command = advanced_command(
        account,
        instrument,
        "scheduler-trailing",
        OrderSide::Sell,
        AdvancedOrderSpecV1::trailing_stop(parameters, None, None)?,
        Price::from_raw(1_000_000)?,
        1,
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_000_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let first = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "trailing-tick-1".to_owned(),
        vec![scheduled(
            account,
            instrument,
            1,
            1,
            1,
            market(2, 1_050_000, 1_070_000, 1_100_000, 950_000, 'c')?,
        )?],
    )?;
    scheduler.process_tick(&mut owner, &first)?;
    let encoded = encode_order_snapshot(&owner.capture_snapshot())?;
    assert!(encoded.contains("\"advanced_scheduler_state\""));
    assert!(decode_order_snapshot(&encoded.replacen(
        "\"last_observation_sequence\":1",
        "\"last_observation_sequence\":2",
        1
    ))
    .is_err());
    let mut restored = InMemoryOrderOwner::restore_snapshot(decode_order_snapshot(&encoded)?)?;
    assert_eq!(
        restored
            .snapshot()
            .advanced_scheduler_state()
            .ok_or("missing restored scheduler state")?
            .last_observation_sequence(),
        1
    );
    let second = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "trailing-tick-2".to_owned(),
        vec![scheduled(
            account,
            instrument,
            2,
            1,
            2,
            market(3, 1_080_000, 1_090_000, 1_200_000, 1_050_000, 'd')?,
        )?],
    )?;
    scheduler.process_tick(&mut restored, &second)?;
    let order = restored
        .order(account, &order_id)
        .ok_or("missing restored trailing order")?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(
        order.trailing_extreme_price().map(Price::raw),
        Some(1_200_000)
    );
    assert_eq!(
        order.reason_code(),
        Some(OrderReasonCode::TrailingStopTriggered)
    );
    Ok(())
}

#[test]
fn scheduler_buy_trailing_tracks_low_and_rebound() -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-buy-trailing";
    let instrument = "equity:test";
    let parameters = TrailingStopParametersV1::new(
        Price::from_raw(1_000_000)?,
        RateBps::from_minor_units(10_000_000)?,
        RateBps::from_minor_units(1_000_000)?,
    )?;
    let command = advanced_command(
        account,
        instrument,
        "scheduler-buy-trailing",
        OrderSide::Buy,
        AdvancedOrderSpecV1::trailing_stop(parameters, None, None)?,
        Price::from_raw(1_000_000)?,
        1,
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseShort,
        Price::from_raw(1_000_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit_close_short(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    for (sequence, moment, bid, ask, high, low, hash) in [
        (1, 2, 900_000, 920_000, 950_000, 900_000, '1'),
        (2, 3, 880_000, 885_000, 900_000, 850_000, '2'),
        (3, 4, 930_000, 940_000, 950_000, 920_000, '3'),
    ] {
        let tick = AdvancedSchedulerTickCommandV1::new(
            generation()?,
            format!("buy-trailing-tick-{sequence}"),
            vec![scheduled(
                account,
                instrument,
                sequence,
                1,
                sequence,
                market(moment, bid, ask, high, low, hash)?,
            )?],
        )?;
        scheduler.process_tick(&mut owner, &tick)?;
    }
    let order = owner
        .order(account, &order_id)
        .ok_or("missing buy trailing order")?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(
        order.trailing_extreme_price().map(Price::raw),
        Some(850_000)
    );
    Ok(())
}

#[test]
fn scheduler_day_boundary_and_tick_expire_gtd_idempotently(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-gtd";
    let instrument = "equity:test";
    let command = OrderSubmissionCommandV1::new_with_advanced_spec(
        account.to_owned(),
        instrument.to_owned(),
        OrderType::Limit,
        OrderSide::Sell,
        Quantity::from_units(10)?,
        Some(Price::from_raw(1_000_000)?),
        None,
        None,
        TimeInForce::Gtc,
        generation()?,
        "scheduler-gtd".to_owned(),
        1,
        0,
        Some(AdvancedOrderSpecV1::gtd(10)?),
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_000_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let boundary = AdvancedSchedulerDayBoundaryCommandV1::new(
        account.to_owned(),
        generation()?,
        2,
        10,
        "boundary-2".to_owned(),
    )?;
    let first = scheduler.process_day_boundary(&mut owner, &boundary)?;
    assert_eq!(first.status(), OrderCommandStatus::Expired);
    assert_eq!(first.expired_orders().len(), 1);
    assert_eq!(first.released_reservations().len(), 1);
    assert_eq!(
        owner
            .order(account, &order_id)
            .ok_or("missing expired GTD order")?
            .status(),
        OrderStatus::Expired
    );
    let before = owner.capture_snapshot();
    let replay = scheduler.process_day_boundary(&mut owner, &boundary)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before);
    let stable_boundary = encode_order_snapshot(&owner.capture_snapshot())?;
    let conflict = AdvancedSchedulerDayBoundaryCommandV1::new(
        account.to_owned(),
        generation()?,
        2,
        10,
        "boundary-2-other".to_owned(),
    )?;
    let rejected = scheduler.process_day_boundary(&mut owner, &conflict)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::DayBoundaryConflict)
    );
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        stable_boundary
    );

    let tick_gtd = OrderSubmissionCommandV1::new_with_advanced_spec(
        "acct-gtd-tick".to_owned(),
        instrument.to_owned(),
        OrderType::Limit,
        OrderSide::Sell,
        Quantity::from_units(5)?,
        Some(Price::from_raw(1_000_000)?),
        None,
        None,
        TimeInForce::Gtc,
        generation()?,
        "scheduler-gtd-tick".to_owned(),
        21,
        0,
        Some(AdvancedOrderSpecV1::gtd(30)?),
    )?;
    let tick_order_id = "ord-acct-gtd-tick-1";
    let tick_held = reservation(
        tick_order_id,
        &tick_gtd,
        ReservationKind::CloseLong,
        Price::from_raw(1_000_000)?,
    )?;
    owner.submit(&tick_gtd, &tick_held, generation()?, 20)?;
    let tick = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "gtd-expiry-tick".to_owned(),
        vec![scheduled(
            "acct-gtd-tick",
            instrument,
            1,
            3,
            1,
            market(30, 1_000_000, 1_001_000, 1_002_000, 999_000, 'e')?,
        )?],
    )?;
    let tick_result = scheduler.process_tick(&mut owner, &tick)?;
    assert_eq!(tick_result.expired_orders().len(), 1);
    assert_eq!(
        owner
            .order("acct-gtd-tick", tick_order_id)
            .ok_or("missing tick-expired GTD order")?
            .status(),
        OrderStatus::Expired
    );
    Ok(())
}

#[test]
fn scheduler_rejects_regression_conflict_and_stream_mismatch(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-sequence";
    let instrument = "equity:test";
    let command = advanced_command(
        account,
        instrument,
        "sequence-tp",
        OrderSide::Sell,
        AdvancedOrderSpecV1::take_profit(None, None)?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let first = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-2".to_owned(),
        vec![scheduled(
            account,
            instrument,
            2,
            1,
            2,
            market(3, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'f')?,
        )?],
    )?;
    scheduler.process_tick(&mut owner, &first)?;
    let stable = encode_order_snapshot(&owner.capture_snapshot())?;

    let regression = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-1".to_owned(),
        vec![scheduled(
            account,
            instrument,
            1,
            1,
            1,
            market(2, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'a')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &regression)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::ObservationRegression)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let conflict = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-conflict".to_owned(),
        vec![scheduled(
            account,
            instrument,
            2,
            1,
            2,
            market(3, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'b')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &conflict)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::ObservationConflict)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let mismatch = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-mismatch".to_owned(),
        vec![scheduled(
            "acct-wrong",
            instrument,
            3,
            1,
            3,
            market(4, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'c')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &mismatch)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::SchedulerStreamMismatch)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let wrong_instrument = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-wrong-instrument".to_owned(),
        vec![scheduled(
            account,
            "equity:other",
            3,
            1,
            3,
            market(4, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'd')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &wrong_instrument)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::SchedulerStreamMismatch)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let batch_regression = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-batch-regression".to_owned(),
        vec![
            scheduled(
                account,
                instrument,
                3,
                1,
                3,
                market(4, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'e')?,
            )?,
            scheduled(
                account,
                instrument,
                4,
                1,
                2,
                market(5, 1_100_000, 1_101_000, 1_102_000, 1_099_000, 'f')?,
            )?,
        ],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &batch_regression)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::TimeRegression)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let time_regression = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "sequence-tick-time".to_owned(),
        vec![scheduled(
            "acct-sequence",
            instrument,
            3,
            1,
            3,
            market(2, 1_100_000, 1_101_000, 1_102_000, 1_099_000, '1')?,
        )?],
    )?;
    let rejected = scheduler.process_tick(&mut owner, &time_regression)?;
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::TimeRegression)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let expiry_regression = sxb_orders::AdvancedOrderExpiryCommandV1::new(
        account.to_owned(),
        generation()?,
        2,
        "direct-expiry-regression".to_owned(),
        0,
    )?;
    let expiry_rejected = owner.expire_due_advanced_orders(&expiry_regression)?;
    assert_eq!(
        expiry_rejected.reason_code(),
        Some(OrderReasonCode::TimeRegression)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);

    let stale_observation = sxb_orders::AdvancedOrderMarketCommandV1::new(
        account.to_owned(),
        order_id,
        99,
        generation()?,
        market(5, 1_100_000, 1_101_000, 1_102_000, 1_099_000, '2')?,
        "stale-observe".to_owned(),
        0,
    )?;
    let observe_rejected = owner.observe_advanced_market(&stale_observation)?;
    assert_eq!(
        observe_rejected.reason_code(),
        Some(OrderReasonCode::StaleVersion)
    );
    assert_eq!(encode_order_snapshot(&owner.capture_snapshot())?, stable);
    Ok(())
}

#[test]
fn scheduler_oco_requires_pair_entry_and_returns_release_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-oco";
    let instrument = "equity:test";
    let group = "scheduler-oco-1".to_owned();
    let take_profit = advanced_command(
        account,
        instrument,
        "scheduler-oco-tp",
        OrderSide::Sell,
        AdvancedOrderSpecV1::take_profit(None, Some(group.clone()))?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let stop = advanced_command(
        account,
        instrument,
        "scheduler-oco-stop",
        OrderSide::Sell,
        AdvancedOrderSpecV1::oco_basic_stop(group, None)?,
        Price::from_raw(800_000)?,
        1,
    )?;
    let tp_id = format!("ord-{account}-1");
    let stop_id = format!("ord-{account}-2");
    let tp_reservation = reservation(
        &tp_id,
        &take_profit,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let stop_reservation = reservation(
        &stop_id,
        &stop,
        ReservationKind::CloseLong,
        Price::from_raw(800_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    let empty_snapshot = encode_order_snapshot(&owner.capture_snapshot())?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let invalid_stop = advanced_command(
        account,
        instrument,
        "scheduler-oco-invalid-stop",
        OrderSide::Sell,
        AdvancedOrderSpecV1::oco_basic_stop("scheduler-oco-invalid".to_owned(), None)?,
        Price::from_raw(750_000)?,
        1,
    )?;
    let invalid_stop_id = format!("ord-{account}-2");
    let invalid_stop_reservation = reservation(
        &invalid_stop_id,
        &invalid_stop,
        ReservationKind::CloseLong,
        Price::from_raw(750_000)?,
    )?;
    let invalid_stop_left = advanced_command(
        account,
        instrument,
        "scheduler-oco-invalid-stop-left",
        OrderSide::Sell,
        AdvancedOrderSpecV1::oco_basic_stop("scheduler-oco-invalid".to_owned(), None)?,
        Price::from_raw(760_000)?,
        1,
    )?;
    let invalid_stop_left_id = format!("ord-{account}-1");
    let invalid_stop_left_reservation = reservation(
        &invalid_stop_left_id,
        &invalid_stop_left,
        ReservationKind::CloseLong,
        Price::from_raw(760_000)?,
    )?;
    let invalid_pair = scheduler.submit_oco_pair(
        &mut owner,
        (&invalid_stop_left, &invalid_stop_left_reservation),
        (&invalid_stop, &invalid_stop_reservation),
        generation()?,
        20,
    );
    assert!(invalid_pair.is_err());
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        empty_snapshot
    );
    let atomic_rejection = scheduler.submit_oco_pair(
        &mut owner,
        (&take_profit, &tp_reservation),
        (&stop, &stop_reservation),
        generation()?,
        0,
    )?;
    assert_eq!(atomic_rejection.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        atomic_rejection.reason_code(),
        Some(OrderReasonCode::ActiveOrderLimit)
    );
    assert!(atomic_rejection.released_reservations().is_empty());
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        empty_snapshot
    );
    let bypass = owner.submit(&take_profit, &tp_reservation, generation()?, 20)?;
    assert_eq!(bypass.status(), OrderCommandStatus::Rejected);
    assert_eq!(bypass.reason_code(), Some(OrderReasonCode::InvalidCommand));
    let submitted = scheduler.submit_oco_pair(
        &mut owner,
        (&take_profit, &tp_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    assert_eq!(submitted.status(), OrderCommandStatus::Accepted);
    assert!(submitted.released_reservations().is_empty());

    let tick = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "oco-trigger-tick".to_owned(),
        vec![scheduled(
            account,
            instrument,
            1,
            1,
            1,
            market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'e')?,
        )?],
    )?;
    let result = scheduler.process_tick(&mut owner, &tick)?;
    assert_eq!(result.released_reservations().len(), 1);
    assert_eq!(
        owner
            .order(account, &stop_id)
            .ok_or("missing OCO stopped sibling")?
            .reason_code(),
        Some(OrderReasonCode::OcoSiblingTriggered)
    );

    let second_group = "scheduler-oco-cancel".to_owned();
    let cancel_tp = advanced_command(
        account,
        instrument,
        "scheduler-cancel-tp",
        OrderSide::Sell,
        AdvancedOrderSpecV1::take_profit(None, Some(second_group.clone()))?,
        Price::from_raw(1_300_000)?,
        3,
    )?;
    let cancel_stop = advanced_command(
        account,
        instrument,
        "scheduler-cancel-stop",
        OrderSide::Sell,
        AdvancedOrderSpecV1::oco_basic_stop(second_group, None)?,
        Price::from_raw(700_000)?,
        3,
    )?;
    let cancel_tp_id = format!("ord-{account}-3");
    let cancel_stop_id = format!("ord-{account}-4");
    let cancel_tp_reservation = reservation(
        &cancel_tp_id,
        &cancel_tp,
        ReservationKind::CloseLong,
        Price::from_raw(1_300_000)?,
    )?;
    let cancel_stop_reservation = reservation(
        &cancel_stop_id,
        &cancel_stop,
        ReservationKind::CloseLong,
        Price::from_raw(700_000)?,
    )?;
    scheduler.submit_oco_pair(
        &mut owner,
        (&cancel_tp, &cancel_tp_reservation),
        (&cancel_stop, &cancel_stop_reservation),
        generation()?,
        20,
    )?;
    let before_stale_cancel = encode_order_snapshot(&owner.capture_snapshot())?;
    let stale_cancel = OrderCancelCommandV1::new(
        account.to_owned(),
        cancel_stop_id.clone(),
        99,
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        3,
        generation()?,
        "scheduler-cancel-stale".to_owned(),
        0,
    )?;
    let stale = scheduler.cancel_order(&mut owner, &stale_cancel)?;
    assert_eq!(stale.result().status(), OrderCommandStatus::Rejected);
    assert!(stale.released_reservations().is_empty());
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        before_stale_cancel
    );
    let cancel_command = OrderCancelCommandV1::new(
        account.to_owned(),
        cancel_stop_id,
        1,
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        3,
        generation()?,
        "scheduler-cancel-one".to_owned(),
        0,
    )?;
    let cancelled = scheduler.cancel_order(&mut owner, &cancel_command)?;
    assert_eq!(cancelled.result().status(), OrderCommandStatus::Cancelled);
    assert_eq!(cancelled.released_reservations().len(), 2);
    Ok(())
}

#[test]
fn advanced_v3_without_scheduler_state_keeps_legacy_shape() -> Result<(), Box<dyn std::error::Error>>
{
    let account = "acct-v3";
    let instrument = "equity:test";
    let command = advanced_command(
        account,
        instrument,
        "v3-tp",
        OrderSide::Sell,
        AdvancedOrderSpecV1::take_profit(None, None)?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let snapshot = owner.capture_snapshot();
    assert!(snapshot.advanced_scheduler_state().is_none());
    let encoded = encode_order_snapshot(&snapshot)?;
    assert!(encoded.contains("\"canonical_encoding_version\":3"));
    assert!(!encoded.contains("advanced_scheduler_state"));
    assert_eq!(decode_order_snapshot(&encoded)?, snapshot);
    Ok(())
}

#[test]
fn scheduler_gtd_expiry_uses_calendar_moment_not_internal_execution_moment(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = "acct-gtd-calendar";
    let instrument = "equity:test";
    let command = OrderSubmissionCommandV1::new_with_advanced_spec(
        account.to_owned(),
        instrument.to_owned(),
        OrderType::BasicStop,
        OrderSide::Sell,
        Quantity::from_units(5)?,
        None,
        Some(Price::from_raw(1_200_000)?),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation()?,
        "scheduler-gtd-calendar".to_owned(),
        1,
        0,
        Some(AdvancedOrderSpecV1::take_profit(Some(10), None)?),
    )?;
    let order_id = format!("ord-{account}-1");
    let held = reservation(
        &order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let scheduler = AdvancedOrderSchedulerV1::new();
    let before_calendar = MarketObservationV1::new_with_calendar_moment(
        20,
        9,
        Price::from_raw(1_000_000)?,
        Price::from_raw(1_001_000)?,
        Price::from_raw(1_002_000)?,
        Price::from_raw(999_000)?,
        "1".repeat(64),
    )?;
    let first = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "gtd-calendar-before".to_owned(),
        vec![scheduled(account, instrument, 1, 1, 9, before_calendar)?],
    )?;
    let first_result = scheduler.process_tick(&mut owner, &first)?;
    assert_eq!(first_result.status(), OrderCommandStatus::Accepted);
    assert!(first_result.expired_orders().is_empty());
    assert_eq!(
        owner
            .order(account, &order_id)
            .ok_or("GTD order disappeared")?
            .status(),
        OrderStatus::PendingTrigger
    );
    assert_eq!(
        owner
            .order(account, &order_id)
            .ok_or("GTD order disappeared")?
            .advanced_terms()
            .ok_or("advanced terms disappeared")?
            .last_moment(),
        20,
        "internal execution moment must advance independently from calendar expiry"
    );

    let at_calendar = MarketObservationV1::new_with_calendar_moment(
        21,
        10,
        Price::from_raw(1_000_000)?,
        Price::from_raw(1_001_000)?,
        Price::from_raw(1_002_000)?,
        Price::from_raw(999_000)?,
        "2".repeat(64),
    )?;
    let second = AdvancedSchedulerTickCommandV1::new(
        generation()?,
        "gtd-calendar-at".to_owned(),
        vec![scheduled(account, instrument, 2, 1, 10, at_calendar)?],
    )?;
    let second_result = scheduler.process_tick(&mut owner, &second)?;
    assert_eq!(second_result.status(), OrderCommandStatus::Accepted);
    assert_eq!(second_result.expired_orders().len(), 1);
    assert_eq!(
        owner
            .order(account, &order_id)
            .ok_or("expired GTD order disappeared")?
            .status(),
        OrderStatus::Expired
    );
    assert_eq!(
        owner
            .order(account, &order_id)
            .ok_or("expired GTD order disappeared")?
            .advanced_terms()
            .ok_or("expired GTD terms disappeared")?
            .last_moment(),
        20
    );
    assert_eq!(owner.capture_snapshot().advanced_clock_moment(), 10);
    Ok(())
}
