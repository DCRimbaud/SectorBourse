//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/price_chart_render_series.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把一组蜡烛投影为可复用的渲染序列，包含收盘价、MA5/10/20、可选 MACD/KDJ 与价格范围。
//!
//! 边界与不变量：
//!   可见窗口先在完整历史上计算指标再切片，不在窗口左缘重新预热；均线值参与主图范围扩展；
//!   绘图范围按固定留白与原价格域钳制，不读取 UI、运行时或持久化状态。
//!
//! 失败语义：
//!   空蜡烛、空指标、可见窗口非法或空蜡烛元素立即失败；指标计算错误原样向上映射。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use sxb_types::{MAX_PRICE_RAW, PRICE_SCALE};

use crate::price_chart_calculations::{
    calculate_price_chart_kdj, calculate_price_chart_macd, calculate_price_chart_moving_average,
    PriceChartCalculationErrorV1, PriceChartKdjSeriesV1, PriceChartMacdSeriesV1,
};

/// 渲染序列需要的蜡烛价格字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartRenderCandleV1 {
    /// 最低价 raw。
    pub low: i64,
    /// 最高价 raw。
    pub high: i64,
    /// 收盘价 raw。
    pub close: i64,
}

/// 主图可选副图指标。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartIndicatorV1 {
    /// 不计算副图指标。
    None,
    /// 计算 MACD(12,26,9)。
    Macd,
    /// 计算 KDJ(9,3,3)。
    Kdj,
}

impl PriceChartIndicatorV1 {
    /// 从稳定协议名解析指标。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "NONE" => Some(Self::None),
            "MACD" => Some(Self::Macd),
            "KDJ" => Some(Self::Kdj),
            _ => None,
        }
    }
}

/// 图表渲染序列投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartRenderSeriesV1 {
    /// 收盘价 raw。
    pub closes: Vec<i64>,
    /// MA5。
    pub moving_average5: Vec<Option<i64>>,
    /// MA10。
    pub moving_average10: Vec<Option<i64>>,
    /// MA20。
    pub moving_average20: Vec<Option<i64>>,
    /// 可选 MACD。
    pub macd: Option<PriceChartMacdSeriesV1>,
    /// 可选 KDJ。
    pub kdj: Option<PriceChartKdjSeriesV1>,
    /// 可见蜡烛和均线的最低 raw。
    pub minimum_raw: i64,
    /// 可见蜡烛和均线的最高 raw。
    pub maximum_raw: i64,
    /// 带留白的绘图最低 raw。
    pub render_minimum_raw: i64,
    /// 带留白的绘图最高 raw。
    pub render_maximum_raw: i64,
    /// 至少一个价格 tick 的绘图跨度。
    pub price_span_raw: i64,
}

/// 渲染序列错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartRenderSeriesErrorV1 {
    /// 蜡烛集合为空指针。
    CandlesNull,
    /// 指标为空指针。
    IndicatorNull,
    /// 蜡烛集合为空。
    CandlesEmpty,
    /// 蜡烛元素为空指针。
    CandleNull,
    /// 可见窗口越界或为空。
    VisibleRange,
    /// 下层指标计算错误。
    Calculation(PriceChartCalculationErrorV1),
}

impl PriceChartRenderSeriesErrorV1 {
    /// 返回跨 ABI 稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::CandlesNull => "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-NULL",
            Self::IndicatorNull => "SXB-PRICE-CHART-PROJECTION-RENDER-INDICATOR-NULL",
            Self::CandlesEmpty => "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-EMPTY",
            Self::CandleNull => "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL",
            Self::VisibleRange => "SXB-PRICE-CHART-PROJECTION-RENDER-VISIBLE",
            Self::Calculation(error) => error.diagnostic_code(),
        }
    }
}

/// 构建完整蜡烛序列的渲染投影。
pub fn build_price_chart_render_series(
    candles: Option<&[Option<PriceChartRenderCandleV1>]>,
    indicator: Option<PriceChartIndicatorV1>,
) -> Result<PriceChartRenderSeriesV1, PriceChartRenderSeriesErrorV1> {
    let candles = candles.ok_or(PriceChartRenderSeriesErrorV1::CandlesNull)?;
    let indicator = indicator.ok_or(PriceChartRenderSeriesErrorV1::IndicatorNull)?;
    if candles.is_empty() {
        return Err(PriceChartRenderSeriesErrorV1::CandlesEmpty);
    }
    build_validated(candles, indicator)
}

/// 构建完整历史指标后裁出可见窗口。
pub fn build_visible_price_chart_render_series(
    candles: Option<&[Option<PriceChartRenderCandleV1>]>,
    start_inclusive: i32,
    end_exclusive: i32,
    indicator: Option<PriceChartIndicatorV1>,
) -> Result<PriceChartRenderSeriesV1, PriceChartRenderSeriesErrorV1> {
    let candles = candles.ok_or(PriceChartRenderSeriesErrorV1::CandlesNull)?;
    let length =
        i32::try_from(candles.len()).map_err(|_| PriceChartRenderSeriesErrorV1::VisibleRange)?;
    if candles.is_empty()
        || start_inclusive < 0
        || end_exclusive > length
        || start_inclusive >= end_exclusive
    {
        return Err(PriceChartRenderSeriesErrorV1::VisibleRange);
    }
    let indicator = indicator.ok_or(PriceChartRenderSeriesErrorV1::IndicatorNull)?;
    let full = build_validated(candles, indicator)?;
    if start_inclusive == 0 && end_exclusive == length {
        return Ok(full);
    }
    let start = start_inclusive as usize;
    let end = end_exclusive as usize;
    let visible = &candles[start..end];
    let mut closes = Vec::with_capacity(visible.len());
    let first = visible[0].ok_or(PriceChartRenderSeriesErrorV1::CandleNull)?;
    let mut minimum = first.low;
    let mut maximum = first.high;
    for maybe_candle in visible {
        let candle = maybe_candle.ok_or(PriceChartRenderSeriesErrorV1::CandleNull)?;
        closes.push(candle.close);
        minimum = minimum.min(candle.low);
        maximum = maximum.max(candle.high);
    }
    let moving_average5 = full.moving_average5[start..end].to_vec();
    let moving_average10 = full.moving_average10[start..end].to_vec();
    let moving_average20 = full.moving_average20[start..end].to_vec();
    minimum = extend_minimum(
        minimum,
        &moving_average5,
        &moving_average10,
        &moving_average20,
    );
    maximum = extend_maximum(
        maximum,
        &moving_average5,
        &moving_average10,
        &moving_average20,
    );
    let macd = full.macd.map(|series| PriceChartMacdSeriesV1 {
        dif: series.dif[start..end].to_vec(),
        dea: series.dea[start..end].to_vec(),
        histogram: series.histogram[start..end].to_vec(),
    });
    let kdj = full.kdj.map(|series| PriceChartKdjSeriesV1 {
        k: series.k[start..end].to_vec(),
        d: series.d[start..end].to_vec(),
        j: series.j[start..end].to_vec(),
    });
    let (render_minimum_raw, render_maximum_raw, price_span_raw) = render_range(minimum, maximum);
    Ok(PriceChartRenderSeriesV1 {
        closes,
        moving_average5,
        moving_average10,
        moving_average20,
        macd,
        kdj,
        minimum_raw: minimum,
        maximum_raw: maximum,
        render_minimum_raw,
        render_maximum_raw,
        price_span_raw,
    })
}

fn build_validated(
    candles: &[Option<PriceChartRenderCandleV1>],
    indicator: PriceChartIndicatorV1,
) -> Result<PriceChartRenderSeriesV1, PriceChartRenderSeriesErrorV1> {
    let mut closes = Vec::with_capacity(candles.len());
    let first = candles[0].ok_or(PriceChartRenderSeriesErrorV1::CandleNull)?;
    let mut minimum = first.low;
    let mut maximum = first.high;
    for maybe_candle in candles {
        let candle = maybe_candle.ok_or(PriceChartRenderSeriesErrorV1::CandleNull)?;
        closes.push(Some(candle.close));
        minimum = minimum.min(candle.low);
        maximum = maximum.max(candle.high);
    }
    let macd = if indicator == PriceChartIndicatorV1::Macd {
        Some(
            calculate_price_chart_macd(&closes)
                .map_err(PriceChartRenderSeriesErrorV1::Calculation)?,
        )
    } else {
        None
    };
    let kdj = if indicator == PriceChartIndicatorV1::Kdj {
        Some(
            calculate_price_chart_kdj(&closes)
                .map_err(PriceChartRenderSeriesErrorV1::Calculation)?,
        )
    } else {
        None
    };
    let moving_average5 = calculate_price_chart_moving_average(&closes, 5)
        .map_err(PriceChartRenderSeriesErrorV1::Calculation)?;
    let moving_average10 = calculate_price_chart_moving_average(&closes, 10)
        .map_err(PriceChartRenderSeriesErrorV1::Calculation)?;
    let moving_average20 = calculate_price_chart_moving_average(&closes, 20)
        .map_err(PriceChartRenderSeriesErrorV1::Calculation)?;
    minimum = extend_minimum(
        minimum,
        &moving_average5,
        &moving_average10,
        &moving_average20,
    );
    maximum = extend_maximum(
        maximum,
        &moving_average5,
        &moving_average10,
        &moving_average20,
    );
    let (render_minimum_raw, render_maximum_raw, price_span_raw) = render_range(minimum, maximum);
    Ok(PriceChartRenderSeriesV1 {
        closes: closes
            .into_iter()
            .map(|value| value.unwrap_or_default())
            .collect(),
        moving_average5,
        moving_average10,
        moving_average20,
        macd,
        kdj,
        minimum_raw: minimum,
        maximum_raw: maximum,
        render_minimum_raw,
        render_maximum_raw,
        price_span_raw,
    })
}

fn extend_minimum(
    minimum: i64,
    moving_average5: &[Option<i64>],
    moving_average10: &[Option<i64>],
    moving_average20: &[Option<i64>],
) -> i64 {
    let mut result = minimum;
    for series in [moving_average5, moving_average10, moving_average20] {
        for value in series.iter().flatten() {
            result = result.min(*value);
        }
    }
    result
}

fn extend_maximum(
    maximum: i64,
    moving_average5: &[Option<i64>],
    moving_average10: &[Option<i64>],
    moving_average20: &[Option<i64>],
) -> i64 {
    let mut result = maximum;
    for series in [moving_average5, moving_average10, moving_average20] {
        for value in series.iter().flatten() {
            result = result.max(*value);
        }
    }
    result
}

#[allow(clippy::arithmetic_side_effects)] // 价格范围按规范 64 位回绕与中心/留白钳制顺序计算。
fn render_range(minimum_raw: i64, maximum_raw: i64) -> (i64, i64, i64) {
    let minimum_render_span = PRICE_SCALE / 100;
    let actual_span = if maximum_raw >= minimum_raw {
        maximum_raw.wrapping_sub(minimum_raw)
    } else {
        minimum_render_span
    };
    let padded_span = if actual_span > i64::MAX.wrapping_sub(actual_span / 10) {
        i64::MAX
    } else {
        actual_span.wrapping_add(actual_span / 10)
    };
    let render_span = minimum_render_span.max(padded_span);
    let center = minimum_raw.wrapping_add(actual_span / 2);
    let mut candidate_minimum = 1_i64.max(center.wrapping_sub(render_span / 2));
    let candidate_maximum = MAX_PRICE_RAW.min(candidate_minimum.wrapping_add(render_span));
    if candidate_maximum.wrapping_sub(candidate_minimum) < render_span {
        candidate_minimum = 1_i64.max(candidate_maximum.wrapping_sub(render_span));
    }
    let span = 1_i64.max(candidate_maximum.wrapping_sub(candidate_minimum));
    (candidate_minimum, candidate_maximum, span)
}

#[cfg(test)]
mod tests {
    use super::{
        build_price_chart_render_series, build_visible_price_chart_render_series,
        PriceChartIndicatorV1, PriceChartRenderCandleV1, PriceChartRenderSeriesErrorV1,
    };

    fn candles(count: i64) -> Vec<Option<PriceChartRenderCandleV1>> {
        (0..count)
            .map(|index| {
                let price = 100 + index;
                Some(PriceChartRenderCandleV1 {
                    low: price,
                    high: price,
                    close: price,
                })
            })
            .collect()
    }

    #[test]
    fn build_matches_frozen_moving_average_and_render_range_vectors() {
        let source = candles(25);
        let series =
            build_price_chart_render_series(Some(&source), Some(PriceChartIndicatorV1::None))
                .expect("render series");
        assert_eq!(series.closes.len(), 25);
        assert_eq!(series.moving_average5.len(), 25);
        assert_eq!(series.moving_average10.len(), 25);
        assert_eq!(series.moving_average20.len(), 25);
        assert_eq!((series.minimum_raw, series.maximum_raw), (100, 124));
        assert_eq!(series.price_span_raw, 100);
        assert_eq!(
            (series.render_minimum_raw, series.render_maximum_raw),
            (62, 162)
        );
        assert_eq!(series.macd, None);
        assert_eq!(series.kdj, None);
    }

    #[test]
    fn optional_indicators_are_computed_only_when_selected() {
        let source = candles(30);
        let macd =
            build_price_chart_render_series(Some(&source), Some(PriceChartIndicatorV1::Macd))
                .expect("MACD series");
        let kdj = build_price_chart_render_series(Some(&source), Some(PriceChartIndicatorV1::Kdj))
            .expect("KDJ series");
        assert!(macd.macd.is_some());
        assert!(macd.kdj.is_none());
        assert!(kdj.macd.is_none());
        assert!(kdj.kdj.is_some());
    }

    #[test]
    fn flat_series_has_centered_positive_render_span() {
        let source = [Some(PriceChartRenderCandleV1 {
            low: 31_597,
            high: 31_597,
            close: 31_597,
        })];
        let series =
            build_price_chart_render_series(Some(&source), Some(PriceChartIndicatorV1::None))
                .expect("flat series");
        assert_eq!((series.minimum_raw, series.maximum_raw), (31_597, 31_597));
        assert_eq!(series.render_maximum_raw - series.render_minimum_raw, 100);
        assert!(series.render_minimum_raw < 31_597);
        assert!(series.render_maximum_raw > 31_597);
    }

    #[test]
    fn visible_window_keeps_full_history_warmup_for_all_series() {
        let source = candles(40);
        let visible = build_visible_price_chart_render_series(
            Some(&source),
            20,
            30,
            Some(PriceChartIndicatorV1::None),
        )
        .expect("visible series");
        assert_eq!(visible.closes.len(), 10);
        assert!(visible.moving_average5[0].is_some());
        assert!(visible.moving_average10[0].is_some());
        assert!(visible.moving_average20[0].is_some());

        let full =
            build_price_chart_render_series(Some(&source), Some(PriceChartIndicatorV1::Macd))
                .expect("full series");
        let sliced = build_visible_price_chart_render_series(
            Some(&source),
            20,
            30,
            Some(PriceChartIndicatorV1::Macd),
        )
        .expect("sliced MACD");
        assert_eq!(
            sliced.macd.expect("MACD").dif,
            full.macd.expect("full MACD").dif[20..30]
        );
    }

    #[test]
    fn invalid_inputs_and_visible_range_fail_closed_in_contract_order() {
        assert_eq!(
            build_price_chart_render_series(None, Some(PriceChartIndicatorV1::None)),
            Err(PriceChartRenderSeriesErrorV1::CandlesNull)
        );
        assert_eq!(
            build_price_chart_render_series(Some(&[]), None),
            Err(PriceChartRenderSeriesErrorV1::IndicatorNull)
        );
        assert_eq!(
            build_price_chart_render_series(Some(&[]), Some(PriceChartIndicatorV1::None)),
            Err(PriceChartRenderSeriesErrorV1::CandlesEmpty)
        );
        assert_eq!(
            build_visible_price_chart_render_series(Some(&[]), 0, 0, None),
            Err(PriceChartRenderSeriesErrorV1::VisibleRange)
        );
        assert_eq!(
            build_visible_price_chart_render_series(Some(&candles(3)), 0, 4, None),
            Err(PriceChartRenderSeriesErrorV1::VisibleRange)
        );
        assert_eq!(
            build_visible_price_chart_render_series(Some(&candles(3)), 0, 3, None),
            Err(PriceChartRenderSeriesErrorV1::IndicatorNull)
        );
        assert_eq!(
            build_price_chart_render_series(Some(&[None]), Some(PriceChartIndicatorV1::None)),
            Err(PriceChartRenderSeriesErrorV1::CandleNull)
        );
    }
}
