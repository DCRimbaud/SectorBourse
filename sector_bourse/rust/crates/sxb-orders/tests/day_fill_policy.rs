//! 现金订单 `DAY` fill-policy 的合法组合、余量语义与失败恢复回归。
//! 边界：只构造内存命令、成交证据和订单 owner，不访问持久化或宿主 API。
//! 最近修改：2026-12-20

use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_orders::{
    CashFillExecutionCommandV1, CashTradingTickCommandV1, ExecutionDayTickFenceV1,
    ExecutionProjectionReasonCode, FillProposalV1, InMemoryOrderOwner, OrderCancelCommandV1,
    OrderCommandStatus, OrderErrorCode, OrderFillPolicy, OrderReasonCode, OrderReservationPolicyV1,
    OrderSide, OrderStatus, OrderSubmissionCommandV1, OrderType, OrderV2, PositionLotV1,
    RemainderAction, RemainderInstructionV1, ReservationKind, ReservationState, ReservationV1,
    TimeInForce,
};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

const ACCOUNT: &str = "acct-day";
const INSTRUMENT: &str = "equity:aaa";
const POLICY_ID: &str = "cash-day-v1";
const REFERENCE_PRICE_RAW: i64 = 10_000;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

fn generation() -> TestResult<GenerationId> {
    Ok(GenerationId::parse("0000000001")?)
}

fn error_code(error: Box<dyn std::error::Error>) -> TestResult<OrderErrorCode> {
    Ok(error
        .downcast::<sxb_orders::OrderError>()
        .map_err(|_| "expected sxb_orders::OrderError")?
        .code())
}

fn policy() -> TestResult<OrderReservationPolicyV1> {
    Ok(OrderReservationPolicyV1::new(
        POLICY_ID.to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )?)
}

fn day_command(
    key: &str,
    order_type: OrderType,
    quantity: i64,
    time_in_force: TimeInForce,
    fill_policy: OrderFillPolicy,
) -> TestResult<OrderSubmissionCommandV1> {
    let (limit, trigger, protection) = match order_type {
        OrderType::Market => (None, None, None),
        OrderType::Limit => (Some(Price::from_raw(REFERENCE_PRICE_RAW)?), None, None),
        OrderType::BasicStop => (
            None,
            Some(Price::from_raw(REFERENCE_PRICE_RAW)?),
            Some(RateBps::from_minor_units(0)?),
        ),
    };
    Ok(
        OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            ACCOUNT.to_owned(),
            INSTRUMENT.to_owned(),
            order_type,
            OrderSide::Buy,
            Quantity::from_units(quantity)?,
            limit,
            trigger,
            protection,
            time_in_force,
            generation()?,
            key.to_owned(),
            0,
            0,
            None,
            MarginLeverageV1::defaults(),
            fill_policy,
        )?,
    )
}

fn reservation(order_id: &str, command: &OrderSubmissionCommandV1) -> TestResult<ReservationV1> {
    let policy = policy()?;
    let notional = REFERENCE_PRICE_RAW
        .checked_mul(command.requested_quantity().units())
        .ok_or("reservation notional overflow")?;
    Ok(ReservationV1::new(
        format!("res-{order_id}"),
        command.account_id().to_owned(),
        command.generation_id(),
        order_id.to_owned(),
        command.instrument_id().to_owned(),
        ReservationKind::OpenCashBuy,
        command.requested_quantity(),
        Price::from_raw(REFERENCE_PRICE_RAW)?,
        Money::from_minor_units(notional),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        policy.policy_id().to_owned(),
        policy.policy_hash().to_owned(),
        1,
        command.created_moment(),
        ReservationState::Held,
    )?)
}

fn submitted_day_owner(
    quantity: i64,
) -> TestResult<(InMemoryOrderOwner, OrderSubmissionCommandV1, String)> {
    let command = day_command(
        "day-submit",
        OrderType::Market,
        quantity,
        TimeInForce::Day,
        OrderFillPolicy::Day,
    )?;
    let order_id = format!("ord-{ACCOUNT}-1");
    let held = reservation(&order_id, &command)?;
    let mut owner = InMemoryOrderOwner::empty()?;
    let result = owner.submit(&command, &held, generation()?, 20)?;
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    Ok((owner, command, order_id))
}

struct FillParts {
    command: CashFillExecutionCommandV1,
    tick_command: CashTradingTickCommandV1,
    transaction: LedgerTransaction,
    resulting_lots: Vec<PositionLotV1>,
}

#[allow(clippy::too_many_arguments)]
fn fill_parts(
    order_command: &OrderSubmissionCommandV1,
    order_id: &str,
    order_version: u64,
    executable_quantity: i64,
    remaining_after: i64,
    tick: u64,
    fill_id: &str,
    day_tick_fence: ExecutionDayTickFenceV1,
    expire_remainder: bool,
    remainder_action: RemainderAction,
    projection_reason: ExecutionProjectionReasonCode,
) -> TestResult<FillParts> {
    let participant_hash = "a".repeat(64);
    let market_hash = "b".repeat(64);
    let zero_rate = RateBps::from_minor_units(0)?;
    let remainder_id = format!("rem-{fill_id}");
    let proposal = FillProposalV1::new(
        format!("proposal-{fill_id}"),
        order_id.to_owned(),
        generation()?,
        tick,
        Quantity::from_units(executable_quantity)?,
        Price::from_raw(REFERENCE_PRICE_RAW)?,
        Price::from_raw(REFERENCE_PRICE_RAW)?,
        zero_rate,
        zero_rate,
        zero_rate,
        Some(remainder_id.clone()),
        participant_hash.clone(),
        market_hash.clone(),
    )?;
    let remainder = RemainderInstructionV1::new(
        remainder_id,
        order_id.to_owned(),
        Quantity::from_units(remaining_after)?,
        remainder_action,
        projection_reason,
    )?;
    let policy = policy()?;
    let command = CashFillExecutionCommandV1::new(
        ACCOUNT.to_owned(),
        order_id.to_owned(),
        order_version,
        generation()?,
        0,
        proposal,
        tick,
        format!("tx-{fill_id}"),
        format!("idem-{fill_id}"),
        fill_id.to_owned(),
        policy.policy_id().to_owned(),
        policy.policy_hash().to_owned(),
        market_hash.clone(),
        expire_remainder,
        Some(remainder),
        0,
    )?;
    let tick_command = CashTradingTickCommandV1::new(
        ACCOUNT.to_owned(),
        order_id.to_owned(),
        order_version,
        generation()?,
        0,
        1,
        tick,
        day_tick_fence,
        Quantity::from_units(100)?,
        Quantity::from_units(100)?,
        Quantity::from_units(1)?,
        participant_hash,
        market_hash,
        format!("tx-{fill_id}"),
        format!("idem-{fill_id}"),
        fill_id.to_owned(),
        0,
    )?;
    let notional = REFERENCE_PRICE_RAW
        .checked_mul(executable_quantity)
        .ok_or("fill notional overflow")?;
    let transaction = LedgerTransaction::new(
        format!("tx-{fill_id}"),
        ACCOUNT.to_owned(),
        format!("idem-{fill_id}"),
        tick,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(fill_id.to_owned()),
        Some(format!("sector_bourse.fill/{fill_id}")),
        None,
        None,
        vec![
            LedgerPosting::credit_posting(
                AccountCode::ExternalFleet,
                Money::from_minor_units(notional),
            )?,
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(notional))?,
        ],
    )?;
    let lot = PositionLotV1::new(
        format!("lot-{fill_id}"),
        order_command.instrument_id().to_owned(),
        u64::try_from(executable_quantity)?,
        tick,
        Money::from_minor_units(REFERENCE_PRICE_RAW),
        fill_id.to_owned(),
    )?;
    Ok(FillParts {
        command,
        tick_command,
        transaction,
        resulting_lots: vec![lot],
    })
}

#[test]
fn day_fill_policy_requires_day_time_in_force() -> TestResult {
    let valid = day_command(
        "day-valid",
        OrderType::Market,
        25,
        TimeInForce::Day,
        OrderFillPolicy::Day,
    )?;
    assert_eq!(valid.fill_policy(), OrderFillPolicy::Day);
    assert_eq!(valid.time_in_force(), TimeInForce::Day);
    day_command(
        "day-stop-valid",
        OrderType::BasicStop,
        25,
        TimeInForce::Day,
        OrderFillPolicy::Day,
    )?;

    let gtc = error_code(
        day_command(
            "day-invalid-gtc",
            OrderType::Market,
            25,
            TimeInForce::Gtc,
            OrderFillPolicy::Day,
        )
        .err()
        .ok_or("GTC + DAY should be rejected")?,
    )?;
    assert_eq!(gtc, OrderErrorCode::UnsupportedFillPolicy);
    let remaining_shared_day = error_code(
        day_command(
            "remaining-invalid-day",
            OrderType::Market,
            25,
            TimeInForce::Day,
            OrderFillPolicy::RemainingActive,
        )
        .err()
        .ok_or("DAY time in force + REMAINING_ACTIVE should be rejected")?,
    )?;
    assert_eq!(remaining_shared_day, OrderErrorCode::UnsupportedFillPolicy);

    let order = OrderV2::new(
        ACCOUNT.to_owned(),
        generation()?,
        "ord-day-1".to_owned(),
        INSTRUMENT.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(25)?,
        Quantity::from_units(25)?,
        None,
        None,
        None,
        TimeInForce::Day,
        OrderStatus::Active,
        Some("res-ord-day-1".to_owned()),
        OrderFillPolicy::Day,
        1,
        "day-key".to_owned(),
        0,
        1,
        1,
        Some(OrderReasonCode::Accepted),
    )?;
    assert_eq!(order.fill_policy(), OrderFillPolicy::Day);
    let invalid_order = OrderV2::new(
        ACCOUNT.to_owned(),
        generation()?,
        "ord-day-2".to_owned(),
        INSTRUMENT.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(25)?,
        Quantity::from_units(25)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        OrderStatus::Active,
        Some("res-ord-day-2".to_owned()),
        OrderFillPolicy::Day,
        1,
        "day-key-2".to_owned(),
        0,
        1,
        1,
        Some(OrderReasonCode::Accepted),
    )
    .err()
    .ok_or("order GTC + DAY should be rejected")?
    .code();
    assert_eq!(invalid_order, OrderErrorCode::UnsupportedFillPolicy);
    Ok(())
}

#[test]
fn day_fill_keeps_remainder_active_then_expires_at_day_end() -> TestResult {
    let (mut owner, command, order_id) = submitted_day_owner(25)?;
    let fill = fill_parts(
        &command,
        &order_id,
        1,
        5,
        20,
        1,
        "fill-day-partial",
        ExecutionDayTickFenceV1::WithinDay,
        false,
        RemainderAction::RemainActive,
        ExecutionProjectionReasonCode::RemainderActive,
    )?;
    let applied = owner.apply_fill(
        &fill.command,
        Some(fill.tick_command),
        fill.transaction,
        0,
        1,
        fill.resulting_lots,
    )?;
    assert_eq!(applied.status(), OrderCommandStatus::Updated);
    let order = owner
        .order(ACCOUNT, &order_id)
        .ok_or("missing partially filled DAY order")?;
    assert_eq!(order.status(), OrderStatus::PartiallyFilled);
    assert_eq!(order.reason_code(), Some(OrderReasonCode::Accepted));
    assert_eq!(order.remaining_quantity().units(), 20);
    let held = owner
        .reservation(&format!("res-{order_id}"))
        .ok_or("missing held DAY reservation")?;
    assert_eq!(held.state(), ReservationState::Held);
    assert_eq!(held.reservation_version(), 1);
    assert_eq!(
        owner.events(ACCOUNT, &order_id)[1].reservation_delta(),
        Money::zero()
    );

    let expiry = OrderCancelCommandV1::new(
        ACCOUNT.to_owned(),
        order_id.clone(),
        order.version(),
        OrderStatus::Expired,
        OrderReasonCode::DayExpired,
        2,
        generation()?,
        "expire-day-order".to_owned(),
        0,
    )?;
    let expired = owner.cancel(&expiry)?;
    assert_eq!(expired.status(), OrderCommandStatus::Expired);
    let terminal = owner
        .order(ACCOUNT, &order_id)
        .ok_or("missing expired DAY order")?;
    assert_eq!(terminal.status(), OrderStatus::Expired);
    assert_eq!(terminal.reason_code(), Some(OrderReasonCode::DayExpired));
    assert_eq!(terminal.remaining_quantity().units(), 20);
    assert_eq!(
        owner
            .reservation(&format!("res-{order_id}"))
            .ok_or("missing released DAY reservation")?
            .state(),
        ReservationState::Released
    );
    Ok(())
}

#[test]
fn day_fill_expires_partial_remainder_on_final_tick() -> TestResult {
    let (mut owner, command, order_id) = submitted_day_owner(10)?;
    let fill = fill_parts(
        &command,
        &order_id,
        1,
        5,
        5,
        1,
        "fill-day-final",
        ExecutionDayTickFenceV1::FinalTickOfDay,
        true,
        RemainderAction::Expire,
        ExecutionProjectionReasonCode::DayExpired,
    )?;
    let applied = owner.apply_fill(
        &fill.command,
        Some(fill.tick_command),
        fill.transaction,
        0,
        1,
        fill.resulting_lots,
    )?;
    assert_eq!(applied.status(), OrderCommandStatus::Updated);
    let order = owner
        .order(ACCOUNT, &order_id)
        .ok_or("missing final-tick DAY order")?;
    assert_eq!(order.status(), OrderStatus::Expired);
    assert_eq!(order.reason_code(), Some(OrderReasonCode::DayExpired));
    assert_eq!(order.remaining_quantity().units(), 5);
    assert_eq!(
        owner
            .reservation(&format!("res-{order_id}"))
            .ok_or("missing released final-tick reservation")?
            .state(),
        ReservationState::Released
    );
    Ok(())
}

#[test]
fn day_fill_rejects_fence_or_remainder_contradictions_without_mutation() -> TestResult {
    let (mut owner, command, order_id) = submitted_day_owner(10)?;
    let before = owner.capture_snapshot();
    let invalid = fill_parts(
        &command,
        &order_id,
        1,
        5,
        5,
        1,
        "fill-day-invalid",
        ExecutionDayTickFenceV1::WithinDay,
        true,
        RemainderAction::Expire,
        ExecutionProjectionReasonCode::DayExpired,
    )?;
    let error = owner
        .apply_fill(
            &invalid.command,
            Some(invalid.tick_command),
            invalid.transaction,
            0,
            1,
            invalid.resulting_lots,
        )
        .err()
        .ok_or("contradictory DAY expiry should fail")?;
    assert_eq!(error.code(), OrderErrorCode::InvalidOrderShape);
    assert_eq!(owner.capture_snapshot(), before);
    Ok(())
}
