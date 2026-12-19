//! 现金多头整仓可卖数量投影。
//!
//! 职责：从已提交持仓批次汇总指定标的的正多头数量。边界：只读，不创建订单、
//! 不修改持仓或账本；空结果必须表示没有正持仓，不能伪造可卖数量。

/// 可卖多头数量投影的输入失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CashSellableQuantityErrorV1 {
    /// 请求标的为空。
    InvalidInstrumentId,
    /// 输入批次包含负数量，超出当前现金多头范围。
    NegativeLot,
    /// 同标的批次合计超出有符号 64 位整数。
    ArithmeticOverflow,
}

impl CashSellableQuantityErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInstrumentId => "SXB-CASH-SELLABLE-INSTRUMENT",
            Self::NegativeLot => "SXB-CASH-SELLABLE-NEGATIVE-LOT",
            Self::ArithmeticOverflow => "SXB-CASH-SELLABLE-OVERFLOW",
        }
    }
}

/// 汇总指定标的的全部已提交多头批次。
pub fn cash_sellable_long_units<'lot, I>(
    instrument_id: &str,
    positions: I,
) -> Result<Option<i64>, CashSellableQuantityErrorV1>
where
    I: IntoIterator<Item = (&'lot str, i64)>,
{
    if instrument_id.is_empty() {
        return Err(CashSellableQuantityErrorV1::InvalidInstrumentId);
    }
    let mut total = 0_i64;
    for (candidate, signed_quantity) in positions {
        if candidate != instrument_id {
            continue;
        }
        if signed_quantity < 0 {
            return Err(CashSellableQuantityErrorV1::NegativeLot);
        }
        total = total
            .checked_add(signed_quantity)
            .ok_or(CashSellableQuantityErrorV1::ArithmeticOverflow)?;
    }
    Ok((total > 0).then_some(total))
}

#[cfg(test)]
mod tests {
    use super::{cash_sellable_long_units, CashSellableQuantityErrorV1};

    #[test]
    fn sums_matching_lots_and_ignores_other_instruments() {
        assert_eq!(
            cash_sellable_long_units(
                "equity:a",
                [("equity:a", 7), ("equity:a", 5), ("equity:b", 11)]
            ),
            Ok(Some(12))
        );
    }

    #[test]
    fn empty_or_unrelated_positions_return_none() {
        assert_eq!(
            cash_sellable_long_units("equity:a", std::iter::empty::<(&str, i64)>()),
            Ok(None)
        );
        assert_eq!(
            cash_sellable_long_units("equity:a", [("equity:b", 5)]),
            Ok(None)
        );
    }

    #[test]
    fn invalid_instrument_negative_lot_and_overflow_fail_closed() {
        assert_eq!(
            cash_sellable_long_units("", std::iter::empty::<(&str, i64)>()),
            Err(CashSellableQuantityErrorV1::InvalidInstrumentId)
        );
        assert_eq!(
            cash_sellable_long_units("equity:a", [("equity:a", -1)]),
            Err(CashSellableQuantityErrorV1::NegativeLot)
        );
        assert_eq!(
            cash_sellable_long_units("equity:a", [("equity:a", i64::MAX), ("equity:a", 1)]),
            Err(CashSellableQuantityErrorV1::ArithmeticOverflow)
        );
    }
}
