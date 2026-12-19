//! 有符号基点和百万分率。

use crate::{DomainError, DomainResult};

/// 一个基点对应的原始单位数。
pub const RATE_BPS_RAW_PER_BPS: i64 = 10_000;

/// 将规范 BPS 应用到金额时使用的固定分母。
pub const RATE_BPS_RATIO_DENOMINATOR: i64 = RATE_BPS_RAW_PER_BPS * RATE_BPS_RAW_PER_BPS;

/// 规范有符号基点原始值的最小值。
pub const RATE_BPS_MIN_MINOR_UNITS: i64 = -100_000_000;

/// 规范有符号基点原始值的最大值。
pub const RATE_BPS_MAX_MINOR_UNITS: i64 = 100_000_000;

/// 以规范原始单位表示的不可变有符号基点利率。
#[derive(Clone, Copy, Debug, Default, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct RateBps {
    minor_units: i64,
}

impl RateBps {
    /// 从有界规范原始单位构造基点利率。
    pub fn from_minor_units(minor_units: i64) -> DomainResult<Self> {
        if !(RATE_BPS_MIN_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS).contains(&minor_units) {
            return Err(DomainError::OutOfRange {
                field: "rate_bps.minor_units",
            });
        }
        Ok(Self { minor_units })
    }

    /// 从完整基点数量构造利率，显式应用原始单位缩放。
    pub fn from_bps(bps: i64) -> DomainResult<Self> {
        let minor_units = bps
            .checked_mul(RATE_BPS_RAW_PER_BPS)
            .ok_or(DomainError::OutOfRange {
                field: "rate_bps.bps",
            })?;
        Self::from_minor_units(minor_units)
    }

    /// 返回规范有符号原始单位。
    #[must_use]
    pub const fn minor_units(self) -> i64 {
        self.minor_units
    }
}

/// 单位区间百万分率因子的分母。
pub const RATE_PPM_UNIT_DENOMINATOR: i64 = 1_000_000;

/// 一般有符号百万分率的最小值。
pub const RATE_PPM_MIN: i64 = -100_000_000;

/// 一般有符号百万分率的最大值。
pub const RATE_PPM_MAX: i64 = 100_000_000;

/// 不可变有符号百万分率值。
#[derive(Clone, Copy, Debug, Default, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct RatePpm {
    ppm: i64,
}

impl RatePpm {
    /// 构造一般有符号 ppm 值。
    pub fn from_ppm(ppm: i64) -> DomainResult<Self> {
        if !(RATE_PPM_MIN..=RATE_PPM_MAX).contains(&ppm) {
            return Err(DomainError::OutOfRange {
                field: "rate_ppm.ppm",
            });
        }
        Ok(Self { ppm })
    }

    /// 在 `[0, 1_000_000]` 范围内构造单位区间因子。
    pub fn from_unit_interval(ppm: i64) -> DomainResult<Self> {
        if !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&ppm) {
            return Err(DomainError::OutOfRange {
                field: "rate_ppm.unit_interval",
            });
        }
        Ok(Self { ppm })
    }

    /// 返回有符号 ppm。
    #[must_use]
    pub const fn ppm(self) -> i64 {
        self.ppm
    }
}

#[cfg(test)]
mod tests {
    use super::{RateBps, RatePpm, RATE_BPS_MAX_MINOR_UNITS, RATE_PPM_UNIT_DENOMINATOR};
    use crate::DomainError;

    #[test]
    fn rates_enforce_java_compatible_ranges() {
        assert_eq!(
            RateBps::from_minor_units(RATE_BPS_MAX_MINOR_UNITS + 1),
            Err(DomainError::OutOfRange {
                field: "rate_bps.minor_units"
            })
        );
        assert_eq!(
            RatePpm::from_unit_interval(RATE_PPM_UNIT_DENOMINATOR + 1),
            Err(DomainError::OutOfRange {
                field: "rate_ppm.unit_interval"
            })
        );
        assert_eq!(
            RatePpm::from_unit_interval(500_000).map(RatePpm::ppm),
            Ok(500_000)
        );
    }

    #[test]
    fn whole_bps_applies_the_documented_scale() {
        assert_eq!(RateBps::from_bps(20).map(RateBps::minor_units), Ok(200_000));
        assert_eq!(
            RateBps::from_bps(i64::MAX),
            Err(DomainError::OutOfRange {
                field: "rate_bps.bps"
            })
        );
    }
}
