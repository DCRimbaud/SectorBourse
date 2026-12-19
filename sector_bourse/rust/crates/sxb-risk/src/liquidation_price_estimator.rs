//! 单标的强平阈值交点估计。
//!
//! 职责：在其余持仓、权益、总强平保证金和当前目标标记不变的假设下，估算一个股票持仓
//! 恰好触及硬性强平边界的未来价格。边界：只服务图表风险线只读投影，不创建订单、
//! 不修改风险状态，也不替代真实强平确认和计划状态机。

use std::collections::BTreeSet;
use sxb_types::{Price, MAX_PRICE_RAW};

/// 强平价格估计输入校验或算术失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskLiquidationPriceErrorV1 {
    /// 持仓标识不是可见 ASCII 标识。
    InvalidIdentifier,
    /// 标记价格超出规范正价格范围。
    InvalidPrice,
    /// 风险名义价值或强平保证金为负。
    InvalidAmount,
    /// 输入中同一标的出现多次。
    DuplicateInstrument,
    /// 受检整数或定点算术发生溢出。
    ArithmeticOverflow,
}

impl StockRiskLiquidationPriceErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidIdentifier => "SXB-RISK-LIQUIDATION-IDENTIFIER",
            Self::InvalidPrice => "SXB-RISK-LIQUIDATION-PRICE",
            Self::InvalidAmount => "SXB-RISK-LIQUIDATION-AMOUNT",
            Self::DuplicateInstrument => "SXB-RISK-LIQUIDATION-DUPLICATE",
            Self::ArithmeticOverflow => "SXB-RISK-LIQUIDATION-OVERFLOW",
        }
    }
}

/// 单个持仓参与阈值交点计算所需的封闭事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskLiquidationPositionInputV1 {
    instrument_id: String,
    is_long: bool,
    mark_price: Price,
    risk_notional_minor_units: i64,
    liquidation_margin_minor_units: i64,
}

impl StockRiskLiquidationPositionInputV1 {
    /// 创建并校验一个持仓事实。
    pub fn new(
        instrument_id: String,
        is_long: bool,
        mark_price_raw: i64,
        risk_notional_minor_units: i64,
        liquidation_margin_minor_units: i64,
    ) -> Result<Self, StockRiskLiquidationPriceErrorV1> {
        if instrument_id.is_empty()
            || instrument_id.len() > 128
            || !instrument_id
                .bytes()
                .all(|byte| (0x21..=0x7e).contains(&byte))
        {
            return Err(StockRiskLiquidationPriceErrorV1::InvalidIdentifier);
        }
        if risk_notional_minor_units < 0 || liquidation_margin_minor_units < 0 {
            return Err(StockRiskLiquidationPriceErrorV1::InvalidAmount);
        }
        let mark_price = Price::from_raw(mark_price_raw)
            .map_err(|_| StockRiskLiquidationPriceErrorV1::InvalidPrice)?;
        Ok(Self {
            instrument_id,
            is_long,
            mark_price,
            risk_notional_minor_units,
            liquidation_margin_minor_units,
        })
    }
}

/// 估算单个标的强平价格所需的封闭快照事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskLiquidationSnapshotInputV1 {
    margin_equity_minor_units: i64,
    liquidation_margin_minor_units: i64,
    requires_liquidation: bool,
    positions: Vec<StockRiskLiquidationPositionInputV1>,
}

impl StockRiskLiquidationSnapshotInputV1 {
    /// 创建并校验封闭快照事实，按标的排序并拒绝重复持仓。
    pub fn new(
        margin_equity_minor_units: i64,
        liquidation_margin_minor_units: i64,
        requires_liquidation: bool,
        mut positions: Vec<StockRiskLiquidationPositionInputV1>,
    ) -> Result<Self, StockRiskLiquidationPriceErrorV1> {
        if liquidation_margin_minor_units < 0 {
            return Err(StockRiskLiquidationPriceErrorV1::InvalidAmount);
        }
        positions.sort_by(|left, right| left.instrument_id.cmp(&right.instrument_id));
        let mut instruments = BTreeSet::new();
        for position in &positions {
            if !instruments.insert(position.instrument_id.as_str()) {
                return Err(StockRiskLiquidationPriceErrorV1::DuplicateInstrument);
            }
        }
        Ok(Self {
            margin_equity_minor_units,
            liquidation_margin_minor_units,
            requires_liquidation,
            positions,
        })
    }
}

/// 估算指定标的达到硬性强平边界时的价格。
pub fn estimate_stock_liquidation_price(
    snapshot: &StockRiskLiquidationSnapshotInputV1,
    instrument_id: &str,
) -> Result<Option<Price>, StockRiskLiquidationPriceErrorV1> {
    let Some(position) = snapshot
        .positions
        .iter()
        .find(|candidate| candidate.instrument_id == instrument_id)
    else {
        return Ok(None);
    };
    if position.risk_notional_minor_units <= 0 {
        return Ok(None);
    }

    let current_price = i128::from(position.mark_price.raw());
    let current_notional = i128::from(position.risk_notional_minor_units);
    let current_liquidation = i128::from(position.liquidation_margin_minor_units);
    let total_liquidation = i128::from(snapshot.liquidation_margin_minor_units);
    if current_liquidation > current_notional || total_liquidation < current_liquidation {
        return Ok(None);
    }

    let other_liquidation = total_liquidation
        .checked_sub(current_liquidation)
        .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?;
    let margin_equity = i128::from(snapshot.margin_equity_minor_units);
    let other_equity = if position.is_long {
        margin_equity
            .checked_sub(current_notional)
            .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?
    } else {
        margin_equity
            .checked_add(current_notional)
            .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?
    };
    let (numerator, denominator) = if position.is_long {
        (
            other_liquidation
                .checked_sub(other_equity)
                .and_then(|value| value.checked_mul(current_price))
                .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?,
            current_notional
                .checked_sub(current_liquidation)
                .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?,
        )
    } else {
        (
            other_equity
                .checked_sub(other_liquidation)
                .and_then(|value| value.checked_mul(current_price))
                .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?,
            current_notional
                .checked_add(current_liquidation)
                .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?,
        )
    };
    if numerator <= 0 || denominator <= 0 {
        return Ok(None);
    }
    let raw = numerator
        .checked_div(denominator)
        .ok_or(StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?;
    if snapshot.requires_liquidation || raw <= 0 || raw > i128::from(MAX_PRICE_RAW) {
        return Ok(None);
    }
    let raw =
        i64::try_from(raw).map_err(|_| StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?;
    let estimated =
        Price::from_raw(raw).map_err(|_| StockRiskLiquidationPriceErrorV1::ArithmeticOverflow)?;
    if (position.is_long && estimated.raw() >= position.mark_price.raw())
        || (!position.is_long && estimated.raw() <= position.mark_price.raw())
    {
        return Ok(None);
    }
    Ok(Some(estimated))
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{
        estimate_stock_liquidation_price, StockRiskLiquidationPositionInputV1,
        StockRiskLiquidationPriceErrorV1, StockRiskLiquidationSnapshotInputV1,
    };

    fn position(
        instrument_id: &str,
        is_long: bool,
        mark_price_raw: i64,
        risk_notional_minor_units: i64,
        liquidation_margin_minor_units: i64,
    ) -> StockRiskLiquidationPositionInputV1 {
        StockRiskLiquidationPositionInputV1::new(
            instrument_id.to_owned(),
            is_long,
            mark_price_raw,
            risk_notional_minor_units,
            liquidation_margin_minor_units,
        )
        .expect("position")
    }

    fn snapshot(
        margin_equity_minor_units: i64,
        liquidation_margin_minor_units: i64,
        requires_liquidation: bool,
        positions: Vec<StockRiskLiquidationPositionInputV1>,
    ) -> StockRiskLiquidationSnapshotInputV1 {
        StockRiskLiquidationSnapshotInputV1::new(
            margin_equity_minor_units,
            liquidation_margin_minor_units,
            requires_liquidation,
            positions,
        )
        .expect("snapshot")
    }

    #[test]
    fn long_and_short_thresholds_match_legacy_vectors() {
        let long = snapshot(
            500_000_000,
            230_000_000,
            false,
            vec![position(
                "eq.test",
                true,
                1_000_000,
                1_000_000_000,
                230_000_000,
            )],
        );
        let short = snapshot(
            500_000_000,
            230_000_000,
            false,
            vec![position(
                "eq.test",
                false,
                1_000_000,
                1_000_000_000,
                230_000_000,
            )],
        );
        assert_eq!(
            estimate_stock_liquidation_price(&long, "eq.test")
                .expect("estimate")
                .map(|price| price.raw()),
            Some(649_350)
        );
        assert_eq!(
            estimate_stock_liquidation_price(&short, "eq.test")
                .expect("estimate")
                .map(|price| price.raw()),
            Some(1_219_512)
        );
        assert_eq!(
            estimate_stock_liquidation_price(&long, "eq.other").expect("estimate"),
            None
        );
    }

    #[test]
    fn explicit_five_times_leverage_uses_position_threshold() {
        let value = snapshot(
            2_000_000_000,
            920_000_000,
            false,
            vec![position(
                "eq.test",
                true,
                10_000_000,
                10_000_000_000,
                920_000_000,
            )],
        );
        assert_eq!(
            estimate_stock_liquidation_price(&value, "eq.test")
                .expect("estimate")
                .map(|price| price.raw()),
            Some(8_810_572)
        );
    }

    #[test]
    fn overcollateralized_already_liquidated_and_degenerate_thresholds_are_unavailable() {
        let overcollateralized = snapshot(
            11_500_000_000,
            920_000_000,
            false,
            vec![position(
                "eq.test",
                true,
                10_000_000,
                10_000_000_000,
                920_000_000,
            )],
        );
        let already_liquidated = snapshot(
            2_000_000_000,
            920_000_000,
            true,
            vec![position(
                "eq.test",
                true,
                10_000_000,
                10_000_000_000,
                920_000_000,
            )],
        );
        let zero_notional = snapshot(0, 0, false, vec![position("eq.test", true, 10_000, 0, 0)]);
        assert_eq!(
            estimate_stock_liquidation_price(&overcollateralized, "eq.test").expect("estimate"),
            None
        );
        assert_eq!(
            estimate_stock_liquidation_price(&already_liquidated, "eq.test").expect("estimate"),
            None
        );
        assert_eq!(
            estimate_stock_liquidation_price(&zero_notional, "eq.test").expect("estimate"),
            None
        );
    }

    #[test]
    fn invalid_duplicates_prices_and_negative_amounts_fail_closed() {
        assert_eq!(
            StockRiskLiquidationPositionInputV1::new(String::new(), true, 1, 1, 1),
            Err(StockRiskLiquidationPriceErrorV1::InvalidIdentifier)
        );
        assert_eq!(
            StockRiskLiquidationPositionInputV1::new("eq.test".to_owned(), true, 0, 1, 1),
            Err(StockRiskLiquidationPriceErrorV1::InvalidPrice)
        );
        assert_eq!(
            StockRiskLiquidationPositionInputV1::new("eq.test".to_owned(), true, 1, -1, 1),
            Err(StockRiskLiquidationPriceErrorV1::InvalidAmount)
        );
        let duplicate = position("eq.test", true, 1, 1, 1);
        assert_eq!(
            StockRiskLiquidationSnapshotInputV1::new(
                0,
                0,
                false,
                vec![duplicate.clone(), duplicate]
            ),
            Err(StockRiskLiquidationPriceErrorV1::DuplicateInstrument)
        );
    }
}
