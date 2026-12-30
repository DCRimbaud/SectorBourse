//! K 线交易悬浮卡的 FIFO 往返摘要投影。
//!
//! 职责：按时间与成交标识稳定排序，把显式开平仓效果配成只读往返摘要。
//! 边界：只消费调用方提供的逐笔成交字段，不读取账户、订单、游戏 API 或存档；
//! 已实现盈亏缺失、持仓批次不足或效果未知时不发布摘要且不消费批次。

use std::cmp::Ordering;
use std::collections::VecDeque;

/// 成交方向；投影只校验契约，不根据方向反推开平仓效果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartTradeSideV1 {
    /// 买入。
    Buy,
    /// 卖出。
    Sell,
}

/// 显式开平仓效果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartTradeEffectV1 {
    /// 开多。
    OpenLong,
    /// 平多。
    CloseLong,
    /// 开空。
    OpenShort,
    /// 平空。
    CloseShort,
    /// 效果未知，必须忽略。
    Unknown,
}

/// 单笔成交的只读输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartTradeInputV1 {
    /// 成交稳定标识。
    pub fill_id: String,
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 成交方向。
    pub side: PriceChartTradeSideV1,
    /// 游戏日。
    pub game_day: i64,
    /// 当日成交 tick。
    pub transaction_tick: i64,
    /// 成交数量单位。
    pub quantity_units: i64,
    /// 成交价格原始定点值。
    pub fill_price_raw: i64,
    /// 账本已确认的已实现盈亏最小货币单位；缺失时不得发布摘要。
    pub realized_pnl_minor_units: Option<i64>,
    /// 显式开平仓效果。
    pub effect: PriceChartTradeEffectV1,
}

/// 已完整 FIFO 配对的一笔往返摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartTradeSummaryV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 触发本次摘要的平仓成交标识。
    pub close_fill_id: String,
    /// 第一个被消费的开仓成交标识。
    pub first_open_fill_id: String,
    /// 是否为做空往返。
    pub short_position: bool,
    /// 本次完整配对的数量单位。
    pub quantity_units: i64,
    /// 按被消费批次计算的加权开仓价原始定点值。
    pub open_price_raw: i64,
    /// 平仓价格原始定点值。
    pub close_price_raw: i64,
    /// 第一个被消费批次的游戏日。
    pub open_day_id: i64,
    /// 第一个被消费批次的当日 tick。
    pub open_tick: i64,
    /// 平仓游戏日。
    pub close_day_id: i64,
    /// 平仓当日 tick。
    pub close_tick: i64,
    /// 账本确认的已实现盈亏最小货币单位。
    pub realized_pnl_minor_units: i64,
    /// 开仓价乘配对数量；有符号 64 位溢出时为 `None`，不得伪造成本。
    pub cost_minor_units: Option<i64>,
}

/// 交易摘要投影的稳定输入错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartTradeSummaryErrorV1 {
    /// 请求标的为空。
    InvalidInstrumentId,
    /// 成交或标的标识为空。
    InvalidInputIdentity,
    /// 游戏日或成交 tick 为负。
    InvalidInputTime,
    /// 数量不是正数。
    InvalidInputQuantity,
    /// 成交价格不是正数。
    InvalidInputPrice,
    /// 加权和、四舍五入或成本计算溢出。
    ArithmeticOverflow,
}

impl PriceChartTradeSummaryErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInstrumentId => "SXB-TRADE-SUMMARY-INSTRUMENT",
            Self::InvalidInputIdentity => "SXB-TRADE-SUMMARY-IDENTITY",
            Self::InvalidInputTime => "SXB-TRADE-SUMMARY-TIME",
            Self::InvalidInputQuantity => "SXB-TRADE-SUMMARY-QUANTITY",
            Self::InvalidInputPrice => "SXB-TRADE-SUMMARY-PRICE",
            Self::ArithmeticOverflow => "SXB-TRADE-SUMMARY-OVERFLOW",
        }
    }
}

struct OpenLot<'input> {
    input: &'input PriceChartTradeInputV1,
    remaining_units: i64,
}

/// 投影指定标的的全部完整 FIFO 往返摘要。
pub fn price_chart_trade_summaries(
    instrument_id: &str,
    inputs: &[PriceChartTradeInputV1],
) -> Result<Vec<PriceChartTradeSummaryV1>, PriceChartTradeSummaryErrorV1> {
    if instrument_id.trim().is_empty() {
        return Err(PriceChartTradeSummaryErrorV1::InvalidInstrumentId);
    }
    for input in inputs {
        validate_input(input)?;
    }

    let mut ordered = inputs
        .iter()
        .filter(|input| input.instrument_id == instrument_id)
        .collect::<Vec<_>>();
    ordered.sort_by(|left, right| compare_inputs(left, right));

    let mut long_lots = VecDeque::new();
    let mut short_lots = VecDeque::new();
    let mut summaries = Vec::new();
    for input in ordered {
        match input.effect {
            PriceChartTradeEffectV1::OpenLong => long_lots.push_back(OpenLot {
                input,
                remaining_units: input.quantity_units,
            }),
            PriceChartTradeEffectV1::CloseLong => {
                if let Some(summary) = close_lots(&mut long_lots, input, false)? {
                    summaries.push(summary);
                }
            }
            PriceChartTradeEffectV1::OpenShort => short_lots.push_back(OpenLot {
                input,
                remaining_units: input.quantity_units,
            }),
            PriceChartTradeEffectV1::CloseShort => {
                if let Some(summary) = close_lots(&mut short_lots, input, true)? {
                    summaries.push(summary);
                }
            }
            PriceChartTradeEffectV1::Unknown => {}
        }
    }
    Ok(summaries)
}

fn validate_input(input: &PriceChartTradeInputV1) -> Result<(), PriceChartTradeSummaryErrorV1> {
    if input.fill_id.trim().is_empty() || input.instrument_id.trim().is_empty() {
        return Err(PriceChartTradeSummaryErrorV1::InvalidInputIdentity);
    }
    if input.game_day < 0 || input.transaction_tick < 0 {
        return Err(PriceChartTradeSummaryErrorV1::InvalidInputTime);
    }
    if input.quantity_units <= 0 {
        return Err(PriceChartTradeSummaryErrorV1::InvalidInputQuantity);
    }
    if input.fill_price_raw <= 0 {
        return Err(PriceChartTradeSummaryErrorV1::InvalidInputPrice);
    }
    Ok(())
}

fn compare_inputs(left: &PriceChartTradeInputV1, right: &PriceChartTradeInputV1) -> Ordering {
    left.game_day
        .cmp(&right.game_day)
        .then(left.transaction_tick.cmp(&right.transaction_tick))
        .then_with(|| compare_java_string(&left.fill_id, &right.fill_id))
}

// 排序按 String.compareTo 的 UTF-16 代码单元序执行，避免非 BMP 字符排序漂移。
fn compare_java_string(left: &str, right: &str) -> Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn close_lots<'input>(
    lots: &mut VecDeque<OpenLot<'input>>,
    closing: &'input PriceChartTradeInputV1,
    short_position: bool,
) -> Result<Option<PriceChartTradeSummaryV1>, PriceChartTradeSummaryErrorV1> {
    let Some(realized_pnl_minor_units) = closing.realized_pnl_minor_units else {
        return Ok(None);
    };

    let mut available_units = 0_i64;
    for lot in lots.iter() {
        available_units = available_units.saturating_add(lot.remaining_units);
    }
    if available_units < closing.quantity_units {
        return Ok(None);
    }

    let denominator = u128::try_from(closing.quantity_units)
        .map_err(|_| PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
    let mut remaining = closing.quantity_units;
    let mut matched_units = 0_i64;
    let mut quotient_sum = 0_u128;
    let mut remainder_sum = 0_u128;
    let mut first_matched = None;
    while remaining > 0 {
        let Some(lot) = lots.front_mut() else {
            return Ok(None);
        };
        let consumed = remaining.min(lot.remaining_units);
        if first_matched.is_none() {
            first_matched = Some(lot.input);
        }

        let price = u128::try_from(lot.input.fill_price_raw)
            .map_err(|_| PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        let consumed_wide = u128::try_from(consumed)
            .map_err(|_| PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        let product = price
            .checked_mul(consumed_wide)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        let quotient = product
            .checked_div(denominator)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        let remainder = product
            .checked_rem(denominator)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        quotient_sum = quotient_sum
            .checked_add(quotient)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        remainder_sum = remainder_sum
            .checked_add(remainder)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;

        matched_units = matched_units
            .checked_add(consumed)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        remaining = remaining
            .checked_sub(consumed)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        lot.remaining_units = lot
            .remaining_units
            .checked_sub(consumed)
            .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
        if lot.remaining_units == 0 {
            lots.pop_front();
        }
    }

    let Some(first_matched) = first_matched else {
        return Ok(None);
    };
    if matched_units <= 0 {
        return Ok(None);
    }
    let half_denominator = denominator
        .checked_div(2)
        .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
    let rounded_denominator = remainder_sum
        .checked_add(half_denominator)
        .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?
        .checked_div(denominator)
        .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
    let weighted_open_price = quotient_sum
        .checked_add(rounded_denominator)
        .ok_or(PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
    let open_price_raw = i64::try_from(weighted_open_price)
        .map_err(|_| PriceChartTradeSummaryErrorV1::ArithmeticOverflow)?;
    let cost_minor_units = open_price_raw.checked_mul(matched_units);

    Ok(Some(PriceChartTradeSummaryV1 {
        instrument_id: closing.instrument_id.clone(),
        close_fill_id: closing.fill_id.clone(),
        first_open_fill_id: first_matched.fill_id.clone(),
        short_position,
        quantity_units: matched_units,
        open_price_raw,
        close_price_raw: closing.fill_price_raw,
        open_day_id: first_matched.game_day,
        open_tick: first_matched.transaction_tick,
        close_day_id: closing.game_day,
        close_tick: closing.transaction_tick,
        realized_pnl_minor_units,
        cost_minor_units,
    }))
}

#[cfg(test)]
mod tests {
    use super::{
        price_chart_trade_summaries, PriceChartTradeEffectV1, PriceChartTradeInputV1,
        PriceChartTradeSideV1, PriceChartTradeSummaryErrorV1,
    };

    /// 测试夹具逐项列出成交事实，便于在失败样例中只替换单个字段。
    #[allow(clippy::too_many_arguments)]
    fn input(
        fill_id: &str,
        instrument_id: &str,
        side: PriceChartTradeSideV1,
        game_day: i64,
        transaction_tick: i64,
        quantity_units: i64,
        fill_price_raw: i64,
        realized_pnl_minor_units: Option<i64>,
        effect: PriceChartTradeEffectV1,
    ) -> PriceChartTradeInputV1 {
        PriceChartTradeInputV1 {
            fill_id: fill_id.to_owned(),
            instrument_id: instrument_id.to_owned(),
            side,
            game_day,
            transaction_tick,
            quantity_units,
            fill_price_raw,
            realized_pnl_minor_units,
            effect,
        }
    }

    #[test]
    fn fifo_close_consumes_oldest_lots_and_publishes_weighted_open_price() {
        let input = vec![
            input(
                "open-1",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                100,
                10_000,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "open-2",
                "equity",
                PriceChartTradeSideV1::Buy,
                11,
                0,
                100,
                11_000,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "close-1",
                "equity",
                PriceChartTradeSideV1::Sell,
                12,
                0,
                150,
                15_000,
                Some(400_000),
                PriceChartTradeEffectV1::CloseLong,
            ),
        ];

        let summaries = price_chart_trade_summaries("equity", &input).expect("projection");

        assert_eq!(summaries.len(), 1);
        let summary = &summaries[0];
        assert_eq!(summary.quantity_units, 150);
        assert_eq!(summary.open_price_raw, 10_333);
        assert_eq!(summary.close_price_raw, 15_000);
        assert_eq!(summary.open_day_id, 10);
        assert_eq!(summary.close_day_id, 12);
        assert_eq!(summary.realized_pnl_minor_units, 400_000);
        assert_eq!(summary.cost_minor_units, Some(1_549_950));
        assert!(!summary.short_position);
    }

    #[test]
    fn missing_pnl_or_insufficient_lots_do_not_consume_open_lots() {
        let input = vec![
            input(
                "open",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                100,
                10_000,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "close-missing-pnl",
                "equity",
                PriceChartTradeSideV1::Sell,
                11,
                0,
                50,
                12_000,
                None,
                PriceChartTradeEffectV1::CloseLong,
            ),
            input(
                "close-too-large",
                "equity",
                PriceChartTradeSideV1::Sell,
                12,
                0,
                120,
                12_000,
                Some(10_000),
                PriceChartTradeEffectV1::CloseLong,
            ),
            input(
                "close-valid",
                "equity",
                PriceChartTradeSideV1::Sell,
                13,
                0,
                100,
                13_000,
                Some(30_000),
                PriceChartTradeEffectV1::CloseLong,
            ),
        ];

        let summaries = price_chart_trade_summaries("equity", &input).expect("projection");

        assert_eq!(summaries.len(), 1);
        assert_eq!(summaries[0].close_fill_id, "close-valid");
        assert_eq!(summaries[0].open_price_raw, 10_000);
        assert_eq!(summaries[0].open_day_id, 10);
    }

    #[test]
    fn unknown_effect_and_other_instrument_are_validated_then_ignored() {
        let input = vec![
            input(
                "other-open",
                "other",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                100,
                10_000,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "unknown",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                100,
                10_000,
                Some(0),
                PriceChartTradeEffectV1::Unknown,
            ),
            input(
                "close",
                "equity",
                PriceChartTradeSideV1::Sell,
                11,
                0,
                100,
                11_000,
                Some(10_000),
                PriceChartTradeEffectV1::CloseLong,
            ),
        ];

        assert!(price_chart_trade_summaries("equity", &input)
            .expect("projection")
            .is_empty());
    }

    #[test]
    fn short_pair_and_half_unit_rounding_keep_explicit_direction() {
        let input = vec![
            input(
                "short-open-1",
                "equity",
                PriceChartTradeSideV1::Sell,
                20,
                5,
                1,
                2_001,
                Some(0),
                PriceChartTradeEffectV1::OpenShort,
            ),
            input(
                "short-open-2",
                "equity",
                PriceChartTradeSideV1::Sell,
                20,
                6,
                1,
                2_002,
                Some(0),
                PriceChartTradeEffectV1::OpenShort,
            ),
            input(
                "short-close",
                "equity",
                PriceChartTradeSideV1::Buy,
                21,
                7,
                2,
                1_900,
                Some(80),
                PriceChartTradeEffectV1::CloseShort,
            ),
        ];

        let summaries = price_chart_trade_summaries("equity", &input).expect("projection");

        assert_eq!(summaries.len(), 1);
        assert!(summaries[0].short_position);
        assert_eq!(summaries[0].open_price_raw, 2_002);
        assert_eq!(summaries[0].open_day_id, 20);
        assert_eq!(summaries[0].close_day_id, 21);
    }

    #[test]
    fn sorts_inputs_and_matches_java_utf16_tie_break() {
        let input = vec![
            input(
                "close",
                "equity",
                PriceChartTradeSideV1::Sell,
                30,
                0,
                2,
                12,
                Some(2),
                PriceChartTradeEffectV1::CloseLong,
            ),
            input(
                "open-\u{e000}",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                1,
                10,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "open-\u{10000}",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                1,
                20,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
        ];

        let summaries = price_chart_trade_summaries("equity", &input).expect("projection");

        assert_eq!(summaries[0].first_open_fill_id, "open-\u{10000}");
        assert_eq!(summaries[0].open_price_raw, 15);
    }

    #[test]
    fn extreme_weighted_sum_and_cost_overflow_are_exact() {
        let input = vec![
            input(
                "open-a",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                0,
                i64::MAX - 1,
                i64::MAX,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "open-b",
                "equity",
                PriceChartTradeSideV1::Buy,
                10,
                1,
                1,
                i64::MAX,
                Some(0),
                PriceChartTradeEffectV1::OpenLong,
            ),
            input(
                "close",
                "equity",
                PriceChartTradeSideV1::Sell,
                11,
                0,
                i64::MAX,
                i64::MAX,
                Some(0),
                PriceChartTradeEffectV1::CloseLong,
            ),
        ];

        let summaries = price_chart_trade_summaries("equity", &input).expect("projection");

        assert_eq!(summaries[0].open_price_raw, i64::MAX);
        assert_eq!(summaries[0].cost_minor_units, None);
    }

    #[test]
    fn invalid_fields_fail_closed_before_filtering() {
        let base = input(
            "fill",
            "equity",
            PriceChartTradeSideV1::Buy,
            1,
            0,
            1,
            10,
            Some(0),
            PriceChartTradeEffectV1::OpenLong,
        );
        assert_eq!(
            price_chart_trade_summaries(" ", std::slice::from_ref(&base)),
            Err(PriceChartTradeSummaryErrorV1::InvalidInstrumentId)
        );
        let mut invalid = base.clone();
        invalid.fill_id = " ".to_owned();
        assert_eq!(
            price_chart_trade_summaries("equity", &[invalid]),
            Err(PriceChartTradeSummaryErrorV1::InvalidInputIdentity)
        );
        let mut invalid = base.clone();
        invalid.transaction_tick = -1;
        assert_eq!(
            price_chart_trade_summaries("equity", &[invalid]),
            Err(PriceChartTradeSummaryErrorV1::InvalidInputTime)
        );
        let mut invalid = base.clone();
        invalid.quantity_units = 0;
        assert_eq!(
            price_chart_trade_summaries("equity", &[invalid]),
            Err(PriceChartTradeSummaryErrorV1::InvalidInputQuantity)
        );
        let mut invalid = base;
        invalid.fill_price_raw = 0;
        assert_eq!(
            price_chart_trade_summaries("equity", &[invalid]),
            Err(PriceChartTradeSummaryErrorV1::InvalidInputPrice)
        );
    }
}
