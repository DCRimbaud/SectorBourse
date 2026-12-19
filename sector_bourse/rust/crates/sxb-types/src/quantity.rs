//! 非负整数单位数量。

use crate::{DomainError, DomainResult};

/// 规范数量的最大整数单位。
pub const MAX_QUANTITY_UNITS: i64 = 1_000_000_000_000;

/// 不可变非负整数单位数量。
#[derive(Clone, Copy, Debug, Default, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct Quantity {
    units: i64,
}

impl Quantity {
    /// 从 `[0, MAX_QUANTITY_UNITS]` 范围内构造数量。
    pub fn from_units(units: i64) -> DomainResult<Self> {
        if !(0..=MAX_QUANTITY_UNITS).contains(&units) {
            return Err(DomainError::OutOfRange {
                field: "quantity.units",
            });
        }
        Ok(Self { units })
    }

    /// 返回整数单位数。
    #[must_use]
    pub const fn units(self) -> i64 {
        self.units
    }
}

#[cfg(test)]
mod tests {
    use super::{Quantity, MAX_QUANTITY_UNITS};
    use crate::DomainError;

    #[test]
    fn quantity_enforces_non_negative_bounded_units() {
        assert_eq!(
            Quantity::from_units(-1),
            Err(DomainError::OutOfRange {
                field: "quantity.units"
            })
        );
        assert_eq!(
            Quantity::from_units(MAX_QUANTITY_UNITS + 1),
            Err(DomainError::OutOfRange {
                field: "quantity.units"
            })
        );
        assert_eq!(Quantity::from_units(0).map(Quantity::units), Ok(0));
    }
}
