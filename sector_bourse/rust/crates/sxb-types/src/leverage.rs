//! 逐单股票保证金杠杆。
//!
//! 以半倍单位保存，避免浮点误差；单笔旧档默认 2.0x，新配置默认上限 5.0x，硬上限 10.0x。
//! 所有保证金率均从同一构造器派生。

use crate::{DomainError, DomainResult, RatePpm};

/// 每个整倍杠杆包含的半倍单位数。
pub const HALF_UNITS_PER_TURN: i64 = 2;

/// 最小杠杆 1.0x。
pub const MIN_LEVERAGE_HALF_UNITS: i64 = 2;

/// 兼容旧档的默认保证金杠杆 2.0x。
pub const DEFAULT_LEVERAGE_HALF_UNITS: i64 = 4;

/// 新安装配置默认允许的最大杠杆 5.0x；不作为单笔旧档默认值使用。
pub const DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS: i64 = 10;

/// 硬上限 10.0x；玩家配置只能在硬上限内进一步收紧。
pub const MAX_LEVERAGE_HALF_UNITS: i64 = 20;

const MAINTENANCE_PERCENT: i64 = 60;
const WARNING_PERCENT: i64 = 70;
const LIQUIDATION_PERCENT: i64 = 46;
const LIQUIDATION_TARGET_PERCENT: i64 = 80;

/// 不可变逐单股票保证金杠杆。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct MarginLeverageV1 {
    half_units: i64,
}

impl MarginLeverageV1 {
    /// 从半倍值创建杠杆。
    pub fn from_half_units(half_units: i64) -> DomainResult<Self> {
        if !(MIN_LEVERAGE_HALF_UNITS..=MAX_LEVERAGE_HALF_UNITS).contains(&half_units) {
            return Err(DomainError::OutOfRange {
                field: "margin_leverage.half_units",
            });
        }
        Ok(Self { half_units })
    }

    /// 返回兼容旧档的 2.0x。
    #[must_use]
    pub const fn defaults() -> Self {
        Self {
            half_units: DEFAULT_LEVERAGE_HALF_UNITS,
        }
    }

    /// 返回现金与无杠杆路径使用的 1.0x。
    #[must_use]
    pub const fn cash() -> Self {
        Self {
            half_units: MIN_LEVERAGE_HALF_UNITS,
        }
    }

    /// 返回半倍规范值。
    #[must_use]
    pub const fn half_units(self) -> i64 {
        self.half_units
    }

    /// 返回初始保证金 ppm，向上取整。
    #[must_use]
    pub const fn initial_margin_ppm(self) -> i64 {
        divide_ceiling(2_000_000, self.half_units)
    }

    /// 返回维持保证金 ppm。
    #[must_use]
    pub const fn maintenance_margin_ppm(self) -> i64 {
        percentage_of(self.initial_margin_ppm(), MAINTENANCE_PERCENT)
    }

    /// 返回预警保证金 ppm。
    #[must_use]
    pub const fn warning_margin_ppm(self) -> i64 {
        percentage_of(self.initial_margin_ppm(), WARNING_PERCENT)
    }

    /// 返回强硬平保证金 ppm。
    #[must_use]
    pub const fn liquidation_margin_ppm(self) -> i64 {
        percentage_of(self.initial_margin_ppm(), LIQUIDATION_PERCENT)
    }

    /// 返回强平后目标保证金 ppm。
    #[must_use]
    pub const fn liquidation_target_margin_ppm(self) -> i64 {
        percentage_of(self.initial_margin_ppm(), LIQUIDATION_TARGET_PERCENT)
    }

    /// 返回初始保证金率值对象。
    pub fn initial_margin_rate(self) -> DomainResult<RatePpm> {
        RatePpm::from_unit_interval(self.initial_margin_ppm())
    }

    /// 返回维持保证金率值对象。
    pub fn maintenance_margin_rate(self) -> DomainResult<RatePpm> {
        RatePpm::from_unit_interval(self.maintenance_margin_ppm())
    }
}

#[allow(clippy::arithmetic_side_effects)] // value 最大 1,000,000，percent 最大 80，乘积远离 i64 边界。
const fn percentage_of(value: i64, percent: i64) -> i64 {
    value * percent / 100
}

#[allow(clippy::arithmetic_side_effects)] // 分子最大 2,000,000，分母最大 10，算术范围固定且有界。
const fn divide_ceiling(numerator: i64, denominator: i64) -> i64 {
    (numerator + denominator - 1) / denominator
}

#[cfg(test)]
mod tests {
    use super::{MarginLeverageV1, DEFAULT_LEVERAGE_HALF_UNITS, MAX_LEVERAGE_HALF_UNITS};

    #[test]
    fn leverage_rates_are_bounded_and_default_compatible() {
        let default = MarginLeverageV1::defaults();
        assert_eq!(default.half_units(), DEFAULT_LEVERAGE_HALF_UNITS);
        assert_eq!(default.initial_margin_ppm(), 500_000);
        assert_eq!(default.maintenance_margin_ppm(), 300_000);
        assert_eq!(default.warning_margin_ppm(), 350_000);
        assert_eq!(default.liquidation_margin_ppm(), 230_000);

        let maximum = MarginLeverageV1::from_half_units(MAX_LEVERAGE_HALF_UNITS);
        assert_eq!(
            maximum.map(MarginLeverageV1::initial_margin_ppm),
            Ok(100_000)
        );
        assert!(MarginLeverageV1::from_half_units(MAX_LEVERAGE_HALF_UNITS + 1).is_err());
    }
}
