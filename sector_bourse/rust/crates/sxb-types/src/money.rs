//! 以万分之一信用点为单位的定点金额。

use crate::{DomainError, DomainResult};

/// 一整个信用点包含的定点单位数。
pub const MONEY_SCALE: i64 = 10_000;

/// [`MONEY_SCALE`] 表示的小数位数。
pub const MONEY_DECIMAL_SCALE: u32 = 4;

/// 缩放后仍不溢出 `i64` 的最大整数信用点。
pub const MAX_WHOLE_CREDITS: i64 = i64::MAX / MONEY_SCALE;

/// 不可变有符号定点信用点金额。
#[derive(Clone, Copy, Debug, Default, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct Money {
    minor_units: i64,
}

impl Money {
    /// 直接按规范最小单位构造金额。
    #[must_use]
    pub const fn from_minor_units(minor_units: i64) -> Self {
        Self { minor_units }
    }

    /// 将整数信用点换算为定点金额；换算溢出时返回错误。
    pub fn from_whole_credits(credits: i64) -> DomainResult<Self> {
        credits
            .checked_mul(MONEY_SCALE)
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::from_whole_credits",
            })
    }

    /// 返回规范有符号最小单位。
    #[must_use]
    pub const fn minor_units(self) -> i64 {
        self.minor_units
    }

    /// 返回零金额。
    #[must_use]
    pub const fn zero() -> Self {
        Self::from_minor_units(0)
    }

    /// 与另一金额做受检加法，溢出时不回绕。
    pub fn checked_add(self, other: Self) -> DomainResult<Self> {
        self.minor_units
            .checked_add(other.minor_units)
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::checked_add",
            })
    }

    /// 从当前金额减去另一金额，溢出时不回绕。
    pub fn checked_sub(self, other: Self) -> DomainResult<Self> {
        self.minor_units
            .checked_sub(other.minor_units)
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::checked_sub",
            })
    }

    /// 返回加法逆元，最小负数无法取反时返回溢出。
    pub fn checked_neg(self) -> DomainResult<Self> {
        self.minor_units
            .checked_neg()
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::checked_neg",
            })
    }

    /// 返回绝对值，最小负数无法取绝对值时返回溢出。
    pub fn checked_abs(self) -> DomainResult<Self> {
        self.minor_units
            .checked_abs()
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::checked_abs",
            })
    }

    /// 将金额乘以有符号整数因子，溢出时不回绕。
    pub fn checked_mul(self, factor: i64) -> DomainResult<Self> {
        self.minor_units
            .checked_mul(factor)
            .map(Self::from_minor_units)
            .ok_or(DomainError::Overflow {
                operation: "Money::checked_mul",
            })
    }

    /// 返回固定四位小数、与区域设置无关的规范十进制文本。
    #[must_use]
    pub fn canonical_text(self) -> String {
        let absolute = i128::from(self.minor_units).abs();
        let scale = i128::from(MONEY_SCALE);
        let whole = absolute.checked_div(scale).unwrap_or_default();
        let fraction = absolute.checked_rem(scale).unwrap_or_default();
        let sign = if self.minor_units < 0 { "-" } else { "" };
        format!("{sign}{whole}.{fraction:04}")
    }

    /// 判断金额是否小于零。
    #[must_use]
    pub const fn is_negative(self) -> bool {
        self.minor_units < 0
    }
}

#[cfg(test)]
mod tests {
    use super::{Money, MAX_WHOLE_CREDITS};
    use crate::DomainError;

    #[test]
    fn whole_credit_scaling_and_bounds_are_exact() {
        assert_eq!(
            Money::from_whole_credits(1),
            Ok(Money::from_minor_units(10_000))
        );
        assert_eq!(
            Money::from_whole_credits(MAX_WHOLE_CREDITS + 1),
            Err(DomainError::Overflow {
                operation: "Money::from_whole_credits"
            })
        );
    }

    #[test]
    fn checked_arithmetic_reports_overflow() {
        assert_eq!(
            Money::from_minor_units(i64::MAX).checked_add(Money::from_minor_units(1)),
            Err(DomainError::Overflow {
                operation: "Money::checked_add"
            })
        );
        assert_eq!(
            Money::from_minor_units(i64::MIN).checked_sub(Money::from_minor_units(1)),
            Err(DomainError::Overflow {
                operation: "Money::checked_sub"
            })
        );
    }

    #[test]
    fn negation_absolute_multiplication_and_text_match_java_fixed_point() {
        assert_eq!(
            Money::from_minor_units(-25_000).checked_neg(),
            Ok(Money::from_minor_units(25_000))
        );
        assert_eq!(
            Money::from_minor_units(-25_000).checked_abs(),
            Ok(Money::from_minor_units(25_000))
        );
        assert_eq!(
            Money::from_minor_units(10_000).checked_mul(3),
            Ok(Money::from_minor_units(30_000))
        );
        assert_eq!(
            Money::from_minor_units(i64::MIN).checked_neg(),
            Err(DomainError::Overflow {
                operation: "Money::checked_neg"
            })
        );
        assert_eq!(
            Money::from_minor_units(i64::MAX).checked_mul(2),
            Err(DomainError::Overflow {
                operation: "Money::checked_mul"
            })
        );
        assert_eq!(Money::from_minor_units(0).canonical_text(), "0.0000");
        assert_eq!(Money::from_minor_units(12_345).canonical_text(), "1.2345");
        assert_eq!(Money::from_minor_units(-12_345).canonical_text(), "-1.2345");
        assert_eq!(
            Money::from_minor_units(i64::MIN).canonical_text(),
            "-922337203685477.5808"
        );
    }
}
