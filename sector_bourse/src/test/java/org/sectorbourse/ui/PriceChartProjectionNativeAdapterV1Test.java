/*
 * 测试职责：验证 ABI136 薄适配器的严格请求、响应重建、领域诊断映射与无本地公式兜底。
 * 边界：使用离线预览夹具或显式响应桩，不加载原生库、不访问游戏或持久化状态。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.OperationResultHigh;
import sxb.protocol.OperationResultHighUnion;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp136CalculatePriceChartProjectionRequestV1T;
import sxb.protocol.SxbOp136CalculatePriceChartProjectionResultV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsOverlayInputRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsRequestV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1T;

class PriceChartProjectionNativeAdapterV1Test {
  @BeforeAll
  static void installTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void projectedSeriesSerializesCanonicalRequestAndRebuildsExtremes() {
    AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T> captured =
        new AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T>();
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectionNativeAdapterV1.projectedSeries(
            Arrays.asList(
                new PriceChartProjectedSeriesV1.SampleV1(1L, 0L, 10L, 100L),
                new PriceChartProjectedSeriesV1.SampleV1(1L, 1L, 12L, 200L),
                new PriceChartProjectedSeriesV1.SampleV1(2L, 0L, 13L, 0L)),
            Collections.singletonList(new PriceChartProjectedSeriesV1.ExtremumV1(2L, 0L, 15L)),
            PriceChartPeriodV1.DAY,
            10,
            request -> {
              captured.set(request);
              return PriceChartProjectionPreviewTransportV1.calculate(request);
            });

    assertEquals(SxbPriceChartProjectionsRequestV1KindV1.ProjectedSeries, captured.get().getTag());
    assertEquals(3, captured.get().getSamples().length);
    assertEquals(1L, captured.get().getSamples()[0].getValue().getDayId());
    assertEquals(200L, captured.get().getSamples()[1].getValue().getMarketActivityVolumeUnits());
    assertEquals(1, captured.get().getExtremes().length);
    assertEquals("DAY", captured.get().getPeriod());
    assertEquals(10, captured.get().getMaximumPoints());
    assertEquals(2, candles.size());
    assertEquals(300L, candles.get(0).volumeUnits());
    assertEquals(15L, candles.get(1).high());
    assertEquals(12L, candles.get(1).open());
    assertThrows(UnsupportedOperationException.class, () -> candles.clear());

    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.projectedSeries(
                null,
                Collections.<PriceChartProjectedSeriesV1.ExtremumV1>emptyList(),
                PriceChartPeriodV1.DAY,
                1,
                request -> {
                  assertTrue(request.getHasSamples());
                  assertTrue(request.getSamplesIsNull());
                  return PriceChartProjectionPreviewTransportV1.calculate(request);
                }));
  }

  @Test
  void viewportOperationsPreserveCanonicalStateAndAnchorBits() {
    PriceChartViewportV1 initial = PriceChartViewportV1.initial(12);
    assertEquals(12, initial.visiblePointCount());
    assertEquals(PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, initial.configuredVisiblePoints());
    assertEquals(0, initial.startIndex());
    assertEquals(12, initial.endExclusive());

    PriceChartViewportV1 created = PriceChartViewportV1.create(120, 40);
    AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T> zoomRequest =
        new AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T>();
    PriceChartViewportV1 zoomed =
        PriceChartProjectionNativeAdapterV1.viewportZoomAt(
            created,
            0.25f,
            true,
            request -> {
              zoomRequest.set(request);
              return PriceChartProjectionPreviewTransportV1.calculate(request);
            });
    assertEquals(36, zoomed.visiblePointCount());
    assertEquals(81, zoomed.startIndex());
    assertEquals(117, zoomed.endExclusive());
    assertFalse(zoomed.isAtLatest());
    assertEquals(
        SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomAt, zoomRequest.get().getTag());
    assertEquals(1048576000, zoomRequest.get().getAnchorRatioBits());
    assertTrue(zoomRequest.get().getZoomIn());

    PriceChartViewportV1 older = created.panOlder(500);
    assertEquals(0, older.startIndex());
    assertEquals(40, older.endExclusive());
    PriceChartViewportV1 followed = older.panNewer(500);
    assertEquals(80, followed.startIndex());
    assertEquals(120, followed.endExclusive());

    PriceChartViewportV1 preset =
        PriceChartViewportPresetV1.resolve(
            dailyCandles(400), PriceChartViewportPresetV1.RangeV1.ONE_YEAR);
    assertEquals(360, preset.visiblePointCount());
  }

  @Test
  void priceViewportUsesRawDoubleBitsAndMapsRangeSemantics() {
    PriceChartPriceViewportV1 initial = PriceChartPriceViewportV1.initial();
    assertTrue(initial.isAutomatic());
    assertEquals(4_607_182_418_800_017_408L, Double.doubleToRawLongBits(initial.zoomValue()));
    assertEquals(0L, Double.doubleToRawLongBits(initial.centerOffsetRatioValue()));

    PriceChartPriceViewportV1 zoomed = initial.zoomAt(0.25f, true, 10_000L, 20_000L);
    assertEquals(4_607_857_958_744_122_982L, Double.doubleToRawLongBits(zoomed.zoomValue()));
    assertEquals(
        -4_638_511_807_512_159_977L, Double.doubleToRawLongBits(zoomed.centerOffsetRatioValue()));
    PriceChartPriceViewportV1.RangeV1 range = zoomed.apply(10_000L, 20_000L);
    assertEquals(10_326L, range.minimum());
    assertEquals(19_022L, range.maximum());
    assertEquals(8_696L, range.span());

    AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T> captured =
        new AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T>();
    PriceChartPriceViewportV1.RangeV1 applied =
        PriceChartProjectionNativeAdapterV1.priceViewportApply(
            zoomed,
            10_000L,
            20_000L,
            request -> {
              captured.set(request);
              return PriceChartProjectionPreviewTransportV1.calculate(request);
            });
    assertEquals(8_696L, applied.span());
    assertEquals(4607857958744122982L, captured.get().getZoomBits());
    assertEquals(-4638511807512159977L, captured.get().getCenterOffsetBits());
  }

  @Test
  void overlayAndEventRequestsKeepNullableFieldsAndStableOrdering() {
    AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T> overlayRequest =
        new AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T>();
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartProjectionNativeAdapterV1.overlayProject(
            "eq.current",
            1L,
            20L,
            Arrays.asList(
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current", PriceChartOverlayProjectionV1.Kind.BUY_FILL, 101L, 1L, 20L, "b"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_BUY,
                    90L,
                    -1L,
                    -1L,
                    "buy"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.other",
                    PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                    105L,
                    -1L,
                    -1L,
                    "other")),
            request -> {
              overlayRequest.set(request);
              return PriceChartProjectionPreviewTransportV1.calculate(request);
            });
    assertEquals(2, overlays.size());
    assertEquals("buy", overlays.get(0).sourceId());
    assertEquals("b", overlays.get(1).sourceId());
    assertFalse(overlays.get(0).ageTicks().isPresent());
    assertEquals(0L, overlays.get(1).ageTicks().getAsLong());
    assertEquals("eq.current", overlayRequest.get().getInstrumentId());
    SxbOptionalPriceChartProjectionsOverlayInputRequestV1T encodedOverlay =
        overlayRequest.get().getOverlayProjectionInputs()[1];
    assertTrue(encodedOverlay.getHasValue());
    assertEquals(-1L, encodedOverlay.getValue().getDayId());
    assertEquals(-1L, encodedOverlay.getValue().getTick());

    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.overlayProject(
                null,
                0L,
                0L,
                Collections.<PriceChartOverlayProjectionV1.InputV1>emptyList(),
                request -> {
                  assertTrue(request.getHasInstrumentId());
                  assertTrue(request.getInstrumentIdIsNull());
                  return PriceChartProjectionPreviewTransportV1.calculate(request);
                }));

    List<PriceChartEventMarkerProjectionV1.MarkerV1> markers =
        PriceChartEventMarkerProjectionV1.project(
            dailyCandles(3),
            Arrays.asList(
                new PriceChartEventMarkerProjectionV1.InputV1(7200L, Long.MAX_VALUE, "first"),
                new PriceChartEventMarkerProjectionV1.InputV1(7200L, 1L, "second")));
    assertEquals(1, markers.size());
    assertEquals(2, markers.get(0).count());
    assertEquals(Long.MAX_VALUE, markers.get(0).netPressureBps());
    assertEquals("first", markers.get(0).sourceId());
  }

  @Test
  void renderSeriesBuildAndVisibleKeepFrozenRangesAndIndicatorSelection() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = sequentialCandles(25);
    PriceChartRenderSeriesV1 build =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.NONE);
    assertEquals(25, build.closes().size());
    assertEquals(100L, build.minimumRaw());
    assertEquals(124L, build.maximumRaw());
    assertEquals(62L, build.renderMinimumRaw());
    assertEquals(162L, build.renderMaximumRaw());
    assertEquals(100L, build.priceSpanRaw());
    assertNull(build.macd());
    assertNull(build.kdj());
    assertThrows(UnsupportedOperationException.class, () -> build.closes().add(1L));

    PriceChartRenderSeriesV1 macd =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.MACD);
    assertNotNull(macd.macd());
    assertNull(macd.kdj());
    assertEquals(25, macd.macd().dif().size());

    List<PriceChartProjectedSeriesV1.CandleV1> forty = sequentialCandles(40);
    PriceChartRenderSeriesV1 visible =
        PriceChartRenderSeriesV1.buildVisible(forty, 20, 30, PriceChartIndicatorV1.MACD);
    assertEquals(10, visible.closes().size());
    assertTrue(visible.movingAverage20().get(0).isPresent());
    assertEquals(10, visible.macd().histogram().size());

    AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T> captured =
        new AtomicReference<SxbOp136CalculatePriceChartProjectionRequestV1T>();
    PriceChartProjectionNativeAdapterV1.renderSeriesBuildVisible(
        forty,
        20,
        30,
        PriceChartIndicatorV1.KDJ,
        request -> {
          captured.set(request);
          return PriceChartProjectionPreviewTransportV1.calculate(request);
        });
    assertEquals(
        SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuildVisible, captured.get().getTag());
    assertEquals(20, captured.get().getStartInclusive());
    assertEquals(30, captured.get().getEndExclusive());
    assertEquals("KDJ", captured.get().getIndicator());
  }

  @Test
  void mapsStableDomainDiagnosticsToExistingRuntimeFailures() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartProjectedSeriesV1.project(
                Arrays.asList(
                    new PriceChartProjectedSeriesV1.SampleV1(1L, 1L, 10L),
                    new PriceChartProjectedSeriesV1.SampleV1(1L, 0L, 11L)),
                PriceChartPeriodV1.TICK,
                10));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartProjectedSeriesV1.project(
                Collections.singletonList(new PriceChartProjectedSeriesV1.SampleV1(1L, 0L, 10L)),
                PriceChartPeriodV1.DAY,
                0));
    assertThrows(IllegalArgumentException.class, () -> PriceChartViewportV1.initial(-1));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartViewportV1.initial(10).zoomAt(Float.NaN, true));
    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartProjectedSeriesV1.project(
                Collections.<PriceChartProjectedSeriesV1.SampleV1>emptyList(), null, 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartRenderSeriesV1.build(
                Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList(),
                PriceChartIndicatorV1.NONE));
  }

  @Test
  void rejectsMalformedOrSemanticallyInconsistentNativeResponses() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        Collections.singletonList(new PriceChartProjectedSeriesV1.SampleV1(1L, 0L, 10L));
    SxbPriceChartProjectionsResultViewV1T projected = new SxbPriceChartProjectionsResultViewV1T();
    projected.setKind(SxbPriceChartProjectionsResultViewV1KindV1.ProjectedSeries);
    projected.setCandles(new sxb.protocol.SxbPriceChartProjectionsCandleViewV1T[0]);
    ResponseEnvelopeV1T schemaMismatch =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.CALCULATED, null, projected);
    schemaMismatch.setSchemaVersion(2L);
    ResponseEnvelopeV1T wrongOperation =
        projectionEnvelope("VIEWPORT_INITIAL", LiveStatus.CALCULATED, null, projected);
    ResponseEnvelopeV1T wrongKind =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.CALCULATED, null, projected);
    projectionPayload(wrongKind)
        .getResult()
        .setKind(SxbPriceChartProjectionsResultViewV1KindV1.Viewport);
    ResponseEnvelopeV1T missingCandles =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.CALCULATED, null, projected);
    projectionPayload(missingCandles).getResult().setCandles(null);
    ResponseEnvelopeV1T wrongStatus =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.ERROR, null, projected);
    ResponseEnvelopeV1T unknownDiagnostic =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.INVALID_INPUT, "SXB-UNKNOWN", null);
    ResponseEnvelopeV1T missingDiagnostic =
        projectionEnvelope("PROJECTED_SERIES", LiveStatus.INVALID_INPUT, null, null);
    ResponseEnvelopeV1T[] malformed = {
      null,
      new ResponseEnvelopeV1T(),
      schemaMismatch,
      wrongOperation,
      wrongKind,
      missingCandles,
      wrongStatus,
      unknownDiagnostic,
      missingDiagnostic
    };
    for (ResponseEnvelopeV1T response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartProjectionNativeAdapterV1.projectedSeries(
                  samples,
                  Collections.<PriceChartProjectedSeriesV1.ExtremumV1>emptyList(),
                  PriceChartPeriodV1.DAY,
                  1,
                  request -> response));
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.projectedSeries(
                samples,
                Collections.<PriceChartProjectedSeriesV1.ExtremumV1>emptyList(),
                PriceChartPeriodV1.DAY,
                1,
                request ->
                    projectionEnvelope(
                        "PROJECTED_SERIES",
                        LiveStatus.INVALID_INPUT,
                        "SXB-PRICE-CHART-PROJECTION-ORDER",
                        null)));

    SxbPriceChartProjectionsResultViewV1T viewport = new SxbPriceChartProjectionsResultViewV1T();
    viewport.setKind(SxbPriceChartProjectionsResultViewV1KindV1.Viewport);
    viewport.setTotalPoints(10);
    viewport.setConfiguredVisiblePoints(10);
    viewport.setVisiblePointCount(10);
    viewport.setStartIndex(1);
    viewport.setEndExclusive(10);
    viewport.setAtLatest(true);
    viewport.setCanPanOlder(true);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.viewportInitial(
                10,
                request ->
                    projectionEnvelope("VIEWPORT_INITIAL", LiveStatus.CALCULATED, null, viewport)));

    SxbPriceChartProjectionsResultViewV1T priceRange = new SxbPriceChartProjectionsResultViewV1T();
    priceRange.setKind(SxbPriceChartProjectionsResultViewV1KindV1.PriceRange);
    priceRange.setMinimum(10L);
    priceRange.setMaximum(20L);
    priceRange.setSpan(11L);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.priceViewportApply(
                PriceChartPriceViewportV1.initial(),
                10L,
                20L,
                request ->
                    projectionEnvelope(
                        "PRICE_VIEWPORT_APPLY", LiveStatus.CALCULATED, null, priceRange)));

    SxbPriceChartProjectionsResultViewV1T render = new SxbPriceChartProjectionsResultViewV1T();
    render.setKind(SxbPriceChartProjectionsResultViewV1KindV1.RenderSeries);
    render.setCloses(new long[] {100L, 101L});
    render.setMinimumRaw(100L);
    render.setMaximumRaw(101L);
    render.setRenderMinimumRaw(50L);
    render.setRenderMaximumRaw(151L);
    render.setPriceSpanRaw(101L);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.renderSeriesBuild(
                sequentialCandles(2),
                PriceChartIndicatorV1.MACD,
                request ->
                    projectionEnvelope(
                        "RENDER_SERIES_BUILD", LiveStatus.CALCULATED, null, render)));
  }

  @Test
  void nativeFailureAndUnboundTransportFailClosedWithoutFallback() {
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.viewportInitial(
                10,
                request -> {
                  throw new LinkageError("native unavailable");
                }));
    assertThrows(
        IllegalStateException.class,
        () -> PriceChartProjectionNativeAdapterV1.viewportInitial(10, request -> null));
    assertThrows(NullPointerException.class, () -> PriceChartProjectionTransportV1.bind(null));
  }

  private static ResponseEnvelopeV1T projectionEnvelope(
      String operation,
      int status,
      String diagnosticCode,
      SxbPriceChartProjectionsResultViewV1T view) {
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    response.setStatus(status);
    response.setDiagnosticCode(diagnosticCode);
    if (view != null) {
      SxbOp136CalculatePriceChartProjectionResultV1T payload =
          new SxbOp136CalculatePriceChartProjectionResultV1T();
      payload.setOperation(operation);
      payload.setResult(view);
      OperationResultHighUnion union = new OperationResultHighUnion();
      union.setType(OperationResultHigh.SxbOp136CalculatePriceChartProjectionResultV1);
      union.setValue(payload);
      response.setHighResult(union);
    }
    return response;
  }

  private static SxbOp136CalculatePriceChartProjectionResultV1T projectionPayload(
      ResponseEnvelopeV1T response) {
    return (SxbOp136CalculatePriceChartProjectionResultV1T) response.getHighResult().getValue();
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> dailyCandles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(count);
    for (int index = 0; index < count; index++) {
      samples.add(new PriceChartProjectedSeriesV1.SampleV1(7200L + index, 0L, 10_000L + index));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> sequentialCandles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(count);
    for (int index = 0; index < count; index++) {
      samples.add(new PriceChartProjectedSeriesV1.SampleV1(index, 0L, 100L + index));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }
}
