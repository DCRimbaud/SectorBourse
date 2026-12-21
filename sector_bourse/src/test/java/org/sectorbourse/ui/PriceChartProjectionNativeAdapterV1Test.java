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

class PriceChartProjectionNativeAdapterV1Test {
  @BeforeAll
  static void installTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void projectedSeriesSerializesCanonicalRequestAndRebuildsExtremes() {
    AtomicReference<String> captured = new AtomicReference<String>();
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
              return PriceChartProjectionPreviewTransportV1.calculateJson(request);
            });

    assertEquals(
        "{\"operation\":\"PROJECTED_SERIES\",\"samples\":["
            + "{\"dayId\":1,\"tick\":0,\"priceRaw\":10,\"marketActivityVolumeUnits\":100},"
            + "{\"dayId\":1,\"tick\":1,\"priceRaw\":12,\"marketActivityVolumeUnits\":200},"
            + "{\"dayId\":2,\"tick\":0,\"priceRaw\":13,\"marketActivityVolumeUnits\":0}],"
            + "\"extremes\":[{\"dayId\":2,\"tick\":0,\"priceRaw\":15}],"
            + "\"period\":\"DAY\",\"maximumPoints\":10}",
        captured.get());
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
                  assertTrue(request.contains("\"samples\":null"));
                  return PriceChartProjectionPreviewTransportV1.calculateJson(request);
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
    AtomicReference<String> zoomRequest = new AtomicReference<String>();
    PriceChartViewportV1 zoomed =
        PriceChartProjectionNativeAdapterV1.viewportZoomAt(
            created,
            0.25f,
            true,
            request -> {
              zoomRequest.set(request);
              return PriceChartProjectionPreviewTransportV1.calculateJson(request);
            });
    assertEquals(36, zoomed.visiblePointCount());
    assertEquals(81, zoomed.startIndex());
    assertEquals(117, zoomed.endExclusive());
    assertFalse(zoomed.isAtLatest());
    assertTrue(zoomRequest.get().contains("\"anchorRatioBits\":1048576000"));
    assertTrue(zoomRequest.get().contains("\"zoomIn\":true"));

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

    AtomicReference<String> captured = new AtomicReference<String>();
    PriceChartPriceViewportV1.RangeV1 applied =
        PriceChartProjectionNativeAdapterV1.priceViewportApply(
            zoomed,
            10_000L,
            20_000L,
            request -> {
              captured.set(request);
              return PriceChartProjectionPreviewTransportV1.calculateJson(request);
            });
    assertEquals(8_696L, applied.span());
    assertTrue(captured.get().contains("\"zoomBits\":4607857958744122982"));
    assertTrue(captured.get().contains("\"centerOffsetBits\":-4638511807512159977"));
  }

  @Test
  void overlayAndEventRequestsKeepNullableFieldsAndStableOrdering() {
    AtomicReference<String> overlayRequest = new AtomicReference<String>();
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
              return PriceChartProjectionPreviewTransportV1.calculateJson(request);
            });
    assertEquals(2, overlays.size());
    assertEquals("buy", overlays.get(0).sourceId());
    assertEquals("b", overlays.get(1).sourceId());
    assertFalse(overlays.get(0).ageTicks().isPresent());
    assertEquals(0L, overlays.get(1).ageTicks().getAsLong());
    assertTrue(overlayRequest.get().contains("\"instrumentId\":\"eq.current\""));
    assertTrue(overlayRequest.get().contains("\"dayId\":-1,\"tick\":-1"));

    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.overlayProject(
                null,
                0L,
                0L,
                Collections.<PriceChartOverlayProjectionV1.InputV1>emptyList(),
                request -> {
                  assertTrue(request.contains("\"instrumentId\":null"));
                  return PriceChartProjectionPreviewTransportV1.calculateJson(request);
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

    AtomicReference<String> captured = new AtomicReference<String>();
    PriceChartProjectionNativeAdapterV1.renderSeriesBuildVisible(
        forty,
        20,
        30,
        PriceChartIndicatorV1.KDJ,
        request -> {
          captured.set(request);
          return PriceChartProjectionPreviewTransportV1.calculateJson(request);
        });
    assertTrue(captured.get().contains("\"startInclusive\":20,\"endExclusive\":30"));
    assertTrue(captured.get().contains("\"indicator\":\"KDJ\""));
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
    List<String> malformed =
        Arrays.asList(
            "null",
            "{}",
            "{\"schemaVersion\":1,\"schemaVersion\":1,\"status\":\"CALCULATED\","
                + "\"operation\":\"PROJECTED_SERIES\",\"diagnosticCode\":null,"
                + "\"result\":{\"kind\":\"PROJECTED_SERIES\",\"candles\":[]}}",
            "{\"schemaVersion\":2,\"status\":\"CALCULATED\","
                + "\"operation\":\"PROJECTED_SERIES\",\"diagnosticCode\":null,"
                + "\"result\":{\"kind\":\"PROJECTED_SERIES\",\"candles\":[]}}",
            "{\"schemaVersion\":1,\"status\":\"CALCULATED\","
                + "\"operation\":\"VIEWPORT_INITIAL\",\"diagnosticCode\":null,"
                + "\"result\":{\"kind\":\"PROJECTED_SERIES\",\"candles\":[]}}",
            "{\"schemaVersion\":1,\"status\":\"CALCULATED\","
                + "\"operation\":\"PROJECTED_SERIES\",\"diagnosticCode\":null,"
                + "\"result\":{\"kind\":\"PROJECTED_SERIES\",\"candles\":[],\"extra\":1}}",
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                + "\"operation\":\"PROJECTED_SERIES\","
                + "\"diagnosticCode\":\"SXB-PRICE-CHART-PROJECTION-ORDER\","
                + "\"result\":{}}",
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                + "\"operation\":\"PROJECTED_SERIES\","
                + "\"diagnosticCode\":\"SXB-UNKNOWN\",\"result\":null}",
            "{");
    for (String response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartProjectionNativeAdapterV1.projectedSeries(
                  samples,
                  Collections.<PriceChartProjectedSeriesV1.ExtremumV1>emptyList(),
                  PriceChartPeriodV1.DAY,
                  1,
                  request -> response),
          response);
    }

    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.viewportInitial(
                10,
                request ->
                    success(
                        "VIEWPORT_INITIAL",
                        "VIEWPORT",
                        "{\"kind\":\"VIEWPORT\",\"totalPoints\":10,"
                            + "\"configuredVisiblePoints\":10,\"visiblePointCount\":10,"
                            + "\"startIndex\":1,\"endExclusive\":10,\"atLatest\":true,"
                            + "\"canPanOlder\":true,\"canPanNewer\":false,"
                            + "\"canZoomIn\":false,\"canZoomOut\":false}")));
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.priceViewportApply(
                PriceChartPriceViewportV1.initial(),
                10L,
                20L,
                request ->
                    success(
                        "PRICE_VIEWPORT_APPLY",
                        "PRICE_RANGE",
                        "{\"kind\":\"PRICE_RANGE\",\"minimum\":10,"
                            + "\"maximum\":20,\"span\":11}")));
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartProjectionNativeAdapterV1.renderSeriesBuild(
                sequentialCandles(2),
                PriceChartIndicatorV1.MACD,
                request ->
                    success(
                        "RENDER_SERIES_BUILD",
                        "RENDER_SERIES",
                        "{\"kind\":\"RENDER_SERIES\",\"closes\":[100,101],"
                            + "\"movingAverage5\":[null,null],"
                            + "\"movingAverage10\":[null,null],"
                            + "\"movingAverage20\":[null,null],"
                            + "\"macd\":null,\"kdj\":null,"
                            + "\"minimumRaw\":100,\"maximumRaw\":101,"
                            + "\"renderMinimumRaw\":50,\"renderMaximumRaw\":151,"
                            + "\"priceSpanRaw\":101}")));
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

    PriceChartProjectionStrictJsonParserV1.parseObject("{\"value\":null}");
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartProjectionStrictJsonParserV1.parseObject("{\"a\":1,\"a\":1}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartProjectionStrictJsonParserV1.parseObject("{\"a\":1.0}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartProjectionStrictJsonParserV1.parseObject("{\"a\":1} trailing"));
  }

  private static String success(String operation, String kind, String resultBody) {
    assertTrue(resultBody.contains("\"kind\":\"" + kind + "\""));
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
        + operation
        + "\",\"diagnosticCode\":null,\"result\":"
        + resultBody
        + "}";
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
