//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/price_chart_viewports.rs
//! Crate：sxb-application
//!
//! 职责：
//!   维护时间轴可见窗口、显示范围预设、价格轴缩放状态与规范化价格范围。
//!
//! 边界与不变量：
//!   时间窗口始终位于 `[0,totalPoints]` 且满足最小可读点数和最新点跟随规则；价格轴结果始终
//!   位于规范价格域内；浮点运算保留调用方传入的 f32/f64 精度与规范舍入顺序。
//!
//! 失败语义：
//!   负总量、非正目标可见数、非有限时间轴锚点或非法视图状态返回稳定错误，不生成半状态对象。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use sxb_types::MAX_PRICE_RAW;

/// 时间轴最小可读样本数。
pub const PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS: i32 = 20;
/// 时间轴默认可见样本数。
pub const PRICE_CHART_VIEWPORT_DEFAULT_VISIBLE_POINTS: i32 = 120;
/// 价格轴最小缩放倍率。
pub const PRICE_CHART_PRICE_VIEWPORT_MIN_ZOOM: f64 = 0.5;
/// 价格轴最大缩放倍率。
pub const PRICE_CHART_PRICE_VIEWPORT_MAX_ZOOM: f64 = 8.0;

const ZOOM_STEP_RATIO: f64 = 0.10;
const PRICE_ZOOM_STEP: f64 = 1.15;
const MAX_CENTER_OFFSET_RATIO: f64 = 4.0;

/// 时间轴显示范围预设。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartViewportRangeV1 {
    /// 最近三十个游戏日。
    OneMonth,
    /// 最近九十个游戏日。
    ThreeMonths,
    /// 最近三百六十个游戏日。
    OneYear,
    /// 全部已有蜡烛。
    All,
}

impl PriceChartViewportRangeV1 {
    /// 从稳定协议名解析范围。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "ONE_MONTH" => Some(Self::OneMonth),
            "THREE_MONTHS" => Some(Self::ThreeMonths),
            "ONE_YEAR" => Some(Self::OneYear),
            "ALL" => Some(Self::All),
            _ => None,
        }
    }

    /// 返回范围覆盖的游戏日数；全部范围返回零。
    #[must_use]
    pub const fn days(self) -> i64 {
        match self {
            Self::OneMonth => 30,
            Self::ThreeMonths => 90,
            Self::OneYear => 360,
            Self::All => 0,
        }
    }
}

/// 时间轴可见窗口的规范投影。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartViewportV1 {
    /// 数据源总样本数。
    pub total_points: i32,
    /// 配置的目标可见样本数。
    pub configured_visible_points: i32,
    /// 实际可见样本数。
    pub visible_point_count: i32,
    /// 可见窗口起始索引。
    pub start_index: i32,
    /// 可见窗口半开区间右边界。
    pub end_exclusive: i32,
    /// 窗口是否贴合最新点。
    pub at_latest: bool,
    /// 是否可向更早数据平移。
    pub can_pan_older: bool,
    /// 是否可向更新数据平移。
    pub can_pan_newer: bool,
    /// 是否可继续放大。
    pub can_zoom_in: bool,
    /// 是否可继续缩小。
    pub can_zoom_out: bool,
}

/// 时间轴视口错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartViewportErrorV1 {
    /// `totalPoints` 为负。
    TotalPoints,
    /// 追加后的总样本数为负。
    NextTotalPoints,
    /// 目标可见样本数非正。
    PreferredVisiblePoints,
    /// 当前视口三字段不构成合法规范状态。
    InvalidState,
    /// 缩放锚点不是有限数。
    AnchorNotFinite,
    /// 预设日志列包含空元素。
    CandleNull,
    /// 最新蜡烛结束日为负。
    CandleDayNegative,
}

impl PriceChartViewportErrorV1 {
    /// 返回跨 ABI 稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::TotalPoints => "SXB-PRICE-CHART-PROJECTION-VIEWPORT-TOTAL",
            Self::NextTotalPoints => "SXB-PRICE-CHART-PROJECTION-VIEWPORT-NEXT-TOTAL",
            Self::PreferredVisiblePoints => "SXB-PRICE-CHART-PROJECTION-VIEWPORT-PREFERRED",
            Self::InvalidState => "SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE",
            Self::AnchorNotFinite => "SXB-PRICE-CHART-PROJECTION-VIEWPORT-ANCHOR",
            Self::CandleNull => "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLE",
            Self::CandleDayNegative => "SXB-PRICE-CHART-PROJECTION-PRESET-DAY",
        }
    }
}

/// 价格轴缩放状态。
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PriceChartPriceViewportV1 {
    /// 缩放倍率。
    pub zoom: f64,
    /// 相对自动范围中心的偏移比例。
    pub center_offset_ratio: f64,
    /// 是否处于自动范围。
    pub automatic: bool,
}

/// 规范化后的价格范围。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartPriceRangeV1 {
    /// 最小价格 raw。
    pub minimum: i64,
    /// 最大价格 raw。
    pub maximum: i64,
    /// 最大与最小差值。
    pub span: i64,
}

/// 创建默认跟随最新点的时间轴视口。
pub fn price_chart_viewport_initial(
    total_points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    price_chart_viewport_create(total_points, PRICE_CHART_VIEWPORT_DEFAULT_VISIBLE_POINTS)
}

/// 创建指定目标可见数的时间轴视口。
pub fn price_chart_viewport_create(
    total_points: i32,
    preferred_visible_points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    require_non_negative(total_points, PriceChartViewportErrorV1::TotalPoints)?;
    if preferred_visible_points <= 0 {
        return Err(PriceChartViewportErrorV1::PreferredVisiblePoints);
    }
    let visible = preferred_visible_points.max(PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS);
    Ok(canonical_viewport(total_points, visible, total_points))
}

/// 数据源总量变化时保持历史回看或自动跟随。
pub fn price_chart_viewport_with_total_points(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
    next_total_points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    require_non_negative(
        next_total_points,
        PriceChartViewportErrorV1::NextTotalPoints,
    )?;
    let core = validate_viewport_core(total_points, configured_visible_points, end_exclusive)?;
    if next_total_points == total_points {
        return Ok(canonical_viewport(
            total_points,
            configured_visible_points,
            end_exclusive,
        ));
    }
    let follows_latest = core.follows_latest();
    let next_end = if follows_latest {
        next_total_points
    } else {
        end_exclusive.min(next_total_points)
    };
    let next_end = next_end.max(configured_visible_points.min(next_total_points));
    Ok(canonical_viewport(
        next_total_points,
        configured_visible_points,
        next_end,
    ))
}

/// 向更早数据平移指定样本数。
#[allow(clippy::arithmetic_side_effects)] // 状态已规范化，end 与 points 的有符号扩展不会越过 i64 范围。
pub fn price_chart_viewport_pan_older(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
    points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    let core = validate_viewport_core(total_points, configured_visible_points, end_exclusive)?;
    if points <= 0 || core.start_index() <= 0 {
        return Ok(core.into_view());
    }
    let next_end =
        (i64::from(end_exclusive) - i64::from(points)).max(i64::from(core.visible_count()));
    Ok(canonical_viewport(
        total_points,
        configured_visible_points,
        i32::try_from(next_end).unwrap_or(total_points),
    ))
}

/// 向更新数据平移指定样本数。
#[allow(clippy::arithmetic_side_effects)] // 状态已规范化，end 与 points 的有符号扩展不会越过 i64 范围。
pub fn price_chart_viewport_pan_newer(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
    points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    let core = validate_viewport_core(total_points, configured_visible_points, end_exclusive)?;
    if points <= 0 || end_exclusive >= total_points {
        return Ok(core.into_view());
    }
    let next_end = (i64::from(end_exclusive) + i64::from(points)).min(i64::from(total_points));
    Ok(canonical_viewport(
        total_points,
        configured_visible_points,
        i32::try_from(next_end).unwrap_or(total_points),
    ))
}

/// 放大时间轴到更少样本。
pub fn price_chart_viewport_zoom_in(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    price_chart_viewport_zoom_at(
        total_points,
        configured_visible_points,
        end_exclusive,
        0.5_f32,
        true,
    )
}

/// 缩小时间轴到更多样本。
pub fn price_chart_viewport_zoom_out(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    price_chart_viewport_zoom_at(
        total_points,
        configured_visible_points,
        end_exclusive,
        0.5_f32,
        false,
    )
}

/// 围绕 f32 锚点缩放时间轴。
#[allow(clippy::arithmetic_side_effects)] // 输入状态与 f32 舍入意图明确，变量范围由总量和最小可见点数约束。
pub fn price_chart_viewport_zoom_at(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
    anchor_ratio: f32,
    zoom_in: bool,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    if !anchor_ratio.is_finite() {
        return Err(PriceChartViewportErrorV1::AnchorNotFinite);
    }
    let core = validate_viewport_core(total_points, configured_visible_points, end_exclusive)?;
    let anchor = anchor_ratio.clamp(0.0_f32, 1.0_f32);
    let current_visible = core.visible_count();
    let step = java_round_f64_to_i64(f64::from(current_visible) * ZOOM_STEP_RATIO)
        .max(1)
        .min(i64::from(i32::MAX)) as i32;
    let next_visible = if zoom_in {
        current_visible
            .saturating_sub(step)
            .max(PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS)
    } else {
        current_visible.wrapping_add(step).min(total_points)
    };
    Ok(with_visible_points(core, next_visible, anchor))
}

/// 保持缩放并贴合最新点。
pub fn price_chart_viewport_follow_latest(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    let core = validate_viewport_core(total_points, configured_visible_points, end_exclusive)?;
    if end_exclusive == total_points {
        return Ok(core.into_view());
    }
    Ok(canonical_viewport(
        total_points,
        configured_visible_points,
        total_points,
    ))
}

/// 恢复默认可见数并贴合最新点。
pub fn price_chart_viewport_reset(
    total_points: i32,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    price_chart_viewport_create(total_points, PRICE_CHART_VIEWPORT_DEFAULT_VISIBLE_POINTS)
}

/// 按最新蜡烛日期与范围创建贴合最新点的视口。
#[allow(clippy::arithmetic_side_effects)] // 非空列表的末索引与扫描计数均受 slice 长度约束。
pub fn price_chart_viewport_preset(
    candle_end_days: &[Option<i64>],
    range: PriceChartViewportRangeV1,
) -> Result<PriceChartViewportV1, PriceChartViewportErrorV1> {
    let total = i32::try_from(candle_end_days.len())
        .map_err(|_| PriceChartViewportErrorV1::InvalidState)?;
    if total == 0 {
        return price_chart_viewport_initial(0);
    }
    if range == PriceChartViewportRangeV1::All {
        return price_chart_viewport_create(total, total);
    }
    let latest_day =
        candle_end_days[total as usize - 1].ok_or(PriceChartViewportErrorV1::CandleNull)?;
    if latest_day < 0 {
        return Err(PriceChartViewportErrorV1::CandleDayNegative);
    }
    let cutoff = (latest_day - range.days() + 1).max(0);
    let mut start = 0_usize;
    while start < candle_end_days.len() {
        let end_day = candle_end_days[start].ok_or(PriceChartViewportErrorV1::CandleNull)?;
        if end_day >= cutoff {
            break;
        }
        start += 1;
    }
    let visible = i32::try_from(candle_end_days.len() - start)
        .unwrap_or(i32::MAX)
        .max(1);
    price_chart_viewport_create(total, visible)
}

/// 创建自动价格轴状态。
#[must_use]
pub fn price_chart_price_viewport_initial() -> PriceChartPriceViewportV1 {
    PriceChartPriceViewportV1::new(1.0, 0.0)
}

/// 从双精度分量重建并规范化价格轴状态。
#[must_use]
pub fn price_chart_price_viewport_from_state(
    zoom: f64,
    center_offset_ratio: f64,
) -> PriceChartPriceViewportV1 {
    PriceChartPriceViewportV1::new(zoom, center_offset_ratio)
}

/// 围绕 f32 纵向锚点缩放价格轴。
#[allow(clippy::arithmetic_side_effects)] // 双精度运算按规范顺序执行，输入价格范围由规范化函数约束。
pub fn price_chart_price_viewport_zoom_at(
    viewport: PriceChartPriceViewportV1,
    anchor_ratio: f32,
    zoom_in: bool,
    base_minimum: i64,
    base_maximum: i64,
) -> PriceChartPriceViewportV1 {
    let base = normalize_price_range(base_minimum, base_maximum);
    let current = price_chart_price_viewport_apply(viewport, base_minimum, base_maximum);
    let anchor = java_clamp_f32(0.0_f32, 1.0_f32, anchor_ratio);
    let next_zoom = if zoom_in {
        java_min_f64(
            PRICE_CHART_PRICE_VIEWPORT_MAX_ZOOM,
            viewport.zoom * PRICE_ZOOM_STEP,
        )
    } else {
        java_max_f64(
            PRICE_CHART_PRICE_VIEWPORT_MIN_ZOOM,
            viewport.zoom / PRICE_ZOOM_STEP,
        )
    };
    if (next_zoom - viewport.zoom).abs() < 1.0e-9 {
        return viewport;
    }
    let anchor_double = f64::from(anchor);
    let anchor_price = current.minimum as f64 + current.span as f64 * anchor_double;
    let next_span = base.span as f64 / next_zoom;
    let next_center = anchor_price + (0.5 - anchor_double) * next_span;
    let base_center = base.min as f64 + base.span as f64 * 0.5;
    PriceChartPriceViewportV1::new(next_zoom, (next_center - base_center) / base.span as f64)
}

/// 应用价格轴缩放与中心偏移。
#[allow(clippy::arithmetic_side_effects)] // 价格域上限与 Math.round 语义固定，钳制后不会超出 i64 合法范围。
pub fn price_chart_price_viewport_apply(
    viewport: PriceChartPriceViewportV1,
    base_minimum: i64,
    base_maximum: i64,
) -> PriceChartPriceRangeV1 {
    let base = normalize_price_range(base_minimum, base_maximum);
    let target_span = base.span as f64 / viewport.zoom;
    let base_center = base.min as f64 + base.span as f64 * 0.5;
    let center = base_center + viewport.center_offset_ratio * base.span as f64;
    let requested_minimum = center - target_span * 0.5;
    let requested_maximum = requested_minimum + target_span;
    let mut minimum = java_round_f64_to_i64(requested_minimum).clamp(1, MAX_PRICE_RAW - 1);
    let mut maximum = java_round_f64_to_i64(requested_maximum)
        .min(MAX_PRICE_RAW)
        .max(minimum + 1);
    if maximum - minimum < 1 {
        maximum = (minimum + 1).min(MAX_PRICE_RAW);
        minimum = (maximum - 1).max(1);
    }
    PriceChartPriceRangeV1 {
        minimum,
        maximum,
        span: maximum - minimum,
    }
}

impl PriceChartPriceViewportV1 {
    fn new(zoom: f64, center_offset_ratio: f64) -> Self {
        let zoom = java_clamp_f64(
            PRICE_CHART_PRICE_VIEWPORT_MIN_ZOOM,
            PRICE_CHART_PRICE_VIEWPORT_MAX_ZOOM,
            zoom,
        );
        let center_offset_ratio = java_clamp_f64(
            -MAX_CENTER_OFFSET_RATIO,
            MAX_CENTER_OFFSET_RATIO,
            center_offset_ratio,
        );
        let automatic = (zoom - 1.0).abs() < 1.0e-9 && center_offset_ratio.abs() < 1.0e-9;
        Self {
            zoom,
            center_offset_ratio,
            automatic,
        }
    }
}

#[derive(Clone, Copy)]
struct ViewportCore {
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
    visible_count: i32,
}

impl ViewportCore {
    fn follows_latest(self) -> bool {
        self.end_exclusive == self.total_points
    }

    fn start_index(self) -> i32 {
        self.end_exclusive.saturating_sub(self.visible_count)
    }

    fn visible_count(self) -> i32 {
        self.visible_count
    }

    fn into_view(self) -> PriceChartViewportV1 {
        canonical_viewport(
            self.total_points,
            self.configured_visible_points,
            self.end_exclusive,
        )
    }
}

fn canonical_viewport(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
) -> PriceChartViewportV1 {
    let visible_point_count = configured_visible_points.min(total_points);
    let start_index = end_exclusive.saturating_sub(visible_point_count);
    let at_latest = end_exclusive == total_points;
    PriceChartViewportV1 {
        total_points,
        configured_visible_points,
        visible_point_count,
        start_index,
        end_exclusive,
        at_latest,
        can_pan_older: start_index > 0,
        can_pan_newer: end_exclusive < total_points,
        can_zoom_in: visible_point_count > PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS,
        can_zoom_out: visible_point_count < total_points,
    }
}

fn validate_viewport_core(
    total_points: i32,
    configured_visible_points: i32,
    end_exclusive: i32,
) -> Result<ViewportCore, PriceChartViewportErrorV1> {
    if total_points < 0
        || configured_visible_points < 0
        || end_exclusive < 0
        || end_exclusive > total_points
    {
        return Err(PriceChartViewportErrorV1::InvalidState);
    }
    let visible_count = configured_visible_points.min(total_points);
    if end_exclusive < visible_count {
        return Err(PriceChartViewportErrorV1::InvalidState);
    }
    Ok(ViewportCore {
        total_points,
        configured_visible_points,
        end_exclusive,
        visible_count,
    })
}

fn require_non_negative(
    value: i32,
    error: PriceChartViewportErrorV1,
) -> Result<(), PriceChartViewportErrorV1> {
    if value < 0 {
        Err(error)
    } else {
        Ok(())
    }
}

#[allow(clippy::arithmetic_side_effects)] // 锚点与可见数经钳制，f32 运算逐步保留 Java Math.round(float) 的舍入顺序。
fn with_visible_points(core: ViewportCore, requested: i32, anchor: f32) -> PriceChartViewportV1 {
    let clamped = clamp_visible(core.total_points, requested);
    if clamped == core.configured_visible_points {
        return core.into_view();
    }
    let current_start = core.start_index();
    let current_start_f = current_start as f32;
    let current_span = core.visible_count.saturating_sub(1).max(0) as f32;
    let anchor_index = current_start_f + current_span * anchor;
    let next_span = clamped.saturating_sub(1).max(0) as f32;
    let rounded = java_round_f32_to_i32(anchor_index - next_span * anchor);
    let max_start = core.total_points - clamped;
    let next_start = rounded.max(0).min(max_start);
    let mut next_end = next_start + clamped;
    if core.follows_latest() && anchor >= 0.95_f32 {
        next_end = core.total_points;
    }
    canonical_viewport(core.total_points, clamped, next_end)
}

fn clamp_visible(total_points: i32, requested: i32) -> i32 {
    if total_points == 0 {
        return 0;
    }
    let minimum = PRICE_CHART_VIEWPORT_MIN_VISIBLE_POINTS.min(total_points);
    requested.max(minimum).min(total_points)
}

#[allow(clippy::arithmetic_side_effects)] // 最小值钳制在 [1, MAX-1]，max/min 加一与差值均保持正范围。
fn normalize_price_range(minimum: i64, maximum: i64) -> PriceRangeCore {
    let checked_minimum = java_max_i64(1, java_min_i64(MAX_PRICE_RAW - 1, minimum));
    let checked_maximum = java_max_i64(checked_minimum + 1, java_min_i64(MAX_PRICE_RAW, maximum));
    PriceRangeCore {
        min: checked_minimum,
        span: checked_maximum - checked_minimum,
    }
}

#[derive(Clone, Copy)]
struct PriceRangeCore {
    min: i64,
    span: i64,
}

fn java_min_i64(left: i64, right: i64) -> i64 {
    if left < right {
        left
    } else {
        right
    }
}

fn java_max_i64(left: i64, right: i64) -> i64 {
    if left > right {
        left
    } else {
        right
    }
}

fn java_min_f64(left: f64, right: f64) -> f64 {
    if left.is_nan() || right.is_nan() {
        f64::NAN
    } else if left < right {
        left
    } else {
        right
    }
}

fn java_max_f64(left: f64, right: f64) -> f64 {
    if left.is_nan() || right.is_nan() {
        f64::NAN
    } else if left > right {
        left
    } else {
        right
    }
}

fn java_clamp_f64(minimum: f64, maximum: f64, value: f64) -> f64 {
    java_max_f64(minimum, java_min_f64(maximum, value))
}

fn java_min_f32(left: f32, right: f32) -> f32 {
    if left.is_nan() || right.is_nan() {
        f32::NAN
    } else if left < right {
        left
    } else {
        right
    }
}

fn java_max_f32(left: f32, right: f32) -> f32 {
    if left.is_nan() || right.is_nan() {
        f32::NAN
    } else if left > right {
        left
    } else {
        right
    }
}

fn java_clamp_f32(minimum: f32, maximum: f32, value: f32) -> f32 {
    java_max_f32(minimum, java_min_f32(maximum, value))
}

fn java_round_f64_to_i64(value: f64) -> i64 {
    if value.is_nan() {
        return 0;
    }
    if value >= i64::MAX as f64 {
        return i64::MAX;
    }
    if value <= i64::MIN as f64 {
        return i64::MIN;
    }
    (value + 0.5).floor() as i64
}

fn java_round_f32_to_i32(value: f32) -> i32 {
    if value.is_nan() {
        return 0;
    }
    if value >= i32::MAX as f32 {
        return i32::MAX;
    }
    if value <= i32::MIN as f32 {
        return i32::MIN;
    }
    (value + 0.5_f32).floor() as i32
}

#[cfg(test)]
mod tests {
    use super::{
        price_chart_price_viewport_apply, price_chart_price_viewport_initial,
        price_chart_price_viewport_zoom_at, price_chart_viewport_create,
        price_chart_viewport_follow_latest, price_chart_viewport_initial,
        price_chart_viewport_pan_newer, price_chart_viewport_pan_older,
        price_chart_viewport_preset, price_chart_viewport_with_total_points,
        price_chart_viewport_zoom_at, price_chart_viewport_zoom_in, price_chart_viewport_zoom_out,
        PriceChartViewportErrorV1, PriceChartViewportRangeV1, PriceChartViewportV1,
    };

    /// 测试断言显式列出全部视口期望值，失败时能直接定位被破坏的字段。
    #[allow(clippy::too_many_arguments)]
    fn assert_viewport(
        view: PriceChartViewportV1,
        total: i32,
        configured: i32,
        count: i32,
        start: i32,
        end: i32,
        latest: bool,
        pan_older: bool,
        pan_newer: bool,
        zoom_in: bool,
        zoom_out: bool,
    ) {
        assert_eq!(
            (
                view.total_points,
                view.configured_visible_points,
                view.visible_point_count,
                view.start_index,
                view.end_exclusive,
                view.at_latest,
                view.can_pan_older,
                view.can_pan_newer,
                view.can_zoom_in,
                view.can_zoom_out,
            ),
            (
                total, configured, count, start, end, latest, pan_older, pan_newer, zoom_in,
                zoom_out
            )
        );
    }

    #[test]
    fn viewport_frozen_states_match_rounding_and_follow_contract() {
        assert_viewport(
            price_chart_viewport_initial(12).expect("initial"),
            12,
            120,
            12,
            0,
            12,
            true,
            false,
            false,
            false,
            false,
        );
        let base = price_chart_viewport_create(120, 40).expect("create");
        assert_viewport(base, 120, 40, 40, 80, 120, true, true, false, true, true);
        assert_viewport(
            price_chart_viewport_zoom_at(120, 40, 120, 0.25_f32, true).expect("zoom anchor"),
            120,
            36,
            36,
            81,
            117,
            false,
            true,
            true,
            true,
            true,
        );
        assert_viewport(
            price_chart_viewport_zoom_at(120, 40, 120, 1.0_f32, true).expect("zoom right"),
            120,
            36,
            36,
            84,
            120,
            true,
            true,
            false,
            true,
            true,
        );
        assert_viewport(
            price_chart_viewport_pan_older(120, 40, 120, 500).expect("pan older"),
            120,
            40,
            40,
            0,
            40,
            false,
            false,
            true,
            true,
            true,
        );
        assert_viewport(
            price_chart_viewport_pan_newer(120, 40, 40, 500).expect("pan newer"),
            120,
            40,
            40,
            80,
            120,
            true,
            true,
            false,
            true,
            true,
        );
    }

    #[test]
    fn viewport_append_follow_shorten_and_zoom_limits_match_vectors() {
        let historical = price_chart_viewport_pan_older(60, 20, 60, 10).expect("historical");
        let appended = price_chart_viewport_with_total_points(60, 20, 50, 61).expect("append");
        assert_viewport(appended, 61, 20, 20, 30, 50, false, true, true, false, true);
        let followed = price_chart_viewport_follow_latest(61, 20, 50).expect("follow");
        assert_viewport(followed, 61, 20, 20, 41, 61, true, true, false, false, true);
        assert_eq!(historical.end_exclusive, 50);
        let shortened = price_chart_viewport_with_total_points(120, 40, 100, 50).expect("shorten");
        assert_viewport(shortened, 50, 40, 40, 10, 50, true, true, false, true, true);

        let mut zoomed_in = price_chart_viewport_create(120, 16).expect("create");
        while zoomed_in.can_zoom_in {
            zoomed_in = price_chart_viewport_zoom_in(120, zoomed_in.configured_visible_points, 120)
                .expect("zoom in");
        }
        assert_eq!(zoomed_in.visible_point_count, 20);
        let mut zoomed_out = zoomed_in;
        while zoomed_out.can_zoom_out {
            zoomed_out =
                price_chart_viewport_zoom_out(120, zoomed_out.configured_visible_points, 120)
                    .expect("zoom out");
        }
        assert_eq!(zoomed_out.visible_point_count, 120);
        assert_eq!(zoomed_out.start_index, 0);
        assert_eq!(
            price_chart_viewport_zoom_at(120, 40, 120, f32::NAN, true),
            Err(PriceChartViewportErrorV1::AnchorNotFinite)
        );
    }

    #[test]
    fn viewport_presets_only_change_visible_range() {
        let daily: Vec<Option<i64>> = (7200..7600).map(Some).collect();
        assert_eq!(
            price_chart_viewport_preset(&daily, PriceChartViewportRangeV1::OneMonth)
                .expect("month")
                .visible_point_count,
            30
        );
        assert_eq!(
            price_chart_viewport_preset(&daily, PriceChartViewportRangeV1::ThreeMonths)
                .expect("quarter")
                .visible_point_count,
            90
        );
        assert_eq!(
            price_chart_viewport_preset(&daily, PriceChartViewportRangeV1::OneYear)
                .expect("year")
                .visible_point_count,
            360
        );
        assert_eq!(
            price_chart_viewport_preset(&daily, PriceChartViewportRangeV1::All)
                .expect("all")
                .visible_point_count,
            400
        );

        let weekly_days: Vec<Option<i64>> = (0..58).map(|index| Some(7200 + index * 7)).collect();
        let one_month =
            price_chart_viewport_preset(&weekly_days, PriceChartViewportRangeV1::OneMonth)
                .expect("weekly month");
        assert_eq!(one_month.total_points, 58);
        assert_eq!(one_month.visible_point_count, 20);
        assert_eq!(one_month.end_exclusive, 58);
        let empty =
            price_chart_viewport_preset(&[], PriceChartViewportRangeV1::All).expect("empty");
        assert_eq!(empty.total_points, 0);
        assert_eq!(empty.visible_point_count, 0);
        let short_history = price_chart_viewport_preset(
            &[Some(0), Some(1), Some(2)],
            PriceChartViewportRangeV1::OneMonth,
        )
        .expect("short history month");
        assert_eq!(short_history.visible_point_count, 3);
        assert_eq!(
            price_chart_viewport_preset(&[Some(10), Some(-1)], PriceChartViewportRangeV1::OneMonth),
            Err(PriceChartViewportErrorV1::CandleDayNegative)
        );
    }

    #[test]
    fn price_viewport_bits_and_ranges_match_frozen_vectors() {
        let initial = price_chart_price_viewport_initial();
        assert_eq!(initial.zoom.to_bits(), 4_607_182_418_800_017_408);
        assert_eq!(initial.center_offset_ratio.to_bits(), 0);
        assert!(initial.automatic);
        let initial_range = price_chart_price_viewport_apply(initial, 10_000, 20_000);
        assert_eq!(
            (
                initial_range.minimum,
                initial_range.maximum,
                initial_range.span
            ),
            (10_000, 20_000, 10_000)
        );

        let zoomed = price_chart_price_viewport_zoom_at(initial, 0.25_f32, true, 10_000, 20_000);
        assert_eq!(zoomed.zoom.to_bits(), 4_607_857_958_744_122_982);
        assert_eq!(
            zoomed.center_offset_ratio.to_bits() as i64,
            -4_638_511_807_512_159_977
        );
        assert!(!zoomed.automatic);
        let zoomed_range = price_chart_price_viewport_apply(zoomed, 10_000, 20_000);
        assert_eq!(
            (
                zoomed_range.minimum,
                zoomed_range.maximum,
                zoomed_range.span
            ),
            (10_326, 19_022, 8_696)
        );
        let twice = price_chart_price_viewport_zoom_at(zoomed, 0.25_f32, true, 10_000, 20_000);
        assert_eq!(twice.zoom.to_bits(), 4_608_634_829_679_844_392);
        assert_eq!(
            twice.center_offset_ratio.to_bits() as i64,
            -4_634_425_365_506_228_355
        );
        let twice_range = price_chart_price_viewport_apply(twice, 10_000, 20_000);
        assert_eq!(
            (twice_range.minimum, twice_range.maximum, twice_range.span),
            (10_610, 18_171, 7_561)
        );

        let mut extreme = initial;
        for _ in 0..40 {
            extreme = price_chart_price_viewport_zoom_at(extreme, 0.0_f32, true, 1, 2);
        }
        assert_eq!(extreme.zoom.to_bits(), 4_620_693_217_682_128_896);
        assert_eq!(
            extreme.center_offset_ratio.to_bits() as i64,
            -4_621_819_117_588_971_520
        );
        let extreme_range = price_chart_price_viewport_apply(extreme, 1, 2);
        assert_eq!(
            (
                extreme_range.minimum,
                extreme_range.maximum,
                extreme_range.span
            ),
            (1, 2, 1)
        );
        for _ in 0..40 {
            extreme = price_chart_price_viewport_zoom_at(extreme, 1.0_f32, false, 1, 2);
        }
        assert_eq!(extreme.zoom.to_bits(), 4_602_678_819_172_646_912);
        assert_eq!(
            extreme.center_offset_ratio.to_bits(),
            4_615_063_718_147_915_776
        );
        let extreme_range = price_chart_price_viewport_apply(extreme, 1, 2);
        assert_eq!(
            (
                extreme_range.minimum,
                extreme_range.maximum,
                extreme_range.span
            ),
            (4, 6, 2)
        );
    }
}
