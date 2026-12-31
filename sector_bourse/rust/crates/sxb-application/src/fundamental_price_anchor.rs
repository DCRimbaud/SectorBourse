//! 基本面价格锚的确定性日级收敛。
//!
//! 职责：把正观察价格按单位区间 ppm 向正基本面价格移动一步。
//!
//! 边界与不变量：纯定点计算，不读取市场、公司、订单、UI 或持久化；结果始终位于
//! `[1, MAX_PRICE_RAW]`，不越过基本面目标，也不因无限精度差异舍入为零。

use sxb_types::{MAX_PRICE_RAW, RATE_PPM_UNIT_DENOMINATOR};

/// 每个市场日默认向基本面锚收敛 0.15%（仅用于价格恰好等于锚时的中性分支）。
///
/// 旧版 5% 的日收敛会在约两周内抹平任何偏离基本面的趋势，导致长期价格被静态经营数据钉死。
/// 现在只把基本面锚作为慢速估值引力，给多季度趋势与多年情绪周期留出空间。
pub const DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM: i64 = 1_500;

/// 价格高于基本面锚时每日只修正 0.11% 的估值缺口，让高估和牛市可持续数月到数年。
pub const UPSIDE_ANCHOR_CONVERGENCE_PPM: i64 = 1_100;

/// 价格低于基本面锚时每日修正 0.22% 的估值缺口，使低估修复快于高估回落但不会瞬间反弹。
pub const DOWNSIDE_ANCHOR_CONVERGENCE_PPM: i64 = 2_200;

/// 按观察价相对基本面锚的方向返回日收敛比例（ppm）。
///
/// 观察价高于锚时返回 `UPSIDE_ANCHOR_CONVERGENCE_PPM`，低于锚时返回
/// `DOWNSIDE_ANCHOR_CONVERGENCE_PPM`；两者相等时返回中性默认值。
#[must_use]
pub const fn daily_anchor_convergence_ppm(
    current_price_raw: i64,
    fundamental_price_raw: i64,
) -> i64 {
    if current_price_raw > fundamental_price_raw {
        UPSIDE_ANCHOR_CONVERGENCE_PPM
    } else if current_price_raw < fundamental_price_raw {
        DOWNSIDE_ANCHOR_CONVERGENCE_PPM
    } else {
        DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM
    }
}

/// 基本面价格锚输入或算术失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FundamentalPriceAnchorErrorV1 {
    /// 观察价格不是规范正价格。
    InvalidObservedPrice,
    /// 基本面价格不是规范正价格。
    InvalidFundamentalPrice,
    /// 收敛比例不在 `(0, 1_000_000]`。
    InvalidConvergencePpm,
    /// 受检算术失败；当前规范价格范围内不会发生。
    ArithmeticOverflow,
}

impl FundamentalPriceAnchorErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidObservedPrice => "SXB-ANCHOR-OBSERVED-PRICE",
            Self::InvalidFundamentalPrice => "SXB-ANCHOR-FUNDAMENTAL-PRICE",
            Self::InvalidConvergencePpm => "SXB-ANCHOR-CONVERGENCE",
            Self::ArithmeticOverflow => "SXB-ANCHOR-OVERFLOW",
        }
    }
}

/// 把观察价格向基本面目标移动指定 ppm。
///
/// 结果为 `observed + trunc((fundamental - observed) * ppm / 1_000_000)`；差异非零但
/// 整数商为零时，至少朝目标移动一个原始单位。输出再做正价格边界钳制。
pub fn converge_fundamental_price(
    observed_price_raw: i64,
    fundamental_price_raw: i64,
    convergence_ppm: i64,
) -> Result<i64, FundamentalPriceAnchorErrorV1> {
    if !(1..=MAX_PRICE_RAW).contains(&observed_price_raw) {
        return Err(FundamentalPriceAnchorErrorV1::InvalidObservedPrice);
    }
    if !(1..=MAX_PRICE_RAW).contains(&fundamental_price_raw) {
        return Err(FundamentalPriceAnchorErrorV1::InvalidFundamentalPrice);
    }
    if !(1..=RATE_PPM_UNIT_DENOMINATOR).contains(&convergence_ppm) {
        return Err(FundamentalPriceAnchorErrorV1::InvalidConvergencePpm);
    }
    let observed = i128::from(observed_price_raw);
    let fundamental = i128::from(fundamental_price_raw);
    let difference = fundamental
        .checked_sub(observed)
        .ok_or(FundamentalPriceAnchorErrorV1::ArithmeticOverflow)?;
    let mut delta = difference
        .checked_mul(i128::from(convergence_ppm))
        .and_then(|value| value.checked_div(i128::from(RATE_PPM_UNIT_DENOMINATOR)))
        .ok_or(FundamentalPriceAnchorErrorV1::ArithmeticOverflow)?;
    if delta == 0 && difference != 0 {
        delta = if difference > 0 { 1 } else { -1 };
    }
    let moved = observed
        .checked_add(delta)
        .ok_or(FundamentalPriceAnchorErrorV1::ArithmeticOverflow)?;
    let bounded = moved.clamp(1, i128::from(MAX_PRICE_RAW));
    i64::try_from(bounded).map_err(|_| FundamentalPriceAnchorErrorV1::ArithmeticOverflow)
}

#[cfg(test)]
mod tests {
    use super::{
        converge_fundamental_price, FundamentalPriceAnchorErrorV1,
        DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM,
    };
    use sxb_types::MAX_PRICE_RAW;

    #[test]
    fn default_anchor_is_slow_and_does_not_cross_target() {
        assert_eq!(
            converge_fundamental_price(100, 200, DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM),
            Ok(101)
        );
        assert_eq!(
            converge_fundamental_price(100, 50, DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM),
            Ok(99)
        );
        assert_eq!(converge_fundamental_price(100, 101, 1_000_000), Ok(101));
    }

    #[test]
    fn tiny_nonzero_difference_moves_at_least_one_raw_unit() {
        assert_eq!(
            converge_fundamental_price(100, 101, DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM),
            Ok(101)
        );
        assert_eq!(
            converge_fundamental_price(101, 100, DEFAULT_FUNDAMENTAL_ANCHOR_CONVERGENCE_PPM),
            Ok(100)
        );
    }

    #[test]
    fn invalid_inputs_and_out_of_range_prices_fail_closed() {
        assert_eq!(
            converge_fundamental_price(100, 200, 0),
            Err(FundamentalPriceAnchorErrorV1::InvalidConvergencePpm)
        );
        assert_eq!(
            converge_fundamental_price(100, 200, 1_000_001),
            Err(FundamentalPriceAnchorErrorV1::InvalidConvergencePpm)
        );
        assert_eq!(
            converge_fundamental_price(0, 200, 50_000),
            Err(FundamentalPriceAnchorErrorV1::InvalidObservedPrice)
        );
        assert_eq!(
            converge_fundamental_price(100, MAX_PRICE_RAW + 1, 50_000),
            Err(FundamentalPriceAnchorErrorV1::InvalidFundamentalPrice)
        );
    }
}
