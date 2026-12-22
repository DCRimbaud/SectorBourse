//! 现金买入订单的保守预占与最大可买数量计算。
//!
//! 职责：按价格缓冲、费用、市场冲击和可用现金计算现金买入预占明细，并反推最大整手可买数量。
//! 边界：只处理纯值领域计算，不读取账户、订单、市场 owner、UI 或持久化状态。

use sxb_market::{
    liquidity_impact_average_execution_impact, liquidity_impact_pressure_after_fill_with_amplitude,
    MarketError,
};
use sxb_math::mul_div_ceiling;
use sxb_orders::{OrderError, OrderErrorCode, OrderReservationPolicyV1};
use sxb_types::{Money, Price, Quantity, RateBps, MAX_QUANTITY_UNITS, RATE_BPS_RATIO_DENOMINATOR};

/// 单笔现金买入的保守资金预占明细。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CashBuyReservationEstimateV1 {
    principal: Money,
    fee: Money,
    impact: Money,
    total: Money,
}

impl CashBuyReservationEstimateV1 {
    /// 返回包含价格缓冲的本金预占。
    #[must_use]
    pub const fn principal(self) -> Money {
        self.principal
    }

    /// 返回比例费用与最低费用中的较高值。
    #[must_use]
    pub const fn fee(self) -> Money {
        self.fee
    }

    /// 返回按平均执行冲击计算的冲击缓冲。
    #[must_use]
    pub const fn impact(self) -> Money {
        self.impact
    }

    /// 返回本金、费用与冲击缓冲之和。
    #[must_use]
    pub const fn total(self) -> Money {
        self.total
    }
}

/// 估算一笔现金买入的完整资金预占。
pub fn estimate_cash_buy_reservation(
    base_price: Price,
    quantity: Quantity,
    base_volume_at_open_units: i64,
    inventory_pressure_bps: RateBps,
    policy: &OrderReservationPolicyV1,
    impact_amplitude_bps: RateBps,
) -> Result<CashBuyReservationEstimateV1, OrderError> {
    if quantity.units() <= 0 || base_volume_at_open_units < 0 {
        return Err(OrderError::new(
            OrderErrorCode::InvalidQuantity,
            Some(
                "cash buy estimate requires positive quantity and non-negative base volume".into(),
            ),
        ));
    }
    let raw_principal = Money::from_minor_units(
        base_price
            .raw()
            .checked_mul(quantity.units())
            .ok_or_else(|| arithmetic_error("cash buy raw principal overflow"))?,
    );
    let price_buffer = apply_bps_ceiling(raw_principal, policy.price_buffer_bps())?;
    let principal = raw_principal
        .checked_add(price_buffer)
        .map_err(OrderError::from)?;
    let fee = policy.fee_for(principal)?;
    let impact_rate = if base_volume_at_open_units == 0 {
        RateBps::from_minor_units(0).map_err(OrderError::from)?
    } else {
        let next_pressure = liquidity_impact_pressure_after_fill_with_amplitude(
            inventory_pressure_bps,
            quantity.units(),
            base_volume_at_open_units,
            sxb_types::OrderSide::Buy,
            impact_amplitude_bps,
        )
        .map_err(map_market_error)?;
        liquidity_impact_average_execution_impact(inventory_pressure_bps, next_pressure)
            .map_err(map_market_error)?
    };
    let impact = apply_bps_ceiling(principal, impact_rate)?;
    let total = principal
        .checked_add(fee)
        .map_err(OrderError::from)?
        .checked_add(impact)
        .map_err(OrderError::from)?;
    Ok(CashBuyReservationEstimateV1 {
        principal,
        fee,
        impact,
        total,
    })
}

/// 按与后端预占一致的公式反推最大可买整手数量。
pub fn maximum_affordable_cash_buy_quantity(
    base_price: Price,
    lot_size_units: i64,
    base_volume_at_open_units: i64,
    inventory_pressure_bps: RateBps,
    policy: &OrderReservationPolicyV1,
    impact_amplitude_bps: RateBps,
    spendable_cash: Money,
) -> Result<i64, OrderError> {
    if lot_size_units <= 0 || base_volume_at_open_units < 0 {
        return Err(OrderError::new(
            OrderErrorCode::InvalidQuantity,
            Some("lot size must be positive and base volume non-negative".into()),
        ));
    }
    if spendable_cash.minor_units() < 0 {
        return Err(OrderError::new(
            OrderErrorCode::NegativeValue,
            Some("spendableCashMinorUnits must be non-negative".into()),
        ));
    }
    let affordable_units = spendable_cash
        .minor_units()
        .checked_div(base_price.raw())
        .ok_or_else(|| arithmetic_error("maximum affordable unit division overflow"))?;
    let maximum_units = MAX_QUANTITY_UNITS.min(affordable_units);
    let maximum_lots = maximum_units
        .checked_div(lot_size_units)
        .ok_or_else(|| arithmetic_error("maximum affordable lot division overflow"))?;
    let mut high = maximum_lots
        .checked_mul(lot_size_units)
        .ok_or_else(|| arithmetic_error("maximum affordable high bound overflow"))?;
    let mut low = 0_i64;
    while low < high {
        let half = high
            .checked_sub(low)
            .and_then(|value| value.checked_add(1))
            .and_then(|value| value.checked_div(2))
            .ok_or_else(|| arithmetic_error("affordable binary search overflow"))?;
        let rounded_lots = low
            .checked_add(half)
            .ok_or_else(|| arithmetic_error("affordable binary search overflow"))?
            .checked_div(lot_size_units)
            .ok_or_else(|| arithmetic_error("affordable binary search division overflow"))?;
        let mut middle = rounded_lots
            .checked_mul(lot_size_units)
            .ok_or_else(|| arithmetic_error("affordable middle overflow"))?;
        if middle <= low {
            middle = high.min(
                low.checked_add(lot_size_units)
                    .ok_or_else(|| arithmetic_error("affordable lower bound overflow"))?,
            );
        }
        let affordable = Quantity::from_units(middle)
            .ok()
            .and_then(|quantity| {
                estimate_cash_buy_reservation(
                    base_price,
                    quantity,
                    base_volume_at_open_units,
                    inventory_pressure_bps,
                    policy,
                    impact_amplitude_bps,
                )
                .ok()
            })
            .is_some_and(|estimate| estimate.total().minor_units() <= spendable_cash.minor_units());
        if affordable {
            low = middle;
        } else {
            high = middle.saturating_sub(lot_size_units).max(0);
        }
    }
    low.checked_div(lot_size_units)
        .and_then(|lots| lots.checked_mul(lot_size_units))
        .ok_or_else(|| arithmetic_error("maximum affordable result overflow"))
}

fn apply_bps_ceiling(amount: Money, rate: RateBps) -> Result<Money, OrderError> {
    let value = mul_div_ceiling(
        amount.minor_units(),
        rate.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(|_| arithmetic_error("bps ceiling conversion overflow"))?;
    Ok(Money::from_minor_units(value))
}

fn map_market_error(failure: MarketError) -> OrderError {
    OrderError::new(
        OrderErrorCode::Overflow,
        Some(failure.diagnostic().to_owned()),
    )
}

fn arithmetic_error(detail: &str) -> OrderError {
    OrderError::new(OrderErrorCode::Overflow, Some(detail.to_owned()))
}

#[cfg(test)]
mod tests {
    use super::{estimate_cash_buy_reservation, maximum_affordable_cash_buy_quantity};
    use sxb_market::liquidity_impact_curve_amplitude_bps;
    use sxb_orders::OrderReservationPolicyV1;
    use sxb_types::{Money, Price, Quantity, RateBps};

    fn rate_bps(value: i64) -> RateBps {
        RateBps::from_bps(value).expect("valid rate")
    }

    fn policy(
        price_bps: i64,
        impact_bps: i64,
        fee_bps: i64,
        minimum_fee: Money,
    ) -> OrderReservationPolicyV1 {
        OrderReservationPolicyV1::new(
            "estimator-test".into(),
            rate_bps(price_bps),
            rate_bps(impact_bps),
            rate_bps(fee_bps),
            minimum_fee,
        )
        .expect("valid policy")
    }

    #[test]
    fn total_includes_price_fee_and_impact_buffers() {
        let policy = policy(50, 100, 10, Money::from_whole_credits(1).expect("credits"));
        let estimate = estimate_cash_buy_reservation(
            Price::from_raw(100_000).expect("price"),
            Quantity::from_units(100).expect("quantity"),
            10_000,
            rate_bps(20),
            &policy,
            liquidity_impact_curve_amplitude_bps(),
        )
        .expect("estimate");
        let expected_total = estimate
            .principal()
            .checked_add(estimate.fee())
            .and_then(|value| value.checked_add(estimate.impact()))
            .expect("total");
        assert_eq!(estimate.total(), expected_total);
        assert!(estimate.total() > estimate.principal());
        assert!(estimate.fee().minor_units() > 0);
        assert!(estimate.impact().minor_units() > 0);
    }

    #[test]
    fn zero_quantity_and_negative_base_volume_fail_closed() {
        let policy = policy(0, 0, 0, Money::zero());
        let price = Price::from_raw(100_000).expect("price");
        assert!(estimate_cash_buy_reservation(
            price,
            Quantity::from_units(0).expect("zero"),
            1_000,
            RateBps::from_minor_units(0).expect("zero rate"),
            &policy,
            liquidity_impact_curve_amplitude_bps(),
        )
        .is_err());
        assert!(estimate_cash_buy_reservation(
            price,
            Quantity::from_units(1).expect("one"),
            -1,
            RateBps::from_minor_units(0).expect("zero rate"),
            &policy,
            liquidity_impact_curve_amplitude_bps(),
        )
        .is_err());
    }

    #[test]
    fn maximum_affordable_quantity_respects_buffers_and_board_lots() {
        let zero_policy = policy(0, 0, 0, Money::zero());
        let price = Price::from_raw(100_000).expect("price");
        let zero_rate = RateBps::from_minor_units(0).expect("zero rate");
        assert_eq!(
            maximum_affordable_cash_buy_quantity(
                price,
                100,
                0,
                zero_rate,
                &zero_policy,
                zero_rate,
                Money::from_minor_units(25_000_000),
            )
            .expect("maximum"),
            200
        );
        let buffered = policy(50, 0, 10, Money::from_minor_units(0));
        let maximum = maximum_affordable_cash_buy_quantity(
            price,
            100,
            10_000,
            zero_rate,
            &buffered,
            liquidity_impact_curve_amplitude_bps(),
            Money::from_minor_units(15_000_000),
        )
        .expect("buffered maximum");
        assert!(maximum < 200);
        assert_eq!(maximum % 100, 0);
    }

    #[test]
    fn maximum_affordable_quantity_is_zero_when_one_lot_is_unaffordable() {
        let zero_policy = policy(0, 0, 0, Money::zero());
        let price = Price::from_raw(100_000).expect("price");
        let zero_rate = RateBps::from_minor_units(0).expect("zero rate");
        assert_eq!(
            maximum_affordable_cash_buy_quantity(
                price,
                100,
                0,
                zero_rate,
                &zero_policy,
                zero_rate,
                Money::from_minor_units(9_999_999),
            )
            .expect("maximum"),
            0
        );
    }
}
