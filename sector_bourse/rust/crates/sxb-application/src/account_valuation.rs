//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/account_valuation.rs
//! Crate：sxb-application
//!
//! 职责：
//!   按工具聚合已提交持仓批次，并以同快照 clean mark 计算持仓市值、总浮动盈亏和成本收益率。
//!
//! 边界与不变量：
//!   只读取持仓与标记价，不读取游戏、UI、持久化或 JNI；数量与成本保留符号，收益率分母为成本绝对值。
//!
//! 已知风险：
//!   任一有效持仓缺少标记价或发生算术溢出时，受影响持仓与账户合计必须显式不可用。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeMap;
use sxb_orders::PositionLotV1;
use sxb_types::Price;

/// 账户浮动盈亏相对成本的方向。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum UnrealizedPnlDirectionV1 {
    /// 总浮动盈亏为正。
    Positive,
    /// 总浮动盈亏为负。
    Negative,
    /// 总浮动盈亏为零。
    Flat,
    /// 任一有效持仓或账户合计不可用。
    Unavailable,
}

impl UnrealizedPnlDirectionV1 {
    /// 返回稳定的 ABI 文本。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Positive => "POSITIVE",
            Self::Negative => "NEGATIVE",
            Self::Flat => "FLAT",
            Self::Unavailable => "UNAVAILABLE",
        }
    }
}

/// 单个工具的不可变持仓估值。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountPnlPositionV1 {
    instrument_id: String,
    signed_units: Option<i64>,
    signed_cost_minor_units: Option<i64>,
    last_mark_raw: Option<i64>,
    market_value_minor_units: Option<i64>,
    unrealized_pnl_minor_units: Option<i64>,
    complete: bool,
}

impl AccountPnlPositionV1 {
    /// 返回工具身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回带符号聚合数量；算术不可用时为空。
    #[must_use]
    pub const fn signed_units(&self) -> Option<i64> {
        self.signed_units
    }

    /// 返回带符号聚合成本；算术不可用时为空。
    #[must_use]
    pub const fn signed_cost_minor_units(&self) -> Option<i64> {
        self.signed_cost_minor_units
    }

    /// 返回同快照 clean mark 原始价格；缺失时为空。
    #[must_use]
    pub const fn last_mark_raw(&self) -> Option<i64> {
        self.last_mark_raw
    }

    /// 返回带符号持仓市值；缺失标记或溢出时为空。
    #[must_use]
    pub const fn market_value_minor_units(&self) -> Option<i64> {
        self.market_value_minor_units
    }

    /// 返回带符号未实现盈亏；缺失标记或溢出时为空。
    #[must_use]
    pub const fn unrealized_pnl_minor_units(&self) -> Option<i64> {
        self.unrealized_pnl_minor_units
    }

    /// 返回该工具的全部估值字段是否可用。
    #[must_use]
    pub const fn is_complete(&self) -> bool {
        self.complete
    }
}

/// 账户逐工具估值和总浮动盈亏摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountPnlSummaryV1 {
    positions: Vec<AccountPnlPositionV1>,
    total_unrealized_pnl_minor_units: Option<i64>,
    total_cost_basis_minor_units: Option<i64>,
    direction: UnrealizedPnlDirectionV1,
    complete: bool,
    return_percent_text: String,
}

impl AccountPnlSummaryV1 {
    /// 返回按工具身份排序的逐工具估值。
    #[must_use]
    pub fn positions(&self) -> &[AccountPnlPositionV1] {
        &self.positions
    }

    /// 返回账户总未实现盈亏；任一有效持仓不可用时为空。
    #[must_use]
    pub const fn total_unrealized_pnl_minor_units(&self) -> Option<i64> {
        self.total_unrealized_pnl_minor_units
    }

    /// 返回账户总绝对成本；任一有效持仓不可用时为空。
    #[must_use]
    pub const fn total_cost_basis_minor_units(&self) -> Option<i64> {
        self.total_cost_basis_minor_units
    }

    /// 返回总浮动盈亏方向。
    #[must_use]
    pub const fn direction(&self) -> UnrealizedPnlDirectionV1 {
        self.direction
    }

    /// 返回账户摘要是否完整可用。
    #[must_use]
    pub const fn is_complete(&self) -> bool {
        self.complete
    }

    /// 返回保留两位小数、带正号的正收益率或短横线。
    #[must_use]
    pub fn return_percent_text(&self) -> &str {
        &self.return_percent_text
    }
}

struct Aggregate {
    units: Option<i64>,
    cost: Option<i64>,
}

impl Default for Aggregate {
    fn default() -> Self {
        Self {
            units: Some(0),
            cost: Some(0),
        }
    }
}

impl Aggregate {
    fn add(&mut self, lot: &PositionLotV1) {
        let units = i64::try_from(lot.signed_quantity()).ok();
        let lot_cost =
            units.and_then(|quantity| lot.cost_per_unit().minor_units().checked_mul(quantity));
        self.units = add_optional(self.units, units);
        self.cost = add_optional(self.cost, lot_cost);
    }
}

/// 从持仓批次和同快照 clean mark 计算账户未实现盈亏摘要。
#[must_use]
pub fn account_unrealized_pnl_summary(
    lots: &[PositionLotV1],
    clean_marks: &BTreeMap<String, Price>,
) -> AccountPnlSummaryV1 {
    let mut aggregates = BTreeMap::<String, Aggregate>::new();
    for lot in lots {
        aggregates
            .entry(lot.instrument_id().to_owned())
            .or_default()
            .add(lot);
    }

    let mut positions = Vec::with_capacity(aggregates.len());
    let mut total_pnl = Some(0_i64);
    let mut total_cost = Some(0_i64);
    let mut complete = true;
    for (instrument_id, aggregate) in aggregates {
        let position = value_position(instrument_id, aggregate, clean_marks);
        if position.complete && position.signed_units == Some(0) {
            continue;
        }
        if !position.complete {
            complete = false;
            positions.push(position);
            continue;
        }
        let absolute_cost = position.signed_cost_minor_units.and_then(i64::checked_abs);
        total_pnl = add_optional(total_pnl, position.unrealized_pnl_minor_units);
        total_cost = add_optional(total_cost, absolute_cost);
        if total_pnl.is_none() || total_cost.is_none() {
            complete = false;
        }
        positions.push(position);
    }

    if !complete {
        return AccountPnlSummaryV1 {
            positions,
            total_unrealized_pnl_minor_units: None,
            total_cost_basis_minor_units: None,
            direction: UnrealizedPnlDirectionV1::Unavailable,
            complete: false,
            return_percent_text: "-".to_owned(),
        };
    }

    let total_pnl = total_pnl.unwrap_or(0);
    let total_cost = total_cost.unwrap_or(0);
    let direction = if total_pnl > 0 {
        UnrealizedPnlDirectionV1::Positive
    } else if total_pnl < 0 {
        UnrealizedPnlDirectionV1::Negative
    } else {
        UnrealizedPnlDirectionV1::Flat
    };
    AccountPnlSummaryV1 {
        positions,
        total_unrealized_pnl_minor_units: Some(total_pnl),
        total_cost_basis_minor_units: Some(total_cost),
        direction,
        complete: true,
        return_percent_text: return_percent_text(total_pnl, total_cost),
    }
}

fn value_position(
    instrument_id: String,
    aggregate: Aggregate,
    clean_marks: &BTreeMap<String, Price>,
) -> AccountPnlPositionV1 {
    let mark = clean_marks
        .get(&instrument_id)
        .map(|price| price.raw())
        .filter(|value| *value > 0);
    let market_value = aggregate
        .units
        .zip(mark)
        .and_then(|(units, mark)| mark.checked_mul(units));
    let pnl = market_value
        .zip(aggregate.cost)
        .and_then(|(market_value, cost)| market_value.checked_sub(cost));
    let complete =
        aggregate.units.is_some() && aggregate.cost.is_some() && mark.is_some() && pnl.is_some();
    AccountPnlPositionV1 {
        instrument_id,
        signed_units: aggregate.units,
        signed_cost_minor_units: aggregate.cost,
        last_mark_raw: mark,
        market_value_minor_units: if complete { market_value } else { None },
        unrealized_pnl_minor_units: if complete { pnl } else { None },
        complete,
    }
}

fn add_optional(total: Option<i64>, value: Option<i64>) -> Option<i64> {
    total
        .zip(value)
        .and_then(|(left, right)| left.checked_add(right))
}

#[allow(clippy::arithmetic_side_effects)] // i64 先扩为 i128 再乘固定 10,000，范围有界。
fn return_percent_text(total_pnl: i64, total_cost: i64) -> String {
    if total_cost == 0 {
        return "0.00%".to_owned();
    }
    let numerator = i128::from(total_pnl) * 10_000_i128;
    let denominator = i128::from(total_cost);
    if denominator <= 0 {
        return "-".to_owned();
    }
    let negative = numerator < 0;
    let absolute = numerator.abs();
    let mut basis_points = absolute / denominator;
    let remainder = absolute % denominator;
    if remainder
        .checked_mul(2)
        .is_some_and(|twice| twice >= denominator)
    {
        basis_points += 1;
    }
    let sign = if negative {
        "-"
    } else if basis_points > 0 {
        "+"
    } else {
        ""
    };
    let whole = basis_points / 100;
    let fraction = basis_points % 100;
    format!("{sign}{whole}.{fraction:02}%")
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{account_unrealized_pnl_summary, UnrealizedPnlDirectionV1};
    use std::collections::BTreeMap;
    use sxb_orders::PositionLotV1;
    use sxb_types::{Money, Price};

    #[test]
    fn aggregates_lots_and_computes_signed_pnl_and_cost_return() {
        let lots = vec![
            lot("lot-1", "equity:long", 60, 100),
            lot("lot-2", "equity:long", 40, 100),
            lot("lot-3", "equity:loss", 50, 100),
        ];
        let marks = BTreeMap::from([
            (
                "equity:long".to_owned(),
                Price::from_raw(120).expect("mark"),
            ),
            ("equity:loss".to_owned(), Price::from_raw(90).expect("mark")),
        ]);

        let summary = account_unrealized_pnl_summary(&lots, &marks);

        assert!(summary.is_complete());
        assert_eq!(summary.positions().len(), 2);
        let gain = &summary.positions()[0];
        assert_eq!(gain.instrument_id(), "equity:long");
        assert_eq!(gain.signed_units(), Some(100));
        assert_eq!(gain.signed_cost_minor_units(), Some(10_000));
        assert_eq!(gain.last_mark_raw(), Some(120));
        assert_eq!(gain.market_value_minor_units(), Some(12_000));
        assert_eq!(gain.unrealized_pnl_minor_units(), Some(2_000));
        assert!(gain.is_complete());
        assert_eq!(
            summary.positions()[1].unrealized_pnl_minor_units(),
            Some(-500)
        );
        assert_eq!(summary.total_unrealized_pnl_minor_units(), Some(1_500));
        assert_eq!(summary.total_cost_basis_minor_units(), Some(15_000));
        assert_eq!(summary.direction(), UnrealizedPnlDirectionV1::Positive);
        assert_eq!(summary.return_percent_text(), "+10.00%");
    }

    #[test]
    fn empty_positions_are_flat_and_zero_cost_has_neutral_return() {
        let summary = account_unrealized_pnl_summary(&[], &BTreeMap::new());

        assert!(summary.is_complete());
        assert!(summary.positions().is_empty());
        assert_eq!(summary.total_unrealized_pnl_minor_units(), Some(0));
        assert_eq!(summary.total_cost_basis_minor_units(), Some(0));
        assert_eq!(summary.direction(), UnrealizedPnlDirectionV1::Flat);
        assert_eq!(summary.return_percent_text(), "0.00%");
    }

    #[test]
    fn missing_mark_keeps_position_visible_but_makes_summary_unavailable() {
        let lots = vec![lot("lot-1", "equity:missing", 100, 100)];

        let summary = account_unrealized_pnl_summary(&lots, &BTreeMap::new());

        assert!(!summary.is_complete());
        assert_eq!(summary.positions().len(), 1);
        let position = &summary.positions()[0];
        assert_eq!(position.signed_units(), Some(100));
        assert_eq!(position.signed_cost_minor_units(), Some(10_000));
        assert_eq!(position.last_mark_raw(), None);
        assert_eq!(position.unrealized_pnl_minor_units(), None);
        assert!(!position.is_complete());
        assert_eq!(summary.total_unrealized_pnl_minor_units(), None);
        assert_eq!(summary.total_cost_basis_minor_units(), None);
        assert_eq!(summary.direction(), UnrealizedPnlDirectionV1::Unavailable);
        assert_eq!(summary.return_percent_text(), "-");
    }

    #[test]
    fn arithmetic_overflow_fails_closed_without_partial_totals() {
        let lot = PositionLotV1::new(
            "lot-overflow".to_owned(),
            "equity:overflow".to_owned(),
            2,
            1,
            Money::from_minor_units(i64::MAX),
            "fill-lot-overflow".to_owned(),
        )
        .expect("lot");
        let marks = BTreeMap::from([(
            "equity:overflow".to_owned(),
            Price::from_raw(2).expect("mark"),
        )]);

        let summary = account_unrealized_pnl_summary(&[lot], &marks);

        assert!(!summary.is_complete());
        assert!(!summary.positions()[0].is_complete());
        assert_eq!(summary.total_unrealized_pnl_minor_units(), None);
        assert_eq!(summary.total_cost_basis_minor_units(), None);
        assert_eq!(summary.return_percent_text(), "-");
    }

    fn lot(id: &str, instrument_id: &str, quantity: u64, cost_per_unit: i64) -> PositionLotV1 {
        PositionLotV1::new(
            id.to_owned(),
            instrument_id.to_owned(),
            quantity,
            1,
            Money::from_minor_units(cost_per_unit),
            format!("fill-{id}"),
        )
        .expect("lot")
    }
}
