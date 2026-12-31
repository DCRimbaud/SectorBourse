//! 股票每日流动性率、完整价差与数量上限的确定性策略投影。
//!
//! 职责：按市值锚点归一、收入/维护/中断压力缩放和势力覆盖溢价生成与公司证据一致的流动性策略。
//! 边界：只消费显式整数事实，不读取游戏、公司对象、配置或持久化状态。

/// 当前权益日流动性策略的模型身份；版本变化必须进入配置哈希。
pub const EQUITY_DAILY_LIQUIDITY_MODEL_ID: &str = "equity-daily-liquidity-v4";
/// 最小市值锚点。
pub const MINIMUM_MARKET_CAP_ANCHOR_CREDITS: i64 = 6_300_000_000;
/// 流动性/价差档位的最大市值锚点，不是公司估值上限。
///
/// <p>模型市值超过该锚后，基础价差维持 `8 bps` 的流动性底价，但公司仍可继续通过幂律
/// 估值曲线增长；该常量只决定价差随规模收窄到何时停止，不参与市值封顶。
pub const MAXIMUM_MARKET_CAP_ANCHOR_CREDITS: i64 = 20_000_000_000;
/// 正常每日流动性率。
pub const BASE_DAILY_LIQUIDITY_PPM: i64 = 10_000;
/// 严重压力下最低每日流动性率。
pub const MINIMUM_STRESSED_LIQUIDITY_PPM: i64 = 5_000;
/// 大公司基础完整价差。
pub const MINIMUM_BASE_SPREAD_BPS: i64 = 8;
/// 小公司基础完整价差。
pub const MAXIMUM_BASE_SPREAD_BPS: i64 = 60;
/// 中断压力可增加的最大价差。
pub const MAXIMUM_STRESS_SPREAD_BPS: i64 = 80;
/// 最终完整价差下限。
pub const MINIMUM_TOTAL_SPREAD_BPS: i64 = 4;
/// 最终完整价差上限。
pub const MAXIMUM_TOTAL_SPREAD_BPS: i64 = 200;
/// 单日数量硬上限。
pub const MAXIMUM_DAILY_VOLUME_UNITS: i64 = 1_000_000_000;

const PPM_DENOMINATOR: i128 = 1_000_000;

/// 流动性策略输入不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EquityMarketLiquidityPolicyErrorV1 {
    /// 市值或市场数量不合法。
    InvalidInput,
}

impl EquityMarketLiquidityPolicyErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        "SXB-EQUITY-LIQUIDITY-INPUT"
    }
}

/// 已归一流动性策略参数。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityMarketLiquidityPolicyProjectionV1 {
    /// 每日流动性率，单位 ppm。
    pub daily_liquidity_rate_ppm: i64,
    /// 完整买卖价差率，单位 ppm。
    pub total_spread_rate_ppm: i64,
    /// 单日数量上限。
    pub maximum_daily_volume_units: i64,
}

/// 根据公司证据生成单只股票的流动性策略。
pub fn project_equity_market_liquidity_policy(
    market_cap_credits: i64,
    income_minor_units: i64,
    upkeep_minor_units: i64,
    disruption_minor_units: i64,
    market_count: u32,
) -> Result<EquityMarketLiquidityPolicyProjectionV1, EquityMarketLiquidityPolicyErrorV1> {
    if market_cap_credits <= 0 || market_count == 0 {
        return Err(EquityMarketLiquidityPolicyErrorV1::InvalidInput);
    }
    let size_ppm = normalize_market_cap(market_cap_credits)?;
    let spread_span = MAXIMUM_BASE_SPREAD_BPS
        .checked_sub(MINIMUM_BASE_SPREAD_BPS)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    let base_spread_bps = MAXIMUM_BASE_SPREAD_BPS
        .checked_sub(scaled_span(spread_span, size_ppm)?)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;

    let income = income_minor_units.max(0);
    let upkeep = upkeep_minor_units.max(0);
    let disruption = disruption_minor_units.max(0);
    let observed_activity = saturating_add_non_negative(income, upkeep);
    let exposed_activity = saturating_add_non_negative(observed_activity, disruption);
    let stress_ppm = if observed_activity == 0 || disruption == 0 {
        0
    } else {
        ratio_ppm(disruption, exposed_activity)?
    };
    let liquidity_stress_ppm = scaled_span(BASE_DAILY_LIQUIDITY_PPM / 2, stress_ppm)?;
    let daily_liquidity_ppm = MINIMUM_STRESSED_LIQUIDITY_PPM.max(
        BASE_DAILY_LIQUIDITY_PPM
            .checked_sub(liquidity_stress_ppm)
            .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?,
    );
    let stress_spread_bps = scaled_span(MAXIMUM_STRESS_SPREAD_BPS, stress_ppm)?;
    let coverage_bps = market_coverage_premium_bps(market_count);
    let total_spread_bps = between(
        MINIMUM_TOTAL_SPREAD_BPS,
        MAXIMUM_TOTAL_SPREAD_BPS,
        saturating_add_non_negative(
            base_spread_bps,
            saturating_add_non_negative(stress_spread_bps, coverage_bps),
        ),
    );
    Ok(EquityMarketLiquidityPolicyProjectionV1 {
        daily_liquidity_rate_ppm: daily_liquidity_ppm,
        total_spread_rate_ppm: total_spread_bps
            .checked_mul(100)
            .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?,
        maximum_daily_volume_units: MAXIMUM_DAILY_VOLUME_UNITS,
    })
}

fn normalize_market_cap(
    market_cap_credits: i64,
) -> Result<i64, EquityMarketLiquidityPolicyErrorV1> {
    let capped = market_cap_credits.clamp(
        MINIMUM_MARKET_CAP_ANCHOR_CREDITS,
        MAXIMUM_MARKET_CAP_ANCHOR_CREDITS,
    );
    let numerator = capped
        .checked_sub(MINIMUM_MARKET_CAP_ANCHOR_CREDITS)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    let denominator = MAXIMUM_MARKET_CAP_ANCHOR_CREDITS
        .checked_sub(MINIMUM_MARKET_CAP_ANCHOR_CREDITS)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    ratio_ppm(numerator, denominator)
}

fn market_coverage_premium_bps(market_count: u32) -> i64 {
    match market_count {
        0 | 1 => 10,
        2 => 5,
        _ => 0,
    }
}

fn ratio_ppm(numerator: i64, denominator: i64) -> Result<i64, EquityMarketLiquidityPolicyErrorV1> {
    if numerator <= 0 {
        return Ok(0);
    }
    if denominator <= 0 {
        return Err(EquityMarketLiquidityPolicyErrorV1::InvalidInput);
    }
    let scaled = i128::from(numerator)
        .checked_mul(PPM_DENOMINATOR)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    let value = scaled
        .checked_div(i128::from(denominator))
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    i64::try_from(value.min(PPM_DENOMINATOR))
        .map_err(|_| EquityMarketLiquidityPolicyErrorV1::InvalidInput)
}

fn scaled_span(span: i64, ppm: i64) -> Result<i64, EquityMarketLiquidityPolicyErrorV1> {
    if span <= 0 || ppm <= 0 {
        return Ok(0);
    }
    let scaled = i128::from(span)
        .checked_mul(i128::from(ppm))
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    let value = scaled
        .checked_div(PPM_DENOMINATOR)
        .ok_or(EquityMarketLiquidityPolicyErrorV1::InvalidInput)?;
    i64::try_from(value).map_err(|_| EquityMarketLiquidityPolicyErrorV1::InvalidInput)
}

fn saturating_add_non_negative(left: i64, right: i64) -> i64 {
    left.max(0).checked_add(right.max(0)).unwrap_or(i64::MAX)
}

fn between(minimum: i64, maximum: i64, value: i64) -> i64 {
    value.max(minimum).min(maximum)
}

#[cfg(test)]
mod tests {
    use super::{
        project_equity_market_liquidity_policy, EquityMarketLiquidityPolicyErrorV1,
        MAXIMUM_TOTAL_SPREAD_BPS, MINIMUM_STRESSED_LIQUIDITY_PPM,
    };

    #[test]
    fn market_cap_anchors_narrow_spread_to_liquidity_floor() {
        let small = project(6_300_000_000, 1_000_000, 1_000_000, 0, 1).expect("small policy");
        let large = project(20_000_000_000, 1_000_000, 1_000_000, 0, 1).expect("large policy");
        assert_eq!(10_000, small.daily_liquidity_rate_ppm);
        assert_eq!(10_000, large.daily_liquidity_rate_ppm);
        assert_eq!(70, small.total_spread_rate_ppm / 100);
        assert_eq!(18, large.total_spread_rate_ppm / 100);
    }

    #[test]
    fn disruption_reduces_liquidity_and_widens_spread_within_caps() {
        let calm = project(1_000_000_000, 4_000_000, 4_000_000, 1_000_000, 1).expect("calm policy");
        let stressed =
            project(1_000_000_000, 4_000_000, 4_000_000, 100_000_000, 1).expect("stressed policy");
        assert!(stressed.daily_liquidity_rate_ppm < calm.daily_liquidity_rate_ppm);
        assert!(stressed.total_spread_rate_ppm > calm.total_spread_rate_ppm);
        assert!(stressed.daily_liquidity_rate_ppm >= MINIMUM_STRESSED_LIQUIDITY_PPM);
        assert!(stressed.total_spread_rate_ppm / 100 <= MAXIMUM_TOTAL_SPREAD_BPS);
    }

    #[test]
    fn negative_activity_is_clamped_and_extreme_addition_saturates() {
        let clamped = project(8_000_000_000, -10, -20, -30, 3).expect("clamped policy");
        assert_eq!(
            clamped,
            project(8_000_000_000, 0, 0, 0, 3).expect("zero policy")
        );
        let extreme =
            project(8_000_000_000, i64::MAX, i64::MAX, i64::MAX, 3).expect("saturated policy");
        assert!(extreme.total_spread_rate_ppm / 100 <= MAXIMUM_TOTAL_SPREAD_BPS);
    }

    #[test]
    fn invalid_market_cap_or_market_count_fails_closed() {
        assert_eq!(
            project_equity_market_liquidity_policy(0, 0, 0, 0, 1),
            Err(EquityMarketLiquidityPolicyErrorV1::InvalidInput)
        );
        assert_eq!(
            project_equity_market_liquidity_policy(1, 0, 0, 0, 0),
            Err(EquityMarketLiquidityPolicyErrorV1::InvalidInput)
        );
    }

    fn project(
        market_cap: i64,
        income: i64,
        upkeep: i64,
        disruption: i64,
        market_count: u32,
    ) -> Result<super::EquityMarketLiquidityPolicyProjectionV1, EquityMarketLiquidityPolicyErrorV1>
    {
        project_equity_market_liquidity_policy(market_cap, income, upkeep, disruption, market_count)
    }
}
