//! 阶段 5 高级条件单的 GTD、止盈、OCO 和移动止损行为测试。

use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_orders::{
    AdvancedOrderExpiryCommandV1, AdvancedOrderMarketCommandV1, AdvancedOrderSpecV1,
    CashFillExecutionCommandV1, ExecutionProjectionReasonCode, FillProposalV1, InMemoryOrderOwner,
    MarketObservationV1, OcoPairResultV1, OrderCancelCommandV1, OrderCommandStatus,
    OrderReasonCode, OrderReservationPolicyV1, OrderSide, OrderStatus, OrderSubmissionCommandV1,
    OrderType, RemainderAction, RemainderInstructionV1, ReservationKind, ReservationV1,
    TimeInForce, TrailingStopParametersV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps};

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000001")?)
}

fn policy() -> Result<OrderReservationPolicyV1, Box<dyn std::error::Error>> {
    Ok(OrderReservationPolicyV1::new(
        "cash-reservation-v1".to_owned(),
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
    key: &str,
    spec: AdvancedOrderSpecV1,
    trigger: Price,
    created_moment: u64,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new_with_advanced_spec(
        "acct-advanced".to_owned(),
        "equity:test".to_owned(),
        OrderType::BasicStop,
        OrderSide::Sell,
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

fn advanced_buy_command(
    key: &str,
    spec: AdvancedOrderSpecV1,
    trigger: Price,
    created_moment: u64,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new_with_advanced_spec(
        "acct-advanced".to_owned(),
        "equity:test".to_owned(),
        OrderType::BasicStop,
        OrderSide::Buy,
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

#[test]
fn gtd_expiry_is_monotonic_and_releases_reservation_once() -> Result<(), Box<dyn std::error::Error>>
{
    let command = OrderSubmissionCommandV1::new_with_advanced_spec(
        "acct-advanced".to_owned(),
        "equity:test".to_owned(),
        OrderType::Limit,
        OrderSide::Sell,
        Quantity::from_units(10)?,
        Some(Price::from_raw(100_000)?),
        None,
        None,
        TimeInForce::Gtc,
        generation()?,
        "gtd-submit".to_owned(),
        1,
        0,
        Some(AdvancedOrderSpecV1::gtd(10)?),
    )?;
    let order_id = "ord-acct-advanced-1";
    let held = reservation(
        order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(100_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    assert_eq!(
        owner.submit(&command, &held, generation()?, 20)?.status(),
        OrderCommandStatus::Accepted
    );

    let expiry = AdvancedOrderExpiryCommandV1::new(
        "acct-advanced".to_owned(),
        generation()?,
        10,
        "gtd-expire".to_owned(),
        0,
    )?;
    let first = owner.expire_due_advanced_orders(&expiry)?;
    assert_eq!(first.status(), OrderCommandStatus::Expired);
    assert_eq!(first.expired_orders().len(), 1);
    let order = owner
        .order("acct-advanced", order_id)
        .ok_or("missing expired order")?;
    assert_eq!(order.effective_time_in_force_name(), "GTD");
    assert_eq!(order.expires_at_moment(), Some(10));
    assert_eq!(order.status(), OrderStatus::Expired);
    assert_eq!(order.reason_code(), Some(OrderReasonCode::GtdExpired));
    assert_eq!(
        owner
            .reservation(&format!("res-{order_id}"))
            .ok_or("missing released reservation")?
            .state(),
        sxb_orders::ReservationState::Released
    );

    let before = owner.capture_snapshot();
    let replay = owner.expire_due_advanced_orders(&expiry)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before);

    let regression = AdvancedOrderExpiryCommandV1::new(
        "acct-advanced".to_owned(),
        generation()?,
        9,
        "gtd-regression".to_owned(),
        0,
    )?;
    let rejected = owner.expire_due_advanced_orders(&regression)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::TimeRegression)
    );
    Ok(())
}

#[test]
fn take_profit_locks_trigger_and_replays_observation_key() -> Result<(), Box<dyn std::error::Error>>
{
    let spec = AdvancedOrderSpecV1::take_profit(None, None)?;
    let command = advanced_command("tp-submit", spec, Price::from_raw(1_200_000)?, 1)?;
    let order_id = "ord-acct-advanced-1";
    let held = reservation(
        order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;
    let observation = market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'a')?;
    let trigger = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        1,
        generation()?,
        observation,
        "tp-trigger".to_owned(),
        0,
    )?;
    let first = owner.observe_advanced_market(&trigger)?;
    assert_eq!(first.status(), OrderCommandStatus::Updated);
    let order = owner
        .order("acct-advanced", order_id)
        .ok_or("missing triggered order")?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(
        order.reason_code(),
        Some(OrderReasonCode::TakeProfitTriggered)
    );
    assert_eq!(
        order
            .trigger_lock()
            .map(|value| value.trigger_price().raw()),
        Some(1_250_000)
    );

    let before = owner.capture_snapshot();
    let replay = owner.observe_advanced_market(&trigger)?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before);
    let different_attempt = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        2,
        generation()?,
        market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'a')?,
        "tp-trigger-second".to_owned(),
        0,
    )?;
    let duplicate = owner.observe_advanced_market(&different_attempt)?;
    assert_eq!(duplicate.status(), OrderCommandStatus::Replayed);
    assert_eq!(owner.capture_snapshot(), before);
    Ok(())
}

#[test]
fn plain_basic_stop_triggers_without_synthetic_oco_or_advanced_terms(
) -> Result<(), Box<dyn std::error::Error>> {
    let command = OrderSubmissionCommandV1::new(
        "acct-advanced".to_owned(),
        "equity:test".to_owned(),
        OrderType::BasicStop,
        OrderSide::Sell,
        Quantity::from_units(10)?,
        None,
        Some(Price::from_raw(100_000)?),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation()?,
        "plain-stop-submit".to_owned(),
        1,
        0,
    )?;
    let order_id = "ord-acct-advanced-1";
    let held = reservation(
        order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(100_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    assert_eq!(
        owner.submit(&command, &held, generation()?, 20)?.status(),
        OrderCommandStatus::Accepted
    );
    let initial = owner
        .order("acct-advanced", order_id)
        .ok_or("missing plain BasicStop")?;
    assert_eq!(initial.status(), OrderStatus::PendingTrigger);
    assert!(initial.advanced_terms().is_none());
    assert!(initial.oco_group_id().is_none());

    let observation = MarketObservationV1::new_with_calendar_moment(
        2,
        1,
        Price::from_raw(99_000)?,
        Price::from_raw(100_000)?,
        Price::from_raw(100_500)?,
        Price::from_raw(98_500)?,
        "1".repeat(64),
    )?;
    let trigger = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        initial.version(),
        generation()?,
        observation,
        "plain-stop-trigger".to_owned(),
        0,
    )?;
    let result = owner.observe_advanced_market(&trigger)?;
    assert_eq!(result.status(), OrderCommandStatus::Updated);
    let triggered = owner
        .order("acct-advanced", order_id)
        .ok_or("missing triggered plain BasicStop")?;
    assert_eq!(triggered.status(), OrderStatus::Active);
    assert_eq!(
        triggered.reason_code(),
        Some(OrderReasonCode::BasicStopTriggered)
    );
    assert!(triggered.advanced_terms().is_none());
    assert!(triggered.oco_group_id().is_none());
    assert_eq!(
        owner.capture_snapshot().advanced_clock_moment(),
        1,
        "the external calendar high-water mark must not absorb the execution sub-step moment"
    );
    Ok(())
}

#[test]
fn oco_trigger_and_cancel_terminate_sibling_atomically() -> Result<(), Box<dyn std::error::Error>> {
    let group = "oco-exit-1".to_owned();
    let take_profit = advanced_command(
        "oco-tp-submit",
        AdvancedOrderSpecV1::take_profit(None, Some(group.clone()))?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let stop = advanced_command(
        "oco-stop-submit",
        AdvancedOrderSpecV1::oco_basic_stop(group.clone(), None)?,
        Price::from_raw(800_000)?,
        1,
    )?;
    let take_profit_id = "ord-acct-advanced-1";
    let stop_id = "ord-acct-advanced-2";
    let take_profit_reservation = reservation(
        take_profit_id,
        &take_profit,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let stop_reservation = reservation(
        stop_id,
        &stop,
        ReservationKind::CloseLong,
        Price::from_raw(800_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    let pair = owner.submit_oco_pair(
        (&take_profit, &take_profit_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    assert_eq!(pair.status(), OrderCommandStatus::Accepted);
    assert_oco_pair(&pair)?;

    let replay = owner.submit_oco_pair(
        (&take_profit, &take_profit_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    assert_eq!(replay.status(), OrderCommandStatus::Replayed);

    let trigger = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        take_profit_id.to_owned(),
        1,
        generation()?,
        market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'b')?,
        "oco-trigger".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&trigger)?;
    let winner = owner
        .order("acct-advanced", take_profit_id)
        .ok_or("missing OCO winner")?;
    let sibling = owner
        .order("acct-advanced", stop_id)
        .ok_or("missing OCO sibling")?;
    assert_eq!(winner.status(), OrderStatus::Active);
    assert_eq!(sibling.status(), OrderStatus::Cancelled);
    assert_eq!(
        sibling.reason_code(),
        Some(OrderReasonCode::OcoSiblingTriggered)
    );
    assert_eq!(
        owner
            .reservation(&format!("res-{stop_id}"))
            .ok_or("missing sibling reservation")?
            .state(),
        sxb_orders::ReservationState::Released
    );

    let cancel = OrderCancelCommandV1::new(
        "acct-advanced".to_owned(),
        take_profit_id.to_owned(),
        winner.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        3,
        generation()?,
        "oco-cancel-winner".to_owned(),
        0,
    )?;
    owner.cancel(&cancel)?;
    assert_eq!(
        owner
            .order("acct-advanced", take_profit_id)
            .ok_or("missing cancelled winner")?
            .status(),
        OrderStatus::Cancelled
    );
    Ok(())
}

#[test]
fn trailing_stop_advances_only_in_favourable_direction_and_restores(
) -> Result<(), Box<dyn std::error::Error>> {
    let parameters = TrailingStopParametersV1::new(
        Price::from_raw(1_000_000)?,
        RateBps::from_minor_units(10_000_000)?,
        RateBps::from_minor_units(1_000_000)?,
    )?;
    let command = advanced_command(
        "trailing-submit",
        AdvancedOrderSpecV1::trailing_stop(parameters, None, None)?,
        Price::from_raw(1_000_000)?,
        1,
    )?;
    let order_id = "ord-acct-advanced-1";
    let held = reservation(
        order_id,
        &command,
        ReservationKind::CloseLong,
        Price::from_raw(1_000_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit(&command, &held, generation()?, 20)?;

    let first_observation = market(2, 1_050_000, 1_070_000, 1_100_000, 950_000, 'c')?;
    let first = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        1,
        generation()?,
        first_observation,
        "trailing-1".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&first)?;
    let after_first = owner
        .order("acct-advanced", order_id)
        .ok_or("missing trailing order")?;
    assert_eq!(
        after_first.trailing_extreme_price().map(Price::raw),
        Some(1_100_000)
    );
    assert_eq!(after_first.status(), OrderStatus::PendingTrigger);

    let encoded = sxb_orders::encode_order_snapshot(&owner.capture_snapshot())?;
    let mut restored =
        InMemoryOrderOwner::restore_snapshot(sxb_orders::decode_order_snapshot(&encoded)?)?;
    assert_eq!(restored.capture_snapshot(), owner.capture_snapshot());

    let second_observation = market(3, 1_080_000, 1_090_000, 1_200_000, 1_050_000, 'd')?;
    let second = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        after_first.version(),
        generation()?,
        second_observation,
        "trailing-2".to_owned(),
        0,
    )?;
    restored.observe_advanced_market(&second)?;
    let triggered = restored
        .order("acct-advanced", order_id)
        .ok_or("missing triggered trailing order")?;
    assert_eq!(triggered.status(), OrderStatus::Active);
    assert_eq!(
        triggered.reason_code(),
        Some(OrderReasonCode::TrailingStopTriggered)
    );
    assert_eq!(
        triggered.trailing_extreme_price().map(Price::raw),
        Some(1_200_000)
    );

    let regression = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        triggered.version(),
        generation()?,
        market(2, 1_000_000, 1_001_000, 1_002_000, 999_000, 'e')?,
        "trailing-regression".to_owned(),
        0,
    )?;
    let rejected = restored.observe_advanced_market(&regression)?;
    assert_eq!(rejected.status(), OrderCommandStatus::Rejected);
    assert_eq!(
        rejected.reason_code(),
        Some(OrderReasonCode::TimeRegression)
    );
    Ok(())
}

#[test]
fn buy_trailing_stop_tracks_lowest_price_and_rebound() -> Result<(), Box<dyn std::error::Error>> {
    let parameters = TrailingStopParametersV1::new(
        Price::from_raw(1_000_000)?,
        RateBps::from_minor_units(10_000_000)?,
        RateBps::from_minor_units(1_000_000)?,
    )?;
    let command = advanced_buy_command(
        "trailing-buy-submit",
        AdvancedOrderSpecV1::trailing_stop(parameters, None, None)?,
        Price::from_raw(1_000_000)?,
        1,
    )?;
    let order_id = "ord-acct-advanced-1";
    let held = reservation(
        order_id,
        &command,
        ReservationKind::CloseShort,
        Price::from_raw(1_000_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit_close_short(&command, &held, generation()?, 20)?;
    let first = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        1,
        generation()?,
        market(2, 900_000, 920_000, 950_000, 900_000, '1')?,
        "trailing-buy-1".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&first)?;
    let second = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        2,
        generation()?,
        market(3, 880_000, 885_000, 900_000, 850_000, '2')?,
        "trailing-buy-2".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&second)?;
    let third = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        order_id.to_owned(),
        3,
        generation()?,
        market(4, 930_000, 940_000, 950_000, 920_000, '3')?,
        "trailing-buy-3".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&third)?;
    let order = owner
        .order("acct-advanced", order_id)
        .ok_or("missing buy trailing order")?;
    assert_eq!(order.status(), OrderStatus::Active);
    assert_eq!(
        order.trailing_extreme_price().map(Price::raw),
        Some(850_000)
    );
    assert_eq!(
        order.reason_code(),
        Some(OrderReasonCode::TrailingStopTriggered)
    );
    Ok(())
}

#[test]
fn partial_oco_fill_cancels_sibling_and_preserves_remainder_evidence(
) -> Result<(), Box<dyn std::error::Error>> {
    let group = "oco-fill-1".to_owned();
    let take_profit = advanced_command(
        "oco-fill-tp",
        AdvancedOrderSpecV1::take_profit(None, Some(group.clone()))?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let stop = advanced_command(
        "oco-fill-stop",
        AdvancedOrderSpecV1::oco_basic_stop(group, None)?,
        Price::from_raw(800_000)?,
        1,
    )?;
    let take_profit_id = "ord-acct-advanced-1";
    let stop_id = "ord-acct-advanced-2";
    let take_profit_reservation = reservation(
        take_profit_id,
        &take_profit,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let stop_reservation = reservation(
        stop_id,
        &stop,
        ReservationKind::CloseLong,
        Price::from_raw(800_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit_oco_pair(
        (&take_profit, &take_profit_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    let trigger = AdvancedOrderMarketCommandV1::new(
        "acct-advanced".to_owned(),
        take_profit_id.to_owned(),
        1,
        generation()?,
        market(2, 1_250_000, 1_260_000, 1_270_000, 1_240_000, 'f')?,
        "oco-fill-trigger".to_owned(),
        0,
    )?;
    owner.observe_advanced_market(&trigger)?;

    let participant_hash = "a".repeat(64);
    let market_hash = "b".repeat(64);
    let remainder = RemainderInstructionV1::new(
        "remainder-1".to_owned(),
        take_profit_id.to_owned(),
        Quantity::from_units(6)?,
        RemainderAction::CancelRemainder,
        ExecutionProjectionReasonCode::RemainderCancelled,
    )?;
    let proposal = FillProposalV1::new(
        "proposal-oco-fill".to_owned(),
        take_profit_id.to_owned(),
        generation()?,
        3,
        Quantity::from_units(4)?,
        Price::from_raw(1_250_000)?,
        Price::from_raw(1_250_000)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Some("remainder-1".to_owned()),
        participant_hash,
        market_hash.clone(),
    )?;
    let fill_command = CashFillExecutionCommandV1::new(
        "acct-advanced".to_owned(),
        take_profit_id.to_owned(),
        2,
        generation()?,
        0,
        proposal,
        3,
        "tx-oco-fill".to_owned(),
        "idem-oco-fill".to_owned(),
        "fill-oco".to_owned(),
        policy()?.policy_id().to_owned(),
        policy()?.policy_hash().to_owned(),
        market_hash,
        false,
        Some(remainder),
        0,
    )?;
    let transaction = LedgerTransaction::new(
        "tx-oco-fill".to_owned(),
        "acct-advanced".to_owned(),
        "idem-oco-fill".to_owned(),
        3,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some("fill-oco".to_owned()),
        Some("sector_bourse.fill/fill-oco".to_owned()),
        None,
        None,
        vec![
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, Money::from_minor_units(1))?,
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(1))?,
        ],
    )?;
    let fill_result = owner.apply_fill(&fill_command, None, transaction, 0, 1, Vec::new())?;
    assert_eq!(
        fill_result.status(),
        OrderCommandStatus::Updated,
        "fill rejection: {:?}",
        fill_result.reason_code()
    );
    let winner = owner
        .order("acct-advanced", take_profit_id)
        .ok_or("missing partially filled OCO winner")?;
    let sibling = owner
        .order("acct-advanced", stop_id)
        .ok_or("missing filled OCO sibling")?;
    assert_eq!(winner.status(), OrderStatus::PartiallyFilledCancelled);
    assert_eq!(winner.remaining_quantity(), Quantity::from_units(6)?);
    assert_eq!(sibling.status(), OrderStatus::Cancelled);
    assert_eq!(
        sibling.reason_code(),
        Some(OrderReasonCode::OcoSiblingTriggered)
    );
    Ok(())
}

#[test]
fn oco_gtd_expiry_terminates_both_legs() -> Result<(), Box<dyn std::error::Error>> {
    let group = "oco-gtd-1".to_owned();
    let take_profit = advanced_command(
        "oco-gtd-tp",
        AdvancedOrderSpecV1::take_profit(Some(10), Some(group.clone()))?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let stop = advanced_command(
        "oco-gtd-stop",
        AdvancedOrderSpecV1::oco_basic_stop(group, Some(10))?,
        Price::from_raw(800_000)?,
        1,
    )?;
    let take_profit_reservation = reservation(
        "ord-acct-advanced-1",
        &take_profit,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let stop_reservation = reservation(
        "ord-acct-advanced-2",
        &stop,
        ReservationKind::CloseLong,
        Price::from_raw(800_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit_oco_pair(
        (&take_profit, &take_profit_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    let expiry = AdvancedOrderExpiryCommandV1::new(
        "acct-advanced".to_owned(),
        generation()?,
        10,
        "oco-gtd-expire".to_owned(),
        0,
    )?;
    let result = owner.expire_due_advanced_orders(&expiry)?;
    assert_eq!(result.status(), OrderCommandStatus::Expired);
    assert_eq!(result.expired_orders().len(), 2);
    for order in result.expired_orders() {
        assert_eq!(order.status(), OrderStatus::Expired);
    }
    Ok(())
}

#[test]
fn cancelling_one_oco_leg_cancels_the_other_before_trigger(
) -> Result<(), Box<dyn std::error::Error>> {
    let group = "oco-cancel-1".to_owned();
    let take_profit = advanced_command(
        "oco-cancel-tp",
        AdvancedOrderSpecV1::take_profit(None, Some(group.clone()))?,
        Price::from_raw(1_200_000)?,
        1,
    )?;
    let stop = advanced_command(
        "oco-cancel-stop",
        AdvancedOrderSpecV1::oco_basic_stop(group, None)?,
        Price::from_raw(800_000)?,
        1,
    )?;
    let take_profit_id = "ord-acct-advanced-1";
    let stop_id = "ord-acct-advanced-2";
    let take_profit_reservation = reservation(
        take_profit_id,
        &take_profit,
        ReservationKind::CloseLong,
        Price::from_raw(1_200_000)?,
    )?;
    let stop_reservation = reservation(
        stop_id,
        &stop,
        ReservationKind::CloseLong,
        Price::from_raw(800_000)?,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    owner.submit_oco_pair(
        (&take_profit, &take_profit_reservation),
        (&stop, &stop_reservation),
        generation()?,
        20,
    )?;
    let cancel = OrderCancelCommandV1::new(
        "acct-advanced".to_owned(),
        stop_id.to_owned(),
        1,
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        2,
        generation()?,
        "oco-cancel-one".to_owned(),
        0,
    )?;
    owner.cancel(&cancel)?;
    let requested = owner
        .order("acct-advanced", stop_id)
        .ok_or("missing cancelled OCO leg")?;
    let sibling = owner
        .order("acct-advanced", take_profit_id)
        .ok_or("missing cancelled OCO sibling")?;
    assert_eq!(requested.status(), OrderStatus::Cancelled);
    assert_eq!(sibling.status(), OrderStatus::Cancelled);
    assert_eq!(
        sibling.reason_code(),
        Some(OrderReasonCode::OcoSiblingCancelled)
    );
    Ok(())
}

fn assert_oco_pair(result: &OcoPairResultV1) -> Result<(), Box<dyn std::error::Error>> {
    let left = result.left().ok_or("missing OCO left")?;
    let right = result.right().ok_or("missing OCO right")?;
    assert_eq!(left.oco_group_id(), right.oco_group_id());
    assert_eq!(left.side(), right.side());
    assert_eq!(left.requested_quantity(), right.requested_quantity());
    Ok(())
}
