//! 严格为正的定点市场价格。

use crate::{DomainError, DomainResult};

/// 一整个价格单位包含的原始单位数。
pub const PRICE_SCALE: i64 = 10_000;

/// 规范原始价格的最大值。
pub const MAX_PRICE_RAW: i64 = 1_000_000_000_000;

/// 以规范原始单位表示的不可变受检价格。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct Price {
    raw: i64,
}

impl Price {
    /// 从 `(0, MAX_PRICE_RAW]` 范围内的规范原始单位构造价格。
    pub fn from_raw(raw: i64) -> DomainResult<Self> {
        if raw <= 0 || raw > MAX_PRICE_RAW {
            return Err(DomainError::OutOfRange { field: "price.raw" });
        }
        Ok(Self { raw })
    }

    /// 返回规范原始单位。
    #[must_use]
    pub const fn raw(self) -> i64 {
        self.raw
    }
}

#[cfg(test)]
mod tests {
    use super::{Price, MAX_PRICE_RAW};
    use crate::DomainError;

    #[test]
    fn price_rejects_zero_negative_and_excess_values() {
        assert_eq!(
            Price::from_raw(0),
            Err(DomainError::OutOfRange { field: "price.raw" })
        );
        assert_eq!(
            Price::from_raw(MAX_PRICE_RAW + 1),
            Err(DomainError::OutOfRange { field: "price.raw" })
        );
        assert_eq!(
            Price::from_raw(MAX_PRICE_RAW).map(Price::raw),
            Ok(MAX_PRICE_RAW)
        );
    }
}
