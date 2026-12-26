//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_price_chart_projections.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI136 入口，严格解析图表投影、时间/价格视口、覆盖层、事件标记与渲染序列请求，
//!   调用 `sxb-application` 纯值算法并返回闭合 camelCase 结果。
//!
//! 边界与不变量：
//!   只接受 handle 0，不读取或修改 live handle、游戏 API、文件或持久化状态。字段使用严格
//!   camelCase；顶层与嵌套可空字段允许显式 `null` 但禁止缺字段，未知/重复字段和非法类型拒绝。
//!
//! 失败语义：
//!   协议或领域失败返回 `INVALID_INPUT`、稳定诊断码与 `result=null`，不返回半截集合或 DTO。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    build_price_chart_render_series, build_visible_price_chart_render_series,
    price_chart_price_viewport_apply, price_chart_price_viewport_from_state,
    price_chart_price_viewport_initial, price_chart_price_viewport_zoom_at,
    price_chart_viewport_create, price_chart_viewport_follow_latest, price_chart_viewport_initial,
    price_chart_viewport_pan_newer, price_chart_viewport_pan_older, price_chart_viewport_preset,
    price_chart_viewport_reset, price_chart_viewport_with_total_points,
    price_chart_viewport_zoom_at, price_chart_viewport_zoom_in, price_chart_viewport_zoom_out,
    project_price_chart_event_markers, project_price_chart_overlays, project_price_chart_series,
    PriceChartEventMarkerCandleV1, PriceChartEventMarkerInputV1, PriceChartExtremumV1,
    PriceChartIndicatorV1, PriceChartKdjSeriesV1, PriceChartMacdSeriesV1, PriceChartOverlayInputV1,
    PriceChartOverlayKindV1, PriceChartPeriodV1, PriceChartPriceViewportV1,
    PriceChartRenderCandleV1, PriceChartRenderSeriesV1, PriceChartSampleV1,
    PriceChartViewportRangeV1, PriceChartViewportV1,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-SERIALIZE";
const SAMPLES_NULL_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-SAMPLES-NULL";
const EXTREMES_NULL_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-EXTREMES-NULL";
const PERIOD_NULL_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-PERIOD-NULL";
const PRESET_CANDLES_NULL_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLES-NULL";
const PRESET_RANGE_NULL_DIAGNOSTIC: &str = "SXB-PRICE-CHART-PROJECTION-PRESET-RANGE-NULL";

#[derive(Clone, Copy, Debug)]
struct PresentNullable<T>(Option<T>);

fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

#[derive(Debug, Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    ProjectedSeries {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        samples: Option<PresentNullable<Vec<Option<SampleRequest>>>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        extremes: Option<PresentNullable<Vec<Option<ExtremumRequest>>>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        period: Option<PresentNullable<String>>,
        maximum_points: i32,
    },
    ViewportInitial {
        total_points: i32,
    },
    ViewportCreate {
        total_points: i32,
        preferred_visible_points: i32,
    },
    ViewportWithTotalPoints {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
        next_total_points: i32,
    },
    ViewportPanOlder {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
        points: i32,
    },
    ViewportPanNewer {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
        points: i32,
    },
    ViewportZoomIn {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
    },
    ViewportZoomOut {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
    },
    ViewportZoomAt {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
        anchor_ratio_bits: i32,
        zoom_in: bool,
    },
    ViewportFollowLatest {
        total_points: i32,
        configured_visible_points: i32,
        end_exclusive: i32,
    },
    ViewportReset {
        total_points: i32,
    },
    ViewportPreset {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        candle_end_days: Option<PresentNullable<Vec<Option<i64>>>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        range: Option<PresentNullable<String>>,
    },
    PriceViewportInitial,
    PriceViewportZoomAt {
        zoom_bits: i64,
        center_offset_bits: i64,
        anchor_ratio_bits: i32,
        zoom_in: bool,
        base_minimum: i64,
        base_maximum: i64,
    },
    PriceViewportApply {
        zoom_bits: i64,
        center_offset_bits: i64,
        base_minimum: i64,
        base_maximum: i64,
    },
    OverlayProjection {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        instrument_id: Option<PresentNullable<String>>,
        current_day_id: i64,
        current_tick: i64,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        inputs: Option<PresentNullable<Vec<Option<OverlayInputRequest>>>>,
    },
    EventMarkerProjection {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        candles: Option<PresentNullable<Vec<Option<MarkerCandleRequest>>>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        inputs: Option<PresentNullable<Vec<Option<MarkerInputRequest>>>>,
    },
    RenderSeriesBuild {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        candles: Option<PresentNullable<Vec<Option<RenderCandleRequest>>>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        indicator: Option<PresentNullable<String>>,
    },
    RenderSeriesBuildVisible {
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        candles: Option<PresentNullable<Vec<Option<RenderCandleRequest>>>>,
        start_inclusive: i32,
        end_exclusive: i32,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        indicator: Option<PresentNullable<String>>,
    },
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SampleRequest {
    day_id: i64,
    tick: i64,
    price_raw: i64,
    market_activity_volume_units: i64,
    #[serde(default)]
    session_open_raw: Option<i64>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ExtremumRequest {
    day_id: i64,
    tick: i64,
    price_raw: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OverlayInputRequest {
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    instrument_id: Option<PresentNullable<String>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    kind: Option<PresentNullable<String>>,
    price_raw: i64,
    day_id: i64,
    tick: i64,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    source_id: Option<PresentNullable<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarkerCandleRequest {
    start_day_id: i64,
    end_day_id: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarkerInputRequest {
    source_day: i64,
    pressure_delta_bps: i64,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    source_id: Option<PresentNullable<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RenderCandleRequest {
    low: i64,
    high: i64,
    close: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    operation: Option<&'static str>,
    diagnostic_code: Option<&'static str>,
    result: Option<ResultView>,
}

impl Response {
    fn invalid(operation: Option<&'static str>, diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            operation,
            diagnostic_code: Some(diagnostic_code),
            result: None,
        }
    }

    fn calculated(operation: &'static str, result: ResultView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            operation: Some(operation),
            diagnostic_code: None,
            result: Some(result),
        }
    }
}

#[derive(Serialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase"
)]
#[allow(clippy::large_enum_variant)] // 单次响应只构造一个变体，渲染序列字段集中保留以维持闭包协议形状。
enum ResultView {
    ProjectedSeries {
        candles: Vec<CandleView>,
    },
    Viewport {
        total_points: i32,
        configured_visible_points: i32,
        visible_point_count: i32,
        start_index: i32,
        end_exclusive: i32,
        at_latest: bool,
        can_pan_older: bool,
        can_pan_newer: bool,
        can_zoom_in: bool,
        can_zoom_out: bool,
    },
    PriceViewport {
        zoom_bits: i64,
        center_offset_bits: i64,
        automatic: bool,
    },
    PriceRange {
        minimum: i64,
        maximum: i64,
        span: i64,
    },
    OverlayProjection {
        overlays: Vec<OverlayView>,
    },
    EventMarkers {
        markers: Vec<MarkerView>,
    },
    RenderSeries {
        closes: Vec<i64>,
        moving_average5: Vec<Option<i64>>,
        moving_average10: Vec<Option<i64>>,
        moving_average20: Vec<Option<i64>>,
        macd: Option<MacdView>,
        kdj: Option<KdjView>,
        minimum_raw: i64,
        maximum_raw: i64,
        render_minimum_raw: i64,
        render_maximum_raw: i64,
        price_span_raw: i64,
    },
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CandleView {
    start_day_id: i64,
    start_tick: i64,
    end_day_id: i64,
    end_tick: i64,
    open: i64,
    high: i64,
    low: i64,
    close: i64,
    volume_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OverlayView {
    kind: &'static str,
    price_raw: i64,
    day_id: i64,
    tick: i64,
    source_id: String,
    age_ticks: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MarkerView {
    candle_index: i32,
    source_day: i64,
    count: i32,
    net_pressure_bps: i64,
    source_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MacdView {
    dif: Vec<Option<i64>>,
    dea: Vec<Option<i64>>,
    histogram: Vec<Option<i64>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct KdjView {
    k: Vec<Option<i64>>,
    d: Vec<Option<i64>>,
    j: Vec<Option<i64>>,
}

/// 执行一次无状态图表投影请求并返回 typed 结果。
fn calculate_typed(request: Request) -> Response {
    let finish = |operation: &'static str, result: Result<ResultView, &'static str>| match result {
        Ok(result) => Response::calculated(operation, result),
        Err(diagnostic) => Response::invalid(Some(operation), diagnostic),
    };
    match request {
        Request::ProjectedSeries {
            samples,
            extremes,
            period,
            maximum_points,
        } => finish(
            "PROJECTED_SERIES",
            projected_series_response(samples, extremes, period, maximum_points),
        ),
        Request::ViewportInitial { total_points } => finish(
            "VIEWPORT_INITIAL",
            price_chart_viewport_initial(total_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportCreate {
            total_points,
            preferred_visible_points,
        } => finish(
            "VIEWPORT_CREATE",
            price_chart_viewport_create(total_points, preferred_visible_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportWithTotalPoints {
            total_points,
            configured_visible_points,
            end_exclusive,
            next_total_points,
        } => finish(
            "VIEWPORT_WITH_TOTAL_POINTS",
            price_chart_viewport_with_total_points(
                total_points,
                configured_visible_points,
                end_exclusive,
                next_total_points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPanOlder {
            total_points,
            configured_visible_points,
            end_exclusive,
            points,
        } => finish(
            "VIEWPORT_PAN_OLDER",
            price_chart_viewport_pan_older(
                total_points,
                configured_visible_points,
                end_exclusive,
                points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPanNewer {
            total_points,
            configured_visible_points,
            end_exclusive,
            points,
        } => finish(
            "VIEWPORT_PAN_NEWER",
            price_chart_viewport_pan_newer(
                total_points,
                configured_visible_points,
                end_exclusive,
                points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomIn {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_ZOOM_IN",
            price_chart_viewport_zoom_in(total_points, configured_visible_points, end_exclusive)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomOut {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_ZOOM_OUT",
            price_chart_viewport_zoom_out(total_points, configured_visible_points, end_exclusive)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomAt {
            total_points,
            configured_visible_points,
            end_exclusive,
            anchor_ratio_bits,
            zoom_in,
        } => finish(
            "VIEWPORT_ZOOM_AT",
            price_chart_viewport_zoom_at(
                total_points,
                configured_visible_points,
                end_exclusive,
                f32::from_bits(anchor_ratio_bits as u32),
                zoom_in,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportFollowLatest {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_FOLLOW_LATEST",
            price_chart_viewport_follow_latest(
                total_points,
                configured_visible_points,
                end_exclusive,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportReset { total_points } => finish(
            "VIEWPORT_RESET",
            price_chart_viewport_reset(total_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPreset {
            candle_end_days,
            range,
        } => finish(
            "VIEWPORT_PRESET",
            viewport_preset_response(candle_end_days, range),
        ),
        Request::PriceViewportInitial => finish(
            "PRICE_VIEWPORT_INITIAL",
            Ok(price_viewport_view(price_chart_price_viewport_initial())),
        ),
        Request::PriceViewportZoomAt {
            zoom_bits,
            center_offset_bits,
            anchor_ratio_bits,
            zoom_in,
            base_minimum,
            base_maximum,
        } => {
            let viewport = price_viewport_from_bits(zoom_bits, center_offset_bits);
            let result = price_chart_price_viewport_zoom_at(
                viewport,
                f32::from_bits(anchor_ratio_bits as u32),
                zoom_in,
                base_minimum,
                base_maximum,
            );
            finish("PRICE_VIEWPORT_ZOOM_AT", Ok(price_viewport_view(result)))
        }
        Request::PriceViewportApply {
            zoom_bits,
            center_offset_bits,
            base_minimum,
            base_maximum,
        } => {
            let viewport = price_viewport_from_bits(zoom_bits, center_offset_bits);
            let range = price_chart_price_viewport_apply(viewport, base_minimum, base_maximum);
            finish(
                "PRICE_VIEWPORT_APPLY",
                Ok(ResultView::PriceRange {
                    minimum: range.minimum,
                    maximum: range.maximum,
                    span: range.span,
                }),
            )
        }
        Request::OverlayProjection {
            instrument_id,
            current_day_id,
            current_tick,
            inputs,
        } => finish(
            "OVERLAY_PROJECTION",
            overlay_projection_response(instrument_id, current_day_id, current_tick, inputs),
        ),
        Request::EventMarkerProjection { candles, inputs } => finish(
            "EVENT_MARKER_PROJECTION",
            event_marker_response(candles, inputs),
        ),
        Request::RenderSeriesBuild { candles, indicator } => finish(
            "RENDER_SERIES_BUILD",
            render_series_build_response(candles, indicator),
        ),
        Request::RenderSeriesBuildVisible {
            candles,
            start_inclusive,
            end_exclusive,
            indicator,
        } => finish(
            "RENDER_SERIES_BUILD_VISIBLE",
            render_series_visible_response(candles, start_inclusive, end_exclusive, indicator),
        ),
    }
}

#[cfg(test)]
pub(crate) fn calculate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(None, CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(None, REQUEST_DIAGNOSTIC)),
    };
    match request {
        Request::ProjectedSeries {
            samples,
            extremes,
            period,
            maximum_points,
        } => finish(
            "PROJECTED_SERIES",
            projected_series_response(samples, extremes, period, maximum_points),
        ),
        Request::ViewportInitial { total_points } => finish(
            "VIEWPORT_INITIAL",
            price_chart_viewport_initial(total_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportCreate {
            total_points,
            preferred_visible_points,
        } => finish(
            "VIEWPORT_CREATE",
            price_chart_viewport_create(total_points, preferred_visible_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportWithTotalPoints {
            total_points,
            configured_visible_points,
            end_exclusive,
            next_total_points,
        } => finish(
            "VIEWPORT_WITH_TOTAL_POINTS",
            price_chart_viewport_with_total_points(
                total_points,
                configured_visible_points,
                end_exclusive,
                next_total_points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPanOlder {
            total_points,
            configured_visible_points,
            end_exclusive,
            points,
        } => finish(
            "VIEWPORT_PAN_OLDER",
            price_chart_viewport_pan_older(
                total_points,
                configured_visible_points,
                end_exclusive,
                points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPanNewer {
            total_points,
            configured_visible_points,
            end_exclusive,
            points,
        } => finish(
            "VIEWPORT_PAN_NEWER",
            price_chart_viewport_pan_newer(
                total_points,
                configured_visible_points,
                end_exclusive,
                points,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomIn {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_ZOOM_IN",
            price_chart_viewport_zoom_in(total_points, configured_visible_points, end_exclusive)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomOut {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_ZOOM_OUT",
            price_chart_viewport_zoom_out(total_points, configured_visible_points, end_exclusive)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportZoomAt {
            total_points,
            configured_visible_points,
            end_exclusive,
            anchor_ratio_bits,
            zoom_in,
        } => finish(
            "VIEWPORT_ZOOM_AT",
            price_chart_viewport_zoom_at(
                total_points,
                configured_visible_points,
                end_exclusive,
                f32::from_bits(anchor_ratio_bits as u32),
                zoom_in,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportFollowLatest {
            total_points,
            configured_visible_points,
            end_exclusive,
        } => finish(
            "VIEWPORT_FOLLOW_LATEST",
            price_chart_viewport_follow_latest(
                total_points,
                configured_visible_points,
                end_exclusive,
            )
            .map(viewport_view)
            .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportReset { total_points } => finish(
            "VIEWPORT_RESET",
            price_chart_viewport_reset(total_points)
                .map(viewport_view)
                .map_err(|error| error.diagnostic_code()),
        ),
        Request::ViewportPreset {
            candle_end_days,
            range,
        } => finish(
            "VIEWPORT_PRESET",
            viewport_preset_response(candle_end_days, range),
        ),
        Request::PriceViewportInitial => finish(
            "PRICE_VIEWPORT_INITIAL",
            Ok(price_viewport_view(price_chart_price_viewport_initial())),
        ),
        Request::PriceViewportZoomAt {
            zoom_bits,
            center_offset_bits,
            anchor_ratio_bits,
            zoom_in,
            base_minimum,
            base_maximum,
        } => {
            let viewport = price_viewport_from_bits(zoom_bits, center_offset_bits);
            let result = price_chart_price_viewport_zoom_at(
                viewport,
                f32::from_bits(anchor_ratio_bits as u32),
                zoom_in,
                base_minimum,
                base_maximum,
            );
            finish("PRICE_VIEWPORT_ZOOM_AT", Ok(price_viewport_view(result)))
        }
        Request::PriceViewportApply {
            zoom_bits,
            center_offset_bits,
            base_minimum,
            base_maximum,
        } => {
            let viewport = price_viewport_from_bits(zoom_bits, center_offset_bits);
            let range = price_chart_price_viewport_apply(viewport, base_minimum, base_maximum);
            finish(
                "PRICE_VIEWPORT_APPLY",
                Ok(ResultView::PriceRange {
                    minimum: range.minimum,
                    maximum: range.maximum,
                    span: range.span,
                }),
            )
        }
        Request::OverlayProjection {
            instrument_id,
            current_day_id,
            current_tick,
            inputs,
        } => finish(
            "OVERLAY_PROJECTION",
            overlay_projection_response(instrument_id, current_day_id, current_tick, inputs),
        ),
        Request::EventMarkerProjection { candles, inputs } => finish(
            "EVENT_MARKER_PROJECTION",
            event_marker_response(candles, inputs),
        ),
        Request::RenderSeriesBuild { candles, indicator } => finish(
            "RENDER_SERIES_BUILD",
            render_series_build_response(candles, indicator),
        ),
        Request::RenderSeriesBuildVisible {
            candles,
            start_inclusive,
            end_exclusive,
            indicator,
        } => finish(
            "RENDER_SERIES_BUILD_VISIBLE",
            render_series_visible_response(candles, start_inclusive, end_exclusive, indicator),
        ),
    }
}

#[cfg(test)]
fn finish(operation: &'static str, result: Result<ResultView, &'static str>) -> String {
    serialize(match result {
        Ok(result) => Response::calculated(operation, result),
        Err(diagnostic) => Response::invalid(Some(operation), diagnostic),
    })
}

fn projected_series_response(
    samples: Option<PresentNullable<Vec<Option<SampleRequest>>>>,
    extremes: Option<PresentNullable<Vec<Option<ExtremumRequest>>>>,
    period: Option<PresentNullable<String>>,
    maximum_points: i32,
) -> Result<ResultView, &'static str> {
    let samples = require_present(samples)?
        .ok_or(SAMPLES_NULL_DIAGNOSTIC)?
        .into_iter()
        .map(|sample| {
            sample.map(|sample| PriceChartSampleV1 {
                day_id: sample.day_id,
                tick: sample.tick,
                price_raw: sample.price_raw,
                market_activity_volume_units: sample.market_activity_volume_units,
                session_open_raw: sample.session_open_raw,
            })
        })
        .collect::<Vec<_>>();
    let extremes = require_present(extremes)?
        .ok_or(EXTREMES_NULL_DIAGNOSTIC)?
        .into_iter()
        .map(|extreme| {
            extreme.map(|extreme| PriceChartExtremumV1 {
                day_id: extreme.day_id,
                tick: extreme.tick,
                price_raw: extreme.price_raw,
            })
        })
        .collect::<Vec<_>>();
    let period = require_present(period)?.ok_or(PERIOD_NULL_DIAGNOSTIC)?;
    let period = PriceChartPeriodV1::from_name(&period).ok_or(REQUEST_DIAGNOSTIC)?;
    let candles = project_price_chart_series(&samples, &extremes, period, maximum_points)
        .map_err(|error| error.diagnostic_code())?;
    Ok(ResultView::ProjectedSeries {
        candles: candles
            .into_iter()
            .map(|candle| CandleView {
                start_day_id: candle.start_day_id,
                start_tick: candle.start_tick,
                end_day_id: candle.end_day_id,
                end_tick: candle.end_tick,
                open: candle.open,
                high: candle.high,
                low: candle.low,
                close: candle.close,
                volume_units: candle.volume_units,
            })
            .collect(),
    })
}

fn viewport_preset_response(
    candle_end_days: Option<PresentNullable<Vec<Option<i64>>>>,
    range: Option<PresentNullable<String>>,
) -> Result<ResultView, &'static str> {
    let candle_end_days =
        require_present(candle_end_days)?.ok_or(PRESET_CANDLES_NULL_DIAGNOSTIC)?;
    let range = require_present(range)?.ok_or(PRESET_RANGE_NULL_DIAGNOSTIC)?;
    let range = PriceChartViewportRangeV1::from_name(&range).ok_or(REQUEST_DIAGNOSTIC)?;
    price_chart_viewport_preset(&candle_end_days, range)
        .map(viewport_view)
        .map_err(|error| error.diagnostic_code())
}

fn overlay_projection_response(
    instrument_id: Option<PresentNullable<String>>,
    current_day_id: i64,
    current_tick: i64,
    inputs: Option<PresentNullable<Vec<Option<OverlayInputRequest>>>>,
) -> Result<ResultView, &'static str> {
    let instrument_id = require_present(instrument_id)?;
    let inputs = require_present(inputs)?;
    let normalized_inputs = match inputs {
        None => None,
        Some(inputs) => Some(
            inputs
                .into_iter()
                .map(|input| {
                    input
                        .map(|input| {
                            let kind = match require_present(input.kind)? {
                                None => Ok(None),
                                Some(name) => PriceChartOverlayKindV1::from_name(&name)
                                    .map(Some)
                                    .ok_or(REQUEST_DIAGNOSTIC),
                            }?;
                            Ok::<_, &'static str>(PriceChartOverlayInputV1 {
                                instrument_id: require_present(input.instrument_id)?,
                                kind,
                                price_raw: input.price_raw,
                                day_id: input.day_id,
                                tick: input.tick,
                                source_id: require_present(input.source_id)?,
                            })
                        })
                        .transpose()
                })
                .collect::<Result<Vec<_>, _>>()?,
        ),
    };
    let overlays = project_price_chart_overlays(
        instrument_id.as_deref(),
        current_day_id,
        current_tick,
        normalized_inputs.as_deref(),
    )
    .map_err(|error| error.diagnostic_code())?;
    Ok(ResultView::OverlayProjection {
        overlays: overlays
            .into_iter()
            .map(|overlay| OverlayView {
                kind: overlay.kind.as_str(),
                price_raw: overlay.price_raw,
                day_id: overlay.day_id,
                tick: overlay.tick,
                source_id: overlay.source_id,
                age_ticks: overlay.age_ticks,
            })
            .collect(),
    })
}

fn event_marker_response(
    candles: Option<PresentNullable<Vec<Option<MarkerCandleRequest>>>>,
    inputs: Option<PresentNullable<Vec<Option<MarkerInputRequest>>>>,
) -> Result<ResultView, &'static str> {
    let candles = require_present(candles)?.map(|candles| {
        candles
            .into_iter()
            .map(|candle| {
                candle.map(|candle| PriceChartEventMarkerCandleV1 {
                    start_day_id: candle.start_day_id,
                    end_day_id: candle.end_day_id,
                })
            })
            .collect::<Vec<_>>()
    });
    let inputs = match require_present(inputs)? {
        None => None,
        Some(inputs) => Some(
            inputs
                .into_iter()
                .map(|input| {
                    input
                        .map(|input| {
                            Ok::<_, &'static str>(PriceChartEventMarkerInputV1 {
                                source_day: input.source_day,
                                pressure_delta_bps: input.pressure_delta_bps,
                                source_id: require_present(input.source_id)?,
                            })
                        })
                        .transpose()
                })
                .collect::<Result<Vec<_>, _>>()?,
        ),
    };
    let markers = project_price_chart_event_markers(candles.as_deref(), inputs.as_deref())
        .map_err(|error| error.diagnostic_code())?;
    Ok(ResultView::EventMarkers {
        markers: markers
            .into_iter()
            .map(|marker| MarkerView {
                candle_index: marker.candle_index,
                source_day: marker.source_day,
                count: marker.count,
                net_pressure_bps: marker.net_pressure_bps,
                source_id: marker.source_id,
            })
            .collect(),
    })
}

fn render_series_build_response(
    candles: Option<PresentNullable<Vec<Option<RenderCandleRequest>>>>,
    indicator: Option<PresentNullable<String>>,
) -> Result<ResultView, &'static str> {
    let candles = render_candles(candles)?;
    let indicator = render_indicator(indicator)?;
    build_price_chart_render_series(candles.as_deref(), indicator)
        .map(render_series_view)
        .map_err(|error| error.diagnostic_code())
}

fn render_series_visible_response(
    candles: Option<PresentNullable<Vec<Option<RenderCandleRequest>>>>,
    start_inclusive: i32,
    end_exclusive: i32,
    indicator: Option<PresentNullable<String>>,
) -> Result<ResultView, &'static str> {
    let candles = render_candles(candles)?;
    let indicator = render_indicator(indicator)?;
    build_visible_price_chart_render_series(
        candles.as_deref(),
        start_inclusive,
        end_exclusive,
        indicator,
    )
    .map(render_series_view)
    .map_err(|error| error.diagnostic_code())
}

fn render_candles(
    candles: Option<PresentNullable<Vec<Option<RenderCandleRequest>>>>,
) -> Result<Option<Vec<Option<PriceChartRenderCandleV1>>>, &'static str> {
    Ok(require_present(candles)?.map(|candles| {
        candles
            .into_iter()
            .map(|candle| {
                candle.map(|candle| PriceChartRenderCandleV1 {
                    low: candle.low,
                    high: candle.high,
                    close: candle.close,
                })
            })
            .collect()
    }))
}

fn render_indicator(
    indicator: Option<PresentNullable<String>>,
) -> Result<Option<PriceChartIndicatorV1>, &'static str> {
    match require_present(indicator)? {
        None => Ok(None),
        Some(name) => PriceChartIndicatorV1::from_name(&name)
            .map(Some)
            .ok_or(REQUEST_DIAGNOSTIC),
    }
}

fn require_present<T>(value: Option<PresentNullable<T>>) -> Result<Option<T>, &'static str> {
    value.map(|present| present.0).ok_or(REQUEST_DIAGNOSTIC)
}

fn viewport_view(viewport: PriceChartViewportV1) -> ResultView {
    ResultView::Viewport {
        total_points: viewport.total_points,
        configured_visible_points: viewport.configured_visible_points,
        visible_point_count: viewport.visible_point_count,
        start_index: viewport.start_index,
        end_exclusive: viewport.end_exclusive,
        at_latest: viewport.at_latest,
        can_pan_older: viewport.can_pan_older,
        can_pan_newer: viewport.can_pan_newer,
        can_zoom_in: viewport.can_zoom_in,
        can_zoom_out: viewport.can_zoom_out,
    }
}

fn price_viewport_from_bits(zoom_bits: i64, center_offset_bits: i64) -> PriceChartPriceViewportV1 {
    price_chart_price_viewport_from_state(
        f64::from_bits(zoom_bits as u64),
        f64::from_bits(center_offset_bits as u64),
    )
}

fn price_viewport_view(viewport: PriceChartPriceViewportV1) -> ResultView {
    ResultView::PriceViewport {
        zoom_bits: viewport.zoom.to_bits() as i64,
        center_offset_bits: viewport.center_offset_ratio.to_bits() as i64,
        automatic: viewport.automatic,
    }
}

fn render_series_view(series: PriceChartRenderSeriesV1) -> ResultView {
    ResultView::RenderSeries {
        closes: series.closes,
        moving_average5: series.moving_average5,
        moving_average10: series.moving_average10,
        moving_average20: series.moving_average20,
        macd: series.macd.map(macd_view),
        kdj: series.kdj.map(kdj_view),
        minimum_raw: series.minimum_raw,
        maximum_raw: series.maximum_raw,
        render_minimum_raw: series.render_minimum_raw,
        render_maximum_raw: series.render_maximum_raw,
        price_span_raw: series.price_span_raw,
    }
}

fn macd_view(series: PriceChartMacdSeriesV1) -> MacdView {
    MacdView {
        dif: series.dif,
        dea: series.dea,
        histogram: series.histogram,
    }
}

fn kdj_view(series: PriceChartKdjSeriesV1) -> KdjView {
    KdjView {
        k: series.k,
        d: series.d,
        j: series.j,
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"result\":null}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_price_chart_projections.rs
#[path = "wire_generated/live_runtime_price_chart_projections.rs"]
mod _sxb_wire_generated_live_runtime_price_chart_projections;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_price_chart_projections::*;
// @sxb-wire-bindings-end live_runtime_price_chart_projections.rs

#[cfg(test)]
mod tests {
    use super::calculate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    #[test]
    fn projected_series_preserves_tick_day_extremes_and_volume_vectors() {
        let request = concat!(
            r#"{"operation":"PROJECTED_SERIES","samples":["#,
            r#"{"dayId":1,"tick":0,"priceRaw":10,"marketActivityVolumeUnits":100},"#,
            r#"{"dayId":1,"tick":1,"priceRaw":12,"marketActivityVolumeUnits":200},"#,
            r#"{"dayId":2,"tick":0,"priceRaw":13,"marketActivityVolumeUnits":0,"sessionOpenRaw":9}"#,
            r#"],"extremes":[{"dayId":2,"tick":0,"priceRaw":15}],"#,
            r#""period":"DAY","maximumPoints":10}"#
        );
        let response = parse(&calculate_json(request));
        assert_eq!(response["status"], "CALCULATED");
        assert_eq!(response["result"]["kind"], "PROJECTED_SERIES");
        let candles = response["result"]["candles"].as_array().expect("candles");
        assert_eq!(candles.len(), 2);
        assert_eq!(candles[0]["open"], 10);
        assert_eq!(candles[0]["close"], 12);
        assert_eq!(candles[0]["volumeUnits"], 300);
        assert_eq!(candles[1]["open"], 12);
        assert_eq!(candles[1]["high"], 15);
        assert_eq!(candles[1]["low"], 12);

        let empty_extremes = parse(&calculate_json(
            r#"{"operation":"PROJECTED_SERIES","samples":[],"extremes":[null],"period":"DAY","maximumPoints":10}"#,
        ));
        assert_eq!(empty_extremes["status"], "CALCULATED");
        assert_eq!(
            empty_extremes["result"]["candles"].as_array().map(Vec::len),
            Some(0)
        );
    }

    #[test]
    fn viewport_requests_emit_complete_canonical_projection() {
        let create = parse(&calculate_json(
            r#"{"operation":"VIEWPORT_CREATE","totalPoints":120,"preferredVisiblePoints":40}"#,
        ));
        assert_eq!(create["status"], "CALCULATED");
        assert_eq!(create["result"]["kind"], "VIEWPORT");
        assert_eq!(create["result"]["visiblePointCount"], 40);
        assert_eq!(create["result"]["startIndex"], 80);

        let zoom_bits = f32::to_bits(0.25_f32) as i32;
        let zoom = parse(&calculate_json(&format!(
            r#"{{"operation":"VIEWPORT_ZOOM_AT","totalPoints":120,"configuredVisiblePoints":40,"endExclusive":120,"anchorRatioBits":{zoom_bits},"zoomIn":true}}"#
        )));
        assert_eq!(zoom["status"], "CALCULATED");
        assert_eq!(zoom["result"]["configuredVisiblePoints"], 36);
        assert_eq!(zoom["result"]["visiblePointCount"], 36);
        assert_eq!(zoom["result"]["startIndex"], 81);
        assert_eq!(zoom["result"]["endExclusive"], 117);
        assert_eq!(zoom["result"]["atLatest"], false);

        let pan = parse(&calculate_json(
            r#"{"operation":"VIEWPORT_PAN_OLDER","totalPoints":120,"configuredVisiblePoints":40,"endExclusive":120,"points":500}"#,
        ));
        assert_eq!(pan["result"]["startIndex"], 0);
        assert_eq!(pan["result"]["endExclusive"], 40);
        assert_eq!(pan["result"]["canPanOlder"], false);
    }

    #[test]
    fn viewport_preset_and_price_viewport_match_frozen_bits() {
        let daily = (7200..7600)
            .map(|value| value.to_string())
            .collect::<Vec<_>>()
            .join(",");
        let preset = parse(&calculate_json(&format!(
            r#"{{"operation":"VIEWPORT_PRESET","candleEndDays":[{daily}],"range":"ONE_MONTH"}}"#
        )));
        assert_eq!(preset["status"], "CALCULATED");
        assert_eq!(preset["result"]["visiblePointCount"], 30);

        let initial = parse(&calculate_json(r#"{"operation":"PRICE_VIEWPORT_INITIAL"}"#));
        assert_eq!(initial["status"], "CALCULATED");
        assert_eq!(initial["result"]["zoomBits"], 4_607_182_418_800_017_408_i64);
        assert_eq!(initial["result"]["centerOffsetBits"], 0);
        assert_eq!(initial["result"]["automatic"], true);

        let zoomed = parse(&calculate_json(&format!(
            r#"{{"operation":"PRICE_VIEWPORT_ZOOM_AT","zoomBits":4607182418800017408,"centerOffsetBits":0,"anchorRatioBits":{},"zoomIn":true,"baseMinimum":10000,"baseMaximum":20000}}"#,
            f32::to_bits(0.25_f32) as i32
        )));
        assert_eq!(zoomed["status"], "CALCULATED");
        assert_eq!(zoomed["result"]["zoomBits"], 4_607_857_958_744_122_982_i64);
        assert_eq!(
            zoomed["result"]["centerOffsetBits"],
            -4_638_511_807_512_159_977_i64
        );
        let range = parse(&calculate_json(
            r#"{"operation":"PRICE_VIEWPORT_APPLY","zoomBits":4607857958744122982,"centerOffsetBits":-4638511807512159977,"baseMinimum":10000,"baseMaximum":20000}"#,
        ));
        assert_eq!(
            (
                range["result"]["minimum"].as_i64(),
                range["result"]["maximum"].as_i64(),
                range["result"]["span"].as_i64(),
            ),
            (Some(10_326), Some(19_022), Some(8_696))
        );
    }

    #[test]
    fn overlays_and_event_markers_match_sort_and_aggregation_vectors() {
        let overlay_request = concat!(
            r#"{"operation":"OVERLAY_PROJECTION","instrumentId":"eq.current","#,
            r#""currentDayId":1,"currentTick":20,"inputs":["#,
            r#"{"instrumentId":"eq.current","kind":"BUY_FILL","priceRaw":101,"dayId":1,"tick":20,"sourceId":"b"},"#,
            r#"{"instrumentId":"eq.current","kind":"BUY_FILL","priceRaw":100,"dayId":1,"tick":19,"sourceId":"a"},"#,
            r#"{"instrumentId":"eq.current","kind":"LIMIT_SELL","priceRaw":120,"dayId":-1,"tick":-1,"sourceId":"sell"},"#,
            r#"{"instrumentId":"eq.current","kind":"LIMIT_BUY","priceRaw":90,"dayId":-1,"tick":-1,"sourceId":"buy"},"#,
            r#"{"instrumentId":"eq.current","kind":"CURRENT_PRICE","priceRaw":105,"dayId":-1,"tick":-1,"sourceId":"mark"}"#,
            r#"]}"#
        );
        let overlays = parse(&calculate_json(overlay_request));
        assert_eq!(overlays["status"], "CALCULATED");
        assert_eq!(
            overlays["result"]["overlays"]
                .as_array()
                .expect("overlays")
                .iter()
                .map(|overlay| overlay["sourceId"].as_str().unwrap_or(""))
                .collect::<Vec<_>>(),
            ["mark", "buy", "sell", "a", "b"]
        );
        assert_eq!(overlays["result"]["overlays"][4]["ageTicks"], 0);
        assert!(overlays["result"]["overlays"][0]["ageTicks"].is_null());

        let marker_request = concat!(
            r#"{"operation":"EVENT_MARKER_PROJECTION","candles":["#,
            r#"{"startDayId":10,"endDayId":10},{"startDayId":11,"endDayId":11},"#,
            r#"{"startDayId":11,"endDayId":12}],"inputs":["#,
            r#"{"sourceDay":10,"pressureDeltaBps":20,"sourceId":"news-a"},"#,
            r#"{"sourceDay":11,"pressureDeltaBps":-5,"sourceId":"news-b"},"#,
            r#"{"sourceDay":11,"pressureDeltaBps":15,"sourceId":"news-c"},"#,
            r#"{"sourceDay":99,"pressureDeltaBps":100,"sourceId":"outside"}]}"#
        );
        let markers = parse(&calculate_json(marker_request));
        assert_eq!(markers["status"], "CALCULATED");
        assert_eq!(
            markers["result"]["markers"].as_array().map(Vec::len),
            Some(2)
        );
        assert_eq!(markers["result"]["markers"][0]["count"], 1);
        assert_eq!(markers["result"]["markers"][1]["count"], 2);
        assert_eq!(markers["result"]["markers"][1]["netPressureBps"], 10);
    }

    #[test]
    fn render_series_vectors_and_visible_warmup_are_preserved() {
        let candles = (0..25)
            .map(|index| {
                let price = 100 + index;
                format!(r#"{{"low":{price},"high":{price},"close":{price}}}"#)
            })
            .collect::<Vec<_>>()
            .join(",");
        let build = parse(&calculate_json(&format!(
            r#"{{"operation":"RENDER_SERIES_BUILD","candles":[{candles}],"indicator":"NONE"}}"#
        )));
        assert_eq!(build["status"], "CALCULATED");
        assert_eq!(build["result"]["closes"].as_array().map(Vec::len), Some(25));
        assert_eq!(build["result"]["minimumRaw"], 100);
        assert_eq!(build["result"]["maximumRaw"], 124);
        assert_eq!(build["result"]["renderMinimumRaw"], 62);
        assert_eq!(build["result"]["renderMaximumRaw"], 162);
        assert_eq!(build["result"]["priceSpanRaw"], 100);
        assert!(build["result"]["macd"].is_null());
        assert!(build["result"]["kdj"].is_null());

        let visible = parse(&calculate_json(
            r#"{"operation":"RENDER_SERIES_BUILD_VISIBLE","candles":[{"low":100,"high":100,"close":100},{"low":101,"high":101,"close":101},{"low":102,"high":102,"close":102}],"startInclusive":1,"endExclusive":3,"indicator":"KDJ"}"#,
        ));
        assert_eq!(visible["status"], "CALCULATED");
        assert_eq!(visible["result"]["closes"], serde_json::json!([101, 102]));
        assert!(visible["result"]["macd"].is_null());
        assert!(visible["result"]["kdj"].is_object());
    }

    #[test]
    fn malformed_unknown_missing_and_nullable_fields_fail_closed() {
        let malformed = [
            r#"{"operation":"VIEWPORT_INITIAL","totalPoints":1,"extra":true}"#,
            r#"{"operation":"VIEWPORT_INITIAL","totalPoints":1,"totalPoints":2}"#,
            r#"{"operation":"VIEWPORT_INITIAL"}"#,
            r#"{"operation":"VIEWPORT_INITIAL","totalPoints":"1"}"#,
            r#"{"operation":"PRICE_VIEWPORT_ZOOM_AT"}"#,
            r#"{"operation":"PROJECTED_SERIES","extremes":[],"period":"DAY","maximumPoints":1}"#,
            r#"{"operation":"UNKNOWN"}"#,
            "{",
        ];
        for request in malformed {
            let response = parse(&calculate_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(
                response["diagnosticCode"], "SXB-PRICE-CHART-PROJECTION-REQUEST",
                "{request}"
            );
            assert!(response["result"].is_null());
        }
        let explicit_nulls = parse(&calculate_json(
            r#"{"operation":"PROJECTED_SERIES","samples":null,"extremes":[],"period":"DAY","maximumPoints":1}"#,
        ));
        assert_eq!(
            explicit_nulls["diagnosticCode"],
            "SXB-PRICE-CHART-PROJECTION-SAMPLES-NULL"
        );
        let preset_null = parse(&calculate_json(
            r#"{"operation":"VIEWPORT_PRESET","candleEndDays":null,"range":"ALL"}"#,
        ));
        assert_eq!(
            preset_null["diagnosticCode"],
            "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLES-NULL"
        );
    }

    #[test]
    fn domain_failures_return_stable_diagnostics_without_partial_results() {
        let cases = [
            (
                r#"{"operation":"PROJECTED_SERIES","samples":[null],"extremes":[],"period":"DAY","maximumPoints":1}"#,
                "SXB-PRICE-CHART-PROJECTION-SAMPLE-NULL",
            ),
            (
                r#"{"operation":"PROJECTED_SERIES","samples":[{"dayId":1,"tick":1,"priceRaw":10,"marketActivityVolumeUnits":0},{"dayId":1,"tick":0,"priceRaw":11,"marketActivityVolumeUnits":0}],"extremes":[],"period":"TICK","maximumPoints":10}"#,
                "SXB-PRICE-CHART-PROJECTION-ORDER",
            ),
            (
                r#"{"operation":"VIEWPORT_INITIAL","totalPoints":-1}"#,
                "SXB-PRICE-CHART-PROJECTION-VIEWPORT-TOTAL",
            ),
            (
                r#"{"operation":"VIEWPORT_ZOOM_AT","totalPoints":10,"configuredVisiblePoints":10,"endExclusive":10,"anchorRatioBits":2143289344,"zoomIn":true}"#,
                "SXB-PRICE-CHART-PROJECTION-VIEWPORT-ANCHOR",
            ),
            (
                r#"{"operation":"VIEWPORT_PRESET","candleEndDays":[100,-1],"range":"ONE_MONTH"}"#,
                "SXB-PRICE-CHART-PROJECTION-PRESET-DAY",
            ),
            (
                r#"{"operation":"OVERLAY_PROJECTION","instrumentId":"eq","currentDayId":0,"currentTick":0,"inputs":[null]}"#,
                "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-NULL",
            ),
            (
                r#"{"operation":"EVENT_MARKER_PROJECTION","candles":[null],"inputs":[{"sourceDay":1,"pressureDeltaBps":1,"sourceId":"news"}]}"#,
                "SXB-PRICE-CHART-PROJECTION-MARKER-CANDLE",
            ),
            (
                r#"{"operation":"RENDER_SERIES_BUILD","candles":null,"indicator":"NONE"}"#,
                "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-NULL",
            ),
            (
                r#"{"operation":"RENDER_SERIES_BUILD_VISIBLE","candles":[],"startInclusive":0,"endExclusive":1,"indicator":null}"#,
                "SXB-PRICE-CHART-PROJECTION-RENDER-VISIBLE",
            ),
        ];
        for (request, diagnostic) in cases {
            let response = parse(&calculate_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(response["diagnosticCode"], diagnostic, "{request}");
            assert!(response["result"].is_null(), "{request}");
        }
    }
}
