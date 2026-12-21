/*
 * 文件职责：序列化图表投影 ABI136 请求、调用无状态原生端口、严格解析响应并重建不可变 DTO。
 * 边界与不变量：周期聚合、视口约束、价格轴范围、覆盖层排序、事件聚合与渲染指标全部由 Rust 持有；
 * 本类只维护固定协议字段、显式空值与集合副本，不包含本地公式或替代算法。
 * 失败语义：原生失败或畸形响应抛出 IllegalStateException；稳定领域诊断映射为对应运行时异常，
 * 任何失败都不返回部分 DTO。
 * 线程与生命周期：每次调用局部构造请求与解析树，不缓存游戏对象或业务状态。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.contracts.market.Price;

/** 图表投影的严格 ABI136 协议适配器。 */
final class PriceChartProjectionNativeAdapterV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields("schemaVersion", "status", "operation", "diagnosticCode", "result");
  private static final Set<String> PROJECTED_SERIES_FIELDS = fields("kind", "candles");
  private static final Set<String> CANDLE_FIELDS =
      fields(
          "startDayId",
          "startTick",
          "endDayId",
          "endTick",
          "open",
          "high",
          "low",
          "close",
          "volumeUnits");
  private static final Set<String> VIEWPORT_FIELDS =
      fields(
          "kind",
          "totalPoints",
          "configuredVisiblePoints",
          "visiblePointCount",
          "startIndex",
          "endExclusive",
          "atLatest",
          "canPanOlder",
          "canPanNewer",
          "canZoomIn",
          "canZoomOut");
  private static final Set<String> PRICE_VIEWPORT_FIELDS =
      fields("kind", "zoomBits", "centerOffsetBits", "automatic");
  private static final Set<String> PRICE_RANGE_FIELDS =
      fields("kind", "minimum", "maximum", "span");
  private static final Set<String> OVERLAY_RESULT_FIELDS = fields("kind", "overlays");
  private static final Set<String> OVERLAY_FIELDS =
      fields("kind", "priceRaw", "dayId", "tick", "sourceId", "ageTicks");
  private static final Set<String> MARKER_RESULT_FIELDS = fields("kind", "markers");
  private static final Set<String> MARKER_FIELDS =
      fields("candleIndex", "sourceDay", "count", "netPressureBps", "sourceId");
  private static final Set<String> RENDER_SERIES_FIELDS =
      fields(
          "kind",
          "closes",
          "movingAverage5",
          "movingAverage10",
          "movingAverage20",
          "macd",
          "kdj",
          "minimumRaw",
          "maximumRaw",
          "renderMinimumRaw",
          "renderMaximumRaw",
          "priceSpanRaw");
  private static final Set<String> MACD_FIELDS = fields("dif", "dea", "histogram");
  private static final Set<String> KDJ_FIELDS = fields("k", "d", "j");

  private PriceChartProjectionNativeAdapterV1() {}

  static List<PriceChartProjectedSeriesV1.CandleV1> projectedSeries(
      List<PriceChartProjectedSeriesV1.SampleV1> samples,
      List<PriceChartProjectedSeriesV1.ExtremumV1> extremes,
      PriceChartPeriodV1 period,
      int maximumPoints) {
    return projectedSeries(
        samples, extremes, period, maximumPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static List<PriceChartProjectedSeriesV1.CandleV1> projectedSeries(
      List<PriceChartProjectedSeriesV1.SampleV1> samples,
      List<PriceChartProjectedSeriesV1.ExtremumV1> extremes,
      PriceChartPeriodV1 period,
      int maximumPoints,
      UnaryOperator<String> nativeCall) {
    String request = projectedSeriesRequest(samples, extremes, period, maximumPoints);
    return execute(
        request,
        "PROJECTED_SERIES",
        "PROJECTED_SERIES",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseProjectedSeries);
  }

  static PriceChartViewportV1 viewportInitial(int totalPoints) {
    return viewportInitial(totalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportInitial(int totalPoints, UnaryOperator<String> nativeCall) {
    String request = "{\"operation\":\"VIEWPORT_INITIAL\",\"totalPoints\":" + totalPoints + '}';
    return execute(
        request,
        "VIEWPORT_INITIAL",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportCreate(int totalPoints, int preferredVisiblePoints) {
    return viewportCreate(
        totalPoints, preferredVisiblePoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportCreate(
      int totalPoints, int preferredVisiblePoints, UnaryOperator<String> nativeCall) {
    String request =
        "{\"operation\":\"VIEWPORT_CREATE\",\"totalPoints\":"
            + totalPoints
            + ",\"preferredVisiblePoints\":"
            + preferredVisiblePoints
            + '}';
    return execute(
        request,
        "VIEWPORT_CREATE",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportWithTotalPoints(
      PriceChartViewportV1 current, int nextTotalPoints) {
    return viewportWithTotalPoints(
        current, nextTotalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportWithTotalPoints(
      PriceChartViewportV1 current, int nextTotalPoints, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        viewportRequestStart("VIEWPORT_WITH_TOTAL_POINTS", current)
            + ",\"nextTotalPoints\":"
            + nextTotalPoints
            + '}';
    return execute(
        request,
        "VIEWPORT_WITH_TOTAL_POINTS",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportPanOlder(PriceChartViewportV1 current, int points) {
    return viewportPanOlder(current, points, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportPanOlder(
      PriceChartViewportV1 current, int points, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        viewportRequestStart("VIEWPORT_PAN_OLDER", current) + ",\"points\":" + points + '}';
    return execute(
        request,
        "VIEWPORT_PAN_OLDER",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportPanNewer(PriceChartViewportV1 current, int points) {
    return viewportPanNewer(current, points, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportPanNewer(
      PriceChartViewportV1 current, int points, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        viewportRequestStart("VIEWPORT_PAN_NEWER", current) + ",\"points\":" + points + '}';
    return execute(
        request,
        "VIEWPORT_PAN_NEWER",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportZoomIn(PriceChartViewportV1 current) {
    return viewportZoomIn(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportZoomIn(
      PriceChartViewportV1 current, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request = viewportRequestStart("VIEWPORT_ZOOM_IN", current) + '}';
    return execute(
        request,
        "VIEWPORT_ZOOM_IN",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportZoomOut(PriceChartViewportV1 current) {
    return viewportZoomOut(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportZoomOut(
      PriceChartViewportV1 current, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request = viewportRequestStart("VIEWPORT_ZOOM_OUT", current) + '}';
    return execute(
        request,
        "VIEWPORT_ZOOM_OUT",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportZoomAt(
      PriceChartViewportV1 current, float anchorRatio, boolean zoomIn) {
    return viewportZoomAt(
        current, anchorRatio, zoomIn, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportZoomAt(
      PriceChartViewportV1 current,
      float anchorRatio,
      boolean zoomIn,
      UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        viewportRequestStart("VIEWPORT_ZOOM_AT", current)
            + ",\"anchorRatioBits\":"
            + Float.floatToRawIntBits(anchorRatio)
            + ",\"zoomIn\":"
            + zoomIn
            + '}';
    return execute(
        request,
        "VIEWPORT_ZOOM_AT",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportFollowLatest(PriceChartViewportV1 current) {
    return viewportFollowLatest(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportFollowLatest(
      PriceChartViewportV1 current, UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request = viewportRequestStart("VIEWPORT_FOLLOW_LATEST", current) + '}';
    return execute(
        request,
        "VIEWPORT_FOLLOW_LATEST",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportReset(int totalPoints) {
    return viewportReset(totalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportReset(int totalPoints, UnaryOperator<String> nativeCall) {
    String request = "{\"operation\":\"VIEWPORT_RESET\",\"totalPoints\":" + totalPoints + '}';
    return execute(
        request,
        "VIEWPORT_RESET",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportPreset(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartViewportPresetV1.RangeV1 range) {
    return viewportPreset(candles, range, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportPreset(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartViewportPresetV1.RangeV1 range,
      UnaryOperator<String> nativeCall) {
    String request = viewportPresetRequest(candles, range);
    return execute(
        request,
        "VIEWPORT_PRESET",
        "VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartPriceViewportV1 priceViewportInitial() {
    return priceViewportInitial(PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartPriceViewportV1 priceViewportInitial(UnaryOperator<String> nativeCall) {
    return execute(
        "{\"operation\":\"PRICE_VIEWPORT_INITIAL\"}",
        "PRICE_VIEWPORT_INITIAL",
        "PRICE_VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parsePriceViewport);
  }

  static PriceChartPriceViewportV1 priceViewportZoomAt(
      PriceChartPriceViewportV1 current,
      float anchorRatio,
      boolean zoomIn,
      long baseMinimum,
      long baseMaximum) {
    return priceViewportZoomAt(
        current,
        anchorRatio,
        zoomIn,
        baseMinimum,
        baseMaximum,
        PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartPriceViewportV1 priceViewportZoomAt(
      PriceChartPriceViewportV1 current,
      float anchorRatio,
      boolean zoomIn,
      long baseMinimum,
      long baseMaximum,
      UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        "{\"operation\":\"PRICE_VIEWPORT_ZOOM_AT\",\"zoomBits\":"
            + Double.doubleToRawLongBits(current.zoomValue())
            + ",\"centerOffsetBits\":"
            + Double.doubleToRawLongBits(current.centerOffsetRatioValue())
            + ",\"anchorRatioBits\":"
            + Float.floatToRawIntBits(anchorRatio)
            + ",\"zoomIn\":"
            + zoomIn
            + ",\"baseMinimum\":"
            + baseMinimum
            + ",\"baseMaximum\":"
            + baseMaximum
            + '}';
    return execute(
        request,
        "PRICE_VIEWPORT_ZOOM_AT",
        "PRICE_VIEWPORT",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parsePriceViewport);
  }

  static PriceChartPriceViewportV1.RangeV1 priceViewportApply(
      PriceChartPriceViewportV1 current, long baseMinimum, long baseMaximum) {
    return priceViewportApply(
        current, baseMinimum, baseMaximum, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartPriceViewportV1.RangeV1 priceViewportApply(
      PriceChartPriceViewportV1 current,
      long baseMinimum,
      long baseMaximum,
      UnaryOperator<String> nativeCall) {
    Objects.requireNonNull(current, "current");
    String request =
        "{\"operation\":\"PRICE_VIEWPORT_APPLY\",\"zoomBits\":"
            + Double.doubleToRawLongBits(current.zoomValue())
            + ",\"centerOffsetBits\":"
            + Double.doubleToRawLongBits(current.centerOffsetRatioValue())
            + ",\"baseMinimum\":"
            + baseMinimum
            + ",\"baseMaximum\":"
            + baseMaximum
            + '}';
    return execute(
        request,
        "PRICE_VIEWPORT_APPLY",
        "PRICE_RANGE",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parsePriceRange);
  }

  static List<PriceChartOverlayProjectionV1.OverlayV1> overlayProject(
      String instrumentId,
      long currentDayId,
      long currentTick,
      List<PriceChartOverlayProjectionV1.InputV1> inputs) {
    return overlayProject(
        instrumentId,
        currentDayId,
        currentTick,
        inputs,
        PriceChartProjectionTransportV1.requiredCall());
  }

  static List<PriceChartOverlayProjectionV1.OverlayV1> overlayProject(
      String instrumentId,
      long currentDayId,
      long currentTick,
      List<PriceChartOverlayProjectionV1.InputV1> inputs,
      UnaryOperator<String> nativeCall) {
    String request = overlayRequest(instrumentId, currentDayId, currentTick, inputs);
    return execute(
        request,
        "OVERLAY_PROJECTION",
        "OVERLAY_PROJECTION",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseOverlays);
  }

  static List<PriceChartEventMarkerProjectionV1.MarkerV1> eventMarkers(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      List<PriceChartEventMarkerProjectionV1.InputV1> inputs) {
    return eventMarkers(candles, inputs, PriceChartProjectionTransportV1.requiredCall());
  }

  static List<PriceChartEventMarkerProjectionV1.MarkerV1> eventMarkers(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      List<PriceChartEventMarkerProjectionV1.InputV1> inputs,
      UnaryOperator<String> nativeCall) {
    String request = eventMarkerRequest(candles, inputs);
    return execute(
        request,
        "EVENT_MARKER_PROJECTION",
        "EVENT_MARKERS",
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseMarkers);
  }

  static PriceChartRenderSeriesV1 renderSeriesBuild(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, PriceChartIndicatorV1 indicator) {
    return renderSeriesBuild(candles, indicator, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartRenderSeriesV1 renderSeriesBuild(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartIndicatorV1 indicator,
      UnaryOperator<String> nativeCall) {
    String request = renderSeriesRequest("RENDER_SERIES_BUILD", candles, indicator, null, null);
    return execute(
        request,
        "RENDER_SERIES_BUILD",
        "RENDER_SERIES",
        nativeCall,
        result -> parseRenderSeries(result, indicator));
  }

  static PriceChartRenderSeriesV1 renderSeriesBuildVisible(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startInclusive,
      int endExclusive,
      PriceChartIndicatorV1 indicator) {
    return renderSeriesBuildVisible(
        candles,
        startInclusive,
        endExclusive,
        indicator,
        PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartRenderSeriesV1 renderSeriesBuildVisible(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startInclusive,
      int endExclusive,
      PriceChartIndicatorV1 indicator,
      UnaryOperator<String> nativeCall) {
    String request =
        renderSeriesRequest(
            "RENDER_SERIES_BUILD_VISIBLE",
            candles,
            indicator,
            Integer.valueOf(startInclusive),
            Integer.valueOf(endExclusive));
    return execute(
        request,
        "RENDER_SERIES_BUILD_VISIBLE",
        "RENDER_SERIES",
        nativeCall,
        result -> parseRenderSeries(result, indicator));
  }

  static String projectedSeriesRequest(
      List<PriceChartProjectedSeriesV1.SampleV1> samples,
      List<PriceChartProjectedSeriesV1.ExtremumV1> extremes,
      PriceChartPeriodV1 period,
      int maximumPoints) {
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"PROJECTED_SERIES\",\"samples\":");
    appendSamples(request, samples);
    request.append(",\"extremes\":");
    appendExtremes(request, extremes);
    request.append(",\"period\":");
    appendNullableEnum(request, period);
    request.append(",\"maximumPoints\":").append(maximumPoints).append('}');
    return request.toString();
  }

  static String viewportPresetRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartViewportPresetV1.RangeV1 range) {
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"VIEWPORT_PRESET\",\"candleEndDays\":");
    if (candles == null) {
      request.append("null");
    } else {
      request.append('[');
      for (int index = 0; index < candles.size(); index++) {
        if (index > 0) {
          request.append(',');
        }
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle == null) {
          request.append("null");
        } else {
          request.append(candle.endDayId());
        }
      }
      request.append(']');
    }
    request.append(",\"range\":");
    appendNullableEnum(request, range);
    request.append('}');
    return request.toString();
  }

  static String overlayRequest(
      String instrumentId,
      long currentDayId,
      long currentTick,
      List<PriceChartOverlayProjectionV1.InputV1> inputs) {
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"OVERLAY_PROJECTION\",\"instrumentId\":");
    appendNullableJsonString(request, instrumentId);
    request
        .append(",\"currentDayId\":")
        .append(currentDayId)
        .append(",\"currentTick\":")
        .append(currentTick)
        .append(",\"inputs\":");
    if (inputs == null) {
      request.append("null");
    } else {
      request.append('[');
      for (int index = 0; index < inputs.size(); index++) {
        if (index > 0) {
          request.append(',');
        }
        PriceChartOverlayProjectionV1.InputV1 input = inputs.get(index);
        if (input == null) {
          request.append("null");
          continue;
        }
        request.append("{\"instrumentId\":");
        appendNullableJsonString(request, input.instrumentId());
        request.append(",\"kind\":");
        appendNullableEnum(request, input.kind());
        request
            .append(",\"priceRaw\":")
            .append(input.priceRaw())
            .append(",\"dayId\":")
            .append(input.dayId())
            .append(",\"tick\":")
            .append(input.tick())
            .append(",\"sourceId\":");
        appendNullableJsonString(request, input.sourceId());
        request.append('}');
      }
      request.append(']');
    }
    request.append('}');
    return request.toString();
  }

  static String eventMarkerRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      List<PriceChartEventMarkerProjectionV1.InputV1> inputs) {
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"EVENT_MARKER_PROJECTION\",\"candles\":");
    if (candles == null) {
      request.append("null");
    } else {
      request.append('[');
      for (int index = 0; index < candles.size(); index++) {
        if (index > 0) {
          request.append(',');
        }
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle == null) {
          request.append("null");
        } else {
          request
              .append("{\"startDayId\":")
              .append(candle.startDayId())
              .append(",\"endDayId\":")
              .append(candle.endDayId())
              .append('}');
        }
      }
      request.append(']');
    }
    request.append(",\"inputs\":");
    if (inputs == null) {
      request.append("null");
    } else {
      request.append('[');
      for (int index = 0; index < inputs.size(); index++) {
        if (index > 0) {
          request.append(',');
        }
        PriceChartEventMarkerProjectionV1.InputV1 input = inputs.get(index);
        if (input == null) {
          request.append("null");
          continue;
        }
        request
            .append("{\"sourceDay\":")
            .append(input.sourceDay())
            .append(",\"pressureDeltaBps\":")
            .append(input.pressureDeltaBps())
            .append(",\"sourceId\":");
        appendNullableJsonString(request, input.sourceId());
        request.append('}');
      }
      request.append(']');
    }
    request.append('}');
    return request.toString();
  }

  static String renderSeriesRequest(
      String operation,
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartIndicatorV1 indicator,
      Integer startInclusive,
      Integer endExclusive) {
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"").append(operation).append("\",\"candles\":");
    if (candles == null) {
      request.append("null");
    } else {
      request.append('[');
      for (int index = 0; index < candles.size(); index++) {
        if (index > 0) {
          request.append(',');
        }
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle == null) {
          request.append("null");
        } else {
          request
              .append("{\"low\":")
              .append(candle.low())
              .append(",\"high\":")
              .append(candle.high())
              .append(",\"close\":")
              .append(candle.close())
              .append('}');
        }
      }
      request.append(']');
    }
    if (startInclusive != null) {
      request
          .append(",\"startInclusive\":")
          .append(startInclusive.intValue())
          .append(",\"endExclusive\":")
          .append(endExclusive.intValue());
    }
    request.append(",\"indicator\":");
    appendNullableEnum(request, indicator);
    request.append('}');
    return request.toString();
  }

  private static String viewportRequestStart(String operation, PriceChartViewportV1 current) {
    return "{\"operation\":\""
        + operation
        + "\",\"totalPoints\":"
        + current.totalPoints()
        + ",\"configuredVisiblePoints\":"
        + current.configuredVisiblePoints()
        + ",\"endExclusive\":"
        + current.endExclusive();
  }

  private static void appendSamples(
      StringBuilder output, List<PriceChartProjectedSeriesV1.SampleV1> samples) {
    if (samples == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < samples.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      PriceChartProjectedSeriesV1.SampleV1 sample = samples.get(index);
      if (sample == null) {
        output.append("null");
      } else {
        output
            .append("{\"dayId\":")
            .append(sample.dayId())
            .append(",\"tick\":")
            .append(sample.tick())
            .append(",\"priceRaw\":")
            .append(sample.priceRaw())
            .append(",\"marketActivityVolumeUnits\":")
            .append(sample.marketActivityVolumeUnits())
            .append('}');
      }
    }
    output.append(']');
  }

  private static void appendExtremes(
      StringBuilder output, List<PriceChartProjectedSeriesV1.ExtremumV1> extremes) {
    if (extremes == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < extremes.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      PriceChartProjectedSeriesV1.ExtremumV1 extreme = extremes.get(index);
      if (extreme == null) {
        output.append("null");
      } else {
        output
            .append("{\"dayId\":")
            .append(extreme.dayId())
            .append(",\"tick\":")
            .append(extreme.tick())
            .append(",\"priceRaw\":")
            .append(extreme.priceRaw())
            .append('}');
      }
    }
    output.append(']');
  }

  private static void appendNullableEnum(StringBuilder output, Enum<?> value) {
    if (value == null) {
      output.append("null");
    } else {
      appendJsonString(output, value.name());
    }
  }

  private static void appendNullableJsonString(StringBuilder output, String value) {
    if (value == null) {
      output.append("null");
    } else {
      appendJsonString(output, value);
    }
  }

  private static void appendJsonString(StringBuilder output, String value) {
    output.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (current < 0x20) {
            output.append("\\u");
            for (int shift = 12; shift >= 0; shift -= 4) {
              output.append("0123456789abcdef".charAt((current >> shift) & 0xf));
            }
          } else {
            output.append(current);
          }
      }
    }
    output.append('"');
  }

  private static <T> T execute(
      String request,
      String expectedOperation,
      String expectedKind,
      UnaryOperator<String> nativeCall,
      ResultDecoder<T> decoder) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart projection native call failed", failure);
    }
    if (response == null) {
      throw new IllegalStateException("price chart projection response is null");
    }
    Map<String, Object> root;
    try {
      root = PriceChartProjectionStrictJsonParserV1.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "price chart projection response is not strict JSON", failure);
    }
    requireExactFields(root, RESPONSE_FIELDS, "price chart projection response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("price chart projection schema is unsupported");
    }
    Object status = root.get("status");
    Object operation = root.get("operation");
    Object diagnostic = root.get("diagnosticCode");
    Object result = root.get("result");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("price chart projection failure payload is inconsistent");
      }
      if (operation != null && !expectedOperation.equals(operation)) {
        throw new IllegalStateException("price chart projection failure operation is inconsistent");
      }
      if (result != null) {
        throw new IllegalStateException(
            "price chart projection failure response contains a result");
      }
      throw domainFailure((String) diagnostic);
    }
    if (!"CALCULATED".equals(status)
        || diagnostic != null
        || !expectedOperation.equals(operation)
        || !(result instanceof Map)) {
      throw new IllegalStateException("price chart projection success payload is inconsistent");
    }
    Map<String, Object> resultMap = requireMap(result, "price chart projection result");
    if (!expectedKind.equals(resultMap.get("kind"))) {
      throw new IllegalStateException("price chart projection result kind is inconsistent");
    }
    return decoder.decode(resultMap);
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> parseProjectedSeries(
      Map<String, Object> result) {
    requireExactFields(result, PROJECTED_SERIES_FIELDS, "projected-series result");
    List<Object> rawCandles = requireList(result.get("candles"), "candles");
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        new ArrayList<PriceChartProjectedSeriesV1.CandleV1>(rawCandles.size());
    for (Object rawCandle : rawCandles) {
      Map<String, Object> candle = requireMap(rawCandle, "candle");
      requireExactFields(candle, CANDLE_FIELDS, "candle");
      long startDayId = requireLong(candle.get("startDayId"), "startDayId");
      long startTick = requireLong(candle.get("startTick"), "startTick");
      long endDayId = requireLong(candle.get("endDayId"), "endDayId");
      long endTick = requireLong(candle.get("endTick"), "endTick");
      long open = requireLong(candle.get("open"), "open");
      long high = requireLong(candle.get("high"), "high");
      long low = requireLong(candle.get("low"), "low");
      long close = requireLong(candle.get("close"), "close");
      long volumeUnits = requireLong(candle.get("volumeUnits"), "volumeUnits");
      if (startDayId < 0L
          || startTick < 0L
          || endDayId < startDayId
          || endDayId == startDayId && endTick < startTick
          || endTick < 0L
          || open <= 0L
          || close <= 0L
          || low <= 0L
          || high < low
          || high < open
          || high < close
          || low > open
          || low > close
          || volumeUnits < 0L) {
        throw new IllegalStateException("projected candle semantics are inconsistent");
      }
      candles.add(
          new PriceChartProjectedSeriesV1.CandleV1(
              startDayId, startTick, endDayId, endTick, open, high, low, close, volumeUnits));
    }
    return unmodifiableList(candles);
  }

  private static PriceChartViewportV1 parseViewport(Map<String, Object> result) {
    requireExactFields(result, VIEWPORT_FIELDS, "viewport result");
    int totalPoints = requireInt(result.get("totalPoints"), "totalPoints");
    int configuredVisiblePoints =
        requireInt(result.get("configuredVisiblePoints"), "configuredVisiblePoints");
    int visiblePointCount = requireInt(result.get("visiblePointCount"), "visiblePointCount");
    int startIndex = requireInt(result.get("startIndex"), "startIndex");
    int endExclusive = requireInt(result.get("endExclusive"), "endExclusive");
    boolean atLatest = requireBoolean(result.get("atLatest"), "atLatest");
    boolean canPanOlder = requireBoolean(result.get("canPanOlder"), "canPanOlder");
    boolean canPanNewer = requireBoolean(result.get("canPanNewer"), "canPanNewer");
    boolean canZoomIn = requireBoolean(result.get("canZoomIn"), "canZoomIn");
    boolean canZoomOut = requireBoolean(result.get("canZoomOut"), "canZoomOut");
    if (totalPoints < 0
        || configuredVisiblePoints < 0
        || visiblePointCount != Math.min(configuredVisiblePoints, totalPoints)
        || startIndex < 0
        || endExclusive < startIndex
        || endExclusive > totalPoints
        || endExclusive - startIndex != visiblePointCount
        || atLatest != (endExclusive == totalPoints)
        || canPanOlder != (startIndex > 0)
        || canPanNewer != (endExclusive < totalPoints)
        || canZoomIn != (visiblePointCount > 20)
        || canZoomOut != (visiblePointCount < totalPoints)) {
      throw new IllegalStateException("viewport projection semantics are inconsistent");
    }
    return new PriceChartViewportV1(
        totalPoints,
        configuredVisiblePoints,
        visiblePointCount,
        startIndex,
        endExclusive,
        atLatest,
        canPanOlder,
        canPanNewer,
        canZoomIn,
        canZoomOut);
  }

  private static PriceChartPriceViewportV1 parsePriceViewport(Map<String, Object> result) {
    requireExactFields(result, PRICE_VIEWPORT_FIELDS, "price-viewport result");
    double zoom = Double.longBitsToDouble(requireLong(result.get("zoomBits"), "zoomBits"));
    double centerOffsetRatio =
        Double.longBitsToDouble(requireLong(result.get("centerOffsetBits"), "centerOffsetBits"));
    boolean automatic = requireBoolean(result.get("automatic"), "automatic");
    boolean expectedAutomatic =
        Math.abs(zoom - 1.0d) < 1.0e-9d && Math.abs(centerOffsetRatio) < 1.0e-9d;
    if (!Double.isFinite(zoom)
        || zoom < PriceChartPriceViewportV1.MIN_ZOOM
        || zoom > PriceChartPriceViewportV1.MAX_ZOOM
        || (!Double.isNaN(centerOffsetRatio)
            && (centerOffsetRatio < -4.0d || centerOffsetRatio > 4.0d))
        || automatic != expectedAutomatic) {
      throw new IllegalStateException("price viewport projection semantics are inconsistent");
    }
    return new PriceChartPriceViewportV1(zoom, centerOffsetRatio, automatic);
  }

  private static PriceChartPriceViewportV1.RangeV1 parsePriceRange(Map<String, Object> result) {
    requireExactFields(result, PRICE_RANGE_FIELDS, "price-range result");
    long minimum = requireLong(result.get("minimum"), "minimum");
    long maximum = requireLong(result.get("maximum"), "maximum");
    long span = requireLong(result.get("span"), "span");
    if (minimum < 1L
        || maximum > Price.MAX_RAW
        || maximum <= minimum
        || span != maximum - minimum) {
      throw new IllegalStateException("price range projection semantics are inconsistent");
    }
    return new PriceChartPriceViewportV1.RangeV1(minimum, maximum, span);
  }

  private static List<PriceChartOverlayProjectionV1.OverlayV1> parseOverlays(
      Map<String, Object> result) {
    requireExactFields(result, OVERLAY_RESULT_FIELDS, "overlay result");
    List<Object> rawOverlays = requireList(result.get("overlays"), "overlays");
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        new ArrayList<PriceChartOverlayProjectionV1.OverlayV1>(rawOverlays.size());
    for (Object rawOverlay : rawOverlays) {
      Map<String, Object> overlay = requireMap(rawOverlay, "overlay");
      requireExactFields(overlay, OVERLAY_FIELDS, "overlay");
      PriceChartOverlayProjectionV1.Kind kind;
      try {
        kind =
            PriceChartOverlayProjectionV1.Kind.valueOf(requireString(overlay.get("kind"), "kind"));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("overlay kind is unsupported", failure);
      }
      Object rawAge = overlay.get("ageTicks");
      OptionalLong ageTicks =
          rawAge == null ? OptionalLong.empty() : OptionalLong.of(requireLong(rawAge, "ageTicks"));
      long priceRaw = requireLong(overlay.get("priceRaw"), "priceRaw");
      long dayId = requireLong(overlay.get("dayId"), "dayId");
      long tick = requireLong(overlay.get("tick"), "tick");
      String sourceId = requireString(overlay.get("sourceId"), "sourceId");
      if (priceRaw <= 0L
          || sourceId.isEmpty()
          || !sourceId.equals(sourceId.trim())
          || (kind.marker()
              ? dayId < 0L || tick < 0L || !ageTicks.isPresent()
              : dayId != -1L || tick != -1L || ageTicks.isPresent())) {
        throw new IllegalStateException("overlay projection semantics are inconsistent");
      }
      overlays.add(
          new PriceChartOverlayProjectionV1.OverlayV1(
              kind, priceRaw, dayId, tick, sourceId, ageTicks));
    }
    return unmodifiableList(overlays);
  }

  private static List<PriceChartEventMarkerProjectionV1.MarkerV1> parseMarkers(
      Map<String, Object> result) {
    requireExactFields(result, MARKER_RESULT_FIELDS, "event-marker result");
    List<Object> rawMarkers = requireList(result.get("markers"), "markers");
    List<PriceChartEventMarkerProjectionV1.MarkerV1> markers =
        new ArrayList<PriceChartEventMarkerProjectionV1.MarkerV1>(rawMarkers.size());
    for (Object rawMarker : rawMarkers) {
      Map<String, Object> marker = requireMap(rawMarker, "marker");
      requireExactFields(marker, MARKER_FIELDS, "marker");
      int candleIndex = requireInt(marker.get("candleIndex"), "candleIndex");
      long sourceDay = requireLong(marker.get("sourceDay"), "sourceDay");
      int count = requireInt(marker.get("count"), "count");
      long netPressureBps = requireLong(marker.get("netPressureBps"), "netPressureBps");
      String sourceId = requireString(marker.get("sourceId"), "sourceId");
      if (candleIndex < 0
          || sourceDay < 0L
          || count <= 0
          || sourceId.isEmpty()
          || !sourceId.equals(sourceId.trim())) {
        throw new IllegalStateException("event marker projection semantics are inconsistent");
      }
      markers.add(
          new PriceChartEventMarkerProjectionV1.MarkerV1(
              candleIndex, sourceDay, count, netPressureBps, sourceId));
    }
    return unmodifiableList(markers);
  }

  private static PriceChartRenderSeriesV1 parseRenderSeries(
      Map<String, Object> result, PriceChartIndicatorV1 requestedIndicator) {
    requireExactFields(result, RENDER_SERIES_FIELDS, "render-series result");
    List<Long> closes = longList(result.get("closes"), "closes");
    List<OptionalLong> movingAverage5 =
        optionalLongList(result.get("movingAverage5"), "movingAverage5");
    List<OptionalLong> movingAverage10 =
        optionalLongList(result.get("movingAverage10"), "movingAverage10");
    List<OptionalLong> movingAverage20 =
        optionalLongList(result.get("movingAverage20"), "movingAverage20");
    PriceChartTechnicalIndicatorsV1.MacdSeries macd = null;
    Object rawMacd = result.get("macd");
    if (rawMacd != null) {
      Map<String, Object> macdMap = requireMap(rawMacd, "macd");
      requireExactFields(macdMap, MACD_FIELDS, "macd");
      macd =
          new PriceChartTechnicalIndicatorsV1.MacdSeries(
              optionalLongList(macdMap.get("dif"), "dif"),
              optionalLongList(macdMap.get("dea"), "dea"),
              optionalLongList(macdMap.get("histogram"), "histogram"));
    }
    PriceChartTechnicalIndicatorsV1.KdjSeries kdj = null;
    Object rawKdj = result.get("kdj");
    if (rawKdj != null) {
      Map<String, Object> kdjMap = requireMap(rawKdj, "kdj");
      requireExactFields(kdjMap, KDJ_FIELDS, "kdj");
      kdj =
          new PriceChartTechnicalIndicatorsV1.KdjSeries(
              optionalLongList(kdjMap.get("k"), "k"),
              optionalLongList(kdjMap.get("d"), "d"),
              optionalLongList(kdjMap.get("j"), "j"));
    }
    if (requestedIndicator == PriceChartIndicatorV1.MACD && kdj != null
        || requestedIndicator == PriceChartIndicatorV1.KDJ && macd != null
        || requestedIndicator == PriceChartIndicatorV1.MACD && macd == null
        || requestedIndicator == PriceChartIndicatorV1.KDJ && kdj == null
        || requestedIndicator == PriceChartIndicatorV1.NONE && (macd != null || kdj != null)) {
      throw new IllegalStateException("render-series indicator payload is inconsistent");
    }
    int length = closes.size();
    if (length == 0
        || movingAverage5.size() != length
        || movingAverage10.size() != length
        || movingAverage20.size() != length
        || macd != null
            && (macd.dif().size() != length
                || macd.dea().size() != length
                || macd.histogram().size() != length)
        || kdj != null
            && (kdj.k().size() != length || kdj.d().size() != length || kdj.j().size() != length)) {
      throw new IllegalStateException("render-series sequence lengths are inconsistent");
    }
    for (Long close : closes) {
      if (close.longValue() < 0L) {
        throw new IllegalStateException("render-series close is outside the domain");
      }
    }
    long minimumRaw = requireLong(result.get("minimumRaw"), "minimumRaw");
    long maximumRaw = requireLong(result.get("maximumRaw"), "maximumRaw");
    long renderMinimumRaw = requireLong(result.get("renderMinimumRaw"), "renderMinimumRaw");
    long renderMaximumRaw = requireLong(result.get("renderMaximumRaw"), "renderMaximumRaw");
    long priceSpanRaw = requireLong(result.get("priceSpanRaw"), "priceSpanRaw");
    if (minimumRaw > maximumRaw
        || renderMinimumRaw < 1L
        || renderMaximumRaw > Price.MAX_RAW
        || renderMaximumRaw <= renderMinimumRaw
        || priceSpanRaw != renderMaximumRaw - renderMinimumRaw) {
      throw new IllegalStateException("render-series price range is inconsistent");
    }
    return new PriceChartRenderSeriesV1(
        closes,
        movingAverage5,
        movingAverage10,
        movingAverage20,
        macd,
        kdj,
        minimumRaw,
        maximumRaw,
        renderMinimumRaw,
        renderMaximumRaw,
        priceSpanRaw);
  }

  private static List<Long> longList(Object value, String label) {
    List<Object> raw = requireList(value, label);
    List<Long> result = new ArrayList<Long>(raw.size());
    for (Object element : raw) {
      if (!(element instanceof Long)) {
        throw new IllegalStateException(label + " contains a non-integer element");
      }
      result.add((Long) element);
    }
    return unmodifiableList(result);
  }

  private static List<OptionalLong> optionalLongList(Object value, String label) {
    List<Object> raw = requireList(value, label);
    List<OptionalLong> result = new ArrayList<OptionalLong>(raw.size());
    for (Object element : raw) {
      if (element == null) {
        result.add(OptionalLong.empty());
      } else if (element instanceof Long) {
        result.add(OptionalLong.of(((Long) element).longValue()));
      } else {
        throw new IllegalStateException(label + " contains a non-integer element");
      }
    }
    return unmodifiableList(result);
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static List<Object> requireList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException(label + " must be an array");
    }
    @SuppressWarnings("unchecked")
    List<Object> result = (List<Object>) value;
    return result;
  }

  private static void requireExactFields(
      Map<String, Object> values, Set<String> expected, String label) {
    if (!values.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) parsed;
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException(label + " must be a boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requireString(Object value, String label) {
    if (!(value instanceof String)) {
      throw new IllegalStateException(label + " must be a string");
    }
    return (String) value;
  }

  private static <T> List<T> unmodifiableList(List<T> values) {
    return Collections.unmodifiableList(new ArrayList<T>(values));
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private static RuntimeException domainFailure(String diagnosticCode) {
    switch (diagnosticCode) {
      case "SXB-PRICE-CHART-PROJECTION-REQUEST":
      case "SXB-PRICE-CHART-PROJECTION-CAPACITY":
      case "SXB-PRICE-CHART-PROJECTION-SERIALIZE":
        return new IllegalStateException(
            "price chart projection protocol failure: " + diagnosticCode);
      case "SXB-PRICE-CHART-PROJECTION-SAMPLES-NULL":
        return new NullPointerException("samples");
      case "SXB-PRICE-CHART-PROJECTION-EXTREMES-NULL":
        return new NullPointerException("extremes");
      case "SXB-PRICE-CHART-PROJECTION-PERIOD-NULL":
        return new NullPointerException("period");
      case "SXB-PRICE-CHART-PROJECTION-MAXIMUM-POINTS":
        return new IllegalArgumentException("maximumPoints must be positive");
      case "SXB-PRICE-CHART-PROJECTION-SAMPLE-NULL":
        return new NullPointerException("sample");
      case "SXB-PRICE-CHART-PROJECTION-SAMPLE":
        return new IllegalArgumentException("sample day, tick, and price must be positive");
      case "SXB-PRICE-CHART-PROJECTION-VOLUME":
        return new IllegalArgumentException("marketActivityVolumeUnits must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-EXTREMUM-NULL":
        return new NullPointerException("extreme");
      case "SXB-PRICE-CHART-PROJECTION-EXTREMUM":
        return new IllegalArgumentException("extremum day, tick, and price must be valid");
      case "SXB-PRICE-CHART-PROJECTION-ORDER":
        return new IllegalArgumentException("samples must be ordered");
      case "SXB-PRICE-CHART-PROJECTION-VIEWPORT-TOTAL":
        return new IllegalArgumentException("totalPoints must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-VIEWPORT-NEXT-TOTAL":
        return new IllegalArgumentException("nextTotalPoints must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-VIEWPORT-PREFERRED":
        return new IllegalArgumentException("preferredVisiblePoints must be positive");
      case "SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE":
        return new IllegalStateException("price chart viewport state is invalid");
      case "SXB-PRICE-CHART-PROJECTION-VIEWPORT-ANCHOR":
        return new IllegalArgumentException("anchorRatio must be finite");
      case "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLES-NULL":
        return new NullPointerException("candles");
      case "SXB-PRICE-CHART-PROJECTION-PRESET-RANGE-NULL":
        return new NullPointerException("range");
      case "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLE":
        return new NullPointerException("candle");
      case "SXB-PRICE-CHART-PROJECTION-PRESET-DAY":
        return new IllegalArgumentException("candle end day must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT-NULL":
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT-NULL":
        return new NullPointerException("instrumentId");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT":
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT":
        return new IllegalArgumentException("instrumentId must not be blank");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUTS-NULL":
        return new NullPointerException("inputs");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-TIME":
        return new IllegalArgumentException("currentDayId and currentTick must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-NULL":
        return new NullPointerException("input");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-KIND-NULL":
        return new NullPointerException("kind");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-PRICE":
        return new IllegalArgumentException("priceRaw must be positive");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-TIME":
        return new IllegalArgumentException("dayId and tick must be -1 or non-negative");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-MARKER-TIME":
        return new IllegalArgumentException("marker overlay requires day and tick");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-LINE-TIME":
        return new IllegalArgumentException("line overlay must not carry day or tick");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE-NULL":
      case "SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE-NULL":
        return new NullPointerException("sourceId");
      case "SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE":
      case "SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE":
        return new IllegalArgumentException("sourceId must not be blank");
      case "SXB-PRICE-CHART-PROJECTION-MARKER-CANDLES-NULL":
        return new NullPointerException("candles");
      case "SXB-PRICE-CHART-PROJECTION-MARKER-INPUTS-NULL":
        return new NullPointerException("inputs");
      case "SXB-PRICE-CHART-PROJECTION-MARKER-INPUT-NULL":
        return new NullPointerException("input");
      case "SXB-PRICE-CHART-PROJECTION-MARKER-DAY":
        return new IllegalArgumentException("sourceDay must be non-negative");
      case "SXB-PRICE-CHART-PROJECTION-MARKER-CANDLE":
        return new NullPointerException("candle");
      case "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-NULL":
        return new NullPointerException("candles");
      case "SXB-PRICE-CHART-PROJECTION-RENDER-INDICATOR-NULL":
        return new NullPointerException("indicator");
      case "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-EMPTY":
        return new IllegalArgumentException("candles must not be empty");
      case "SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL":
        return new NullPointerException("candle");
      case "SXB-PRICE-CHART-PROJECTION-RENDER-VISIBLE":
        return new IllegalArgumentException("visible range must be a non-empty candle window");
      case "SXB-PRICE-CHART-CLOSE-NULL":
        return new NullPointerException("close");
      case "SXB-PRICE-CHART-CLOSE-RANGE":
        return new IllegalArgumentException("closes must be positive");
      case "SXB-PRICE-CHART-MA-VALUE-NULL":
        return new NullPointerException("value");
      case "SXB-PRICE-CHART-MA-VALUE":
        return new IllegalArgumentException("values must be non-negative");
      case "SXB-PRICE-CHART-MA-OVERFLOW":
      case "SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW":
        return new ArithmeticException("long overflow");
      default:
        return new IllegalStateException(
            "price chart projection rejected with unknown diagnostic: " + diagnosticCode);
    }
  }

  private interface ResultDecoder<T> {
    T decode(Map<String, Object> result);
  }
}
