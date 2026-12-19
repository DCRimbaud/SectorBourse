//! 确定性受检整数和宽中间定点算术。
//!
//! 宽中间值只能以受检 `i64` 结果离开本 crate。除法要求正分母，并显式区分
//! 向下取整、向上取整、精确除法和半远离零舍入语义。

#![deny(missing_docs)]

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 确定性数学辅助函数返回的算术失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MathError {
    /// 分母为零或负数。
    InvalidDenominator,
    /// 精确结果无法放入 `i64`。
    Overflow,
    /// 要求精确时，除法仍有余数。
    NonExact,
}

impl Display for MathError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidDenominator => formatter.write_str("denominator must be positive"),
            Self::Overflow => formatter.write_str("result overflows i64"),
            Self::NonExact => formatter.write_str("result is not exact"),
        }
    }
}

impl Error for MathError {}

/// 对两个有符号值做不回绕加法。
pub fn checked_add(left: i64, right: i64) -> Result<i64, MathError> {
    left.checked_add(right).ok_or(MathError::Overflow)
}

/// 对两个有符号值做不回绕减法。
pub fn checked_subtract(left: i64, right: i64) -> Result<i64, MathError> {
    left.checked_sub(right).ok_or(MathError::Overflow)
}

/// 对两个有符号值做不回绕乘法。
pub fn checked_multiply(left: i64, right: i64) -> Result<i64, MathError> {
    left.checked_mul(right).ok_or(MathError::Overflow)
}

/// 计算 `left * right / denominator` 的数学向下取整。
pub fn mul_div_floor(left: i64, right: i64, denominator: i64) -> Result<i64, MathError> {
    require_positive(denominator)?;
    let product = wide_product(left, right)?;
    checked_i64(product.div_euclid(i128::from(denominator)))
}

/// 计算 `left * right / denominator` 的数学向上取整。
pub fn mul_div_ceiling(left: i64, right: i64, denominator: i64) -> Result<i64, MathError> {
    require_positive(denominator)?;
    let divisor = i128::from(denominator);
    let product = wide_product(left, right)?;
    let mut quotient = product.div_euclid(divisor);
    if product.rem_euclid(divisor) != 0 {
        quotient = quotient.checked_add(1).ok_or(MathError::Overflow)?;
    }
    checked_i64(quotient)
}

/// 先做宽乘积，再按半远离零规则舍入到最近整数。
pub fn mul_div_half_away(left: i64, right: i64, denominator: i64) -> Result<i64, MathError> {
    round_half_away(wide_product(left, right)?, i128::from(denominator))
}

/// 计算精确乘积，结果超出 `i64` 时拒绝。
pub fn exact_product(left: i64, right: i64) -> Result<i64, MathError> {
    checked_multiply(left, right)
}

/// 除法要求宽分子整除，余数非零时拒绝。
pub fn mul_div_exact(left: i64, right: i64, denominator: i64) -> Result<i64, MathError> {
    require_positive(denominator)?;
    let numerator = wide_product(left, right)?;
    let divisor = i128::from(denominator);
    if numerator.rem_euclid(divisor) != 0 {
        return Err(MathError::NonExact);
    }
    checked_i64(
        numerator
            .checked_div(divisor)
            .ok_or(MathError::InvalidDenominator)?,
    )
}

/// 将有符号分数按半远离零规则舍入为最近整数。
pub fn round_half_away(numerator: i128, denominator: i128) -> Result<i64, MathError> {
    if denominator <= 0 {
        return Err(MathError::InvalidDenominator);
    }
    let negative = numerator < 0;
    let magnitude = numerator.abs();
    let mut quotient = magnitude
        .checked_div(denominator)
        .ok_or(MathError::InvalidDenominator)?;
    let remainder = magnitude
        .checked_rem(denominator)
        .ok_or(MathError::InvalidDenominator)?;
    let complement = denominator
        .checked_sub(remainder)
        .ok_or(MathError::Overflow)?;
    if remainder >= complement {
        quotient = quotient.checked_add(1).ok_or(MathError::Overflow)?;
    }
    checked_i64(if negative {
        quotient.checked_neg().ok_or(MathError::Overflow)?
    } else {
        quotient
    })
}

fn require_positive(denominator: i64) -> Result<(), MathError> {
    if denominator <= 0 {
        return Err(MathError::InvalidDenominator);
    }
    Ok(())
}

fn checked_i64(value: i128) -> Result<i64, MathError> {
    i64::try_from(value).map_err(|_| MathError::Overflow)
}

fn wide_product(left: i64, right: i64) -> Result<i128, MathError> {
    i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(MathError::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        checked_add, exact_product, mul_div_ceiling, mul_div_exact, mul_div_floor,
        mul_div_half_away, MathError,
    };

    #[test]
    fn signed_floor_and_ceiling_match_java_contract() {
        assert_eq!(mul_div_floor(-7, 1, 3), Ok(-3));
        assert_eq!(mul_div_ceiling(-7, 1, 3), Ok(-2));
        assert_eq!(mul_div_floor(7, 1, 3), Ok(2));
        assert_eq!(mul_div_ceiling(7, 1, 3), Ok(3));
    }

    #[test]
    fn half_away_rounding_is_symmetric() {
        assert_eq!(mul_div_half_away(5, 1, 2), Ok(3));
        assert_eq!(mul_div_half_away(-5, 1, 2), Ok(-3));
        assert_eq!(mul_div_half_away(4, 1, 3), Ok(1));
    }

    #[test]
    fn overflow_and_non_exact_paths_fail_closed() {
        assert_eq!(checked_add(i64::MAX, 1), Err(MathError::Overflow));
        assert_eq!(exact_product(i64::MAX, 2), Err(MathError::Overflow));
        assert_eq!(mul_div_exact(1, 1, 3), Err(MathError::NonExact));
    }
}
