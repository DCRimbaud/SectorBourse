//! Live runtime 高级条件单调度集成测试。

use super::*;
use crate::{LiveAccountBootstrapV1, LiveCashStockConfigV1};
use sxb_orders::{
    AdvancedOrderSpecV1, AdvancedOrderTermsV1, OrderReservationPolicyV1, OrderResultV1, OrderSide,
    OrderStatus, OrderSubmissionCommandV1, PositionLotV1, TimeInForce, TrailingStopParametersV1,
};
use sxb_risk::{MarginCapacityBookV1, StockRiskPolicyV1};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps};

fn generation() -> Result<GenerationId, sxb_types::DomainError> {
    GenerationId::parse("0000000001")
}

fn policy() -> Result<OrderReservationPolicyV1, sxb_orders::OrderError> {
    OrderReservationPolicyV1::new(
        "cash-standard".to_owned(),
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(0)?,
        Money::zero(),
    )
}

fn lot(
    lot_id: &str,
    instrument_id: &str,
    quantity: i64,
) -> Result<PositionLotV1, Box<dyn std::error::Error>> {
    Ok(PositionLotV1::new(
        lot_id.to_owned(),
        instrument_id.to_owned(),
        u64::try_from(quantity).map_err(|error| error.to_string())?,
        0,
        Money::from_minor_units(100_000),
        format!("seed-{lot_id}"),
    )?)
}

#[allow(clippy::too_many_arguments)]
fn quote_for_generation(
    generation_id: GenerationId,
    instrument_id: &str,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    day_id: u64,
    tick: u64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    Ok(LiquiditySnapshot::new(
        1,
        1,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation_id.to_string(),
        Price::from_raw(clean_mark)?,
        Price::from_raw(bid)?,
        Price::from_raw(ask)?,
        RateBps::from_minor_units(10)?,
        RateBps::from_minor_units(10)?,
        Quantity::from_units(1)?,
        Quantity::from_units(1_000)?,
        Quantity::from_units(100)?,
        Quantity::from_units(1_000)?,
        Quantity::from_units(0)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(0)?,
        RateBps::from_minor_units(100)?,
        1,
        "b".repeat(64),
        1,
        "c".repeat(64),
        "d".repeat(64),
        "participant-open".to_owned(),
        "e".repeat(64),
        "participant-liquidity".to_owned(),
        "f".repeat(64),
        1,
    )?)
}

#[allow(clippy::too_many_arguments)]
fn quote(
    instrument_id: &str,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    day_id: u64,
    tick: u64,
) -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    quote_for_generation(
        generation()?,
        instrument_id,
        clean_mark,
        bid,
        ask,
        day_id,
        tick,
    )
}

fn runtime_with(
    quotes: Vec<LiquiditySnapshot>,
    accounts: Vec<LiveAccountBootstrapV1>,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    Ok(LiveCashStockRuntimeV1::initialize(
        LiveCashStockConfigV1::new(
            generation()?,
            day_id,
            tick,
            ticks_per_day,
            16,
            policy()?,
            quotes,
            accounts,
        )?,
    )?)
}

fn advanced_command(
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    tick: u64,
    idempotency_key: &str,
    trigger: i64,
    spec: AdvancedOrderSpecV1,
) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
    Ok(OrderSubmissionCommandV1::new_with_advanced_spec(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::BasicStop,
        side,
        Quantity::from_units(1)?,
        None,
        Some(Price::from_raw(trigger)?),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation()?,
        idempotency_key.to_owned(),
        tick,
        0,
        Some(spec),
    )?)
}

#[allow(clippy::too_many_arguments)]
fn submit_advanced(
    runtime: &mut LiveCashStockRuntimeV1,
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    tick: u64,
    idempotency_key: &str,
    trigger: i64,
    spec: AdvancedOrderSpecV1,
) -> Result<(String, OrderResultV1), Box<dyn std::error::Error>> {
    let command = advanced_command(
        account_id,
        instrument_id,
        side,
        tick,
        idempotency_key,
        trigger,
        spec,
    )?;
    let result = runtime.submit(&command)?;
    let order_id = result
        .order()
        .ok_or("advanced order result has no order")?
        .order_id()
        .to_owned();
    Ok((order_id, result))
}

fn advance(
    runtime: &mut LiveCashStockRuntimeV1,
    request_id: &str,
) -> Result<LiveTickAdvanceResultV1, Box<dyn std::error::Error>> {
    Ok(runtime.advance_tick(&LiveTickAdvanceCommandV1::new(request_id.to_owned())?)?)
}

#[test]
fn multi_account_advanced_orders_trigger_and_use_stable_tick_sequences(
) -> Result<(), Box<dyn std::error::Error>> {
    let alpha = LiveAccountBootstrapV1::new(
        "acct-alpha".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("alpha-lot", "equity:test", 1)?],
    )?;
    let beta = LiveAccountBootstrapV1::new(
        "acct-beta".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("beta-lot", "equity:test", 1)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote("equity:test", 100_000, 99_000, 101_000, 1, 0)?],
        vec![beta, alpha],
        1,
        0,
        2,
    )?;
    let (alpha_order, _) = submit_advanced(
        &mut runtime,
        "acct-alpha",
        "equity:test",
        OrderSide::Sell,
        0,
        "alpha-take-profit",
        120_000,
        AdvancedOrderSpecV1::take_profit(None, None)?,
    )?;
    let (beta_order, _) = submit_advanced(
        &mut runtime,
        "acct-beta",
        "equity:test",
        OrderSide::Sell,
        0,
        "beta-take-profit",
        120_000,
        AdvancedOrderSpecV1::take_profit(None, None)?,
    )?;

    let first_tick = advance(&mut runtime, "advanced-tick-0")?;
    assert!(first_tick.receipt().fill_ids().is_empty());
    let state = runtime
        .orders()
        .snapshot()
        .advanced_scheduler_state()
        .ok_or("advanced scheduler state is missing")?;
    assert_eq!(
        state
            .streams()
            .iter()
            .map(|stream| stream.account_id())
            .collect::<Vec<_>>(),
        vec!["acct-alpha", "acct-beta"]
    );
    assert_eq!(state.last_observation_sequence(), 2);

    runtime.set_quotes(vec![quote("equity:test", 121_000, 121_000, 122_000, 1, 1)?])?;
    let second_tick = advance(&mut runtime, "advanced-tick-1")?;
    assert_eq!(second_tick.receipt().fill_ids().len(), 2);
    assert_eq!(
        runtime
            .orders()
            .order("acct-alpha", &alpha_order)
            .ok_or("alpha advanced order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(
        runtime
            .orders()
            .order("acct-beta", &beta_order)
            .ok_or("beta advanced order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(
        runtime
            .orders()
            .snapshot()
            .advanced_scheduler_state()
            .ok_or("advanced scheduler state is missing after trigger")?
            .last_observation_sequence(),
        4
    );
    Ok(())
}

#[test]
fn trailing_stop_advances_across_snapshot_restore_and_then_triggers(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-trailing".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("trailing-lot", "equity:test", 2)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote("equity:test", 100_000, 99_000, 101_000, 1, 0)?],
        vec![account],
        1,
        0,
        4,
    )?;
    let trailing = TrailingStopParametersV1::new(
        Price::from_raw(100_000)?,
        RateBps::from_minor_units(10_000_000)?,
        RateBps::from_minor_units(0)?,
    )?;
    let (order_id, _) = submit_advanced(
        &mut runtime,
        "acct-trailing",
        "equity:test",
        OrderSide::Sell,
        0,
        "trailing-sell",
        100_000,
        AdvancedOrderSpecV1::trailing_stop(trailing, None, None)?,
    )?;
    advance(&mut runtime, "trailing-tick-0")?;
    runtime.set_quotes(vec![quote("equity:test", 110_000, 110_000, 111_000, 1, 1)?])?;
    advance(&mut runtime, "trailing-tick-1")?;
    let order = runtime
        .orders()
        .order("acct-trailing", &order_id)
        .ok_or("trailing order is missing")?;
    assert_eq!(order.status(), OrderStatus::PendingTrigger);
    assert_eq!(
        order
            .advanced_terms()
            .and_then(AdvancedOrderTermsV1::trailing_extreme_price)
            .map(Price::raw),
        Some(111_000)
    );

    let encoded = runtime.encode_canonical_snapshot()?;
    let mut restored = LiveCashStockRuntimeV1::restore_canonical_snapshot(&encoded)?;
    restored.set_quotes(vec![quote("equity:test", 99_500, 99_000, 100_000, 1, 2)?])?;
    let result = advance(&mut restored, "trailing-tick-2")?;
    assert_eq!(result.receipt().fill_ids().len(), 1);
    assert_eq!(
        restored
            .orders()
            .order("acct-trailing", &order_id)
            .ok_or("restored trailing order is missing")?
            .status(),
        OrderStatus::Completed
    );
    assert_eq!(
        restored
            .orders()
            .snapshot()
            .advanced_scheduler_state()
            .ok_or("restored scheduler state is missing")?
            .last_observation_sequence(),
        3
    );
    Ok(())
}

#[test]
fn gtd_expires_on_day_boundary_and_releases_its_reservation(
) -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-gtd".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("gtd-lot", "equity:test", 1)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote("equity:test", 100_000, 99_000, 101_000, 1, 0)?],
        vec![account],
        1,
        0,
        2,
    )?;
    let (order_id, _) = submit_advanced(
        &mut runtime,
        "acct-gtd",
        "equity:test",
        OrderSide::Sell,
        0,
        "gtd-sell",
        50_000,
        AdvancedOrderSpecV1::gtd(2)?,
    )?;
    advance(&mut runtime, "gtd-tick-0")?;
    runtime.set_quotes(vec![quote("equity:test", 100_000, 99_000, 101_000, 1, 1)?])?;
    let result = advance(&mut runtime, "gtd-tick-1")?;
    assert!(result.receipt().expired_order_ids().contains(&order_id));
    let order = runtime
        .orders()
        .order("acct-gtd", &order_id)
        .ok_or("gtd order is missing")?;
    assert_eq!(order.status(), OrderStatus::Expired);
    let reservation_id = order
        .reservation_id()
        .ok_or("gtd order has no reservation")?;
    assert_eq!(
        runtime
            .orders()
            .reservation(reservation_id)
            .ok_or("gtd reservation is missing")?
            .state(),
        ReservationState::Released
    );
    assert_eq!(
        runtime
            .orders()
            .snapshot()
            .advanced_scheduler_state()
            .ok_or("gtd scheduler state is missing")?
            .boundaries()
            .first()
            .ok_or("gtd boundary cursor is missing")?
            .last_day_id(),
        2
    );
    Ok(())
}

#[test]
fn scheduler_rejection_rolls_back_the_entire_tick() -> Result<(), Box<dyn std::error::Error>> {
    let account = LiveAccountBootstrapV1::new(
        "acct-rollback".to_owned(),
        Money::from_minor_units(10_000_000),
        vec![lot("rollback-lot", "equity:test", 1)?],
    )?;
    let mut runtime = runtime_with(
        vec![quote("equity:test", 100_000, 99_000, 101_000, 1, 0)?],
        vec![account],
        1,
        0,
        2,
    )?;
    submit_advanced(
        &mut runtime,
        "acct-rollback",
        "equity:test",
        OrderSide::Sell,
        0,
        "rollback-take-profit",
        120_000,
        AdvancedOrderSpecV1::take_profit(None, None)?,
    )?;
    let replacement_generation = GenerationId::parse("0000000002")?;
    runtime.generation_id = replacement_generation;
    runtime.margin_capacity = MarginCapacityBookV1::new(
        replacement_generation,
        StockRiskPolicyV1::current_retail_default()?,
    )?;
    runtime.set_quotes(vec![quote_for_generation(
        replacement_generation,
        "equity:test",
        100_000,
        99_000,
        101_000,
        1,
        0,
    )?])?;
    let before = runtime.capture_snapshot()?;
    assert!(runtime
        .advance_tick(&LiveTickAdvanceCommandV1::new("rollback-tick".to_owned())?)
        .is_err());
    assert_eq!(runtime.capture_snapshot()?, before);
    Ok(())
}
