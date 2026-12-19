//! 单标的熔断状态机的离线行为测试。
//!
//! 测试覆盖异常 tick 暂停与恢复、正常波动倍数、单日累计限制、三日累计冷却、日切恢复、交易权限、
//! 输入时间倒退和 canonical 状态往返。测试不访问游戏、订单、账户、强平计划或 UI。
//!
//! 最近修改：2026-12-08 07:12:39 +08:00

use sxb_risk::{
    decode_circuit_breaker_state, encode_circuit_breaker_state, CircuitBreakerActionV1,
    CircuitBreakerErrorCode, CircuitBreakerInputV1, CircuitBreakerPolicyV1, CircuitBreakerStateV1,
    MoveBpsEvidenceV1,
};
use sxb_types::{Price, RateBps, PRICE_SCALE};

const INSTRUMENT: &str = "eq.breaker";

fn price(whole_units: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let raw = whole_units
        .checked_mul(PRICE_SCALE)
        .ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn price_hundredths(value: i64) -> Result<Price, Box<dyn std::error::Error>> {
    let scale = PRICE_SCALE.checked_div(100).ok_or("price scale")?;
    let raw = value.checked_mul(scale).ok_or("price fixture overflow")?;
    Ok(Price::from_raw(raw)?)
}

fn bps(value: i64) -> Result<RateBps, Box<dyn std::error::Error>> {
    Ok(RateBps::from_minor_units(
        value.checked_mul(10_000).ok_or("bps fixture overflow")?,
    )?)
}

fn move_evidence(value_bps: i64) -> Result<MoveBpsEvidenceV1, Box<dyn std::error::Error>> {
    Ok(MoveBpsEvidenceV1::from_raw(
        value_bps
            .checked_mul(10_000)
            .ok_or("move evidence overflow")?,
    )?)
}

fn input(
    tick: i64,
    day: u64,
    value: i64,
    normal_volatility_bps: i64,
) -> Result<CircuitBreakerInputV1, Box<dyn std::error::Error>> {
    Ok(CircuitBreakerInputV1::new(
        tick,
        day,
        price(value)?,
        bps(normal_volatility_bps)?,
    )?)
}

fn input_hundredths(
    tick: i64,
    day: u64,
    value: i64,
    normal_volatility_bps: i64,
) -> Result<CircuitBreakerInputV1, Box<dyn std::error::Error>> {
    Ok(CircuitBreakerInputV1::new(
        tick,
        day,
        price_hundredths(value)?,
        bps(normal_volatility_bps)?,
    )?)
}

fn state() -> Result<CircuitBreakerStateV1, Box<dyn std::error::Error>> {
    Ok(CircuitBreakerStateV1::new(
        INSTRUMENT.to_owned(),
        CircuitBreakerPolicyV1::current_default()?,
    )?)
}

#[test]
fn baseline_and_sub_six_percent_move_are_accepted() -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    let baseline = state.observe(input(0, 0, 100, 200)?)?;
    assert_eq!(baseline.action(), CircuitBreakerActionV1::Accepted);
    assert!(baseline.risk_price_valid());
    assert_eq!(baseline.accepted_risk_price(), Some(price(100)?));
    assert_eq!(baseline.tick_move_bps(), None);

    let normal = state.observe(input(1, 0, 105, 200)?)?;
    assert_eq!(normal.action(), CircuitBreakerActionV1::Accepted);
    assert_eq!(normal.tick_move_bps(), Some(move_evidence(500)?));
    assert_eq!(normal.day_move_bps(), Some(move_evidence(500)?));
    assert_eq!(normal.multi_day_move_bps(), Some(move_evidence(500)?));
    assert!(normal.allow_market_open());
    Ok(())
}

#[test]
fn abnormal_tick_is_display_only_and_resumes_after_three_ticks(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(0, 0, 100, 100)?)?;
    let abnormal = state.observe(input(1, 0, 107, 100)?)?;
    assert_eq!(abnormal.action(), CircuitBreakerActionV1::DisplayOnlyPause);
    assert!(!abnormal.risk_price_valid());
    assert!(!abnormal.allow_market_open());
    assert!(!abnormal.allow_limit_open());
    assert!(abnormal.allow_risk_reduction());
    assert_eq!(abnormal.paused_until_tick(), Some(4));
    assert_eq!(state.last_accepted_risk_price(), Some(price(100)?));

    let paused = state.observe(input_hundredths(2, 0, 10_750, 100)?)?;
    assert_eq!(paused.action(), CircuitBreakerActionV1::Paused);
    assert!(!paused.risk_price_valid());
    let last_paused = state.observe(input_hundredths(3, 0, 10_720, 100)?)?;
    assert_eq!(last_paused.action(), CircuitBreakerActionV1::Paused);

    let resumed = state.observe(input_hundredths(4, 0, 10_710, 100)?)?;
    assert_eq!(resumed.action(), CircuitBreakerActionV1::Accepted);
    assert!(resumed.risk_price_valid());
    assert_eq!(
        resumed.accepted_risk_price(),
        Some(price_hundredths(10_710)?)
    );
    Ok(())
}

#[test]
fn six_percent_jump_below_three_times_normal_volatility_is_accepted(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(0, 0, 100, 300)?)?;
    let decision = state.observe(input(1, 0, 107, 300)?)?;
    assert_eq!(decision.action(), CircuitBreakerActionV1::Accepted);
    assert_eq!(decision.tick_move_bps(), Some(move_evidence(700)?));
    assert!(decision.risk_price_valid());
    Ok(())
}

#[test]
fn move_above_one_hundred_percent_still_returns_pause_instead_of_overflow(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(0, 0, 100, 100)?)?;
    let abnormal = state.observe(input(1, 0, 300, 100)?)?;
    assert_eq!(abnormal.action(), CircuitBreakerActionV1::DisplayOnlyPause);
    assert_eq!(abnormal.tick_move_bps(), Some(move_evidence(20_000)?));
    assert!(!abnormal.risk_price_valid());
    Ok(())
}

#[test]
fn daily_twelve_percent_move_switches_to_limit_only_for_the_day(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(0, 0, 100, 300)?)?;
    state.observe(input(1, 0, 105, 300)?)?;
    state.observe(input(2, 0, 111, 300)?)?;
    let limited = state.observe(input_hundredths(3, 0, 11_250, 300)?)?;
    assert_eq!(limited.action(), CircuitBreakerActionV1::DailyLimitOnly);
    assert!(limited.risk_price_valid());
    assert!(!limited.allow_market_open());
    assert!(limited.allow_limit_open());
    assert!(limited.allow_risk_reduction());

    let still_limited = state.observe(input_hundredths(4, 0, 11_240, 300)?)?;
    assert_eq!(
        still_limited.action(),
        CircuitBreakerActionV1::DailyLimitOnly
    );
    let next_day = state.observe(input_hundredths(5, 1, 11_240, 300)?)?;
    assert_eq!(next_day.action(), CircuitBreakerActionV1::Accepted);
    assert!(next_day.allow_market_open());
    Ok(())
}

#[test]
fn three_day_twenty_five_percent_move_enters_non_extending_cooldown(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(0, 0, 100, 300)?)?;
    state.observe(input(1, 1, 108, 300)?)?;
    state.observe(input_hundredths(2, 2, 11_664, 300)?)?;
    let cooldown = state.observe(input_hundredths(3, 3, 12_597, 300)?)?;
    assert_eq!(cooldown.action(), CircuitBreakerActionV1::MultiDayCooldown);
    assert_eq!(cooldown.cooldown_until_day(), Some(6));
    assert!(!cooldown.allow_market_open());
    assert!(cooldown.allow_limit_open());
    assert!(cooldown.allow_risk_reduction());

    let day_four = state.observe(input_hundredths(4, 4, 13_605, 300)?)?;
    assert_eq!(day_four.action(), CircuitBreakerActionV1::MultiDayCooldown);
    assert_eq!(day_four.cooldown_until_day(), Some(6));
    let day_five = state.observe(input_hundredths(5, 5, 13_600, 300)?)?;
    assert_eq!(day_five.cooldown_until_day(), Some(6));
    let day_six = state.observe(input_hundredths(6, 6, 13_600, 300)?)?;
    assert_eq!(day_six.action(), CircuitBreakerActionV1::Accepted);
    assert!(day_six.allow_market_open());
    Ok(())
}

#[test]
fn tick_and_day_regression_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe(input(1, 2, 100, 100)?)?;
    assert_eq!(
        state
            .observe(input(1, 2, 101, 100)?)
            .err()
            .map(|error| error.code()),
        Some(CircuitBreakerErrorCode::InvalidObservation)
    );
    assert_eq!(
        state
            .observe(input(2, 1, 101, 100)?)
            .err()
            .map(|error| error.code()),
        Some(CircuitBreakerErrorCode::InvalidObservation)
    );
    Ok(())
}

#[test]
fn invalid_policy_and_identity_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    assert_eq!(
        CircuitBreakerPolicyV1::new(bps(600)?, 0, 20, 3, bps(1_200)?, bps(2_500)?, 3,)
            .err()
            .map(|error| error.code()),
        Some(CircuitBreakerErrorCode::InvalidPolicy)
    );
    assert_eq!(
        CircuitBreakerStateV1::new(
            "bad instrument".to_owned(),
            CircuitBreakerPolicyV1::current_default()?,
        )
        .err()
        .map(|error| error.code()),
        Some(CircuitBreakerErrorCode::InvalidIdentifier)
    );
    Ok(())
}

#[test]
fn failed_day_transition_does_not_publish_partial_state() -> Result<(), Box<dyn std::error::Error>>
{
    let mut state = state()?;
    let last_tick = i64::MAX.checked_sub(1).ok_or("tick fixture overflow")?;
    state.observe(input(last_tick, 0, 100, 100)?)?;
    let failure = state.observe(input(i64::MAX, 1, 200, 100)?);
    assert_eq!(
        failure.err().map(|error| error.code()),
        Some(CircuitBreakerErrorCode::Overflow)
    );
    assert_eq!(state.last_tick(), Some(last_tick));
    assert_eq!(state.last_day(), Some(0));
    assert_eq!(state.last_accepted_risk_price(), Some(price(100)?));
    Ok(())
}

#[test]
fn committed_price_api_estimates_volatility_without_learning_from_an_abnormal_tick(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    assert_eq!(
        state
            .observe_market_quote(0, 0, price(100)?, price(99)?, price(101)?)?
            .action(),
        CircuitBreakerActionV1::Accepted
    );
    assert_eq!(
        state
            .observe_market_quote(1, 0, price(103)?, price(102)?, price(104)?)?
            .action(),
        CircuitBreakerActionV1::Accepted
    );
    assert_eq!(
        state
            .observe_market_quote(2, 0, price(104)?, price(103)?, price(105)?)?
            .action(),
        CircuitBreakerActionV1::Accepted
    );
    let volatility = state.current_normal_volatility_bps()?.minor_units();
    assert!(
        (190 * 10_000..=210 * 10_000).contains(&volatility),
        "unexpected volatility estimate: {volatility}"
    );
    let before = state.recent_absolute_moves_bps().to_vec();
    let abnormal = state.observe_market_quote(3, 0, price(120)?, price(119)?, price(121)?)?;
    assert_eq!(abnormal.action(), CircuitBreakerActionV1::DisplayOnlyPause);
    assert_eq!(state.recent_absolute_moves_bps(), before);
    assert_eq!(state.last_accepted_risk_price(), Some(price(104)?));
    assert_eq!(state.last_accepted_bid(), Some(price(103)?));
    assert_eq!(state.last_accepted_ask(), Some(price(105)?));
    assert_eq!(state.last_accepted_tick(), Some(2));
    assert_eq!(state.last_tick(), Some(3));
    Ok(())
}

#[test]
fn circuit_breaker_state_round_trips_strict_canonical_json_and_rejects_tamper(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut state = state()?;
    state.observe_market_price(0, 0, price(100)?)?;
    state.observe_market_price(1, 0, price(103)?)?;
    state.observe_market_price(2, 0, price(120)?)?;
    let encoded = encode_circuit_breaker_state(&state)?;
    let decoded = decode_circuit_breaker_state(&encoded)?;
    assert_eq!(decoded, state);
    assert_eq!(encode_circuit_breaker_state(&decoded)?, encoded);

    let tampered = encoded.replacen(
        "\"recentAbsoluteMovesBps\":[3000000]",
        "\"recentAbsoluteMovesBps\":[-1]",
        1,
    );
    assert_ne!(tampered, encoded);
    assert_eq!(
        decode_circuit_breaker_state(&tampered)
            .err()
            .map(|error| error.code()),
        Some(CircuitBreakerErrorCode::InvalidObservation)
    );
    Ok(())
}
