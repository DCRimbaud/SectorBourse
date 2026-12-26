/*
 * 文件职责：把图表投影 ABI136 输入映射为生成 typed DTO，调用无状态原生端口并重建不可变结果。
 * 边界与不变量：周期聚合、视口约束、价格轴范围、覆盖层排序、事件聚合与渲染指标全部由 Rust 持有；
 * 本类只填写生成字段并校验返回不变量，不包含本地公式或动态字段解释。
 * 失败语义：原生失败或畸形响应抛出 IllegalStateException；稳定领域诊断映射为对应运行时异常，
 * 任何失败都不返回部分 DTO。
 * 线程与生命周期：每次调用局部构造请求与结果，不缓存游戏对象或业务状态。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Consumer;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp136CalculatePriceChartProjectionRequestV1T;
import sxb.protocol.SxbOptionalLongV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsExtremumRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsMarkerInputRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsOverlayInputRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsRenderCandleRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsSampleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsCandleViewV1T;
import sxb.protocol.SxbPriceChartProjectionsExtremumRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsKdjViewV1T;
import sxb.protocol.SxbPriceChartProjectionsMacdViewV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerCandleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerInputRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerViewV1T;
import sxb.protocol.SxbPriceChartProjectionsOverlayInputRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsOverlayViewV1T;
import sxb.protocol.SxbPriceChartProjectionsRenderCandleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsRequestV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1T;
import sxb.protocol.SxbPriceChartProjectionsSampleRequestV1T;

/** 图表投影的严格 ABI136 协议适配器。 */
final class PriceChartProjectionNativeAdapterV1 {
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        projectedSeriesRequest(samples, extremes, period, maximumPoints),
        "PROJECTED_SERIES",
        SxbPriceChartProjectionsResultViewV1KindV1.ProjectedSeries,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseProjectedSeries);
  }

  static PriceChartViewportV1 viewportInitial(int totalPoints) {
    return viewportInitial(totalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportInitial(
      int totalPoints, PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.ViewportInitial);
    request.setTotalPoints(totalPoints);
    return execute(
        request,
        "VIEWPORT_INITIAL",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportCreate(int totalPoints, int preferredVisiblePoints) {
    return viewportCreate(
        totalPoints, preferredVisiblePoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportCreate(
      int totalPoints,
      int preferredVisiblePoints,
      PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.ViewportCreate);
    request.setTotalPoints(totalPoints);
    request.setPreferredVisiblePoints(preferredVisiblePoints);
    return execute(
        request,
        "VIEWPORT_CREATE",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportWithTotalPoints(
      PriceChartViewportV1 current, int nextTotalPoints) {
    return viewportWithTotalPoints(
        current, nextTotalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportWithTotalPoints(
      PriceChartViewportV1 current,
      int nextTotalPoints,
      PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportWithTotalPoints,
            Objects.requireNonNull(current, "current"));
    request.setNextTotalPoints(nextTotalPoints);
    return execute(
        request,
        "VIEWPORT_WITH_TOTAL_POINTS",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportPanOlder(PriceChartViewportV1 current, int points) {
    return viewportPanOlder(current, points, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportPanOlder(
      PriceChartViewportV1 current, int points, PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportPanOlder,
            Objects.requireNonNull(current, "current"));
    request.setPoints(points);
    return execute(
        request,
        "VIEWPORT_PAN_OLDER",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportPanNewer(PriceChartViewportV1 current, int points) {
    return viewportPanNewer(current, points, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportPanNewer(
      PriceChartViewportV1 current, int points, PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportPanNewer,
            Objects.requireNonNull(current, "current"));
    request.setPoints(points);
    return execute(
        request,
        "VIEWPORT_PAN_NEWER",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportZoomIn(PriceChartViewportV1 current) {
    return viewportZoomIn(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportZoomIn(
      PriceChartViewportV1 current, PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomIn,
            Objects.requireNonNull(current, "current")),
        "VIEWPORT_ZOOM_IN",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportZoomOut(PriceChartViewportV1 current) {
    return viewportZoomOut(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportZoomOut(
      PriceChartViewportV1 current, PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomOut,
            Objects.requireNonNull(current, "current")),
        "VIEWPORT_ZOOM_OUT",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomAt,
            Objects.requireNonNull(current, "current"));
    request.setAnchorRatioBits(Float.floatToRawIntBits(anchorRatio));
    request.setZoomIn(zoomIn);
    return execute(
        request,
        "VIEWPORT_ZOOM_AT",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportFollowLatest(PriceChartViewportV1 current) {
    return viewportFollowLatest(current, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportFollowLatest(
      PriceChartViewportV1 current, PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        viewportRequest(
            SxbPriceChartProjectionsRequestV1KindV1.ViewportFollowLatest,
            Objects.requireNonNull(current, "current")),
        "VIEWPORT_FOLLOW_LATEST",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartViewportV1 viewportReset(int totalPoints) {
    return viewportReset(totalPoints, PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartViewportV1 viewportReset(
      int totalPoints, PriceChartProjectionTransportV1.Call nativeCall) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.ViewportReset);
    request.setTotalPoints(totalPoints);
    return execute(
        request,
        "VIEWPORT_RESET",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        viewportPresetRequest(candles, range),
        "VIEWPORT_PRESET",
        SxbPriceChartProjectionsResultViewV1KindV1.Viewport,
        nativeCall,
        PriceChartProjectionNativeAdapterV1::parseViewport);
  }

  static PriceChartPriceViewportV1 priceViewportInitial() {
    return priceViewportInitial(PriceChartProjectionTransportV1.requiredCall());
  }

  static PriceChartPriceViewportV1 priceViewportInitial(
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        request(SxbPriceChartProjectionsRequestV1KindV1.PriceViewportInitial),
        "PRICE_VIEWPORT_INITIAL",
        SxbPriceChartProjectionsResultViewV1KindV1.PriceViewport,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    PriceChartPriceViewportV1 required = Objects.requireNonNull(current, "current");
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.PriceViewportZoomAt);
    request.setZoomBits(Double.doubleToRawLongBits(required.zoomValue()));
    request.setCenterOffsetBits(Double.doubleToRawLongBits(required.centerOffsetRatioValue()));
    request.setAnchorRatioBits(Float.floatToRawIntBits(anchorRatio));
    request.setZoomIn(zoomIn);
    request.setBaseMinimum(baseMinimum);
    request.setBaseMaximum(baseMaximum);
    return execute(
        request,
        "PRICE_VIEWPORT_ZOOM_AT",
        SxbPriceChartProjectionsResultViewV1KindV1.PriceViewport,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    PriceChartPriceViewportV1 required = Objects.requireNonNull(current, "current");
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.PriceViewportApply);
    request.setZoomBits(Double.doubleToRawLongBits(required.zoomValue()));
    request.setCenterOffsetBits(Double.doubleToRawLongBits(required.centerOffsetRatioValue()));
    request.setBaseMinimum(baseMinimum);
    request.setBaseMaximum(baseMaximum);
    return execute(
        request,
        "PRICE_VIEWPORT_APPLY",
        SxbPriceChartProjectionsResultViewV1KindV1.PriceRange,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        overlayRequest(instrumentId, currentDayId, currentTick, inputs),
        "OVERLAY_PROJECTION",
        SxbPriceChartProjectionsResultViewV1KindV1.OverlayProjection,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        eventMarkerRequest(candles, inputs),
        "EVENT_MARKER_PROJECTION",
        SxbPriceChartProjectionsResultViewV1KindV1.EventMarkers,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        renderSeriesRequest(
            SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuild, candles, indicator, 0, 0),
        "RENDER_SERIES_BUILD",
        SxbPriceChartProjectionsResultViewV1KindV1.RenderSeries,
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
      PriceChartProjectionTransportV1.Call nativeCall) {
    return execute(
        renderSeriesRequest(
            SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuildVisible,
            candles,
            indicator,
            startInclusive,
            endExclusive),
        "RENDER_SERIES_BUILD_VISIBLE",
        SxbPriceChartProjectionsResultViewV1KindV1.RenderSeries,
        nativeCall,
        result -> parseRenderSeries(result, indicator));
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T request(int tag) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        new SxbOp136CalculatePriceChartProjectionRequestV1T();
    request.setTag(tag);
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T viewportRequest(
      int tag, PriceChartViewportV1 current) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request = request(tag);
    request.setTotalPoints(current.totalPoints());
    request.setConfiguredVisiblePoints(current.configuredVisiblePoints());
    request.setEndExclusive(current.endExclusive());
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T projectedSeriesRequest(
      List<PriceChartProjectedSeriesV1.SampleV1> samples,
      List<PriceChartProjectedSeriesV1.ExtremumV1> extremes,
      PriceChartPeriodV1 period,
      int maximumPoints) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.ProjectedSeries);
    request.setHasSamples(true);
    if (samples == null) {
      request.setSamplesIsNull(true);
    } else {
      SxbOptionalPriceChartProjectionsSampleRequestV1T[] encoded =
          new SxbOptionalPriceChartProjectionsSampleRequestV1T[samples.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsSampleRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsSampleRequestV1T();
        PriceChartProjectedSeriesV1.SampleV1 sample = samples.get(index);
        if (sample != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsSampleRequestV1T value =
              new SxbPriceChartProjectionsSampleRequestV1T();
          value.setDayId(sample.dayId());
          value.setTick(sample.tick());
          value.setPriceRaw(sample.priceRaw());
          value.setMarketActivityVolumeUnits(sample.marketActivityVolumeUnits());
          value.setHasSessionOpenRaw(sample.sessionOpenRaw() > 0L);
          if (sample.sessionOpenRaw() > 0L) {
            value.setSessionOpenRaw(sample.sessionOpenRaw());
          }
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
      request.setSamples(encoded);
    }
    request.setHasExtremes(true);
    if (extremes == null) {
      request.setExtremesIsNull(true);
    } else {
      SxbOptionalPriceChartProjectionsExtremumRequestV1T[] encoded =
          new SxbOptionalPriceChartProjectionsExtremumRequestV1T[extremes.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsExtremumRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsExtremumRequestV1T();
        PriceChartProjectedSeriesV1.ExtremumV1 extreme = extremes.get(index);
        if (extreme != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsExtremumRequestV1T value =
              new SxbPriceChartProjectionsExtremumRequestV1T();
          value.setDayId(extreme.dayId());
          value.setTick(extreme.tick());
          value.setPriceRaw(extreme.priceRaw());
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
      request.setExtremes(encoded);
    }
    setNullableString(
        period == null ? null : period.name(),
        request::setHasPeriod,
        request::setPeriodIsNull,
        request::setPeriod);
    request.setMaximumPoints(maximumPoints);
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T viewportPresetRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartViewportPresetV1.RangeV1 range) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.ViewportPreset);
    request.setHasCandleEndDays(true);
    if (candles == null) {
      request.setCandleEndDaysIsNull(true);
    } else {
      SxbOptionalLongV1T[] encoded = new SxbOptionalLongV1T[candles.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalLongV1T wrapper = new SxbOptionalLongV1T();
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle != null) {
          wrapper.setHasValue(true);
          wrapper.setValue(candle.endDayId());
        }
        encoded[index] = wrapper;
      }
      request.setCandleEndDays(encoded);
    }
    setNullableString(
        range == null ? null : range.name(),
        request::setHasRange,
        request::setRangeIsNull,
        request::setRange);
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T overlayRequest(
      String instrumentId,
      long currentDayId,
      long currentTick,
      List<PriceChartOverlayProjectionV1.InputV1> inputs) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.OverlayProjection);
    setNullableString(
        instrumentId,
        request::setHasInstrumentId,
        request::setInstrumentIdIsNull,
        request::setInstrumentId);
    request.setCurrentDayId(currentDayId);
    request.setCurrentTick(currentTick);
    request.setHasOverlayProjectionInputs(true);
    if (inputs == null) {
      request.setOverlayProjectionInputsIsNull(true);
    } else {
      SxbOptionalPriceChartProjectionsOverlayInputRequestV1T[] encoded =
          new SxbOptionalPriceChartProjectionsOverlayInputRequestV1T[inputs.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsOverlayInputRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsOverlayInputRequestV1T();
        PriceChartOverlayProjectionV1.InputV1 input = inputs.get(index);
        if (input != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsOverlayInputRequestV1T value =
              new SxbPriceChartProjectionsOverlayInputRequestV1T();
          setNullableString(
              input.instrumentId(),
              value::setHasInstrumentId,
              value::setInstrumentIdIsNull,
              value::setInstrumentId);
          setNullableString(
              input.kind().name(), value::setHasKind, value::setKindIsNull, value::setKind);
          value.setPriceRaw(input.priceRaw());
          value.setDayId(input.dayId());
          value.setTick(input.tick());
          setNullableString(
              input.sourceId(),
              value::setHasSourceId,
              value::setSourceIdIsNull,
              value::setSourceId);
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
      request.setOverlayProjectionInputs(encoded);
    }
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T eventMarkerRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      List<PriceChartEventMarkerProjectionV1.InputV1> inputs) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request =
        request(SxbPriceChartProjectionsRequestV1KindV1.EventMarkerProjection);
    request.setHasEventMarkerProjectionCandles(true);
    if (candles == null) {
      request.setEventMarkerProjectionCandlesIsNull(true);
    } else {
      SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T[] encoded =
          new SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T[candles.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T();
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsMarkerCandleRequestV1T value =
              new SxbPriceChartProjectionsMarkerCandleRequestV1T();
          value.setStartDayId(candle.startDayId());
          value.setEndDayId(candle.endDayId());
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
      request.setEventMarkerProjectionCandles(encoded);
    }
    request.setHasEventMarkerProjectionInputs(true);
    if (inputs == null) {
      request.setEventMarkerProjectionInputsIsNull(true);
    } else {
      SxbOptionalPriceChartProjectionsMarkerInputRequestV1T[] encoded =
          new SxbOptionalPriceChartProjectionsMarkerInputRequestV1T[inputs.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsMarkerInputRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsMarkerInputRequestV1T();
        PriceChartEventMarkerProjectionV1.InputV1 input = inputs.get(index);
        if (input != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsMarkerInputRequestV1T value =
              new SxbPriceChartProjectionsMarkerInputRequestV1T();
          value.setSourceDay(input.sourceDay());
          value.setPressureDeltaBps(input.pressureDeltaBps());
          setNullableString(
              input.sourceId(),
              value::setHasSourceId,
              value::setSourceIdIsNull,
              value::setSourceId);
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
      request.setEventMarkerProjectionInputs(encoded);
    }
    return request;
  }

  private static SxbOp136CalculatePriceChartProjectionRequestV1T renderSeriesRequest(
      int tag,
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartIndicatorV1 indicator,
      int startInclusive,
      int endExclusive) {
    SxbOp136CalculatePriceChartProjectionRequestV1T request = request(tag);
    boolean visible = tag == SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuildVisible;
    SxbOptionalPriceChartProjectionsRenderCandleRequestV1T[] encoded = null;
    boolean candlesNull = candles == null;
    if (!candlesNull) {
      encoded = new SxbOptionalPriceChartProjectionsRenderCandleRequestV1T[candles.size()];
      for (int index = 0; index < encoded.length; index++) {
        SxbOptionalPriceChartProjectionsRenderCandleRequestV1T wrapper =
            new SxbOptionalPriceChartProjectionsRenderCandleRequestV1T();
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle != null) {
          wrapper.setHasValue(true);
          SxbPriceChartProjectionsRenderCandleRequestV1T value =
              new SxbPriceChartProjectionsRenderCandleRequestV1T();
          value.setLow(candle.low());
          value.setHigh(candle.high());
          value.setClose(candle.close());
          wrapper.setValue(value);
        }
        encoded[index] = wrapper;
      }
    }
    if (visible) {
      request.setHasRenderSeriesBuildVisibleCandles(true);
      if (candlesNull) {
        request.setRenderSeriesBuildVisibleCandlesIsNull(true);
      } else {
        request.setRenderSeriesBuildVisibleCandles(encoded);
      }
      request.setStartInclusive(startInclusive);
      request.setEndExclusive(endExclusive);
    } else {
      request.setHasRenderSeriesBuildCandles(true);
      if (candlesNull) {
        request.setRenderSeriesBuildCandlesIsNull(true);
      } else {
        request.setRenderSeriesBuildCandles(encoded);
      }
    }
    setNullableString(
        indicator == null ? null : indicator.name(),
        request::setHasIndicator,
        request::setIndicatorIsNull,
        request::setIndicator);
    return request;
  }

  private static void setNullableString(
      String value,
      Consumer<Boolean> setHas,
      Consumer<Boolean> setIsNull,
      Consumer<String> setValue) {
    setHas.accept(Boolean.TRUE);
    if (value == null) {
      setIsNull.accept(Boolean.TRUE);
    } else {
      setValue.accept(value);
    }
  }

  private static <T> T execute(
      SxbOp136CalculatePriceChartProjectionRequestV1T request,
      String expectedOperation,
      int expectedResultKind,
      PriceChartProjectionTransportV1.Call nativeCall,
      ResultDecoder<T> decoder) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(nativeCall.invoke(request), "price chart projection response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart projection native call failed", failure);
    }
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("price chart projection failure payload is inconsistent");
      }
      throw domainFailure(diagnostic);
    }
    if (response.getStatus() != LiveStatus.CALCULATED) {
      throw new IllegalStateException("price chart projection success payload is inconsistent");
    }
    if (response.getSchemaVersion() != 1L) {
      throw new IllegalStateException("price chart projection schemaVersion is unsupported");
    }
    final sxb.protocol.SxbOp136CalculatePriceChartProjectionResultV1T payload;
    try {
      payload = GeneratedLiveOperationBindingsV1.requireResultOp136(response);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("price chart projection result is invalid", failure);
    }
    if (!expectedOperation.equals(payload.getOperation())) {
      throw new IllegalStateException("price chart projection operation is inconsistent");
    }
    SxbPriceChartProjectionsResultViewV1T result = payload.getResult();
    if (result == null || result.getKind() != expectedResultKind) {
      throw new IllegalStateException("price chart projection result kind is inconsistent");
    }
    return decoder.decode(result);
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> parseProjectedSeries(
      SxbPriceChartProjectionsResultViewV1T result) {
    SxbPriceChartProjectionsCandleViewV1T[] rawCandles = result.getCandles();
    if (rawCandles == null) {
      throw new IllegalStateException("projected candles are missing");
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        new ArrayList<PriceChartProjectedSeriesV1.CandleV1>(rawCandles.length);
    for (SxbPriceChartProjectionsCandleViewV1T candle : rawCandles) {
      if (candle == null) {
        throw new IllegalStateException("projected candle is missing");
      }
      long startDayId = candle.getStartDayId();
      long startTick = candle.getStartTick();
      long endDayId = candle.getEndDayId();
      long endTick = candle.getEndTick();
      long open = candle.getOpen();
      long high = candle.getHigh();
      long low = candle.getLow();
      long close = candle.getClose();
      long volumeUnits = candle.getVolumeUnits();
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

  private static PriceChartViewportV1 parseViewport(SxbPriceChartProjectionsResultViewV1T result) {
    int totalPoints = result.getTotalPoints();
    int configuredVisiblePoints = result.getConfiguredVisiblePoints();
    int visiblePointCount = result.getVisiblePointCount();
    int startIndex = result.getStartIndex();
    int endExclusive = result.getEndExclusive();
    boolean atLatest = result.getAtLatest();
    boolean canPanOlder = result.getCanPanOlder();
    boolean canPanNewer = result.getCanPanNewer();
    boolean canZoomIn = result.getCanZoomIn();
    boolean canZoomOut = result.getCanZoomOut();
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

  private static PriceChartPriceViewportV1 parsePriceViewport(
      SxbPriceChartProjectionsResultViewV1T result) {
    double zoom = Double.longBitsToDouble(result.getZoomBits());
    double centerOffsetRatio = Double.longBitsToDouble(result.getCenterOffsetBits());
    boolean automatic = result.getAutomatic();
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

  private static PriceChartPriceViewportV1.RangeV1 parsePriceRange(
      SxbPriceChartProjectionsResultViewV1T result) {
    long minimum = result.getMinimum();
    long maximum = result.getMaximum();
    long span = result.getSpan();
    if (minimum < 1L
        || maximum > Price.MAX_RAW
        || maximum <= minimum
        || span != maximum - minimum) {
      throw new IllegalStateException("price range projection semantics are inconsistent");
    }
    return new PriceChartPriceViewportV1.RangeV1(minimum, maximum, span);
  }

  private static List<PriceChartOverlayProjectionV1.OverlayV1> parseOverlays(
      SxbPriceChartProjectionsResultViewV1T result) {
    SxbPriceChartProjectionsOverlayViewV1T[] rawOverlays = result.getOverlays();
    if (rawOverlays == null) {
      throw new IllegalStateException("overlays are missing");
    }
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        new ArrayList<PriceChartOverlayProjectionV1.OverlayV1>(rawOverlays.length);
    for (SxbPriceChartProjectionsOverlayViewV1T overlay : rawOverlays) {
      if (overlay == null) {
        throw new IllegalStateException("overlay is missing");
      }
      PriceChartOverlayProjectionV1.Kind kind;
      try {
        kind = PriceChartOverlayProjectionV1.Kind.valueOf(requireString(overlay.getKind(), "kind"));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException("overlay kind is unsupported", failure);
      }
      OptionalLong ageTicks =
          overlay.getHasAgeTicks() ? OptionalLong.of(overlay.getAgeTicks()) : OptionalLong.empty();
      long priceRaw = overlay.getPriceRaw();
      long dayId = overlay.getDayId();
      long tick = overlay.getTick();
      String sourceId = requireString(overlay.getSourceId(), "sourceId");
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
      SxbPriceChartProjectionsResultViewV1T result) {
    SxbPriceChartProjectionsMarkerViewV1T[] rawMarkers = result.getMarkers();
    if (rawMarkers == null) {
      throw new IllegalStateException("markers are missing");
    }
    List<PriceChartEventMarkerProjectionV1.MarkerV1> markers =
        new ArrayList<PriceChartEventMarkerProjectionV1.MarkerV1>(rawMarkers.length);
    for (SxbPriceChartProjectionsMarkerViewV1T marker : rawMarkers) {
      if (marker == null) {
        throw new IllegalStateException("event marker is missing");
      }
      int candleIndex = marker.getCandleIndex();
      long sourceDay = marker.getSourceDay();
      int count = marker.getCount();
      long netPressureBps = marker.getNetPressureBps();
      String sourceId = requireString(marker.getSourceId(), "sourceId");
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
      SxbPriceChartProjectionsResultViewV1T result, PriceChartIndicatorV1 requestedIndicator) {
    List<Long> closes = longList(result.getCloses(), "closes");
    List<OptionalLong> movingAverage5 =
        optionalLongList(result.getMovingAverage5(), "movingAverage5");
    List<OptionalLong> movingAverage10 =
        optionalLongList(result.getMovingAverage10(), "movingAverage10");
    List<OptionalLong> movingAverage20 =
        optionalLongList(result.getMovingAverage20(), "movingAverage20");
    PriceChartTechnicalIndicatorsV1.MacdSeries macd = null;
    SxbPriceChartProjectionsMacdViewV1T rawMacd = result.getMacd();
    if (rawMacd != null) {
      macd =
          new PriceChartTechnicalIndicatorsV1.MacdSeries(
              optionalLongList(rawMacd.getDif(), "dif"),
              optionalLongList(rawMacd.getDea(), "dea"),
              optionalLongList(rawMacd.getHistogram(), "histogram"));
    }
    PriceChartTechnicalIndicatorsV1.KdjSeries kdj = null;
    SxbPriceChartProjectionsKdjViewV1T rawKdj = result.getKdj();
    if (rawKdj != null) {
      kdj =
          new PriceChartTechnicalIndicatorsV1.KdjSeries(
              optionalLongList(rawKdj.getK(), "k"),
              optionalLongList(rawKdj.getD(), "d"),
              optionalLongList(rawKdj.getJ(), "j"));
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
    long minimumRaw = result.getMinimumRaw();
    long maximumRaw = result.getMaximumRaw();
    long renderMinimumRaw = result.getRenderMinimumRaw();
    long renderMaximumRaw = result.getRenderMaximumRaw();
    long priceSpanRaw = result.getPriceSpanRaw();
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

  private static List<Long> longList(long[] raw, String label) {
    if (raw == null) {
      throw new IllegalStateException(label + " are missing");
    }
    List<Long> result = new ArrayList<Long>(raw.length);
    for (long element : raw) {
      result.add(Long.valueOf(element));
    }
    return unmodifiableList(result);
  }

  private static List<OptionalLong> optionalLongList(SxbOptionalLongV1T[] raw, String label) {
    if (raw == null) {
      throw new IllegalStateException(label + " are missing");
    }
    List<OptionalLong> result = new ArrayList<OptionalLong>(raw.length);
    for (SxbOptionalLongV1T element : raw) {
      if (element == null) {
        throw new IllegalStateException(label + " contains a null element");
      }
      result.add(
          element.getHasValue() ? OptionalLong.of(element.getValue()) : OptionalLong.empty());
    }
    return unmodifiableList(result);
  }

  private static String requireString(String value, String label) {
    if (value == null) {
      throw new IllegalStateException(label + " must be a string");
    }
    return value;
  }

  private static <T> List<T> unmodifiableList(List<T> values) {
    return Collections.unmodifiableList(new ArrayList<T>(values));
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
    T decode(SxbPriceChartProjectionsResultViewV1T result);
  }
}
