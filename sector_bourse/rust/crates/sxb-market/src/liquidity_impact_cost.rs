//! 订单相对单日流动性池的确定性冲击成本计算。
//!
//! 职责：按当前库存压力、成交量、日基础流动性与方向计算成交后压力及平均执行冲击。
//! 边界：只处理纯整数市场值，不读取账户、订单、报价或持久化状态。

use super::{error, MarketError, MarketErrorCode};
use sxb_types::{OrderSide, Price, RateBps, RATE_BPS_RATIO_DENOMINATOR};

/// 流动性冲击模型的稳定身份。
pub const LIQUIDITY_IMPACT_MODEL_ID: &str = "liquidity-impact-v2";

/// 默认累计冲击振幅的规范原始值与 `RateBps::from_bps(800)` 一致。
pub const LIQUIDITY_IMPACT_CURVE_AMPLITUDE_MINOR_UNITS: i64 = 8_000_000;

const RATE_PPM_DENOMINATOR: i128 = 1_000_000;

/// 返回默认累计冲击振幅。
#[must_use]
pub fn liquidity_impact_curve_amplitude_bps() -> RateBps {
    RateBps::from_minor_units(LIQUIDITY_IMPACT_CURVE_AMPLITUDE_MINOR_UNITS).unwrap_or_default()
}

/// 使用默认振幅计算一笔成交后的累计库存压力。
pub fn liquidity_impact_pressure_after_fill(
    current_pressure_bps: RateBps,
    quantity_units: i64,
    base_volume_units: i64,
    side: OrderSide,
) -> Result<RateBps, MarketError> {
    liquidity_impact_pressure_after_fill_with_amplitude(
        current_pressure_bps,
        quantity_units,
        base_volume_units,
        side,
        liquidity_impact_curve_amplitude_bps(),
    )
}

/// 使用显式市场振幅计算一笔成交后的累计库存压力。
pub fn liquidity_impact_pressure_after_fill_with_amplitude(
    current_pressure_bps: RateBps,
    quantity_units: i64,
    base_volume_units: i64,
    side: OrderSide,
    amplitude_bps: RateBps,
) -> Result<RateBps, MarketError> {
    if quantity_units <= 0 || base_volume_units <= 0 {
        return Err(error(
            MarketErrorCode::InvalidState,
            "quantity and base volume must be positive",
        ));
    }
    let amplitude = amplitude_bps.minor_units();
    if amplitude <= 0 {
        return Ok(current_pressure_bps);
    }
    let bound = amplitude
        .checked_sub(1)
        .ok_or_else(|| impact_error("amplitude bound overflow"))?;
    let minimum_pressure = bound
        .checked_neg()
        .ok_or_else(|| impact_error("pressure lower bound overflow"))?;
    let bounded_pressure = current_pressure_bps
        .minor_units()
        .clamp(minimum_pressure, bound);
    let denominator = amplitude
        .checked_sub(
            bounded_pressure
                .checked_abs()
                .ok_or_else(|| impact_error("pressure absolute overflow"))?,
        )
        .filter(|value| *value > 0)
        .ok_or_else(|| impact_error("pressure denominator overflow"))?;
    let current_ratio_ppm = i128::from(bounded_pressure)
        .checked_mul(RATE_PPM_DENOMINATOR)
        .and_then(|value| value.checked_div(i128::from(denominator)))
        .ok_or_else(|| impact_error("current ratio overflow"))?;
    let fill_ratio_ppm = i128::from(quantity_units)
        .checked_mul(RATE_PPM_DENOMINATOR)
        .and_then(|value| value.checked_div(i128::from(base_volume_units)))
        .ok_or_else(|| impact_error("fill ratio overflow"))?;
    let signed_fill_ratio_ppm = match side {
        OrderSide::Buy => fill_ratio_ppm,
        OrderSide::Sell => fill_ratio_ppm
            .checked_neg()
            .ok_or_else(|| impact_error("fill ratio overflow"))?,
    };
    let next_ratio_ppm = current_ratio_ppm
        .checked_add(signed_fill_ratio_ppm)
        .ok_or_else(|| impact_error("next ratio overflow"))?;
    let next_ratio_abs = next_ratio_ppm
        .checked_abs()
        .ok_or_else(|| impact_error("next ratio overflow"))?;
    let ratio_denominator = RATE_PPM_DENOMINATOR
        .checked_add(next_ratio_abs)
        .ok_or_else(|| impact_error("ratio denominator overflow"))?;
    let numerator = i128::from(amplitude)
        .checked_mul(next_ratio_abs)
        .ok_or_else(|| impact_error("pressure numerator overflow"))?;
    let rounded_numerator = numerator
        .checked_add(
            ratio_denominator
                .checked_div(2)
                .ok_or_else(|| impact_error("pressure rounding overflow"))?,
        )
        .ok_or_else(|| impact_error("pressure rounding overflow"))?;
    let pressure = rounded_numerator
        .checked_div(ratio_denominator)
        .ok_or_else(|| impact_error("pressure division overflow"))?
        .min(i128::from(amplitude));
    let signed_pressure = if next_ratio_ppm < 0 {
        pressure
            .checked_neg()
            .ok_or_else(|| impact_error("pressure negation overflow"))?
    } else {
        pressure
    };
    let raw = i64::try_from(signed_pressure).map_err(|_| impact_error("pressure exceeds i64"))?;
    RateBps::from_minor_units(raw).map_err(|failure| {
        error(
            MarketErrorCode::InvalidRate,
            format!("pressure rate invalid: {failure}"),
        )
    })
}

/// 返回一次成交从当前压力移动到下一压力时的平均执行冲击。
pub fn liquidity_impact_average_execution_impact(
    current_pressure_bps: RateBps,
    next_pressure_bps: RateBps,
) -> Result<RateBps, MarketError> {
    let current = i128::from(
        current_pressure_bps
            .minor_units()
            .checked_abs()
            .ok_or_else(|| impact_error("current pressure absolute overflow"))?,
    );
    let next = i128::from(
        next_pressure_bps
            .minor_units()
            .checked_abs()
            .ok_or_else(|| impact_error("next pressure absolute overflow"))?,
    );
    let average = current
        .checked_add(next)
        .and_then(|value| value.checked_add(1))
        .and_then(|value| value.checked_div(2))
        .ok_or_else(|| impact_error("average impact overflow"))?;
    let raw = i64::try_from(average).map_err(|_| impact_error("average impact exceeds i64"))?;
    RateBps::from_minor_units(raw).map_err(|failure| {
        error(
            MarketErrorCode::InvalidRate,
            format!("average impact rate invalid: {failure}"),
        )
    })
}

/// 把已计算的平均执行冲击应用到买价或卖价。
pub fn liquidity_impact_impacted_price(
    base_price: Price,
    side: OrderSide,
    impact_bps: RateBps,
) -> Result<Price, MarketError> {
    if impact_bps.minor_units() < 0 {
        return Err(error(
            MarketErrorCode::InvalidRate,
            "impactBps must be non-negative",
        ));
    }
    let delta = i128::from(base_price.raw())
        .checked_mul(i128::from(impact_bps.minor_units()))
        .and_then(|value| value.checked_div(i128::from(RATE_BPS_RATIO_DENOMINATOR)))
        .ok_or_else(|| impact_error("impacted price delta overflow"))?;
    let delta = if delta == 0 && impact_bps.minor_units() != 0 {
        1
    } else {
        delta
    };
    let base = i128::from(base_price.raw());
    let moved = match side {
        OrderSide::Buy => base.checked_add(delta),
        OrderSide::Sell => base.checked_sub(delta),
    }
    .ok_or_else(|| impact_error("impacted price overflow"))?;
    let bounded = moved.min(i128::from(sxb_types::MAX_PRICE_RAW)).max(1);
    let raw = i64::try_from(bounded).map_err(|_| impact_error("impacted price exceeds i64"))?;
    Price::from_raw(raw)
        .map_err(|failure| error(MarketErrorCode::InvalidState, failure.to_string()))
}

fn impact_error(detail: &'static str) -> MarketError {
    error(MarketErrorCode::InvalidState, detail)
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{
        liquidity_impact_average_execution_impact, liquidity_impact_curve_amplitude_bps,
        liquidity_impact_impacted_price, liquidity_impact_pressure_after_fill,
        liquidity_impact_pressure_after_fill_with_amplitude, LIQUIDITY_IMPACT_MODEL_ID,
    };
    use sxb_types::{OrderSide, Price, RateBps};

    const BASE_VOLUME: i64 = 3_000_000;

    fn rate_bps(bps: i64) -> RateBps {
        RateBps::from_bps(bps).expect("valid test rate")
    }

    #[test]
    fn model_identity_and_default_amplitude_are_frozen() {
        assert_eq!(LIQUIDITY_IMPACT_MODEL_ID, "liquidity-impact-v2");
        assert_eq!(
            liquidity_impact_curve_amplitude_bps().minor_units(),
            rate_bps(800).minor_units()
        );
    }

    #[test]
    fn one_third_of_daily_liquidity_produces_about_two_percent_pressure() {
        let empty = RateBps::from_minor_units(0).expect("zero rate");
        let pressure =
            liquidity_impact_pressure_after_fill(empty, 1_000_000, BASE_VOLUME, OrderSide::Buy)
                .expect("pressure");
        assert!(
            (pressure.minor_units() - rate_bps(200).minor_units()).abs() <= 100,
            "unexpected pressure {}",
            pressure.minor_units()
        );
    }

    #[test]
    fn consuming_daily_liquidity_produces_about_four_percent_pressure() {
        let empty = RateBps::from_minor_units(0).expect("zero rate");
        assert_eq!(
            liquidity_impact_pressure_after_fill(empty, BASE_VOLUME, BASE_VOLUME, OrderSide::Buy)
                .expect("pressure"),
            rate_bps(400)
        );
    }

    #[test]
    fn split_orders_produce_the_same_cumulative_pressure() {
        let empty = RateBps::from_minor_units(0).expect("zero rate");
        let first = liquidity_impact_pressure_after_fill(
            empty,
            BASE_VOLUME / 2,
            BASE_VOLUME,
            OrderSide::Buy,
        )
        .expect("first pressure");
        let split = liquidity_impact_pressure_after_fill(
            first,
            BASE_VOLUME / 2,
            BASE_VOLUME,
            OrderSide::Buy,
        )
        .expect("split pressure");
        let single =
            liquidity_impact_pressure_after_fill(empty, BASE_VOLUME, BASE_VOLUME, OrderSide::Buy)
                .expect("single pressure");
        assert!((single.minor_units() - split.minor_units()).abs() <= 1);
    }

    #[test]
    fn large_orders_pay_much_more_average_impact_than_small_orders() {
        let empty = RateBps::from_minor_units(0).expect("zero rate");
        let small_next = liquidity_impact_pressure_after_fill(
            empty,
            BASE_VOLUME / 100,
            BASE_VOLUME,
            OrderSide::Buy,
        )
        .expect("small pressure");
        let large_next =
            liquidity_impact_pressure_after_fill(empty, BASE_VOLUME, BASE_VOLUME, OrderSide::Buy)
                .expect("large pressure");
        let small_average =
            liquidity_impact_average_execution_impact(empty, small_next).expect("small average");
        let large_average =
            liquidity_impact_average_execution_impact(empty, large_next).expect("large average");
        assert!(
            large_average.minor_units() > small_average.minor_units().saturating_mul(20),
            "large and small average impacts are too close"
        );
        let reference = Price::from_raw(100_000).expect("reference price");
        assert!(
            liquidity_impact_impacted_price(reference, OrderSide::Buy, large_average)
                .expect("buy price")
                .raw()
                > reference.raw()
        );
        assert!(
            liquidity_impact_impacted_price(reference, OrderSide::Sell, large_average)
                .expect("sell price")
                .raw()
                < reference.raw()
        );
    }

    #[test]
    fn sell_pressure_is_symmetric_and_zero_amplitude_is_a_noop() {
        let buy = liquidity_impact_pressure_after_fill(
            rate_bps(0),
            BASE_VOLUME / 10,
            BASE_VOLUME,
            OrderSide::Buy,
        )
        .expect("buy pressure");
        let sell = liquidity_impact_pressure_after_fill(
            rate_bps(0),
            BASE_VOLUME / 10,
            BASE_VOLUME,
            OrderSide::Sell,
        )
        .expect("sell pressure");
        assert_eq!(buy.minor_units(), sell.minor_units().saturating_neg());
        let current = rate_bps(25);
        let retained = liquidity_impact_pressure_after_fill_with_amplitude(
            current,
            BASE_VOLUME / 10,
            BASE_VOLUME,
            OrderSide::Buy,
            rate_bps(0),
        )
        .expect("zero amplitude");
        assert_eq!(retained, current);
    }

    #[test]
    fn invalid_inputs_fail_closed() {
        let empty = RateBps::from_minor_units(0).expect("zero rate");
        assert!(
            liquidity_impact_pressure_after_fill(empty, 0, BASE_VOLUME, OrderSide::Buy).is_err()
        );
        assert!(liquidity_impact_pressure_after_fill(empty, 1, 0, OrderSide::Buy).is_err());
        let price = Price::from_raw(100_000).expect("price");
        assert!(liquidity_impact_impacted_price(price, OrderSide::Buy, rate_bps(-1)).is_err());
    }
}
