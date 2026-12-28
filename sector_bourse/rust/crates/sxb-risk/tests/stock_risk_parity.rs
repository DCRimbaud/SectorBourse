//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/tests/stock_risk_parity.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   校验冻结股票现金保证金向量的默认策略、阈值等号、零敞口、多头、空头、mark 时效和舍入。
//!
//! 边界与不变量：
//!   测试只使用离线强类型值，不执行强平、不提交账本，也不访问运行时。
//!
//! 已知风险：
//!   极值、溢出、非法输入和不可用 mark 必须继续返回稳定原因且不暴露部分快照。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use sxb_risk::{
    StockRiskCalculator, StockRiskErrorCode, StockRiskInputV1, StockRiskMarkV1, StockRiskPolicyV1,
    StockRiskPositionV1, StockRiskReasonCodeV1, StockRiskResultStatusV1, StockRiskResultV1,
    StockRiskSnapshotV1, StockRiskStatusV1,
};
use sxb_types::{Money, Price, Quantity, RatePpm, MAX_PRICE_RAW, MAX_QUANTITY_UNITS, PRICE_SCALE};

const FIXTURE: &str = include_str!("../../../fixtures/risk/stock-risk-v1.properties");
const ACCOUNT: &str = "account";
const INSTRUMENT: &str = "eq.test";
const INSTRUMENT_B: &str = "eq.other";

fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
    FIXTURE
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}

fn number(key: &str) -> Result<i64, Box<dyn std::error::Error>> {
    Ok(value(key)?.parse()?)
}

fn policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    Ok(StockRiskPolicyV1::new(
        value("PolicyId")?.to_owned(),
        RatePpm::from_unit_interval(number("InitialMarginPpm")?)?,
        RatePpm::from_unit_interval(number("MaintenanceMarginPpm")?)?,
        RatePpm::from_unit_interval(number("WarningMarginPpm")?)?,
        RatePpm::from_unit_interval(number("LiquidationMarginPpm")?)?,
        RatePpm::from_unit_interval(number("LiquidationTargetMarginPpm")?)?,
        number("MaximumMarkAgeTicks")?,
    )?)
}

fn credits(value: i64) -> Result<Money, Box<dyn std::error::Error>> {
    Ok(Money::from_whole_credits(value)?)
}

#[allow(clippy::too_many_arguments)]
fn input(
    tick: i64,
    cash_free: i64,
    cash_reserved_order: i64,
    cash_restricted_short: i64,
    loan: i64,
    debt: i64,
    payable: i64,
    reserved_margin: i64,
    positions: Vec<StockRiskPositionV1>,
) -> Result<StockRiskInputV1, Box<dyn std::error::Error>> {
    input_money(
        tick,
        credits(cash_free)?,
        credits(cash_reserved_order)?,
        credits(cash_restricted_short)?,
        Money::zero(),
        Money::zero(),
        credits(loan)?,
        credits(debt)?,
        credits(payable)?,
        credits(reserved_margin)?,
        positions,
    )
}

#[allow(clippy::too_many_arguments)]
fn input_money(
    tick: i64,
    cash_free: Money,
    cash_reserved_order: Money,
    cash_restricted_short: Money,
    cash_settlement_holdback: Money,
    cash_payable_reserve: Money,
    loan: Money,
    debt: Money,
    payable: Money,
    reserved_margin: Money,
    positions: Vec<StockRiskPositionV1>,
) -> Result<StockRiskInputV1, Box<dyn std::error::Error>> {
    Ok(StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        tick,
        cash_free,
        cash_reserved_order,
        cash_restricted_short,
        cash_settlement_holdback,
        cash_payable_reserve,
        loan,
        debt,
        payable,
        reserved_margin,
        positions,
    )?)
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

fn snapshot(result: StockRiskResultV1) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    match result {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable result: {}", reason.as_str()).into())
        }
    }
}

fn status_for_loan(loan_credits: i64) -> Result<StockRiskStatusV1, Box<dyn std::error::Error>> {
    Ok(snapshot(StockRiskCalculator.evaluate(&input(
        10,
        0,
        0,
        0,
        loan_credits,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 1_000, 100, 10)?],
    )?))?
    .status())
}

#[test]
fn current_default_matches_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
    let policy = policy()?;
    assert_eq!(StockRiskPolicyV1::current_retail_default()?, policy);
    assert_eq!(
        policy.initial_margin_rate().ppm(),
        number("InitialMarginPpm")?
    );
    assert_eq!(
        policy.maintenance_margin_rate().ppm(),
        number("MaintenanceMarginPpm")?
    );
    assert_eq!(
        policy.warning_margin_rate().ppm(),
        number("WarningMarginPpm")?
    );
    assert_eq!(
        policy.liquidation_margin_rate().ppm(),
        number("LiquidationMarginPpm")?
    );
    assert_eq!(
        policy.liquidation_target_margin_rate().ppm(),
        number("LiquidationTargetMarginPpm")?
    );
    assert_eq!(
        policy.maximum_mark_age_ticks(),
        number("MaximumMarkAgeTicks")?
    );
    assert_eq!(policy.policy_hash(), value("ExpectedPolicyHash")?);
    Ok(())
}

#[test]
fn invalid_threshold_ordering_is_rejected() {
    let result = StockRiskPolicyV1::new(
        "bad-policy".to_owned(),
        RatePpm::from_unit_interval(300_000).unwrap_or_default(),
        RatePpm::from_unit_interval(350_000).unwrap_or_default(),
        RatePpm::from_unit_interval(400_000).unwrap_or_default(),
        RatePpm::from_unit_interval(200_000).unwrap_or_default(),
        RatePpm::from_unit_interval(450_000).unwrap_or_default(),
        2,
    );
    assert_eq!(
        result.err().map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidPolicy)
    );
}

#[test]
fn no_exposure_keeps_cash_and_omits_ratio() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot =
        snapshot(StockRiskCalculator.evaluate(&input(1, 100, 20, 0, 0, 0, 0, 30, Vec::new())?))?;
    assert_eq!(
        snapshot.cash().minor_units(),
        number("NoExposureCashMinorUnits")?
    );
    assert_eq!(
        snapshot.available_margin().minor_units(),
        number("NoExposureAvailableMinorUnits")?
    );
    assert_eq!(snapshot.status().as_str(), value("NoExposureStatus")?);
    assert_eq!(snapshot.margin_ratio_ppm(), None);
    assert!(snapshot.can_open_risk());
    assert!(!snapshot.requires_liquidation());
    Ok(())
}

#[test]
fn two_times_long_at_fifty_percent_closes_margins() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input(
        10,
        0,
        0,
        0,
        50_000,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 1_000, 100, 10)?],
    )?))?;
    assert_eq!(
        snapshot.long_risk_value().minor_units(),
        number("LongRiskValueMinorUnits")?
    );
    assert_eq!(
        snapshot.gross_exposure().minor_units(),
        number("LongGrossExposureMinorUnits")?
    );
    assert_eq!(
        snapshot.margin_equity().minor_units(),
        number("LongMarginEquityMinorUnits")?
    );
    assert_eq!(
        snapshot.initial_margin().minor_units(),
        number("LongInitialMarginMinorUnits")?
    );
    assert_eq!(
        snapshot.maintenance_margin().minor_units(),
        number("LongMaintenanceMarginMinorUnits")?
    );
    assert_eq!(
        snapshot.margin_ratio_ppm(),
        Some(number("LongMarginRatioPpm")?)
    );
    assert_eq!(snapshot.status().as_str(), value("LongStatus")?);
    assert!(snapshot.can_open_risk());
    Ok(())
}

#[test]
fn exact_threshold_equality_selects_the_stricter_status() -> Result<(), Box<dyn std::error::Error>>
{
    assert_eq!(status_for_loan(64_999)?, StockRiskStatusV1::Healthy);
    assert_eq!(
        status_for_loan(number("WarningBoundaryLoanCredits")?)?,
        StockRiskStatusV1::Warning
    );
    assert_eq!(
        status_for_loan(number("MaintenanceBoundaryLoanCredits")?)?,
        StockRiskStatusV1::MarginCall
    );
    assert_eq!(
        status_for_loan(number("LiquidationBoundaryLoanCredits")?)?,
        StockRiskStatusV1::LiquidationRequired
    );
    Ok(())
}

#[test]
fn short_accounting_matches_java_parity() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input(
        10,
        50_000,
        0,
        100_000,
        0,
        0,
        0,
        0,
        vec![position(INSTRUMENT, -1_000, 100, 10)?],
    )?))?;
    assert_eq!(
        snapshot.cash().minor_units(),
        number("ShortCashMinorUnits")?
    );
    assert_eq!(
        snapshot.short_risk_value().minor_units(),
        number("ShortRiskValueMinorUnits")?
    );
    assert_eq!(
        snapshot.net_exposure().minor_units(),
        number("ShortNetExposureMinorUnits")?
    );
    assert_eq!(snapshot.status().as_str(), value("ShortStatus")?);
    Ok(())
}

#[test]
fn mixed_long_and_short_aggregate_matches_java() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input(
        10,
        10,
        0,
        40,
        0,
        0,
        0,
        0,
        vec![
            position(INSTRUMENT, 1_000, 100, 10)?,
            position(INSTRUMENT_B, -400, 100, 10)?,
        ],
    )?))?;
    assert_eq!(
        snapshot.long_risk_value().minor_units(),
        number("MixedLongRiskValueMinorUnits")?
    );
    assert_eq!(
        snapshot.short_risk_value().minor_units(),
        number("MixedShortRiskValueMinorUnits")?
    );
    assert_eq!(
        snapshot.gross_exposure().minor_units(),
        number("MixedGrossExposureMinorUnits")?
    );
    assert_eq!(
        snapshot.net_exposure().minor_units(),
        number("MixedNetExposureMinorUnits")?
    );
    assert_eq!(
        snapshot.margin_equity().minor_units(),
        number("MixedMarginEquityMinorUnits")?
    );
    assert_eq!(snapshot.positions().len(), 2);
    Ok(())
}

#[test]
fn missing_stale_and_future_marks_are_unavailable() -> Result<(), Box<dyn std::error::Error>> {
    let missing = StockRiskCalculator.evaluate(&input(
        10,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![StockRiskPositionV1::new(
            INSTRUMENT.to_owned(),
            1_000,
            StockRiskMarkV1::missing(),
        )?],
    )?);
    assert_eq!(
        missing.reason_code(),
        Some(StockRiskReasonCodeV1::MissingMark)
    );

    let stale = StockRiskCalculator.evaluate(&input(
        3,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 100, 10, 0)?],
    )?);
    assert_eq!(stale.reason_code(), Some(StockRiskReasonCodeV1::StaleMark));

    let future = StockRiskCalculator.evaluate(&input(
        1,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 100, 10, 2)?],
    )?);
    assert_eq!(
        future.reason_code(),
        Some(StockRiskReasonCodeV1::InconsistentMark)
    );
    Ok(())
}

#[test]
fn mark_age_accepts_the_exact_limit_and_rejects_the_next_tick(
) -> Result<(), Box<dyn std::error::Error>> {
    let exact = StockRiskCalculator.evaluate(&input(
        3,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 100, 10, 1)?],
    )?);
    let stale = StockRiskCalculator.evaluate(&input(
        3,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 100, 10, 0)?],
    )?);
    assert_eq!(exact.status(), StockRiskResultStatusV1::Available);
    assert_eq!(stale.reason_code(), Some(StockRiskReasonCodeV1::StaleMark));
    Ok(())
}

#[test]
fn fractional_margin_rounds_up() -> Result<(), Box<dyn std::error::Error>> {
    let position = StockRiskPositionV1::new(
        INSTRUMENT.to_owned(),
        1,
        StockRiskMarkV1::available(Price::from_raw(1)?, 1, "a".repeat(64))?,
    )?;
    let snapshot =
        snapshot(StockRiskCalculator.evaluate(&input(1, 0, 0, 0, 0, 0, 0, 0, vec![position])?))?;
    assert_eq!(
        snapshot.initial_margin().minor_units(),
        number("RoundedInitialMarginMinorUnits")?
    );
    assert_eq!(
        snapshot.maintenance_margin().minor_units(),
        number("RoundedMaintenanceMarginMinorUnits")?
    );
    Ok(())
}

#[test]
fn overflow_becomes_structured_result() -> Result<(), Box<dyn std::error::Error>> {
    let oversized = StockRiskPositionV1::new(
        INSTRUMENT.to_owned(),
        MAX_QUANTITY_UNITS,
        StockRiskMarkV1::available(Price::from_raw(MAX_PRICE_RAW)?, 1, "a".repeat(64))?,
    )?;
    let result = StockRiskCalculator.evaluate(&input(1, 0, 0, 0, 0, 0, 0, 0, vec![oversized])?);
    assert_eq!(result.status(), StockRiskResultStatusV1::Unavailable);
    assert_eq!(result.reason_code(), Some(StockRiskReasonCodeV1::Overflow));
    Ok(())
}

#[test]
fn aggregate_money_overflow_becomes_structured_result() -> Result<(), Box<dyn std::error::Error>> {
    let price = Price::from_raw(MAX_PRICE_RAW)?;
    let make = |instrument: &str| -> Result<StockRiskPositionV1, Box<dyn std::error::Error>> {
        Ok(StockRiskPositionV1::new(
            instrument.to_owned(),
            4_000_000,
            StockRiskMarkV1::available(price, 1, "a".repeat(64))?,
        )?)
    };
    let result = StockRiskCalculator.evaluate(&input(
        1,
        0,
        0,
        0,
        0,
        0,
        0,
        0,
        vec![make("eq.a")?, make("eq.b")?, make("eq.c")?],
    )?);
    assert_eq!(result.reason_code(), Some(StockRiskReasonCodeV1::Overflow));
    Ok(())
}

#[test]
fn equity_uses_java_left_associative_obligation_subtraction(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input_money(
        1,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(i64::MAX),
        Money::from_minor_units(1),
        Money::zero(),
        Vec::new(),
    )?))?;
    assert_eq!(snapshot.margin_equity(), Money::from_minor_units(i64::MIN));
    assert_eq!(snapshot.status(), StockRiskStatusV1::NoExposure);
    Ok(())
}

#[test]
fn negative_equity_requires_liquidation() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input(
        10,
        0,
        0,
        0,
        150_000,
        0,
        0,
        0,
        vec![position(INSTRUMENT, 1_000, 100, 10)?],
    )?))?;
    assert!(snapshot.margin_equity().is_negative());
    assert_eq!(snapshot.status(), StockRiskStatusV1::LiquidationRequired);
    assert!(snapshot.requires_liquidation());
    assert!(!snapshot.can_open_risk());
    Ok(())
}

#[test]
fn negative_margin_ratio_uses_floor_rounding() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input_money(
        1,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(4),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        vec![StockRiskPositionV1::new(
            INSTRUMENT.to_owned(),
            3,
            StockRiskMarkV1::available(Price::from_raw(1)?, 1, "a".repeat(64))?,
        )?],
    )?))?;
    assert_eq!(snapshot.margin_equity(), Money::from_minor_units(-1));
    assert_eq!(snapshot.margin_ratio_ppm(), Some(-333_334));
    assert_eq!(snapshot.status(), StockRiskStatusV1::LiquidationRequired);
    Ok(())
}

#[test]
fn duplicate_positions_and_negative_amounts_are_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let duplicate = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        1,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        vec![
            position(INSTRUMENT, 1, 10, 1)?,
            position(INSTRUMENT, 2, 10, 1)?,
        ],
    );
    assert_eq!(
        duplicate.err().map(|failure| failure.code()),
        Some(StockRiskErrorCode::DuplicateInstrument)
    );
    let negative = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        1,
        credits(-1)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Vec::new(),
    );
    assert_eq!(
        negative.err().map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidAmount)
    );
    Ok(())
}

#[test]
fn quantities_prices_marks_and_ticks_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
    assert!(Quantity::from_units(-1).is_err());
    assert!(Quantity::from_units(MAX_QUANTITY_UNITS.saturating_add(1)).is_err());
    assert!(Price::from_raw(0).is_err());
    assert!(Price::from_raw(MAX_PRICE_RAW.saturating_add(1)).is_err());
    assert_eq!(
        StockRiskPositionV1::new(INSTRUMENT.to_owned(), 0, StockRiskMarkV1::missing())
            .err()
            .map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidAmount)
    );
    assert_eq!(
        StockRiskPositionV1::new(
            INSTRUMENT.to_owned(),
            MAX_QUANTITY_UNITS.saturating_add(1),
            StockRiskMarkV1::missing(),
        )
        .err()
        .map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidAmount)
    );
    assert_eq!(
        StockRiskMarkV1::available(Price::from_raw(1)?, -1, "a".repeat(64))
            .err()
            .map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidMark)
    );
    assert_eq!(
        StockRiskMarkV1::available(Price::from_raw(1)?, 1, "A".repeat(64))
            .err()
            .map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidMark)
    );
    assert_eq!(
        StockRiskInputV1::new(
            ACCOUNT.to_owned(),
            policy()?,
            -1,
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Vec::new(),
        )
        .err()
        .map(|failure| failure.code()),
        Some(StockRiskErrorCode::InvalidTick)
    );
    Ok(())
}

#[test]
fn holdback_and_payable_reserve_are_part_of_cash() -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input_money(
        1,
        credits(100)?,
        credits(10)?,
        credits(20)?,
        credits(5)?,
        credits(7)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Vec::new(),
    )?))?;
    assert_eq!(snapshot.cash(), Money::from_whole_credits(142)?);
    Ok(())
}

#[test]
fn healthy_ratio_with_negative_available_margin_cannot_open_risk(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = snapshot(StockRiskCalculator.evaluate(&input(
        10,
        0,
        0,
        0,
        0,
        0,
        0,
        200_000,
        vec![position(INSTRUMENT, 1_000, 100, 10)?],
    )?))?;
    assert_eq!(snapshot.status(), StockRiskStatusV1::Healthy);
    assert!(snapshot.available_margin().is_negative());
    assert!(!snapshot.can_open_risk());
    Ok(())
}

#[test]
fn unrealized_gain_never_adds_new_position_available_margin(
) -> Result<(), Box<dyn std::error::Error>> {
    let profitable_position = position(INSTRUMENT, 500, 200, 10)?;
    let legacy_input = input(
        10,
        10_000,
        0,
        0,
        50_000,
        0,
        0,
        0,
        vec![profitable_position.clone()],
    )?;
    let cost_basis_input = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        10,
        credits(10_000)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        credits(50_000)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        vec![profitable_position],
    )?
    .with_cost_basis_equity(credits(10_000)?);

    let legacy = snapshot(StockRiskCalculator.evaluate(&legacy_input))?;
    let adjusted = snapshot(StockRiskCalculator.evaluate(&cost_basis_input))?;
    assert_eq!(legacy.available_margin(), credits(10_000)?);
    assert_eq!(adjusted.available_margin(), Money::zero());
    assert_eq!(adjusted.margin_equity(), legacy.margin_equity());
    assert_eq!(adjusted.status(), legacy.status());
    Ok(())
}

#[test]
fn unrealized_loss_still_reduces_new_position_available_margin(
) -> Result<(), Box<dyn std::error::Error>> {
    let losing_position = position(INSTRUMENT, 1_000, 80, 10)?;
    let legacy_input = input(
        10,
        20_000,
        0,
        0,
        50_000,
        0,
        0,
        0,
        vec![losing_position.clone()],
    )?;
    let cost_basis_input = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        10,
        credits(20_000)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        credits(50_000)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        vec![losing_position],
    )?
    .with_cost_basis_equity(credits(70_000)?);

    let legacy = snapshot(StockRiskCalculator.evaluate(&legacy_input))?;
    let adjusted = snapshot(StockRiskCalculator.evaluate(&cost_basis_input))?;
    assert_eq!(adjusted.margin_equity(), credits(50_000)?);
    assert_eq!(adjusted.initial_margin(), credits(40_000)?);
    assert_eq!(adjusted.available_margin(), credits(10_000)?);
    assert_eq!(adjusted.available_margin(), legacy.available_margin());
    assert!(adjusted.available_margin() < credits(30_000)?);
    Ok(())
}
