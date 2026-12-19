//! 单只股票开盘日流动性引导数学。
//!
//! 职责：从总股本、每日 tick 数、参考价和版本化流动性策略计算日/ tick /玩家活动预算
//! 与双边初始报价。边界：只做纯整数定点计算，不创建市场、订单或持久化状态。

use sxb_types::{Price, RatePpm, MAX_PRICE_RAW};

const MAX_TICKS_PER_DAY: i64 = 4096;
const PPM_DENOMINATOR: i128 = 1_000_000;
const TWO: i128 = 2;

/// 流动性引导数学的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketLiquidityBootstrapErrorV1 {
    /// 字段不满足输入或策略范围。
    InvalidInput(&'static str),
    /// 受检定点整数或价差运算溢出。
    ArithmeticOverflow(&'static str),
}

impl MarketLiquidityBootstrapErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-LIQUIDITY-INVALID-INPUT",
            Self::ArithmeticOverflow(_) => "SXB-LIQUIDITY-OVERFLOW",
        }
    }
}

/// 单只股票不可变的每日流动性策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketLiquidityBootstrapPolicyV1 {
    daily_liquidity_rate: RatePpm,
    total_spread_rate: RatePpm,
    maximum_daily_volume_units: i64,
}

impl MarketLiquidityBootstrapPolicyV1 {
    /// 创建经范围校验的每日流动性策略。
    pub fn new(
        daily_liquidity_rate: RatePpm,
        total_spread_rate: RatePpm,
        maximum_daily_volume_units: i64,
    ) -> Result<Self, MarketLiquidityBootstrapErrorV1> {
        if daily_liquidity_rate.ppm() <= 0 || daily_liquidity_rate.ppm() > PPM_DENOMINATOR as i64 {
            return Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
                "dailyLiquidityRate",
            ));
        }
        if total_spread_rate.ppm() <= 0 || total_spread_rate.ppm() > PPM_DENOMINATOR as i64 {
            return Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
                "totalSpreadRate",
            ));
        }
        if maximum_daily_volume_units <= 0 {
            return Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
                "maximumDailyVolumeUnits",
            ));
        }
        Ok(Self {
            daily_liquidity_rate,
            total_spread_rate,
            maximum_daily_volume_units,
        })
    }
}

/// 开盘日流动性预算与双边初始报价。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketLiquidityBootstrapResultV1 {
    base_volume_units: i64,
    tick_budget_units: i64,
    player_budget_units: i64,
    bid: Price,
    ask: Price,
}

impl MarketLiquidityBootstrapResultV1 {
    /// 返回一天的基本活动数量。
    #[must_use]
    pub const fn base_volume_units(self) -> i64 {
        self.base_volume_units
    }

    /// 返回单个 tick 的基本活动预算。
    #[must_use]
    pub const fn tick_budget_units(self) -> i64 {
        self.tick_budget_units
    }

    /// 返回一天玩家可成交的流动性数量。
    #[must_use]
    pub const fn player_budget_units(self) -> i64 {
        self.player_budget_units
    }

    /// 返回低于参考价的正出价。
    #[must_use]
    pub const fn bid(self) -> Price {
        self.bid
    }

    /// 返回高于参考价的正要价。
    #[must_use]
    pub const fn ask(self) -> Price {
        self.ask
    }
}

/// 计算确定性开盘日流动性计划。
pub fn calculate_market_liquidity_bootstrap(
    shares_outstanding_units: i64,
    ticks_per_day: i64,
    reference_price: Price,
    policy: &MarketLiquidityBootstrapPolicyV1,
) -> Result<MarketLiquidityBootstrapResultV1, MarketLiquidityBootstrapErrorV1> {
    if shares_outstanding_units <= 0 {
        return Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
            "sharesOutstandingUnits",
        ));
    }
    if !(1..=MAX_TICKS_PER_DAY).contains(&ticks_per_day) {
        return Err(MarketLiquidityBootstrapErrorV1::InvalidInput("ticksPerDay"));
    }
    if policy.maximum_daily_volume_units < ticks_per_day {
        return Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
            "maximumDailyVolumeUnits",
        ));
    }

    let turnover_target = multiply_rate_floor(
        shares_outstanding_units,
        policy.daily_liquidity_rate,
        "turnoverTarget",
    )?;
    let target_volume = policy
        .maximum_daily_volume_units
        .min(ticks_per_day.max(turnover_target.max(1)));
    let tick_budget = target_volume
        .checked_div(ticks_per_day)
        .map(|value| value.max(1))
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(
            "tickBudget",
        ))?;
    let base_volume = tick_budget.checked_mul(ticks_per_day).ok_or(
        MarketLiquidityBootstrapErrorV1::ArithmeticOverflow("baseVolume"),
    )?;

    let reference_raw = reference_price.raw();
    let spread_numerator = i128::from(reference_raw)
        .checked_mul(i128::from(policy.total_spread_rate.ppm()))
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(
            "halfSpread",
        ))?;
    let spread_denominator = PPM_DENOMINATOR.checked_mul(TWO).ok_or(
        MarketLiquidityBootstrapErrorV1::ArithmeticOverflow("halfSpread"),
    )?;
    let raw_half_spread = divide_ceiling(spread_numerator, spread_denominator, "halfSpread")?;
    let half_spread = raw_half_spread.max(1);
    let bid_raw = reference_raw
        .checked_sub(half_spread)
        .filter(|value| *value > 0)
        .unwrap_or(1);
    let ask_threshold = MAX_PRICE_RAW.checked_sub(half_spread).ok_or(
        MarketLiquidityBootstrapErrorV1::ArithmeticOverflow("askRaw"),
    )?;
    let ask_raw = if reference_raw > ask_threshold {
        MAX_PRICE_RAW
    } else {
        reference_raw.checked_add(half_spread).ok_or(
            MarketLiquidityBootstrapErrorV1::ArithmeticOverflow("askRaw"),
        )?
    };
    if ask_raw <= bid_raw {
        return Err(MarketLiquidityBootstrapErrorV1::InvalidInput("spread"));
    }
    let bid = Price::from_raw(bid_raw)
        .map_err(|_| MarketLiquidityBootstrapErrorV1::InvalidInput("bid"))?;
    let ask = Price::from_raw(ask_raw)
        .map_err(|_| MarketLiquidityBootstrapErrorV1::InvalidInput("ask"))?;
    Ok(MarketLiquidityBootstrapResultV1 {
        base_volume_units: base_volume,
        tick_budget_units: tick_budget,
        player_budget_units: base_volume,
        bid,
        ask,
    })
}

fn multiply_rate_floor(
    value: i64,
    rate: RatePpm,
    field: &'static str,
) -> Result<i64, MarketLiquidityBootstrapErrorV1> {
    let numerator = i128::from(value)
        .checked_mul(i128::from(rate.ppm()))
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))?;
    let quotient = numerator
        .checked_div(PPM_DENOMINATOR)
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))?;
    i64::try_from(quotient).map_err(|_| MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))
}

fn divide_ceiling(
    numerator: i128,
    denominator: i128,
    field: &'static str,
) -> Result<i64, MarketLiquidityBootstrapErrorV1> {
    let quotient = numerator
        .checked_div(denominator)
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))?;
    let remainder = numerator
        .checked_rem(denominator)
        .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))?;
    let rounded = if remainder == 0 {
        quotient
    } else {
        quotient
            .checked_add(1)
            .ok_or(MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))?
    };
    i64::try_from(rounded).map_err(|_| MarketLiquidityBootstrapErrorV1::ArithmeticOverflow(field))
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{
        calculate_market_liquidity_bootstrap, MarketLiquidityBootstrapErrorV1,
        MarketLiquidityBootstrapPolicyV1,
    };
    use sxb_types::{Price, RatePpm};

    fn policy(
        daily_ppm: i64,
        spread_ppm: i64,
        maximum_daily_volume_units: i64,
    ) -> MarketLiquidityBootstrapPolicyV1 {
        MarketLiquidityBootstrapPolicyV1::new(
            RatePpm::from_unit_interval(daily_ppm).expect("daily rate"),
            RatePpm::from_unit_interval(spread_ppm).expect("spread rate"),
            maximum_daily_volume_units,
        )
        .expect("policy")
    }

    #[test]
    fn default_policy_produces_deterministic_daily_budgets_and_spread() {
        let result = calculate_market_liquidity_bootstrap(
            1_000_000,
            12,
            Price::from_raw(10_000).expect("price"),
            &policy(10_000, 10_000, 1_000_000_000),
        )
        .expect("liquidity");
        assert_eq!(result.base_volume_units(), 9_996);
        assert_eq!(result.tick_budget_units(), 833);
        assert_eq!(result.player_budget_units(), 9_996);
        assert_eq!(result.bid().raw(), 9_950);
        assert_eq!(result.ask().raw(), 10_050);
    }

    #[test]
    fn custom_rates_and_safety_cap_are_applied_before_quote_generation() {
        let result = calculate_market_liquidity_bootstrap(
            10_000_000,
            8,
            Price::from_raw(1_000_000).expect("price"),
            &policy(100_000, 20_000, 1_000),
        )
        .expect("liquidity");
        assert_eq!(result.base_volume_units(), 1_000);
        assert_eq!(result.tick_budget_units(), 125);
        assert_eq!(result.player_budget_units(), 1_000);
        assert_eq!(result.bid().raw(), 990_000);
        assert_eq!(result.ask().raw(), 1_010_000);
    }

    #[test]
    fn sub_one_unit_liquidity_still_reserves_one_executable_unit() {
        let result = calculate_market_liquidity_bootstrap(
            1,
            12,
            Price::from_raw(1).expect("price"),
            &policy(1, 1, 12),
        )
        .expect("liquidity");
        assert_eq!(result.base_volume_units(), 12);
        assert_eq!(result.tick_budget_units(), 1);
        assert_eq!(result.player_budget_units(), 12);
        assert_eq!(result.bid().raw(), 1);
        assert_eq!(result.ask().raw(), 2);
    }

    #[test]
    fn invalid_inputs_fail_closed_instead_of_clamping() {
        let price = Price::from_raw(10_000).expect("price");
        assert!(matches!(
            calculate_market_liquidity_bootstrap(
                0,
                12,
                price,
                &policy(10_000, 10_000, 1_000_000_000)
            ),
            Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
                "sharesOutstandingUnits"
            ))
        ));
        assert!(matches!(
            calculate_market_liquidity_bootstrap(1_000_000, 12, price, &policy(10_000, 10_000, 11)),
            Err(MarketLiquidityBootstrapErrorV1::InvalidInput(
                "maximumDailyVolumeUnits"
            ))
        ));
    }
}
