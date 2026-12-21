/*
 * 测试职责：直接核对预览 ABI135/136 夹具与 Rust 冻结向量，并经过生产 Java 薄适配器验证解析闭环。
 * 边界：只编译并运行于 tools/ui_preview，不加载 DLL、不启动游戏、不写任何预览 PNG。
 */
package org.sectorbourse.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartAxisScaleV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartMovingAverageV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;
import org.sectorbourse.ui.PriceChartViewportPresetV1;
import org.sectorbourse.ui.PriceChartViewportV1;

/** 预览图表传输的独立定向自检入口。 */
public final class PriceChartPreviewTransportSelfTestV1 {
  private static int checks;

  private PriceChartPreviewTransportSelfTestV1() {}

  /** 运行全部冻结向量与适配器闭环检查。 */
  public static void main(String[] args) {
    PriceChartPreviewTransportV1.install();
    verifyMovingAverage();
    verifyMacd();
    verifyKdj();
    verifyAxisScale();
    verifyAxisModel();
    verifyProjectedSeries();
    verifyViewports();
    verifyPriceViewport();
    verifyOverlaysAndEventMarkers();
    verifyRenderSeries();
    verifyProjectionRequestFailures();
    System.out.println("PREVIEW_CHART_TRANSPORT_SELF_TEST=PASS checks=" + checks);
  }

  private static void verifyMovingAverage() {
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\"MOVING_AVERAGE\","
            + "\"diagnosticCode\":null,\"result\":{\"kind\":\"MOVING_AVERAGE\","
            + "\"values\":[null,null,20,30]}}",
        PriceChartPreviewTransportV1.calculateJson(
            "{\"operation\":\"MOVING_AVERAGE\",\"values\":[10,20,30,40],\"period\":3}"));
    List<OptionalLong> rounded = PriceChartMovingAverageV1.calculate(Arrays.asList(1L, 2L, 2L), 3);
    assertEquals(OptionalLong.empty(), rounded.get(0));
    assertEquals(OptionalLong.of(1L), rounded.get(2));
    assertEquals(
        OptionalLong.of(20L),
        PriceChartMovingAverageV1.calculate(Arrays.asList(10L, 20L, 30L, 40L), 3).get(2));
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":\"MOVING_AVERAGE\","
            + "\"diagnosticCode\":\"SXB-PRICE-CHART-MA-OVERFLOW\",\"result\":null}",
        PriceChartPreviewTransportV1.calculateJson(
            "{\"operation\":\"MOVING_AVERAGE\","
                + "\"values\":[9223372036854775807,1,0],\"period\":2}"));
  }

  private static void verifyMacd() {
    PriceChartTechnicalIndicatorsV1.MacdSeries series =
        PriceChartTechnicalIndicatorsV1.macd(increasing(40));
    assertEquals(40, series.dif().size());
    assertTrue(series.dif().subList(0, 25).stream().noneMatch(OptionalLong::isPresent));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(528L),
            OptionalLong.of(541L),
            OptionalLong.of(553L),
            OptionalLong.of(564L),
            OptionalLong.of(574L),
            OptionalLong.of(583L),
            OptionalLong.of(592L),
            OptionalLong.of(600L),
            OptionalLong.of(608L),
            OptionalLong.of(615L),
            OptionalLong.of(622L),
            OptionalLong.of(628L),
            OptionalLong.of(634L),
            OptionalLong.of(639L),
            OptionalLong.of(644L)),
        series.dif().subList(25, 40));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(459L),
            OptionalLong.of(475L),
            OptionalLong.of(490L),
            OptionalLong.of(504L),
            OptionalLong.of(518L),
            OptionalLong.of(531L),
            OptionalLong.of(543L),
            OptionalLong.of(554L),
            OptionalLong.of(564L),
            OptionalLong.of(574L),
            OptionalLong.of(583L),
            OptionalLong.of(592L),
            OptionalLong.of(600L),
            OptionalLong.of(607L),
            OptionalLong.of(614L)),
        series.dea().subList(25, 40));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(138L),
            OptionalLong.of(132L),
            OptionalLong.of(126L),
            OptionalLong.of(120L),
            OptionalLong.of(112L),
            OptionalLong.of(104L),
            OptionalLong.of(98L),
            OptionalLong.of(92L),
            OptionalLong.of(88L),
            OptionalLong.of(82L),
            OptionalLong.of(78L),
            OptionalLong.of(72L),
            OptionalLong.of(68L),
            OptionalLong.of(64L),
            OptionalLong.of(60L)),
        series.histogram().subList(25, 40));

    List<Long> extreme = new ArrayList<Long>(26);
    for (int index = 0; index < 26; index++) {
      extreme.add(Long.valueOf(index % 2 == 0 ? Long.MAX_VALUE : 1L));
    }
    PriceChartTechnicalIndicatorsV1.MacdSeries wrapped =
        PriceChartTechnicalIndicatorsV1.macd(extreme);
    assertEquals(OptionalLong.of(-40_996_598_697_790_331L), wrapped.dif().get(25));
    assertEquals(OptionalLong.of(-41_580_975_140_847_700L), wrapped.dea().get(25));
    assertEquals(OptionalLong.of(1_168_752_886_114_738L), wrapped.histogram().get(25));
  }

  private static void verifyKdj() {
    PriceChartTechnicalIndicatorsV1.KdjSeries series =
        PriceChartTechnicalIndicatorsV1.kdj(increasing(20));
    assertTrue(series.k().subList(0, 8).stream().noneMatch(OptionalLong::isPresent));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(6666L),
            OptionalLong.of(7777L),
            OptionalLong.of(8518L),
            OptionalLong.of(9012L),
            OptionalLong.of(9341L),
            OptionalLong.of(9560L),
            OptionalLong.of(9706L),
            OptionalLong.of(9804L),
            OptionalLong.of(9869L),
            OptionalLong.of(9912L),
            OptionalLong.of(9941L),
            OptionalLong.of(9960L)),
        series.k().subList(8, 20));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(5555L),
            OptionalLong.of(6295L),
            OptionalLong.of(7036L),
            OptionalLong.of(7694L),
            OptionalLong.of(8243L),
            OptionalLong.of(8682L),
            OptionalLong.of(9023L),
            OptionalLong.of(9283L),
            OptionalLong.of(9478L),
            OptionalLong.of(9622L),
            OptionalLong.of(9728L),
            OptionalLong.of(9805L)),
        series.d().subList(8, 20));
    assertEquals(
        Arrays.asList(
            OptionalLong.of(8888L),
            OptionalLong.of(10741L),
            OptionalLong.of(11482L),
            OptionalLong.of(11648L),
            OptionalLong.of(11537L),
            OptionalLong.of(11316L),
            OptionalLong.of(11072L),
            OptionalLong.of(10846L),
            OptionalLong.of(10651L),
            OptionalLong.of(10492L),
            OptionalLong.of(10367L),
            OptionalLong.of(10270L)),
        series.j().subList(8, 20));

    PriceChartTechnicalIndicatorsV1.KdjSeries flat =
        PriceChartTechnicalIndicatorsV1.kdj(
            Arrays.asList(100L, 100L, 100L, 100L, 100L, 100L, 100L, 100L, 100L, 100L));
    assertEquals(OptionalLong.of(5000L), flat.k().get(8));
    assertEquals(OptionalLong.of(5000L), flat.k().get(9));
    PriceChartTechnicalIndicatorsV1.KdjSeries wrapped =
        PriceChartTechnicalIndicatorsV1.kdj(
            Arrays.asList(
                Long.MAX_VALUE,
                1L,
                Long.MAX_VALUE,
                1L,
                Long.MAX_VALUE,
                1L,
                Long.MAX_VALUE,
                1L,
                Long.MAX_VALUE,
                1L));
    assertEquals(OptionalLong.of(3333L), wrapped.k().get(8));
    assertEquals(OptionalLong.of(2222L), wrapped.k().get(9));
    assertEquals(OptionalLong.of(4444L), wrapped.d().get(8));
    assertEquals(OptionalLong.of(3703L), wrapped.d().get(9));
    assertEquals(OptionalLong.of(1111L), wrapped.j().get(8));
    assertEquals(OptionalLong.of(-740L), wrapped.j().get(9));
  }

  private static void verifyAxisScale() {
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\"AXIS_TICKS\","
            + "\"diagnosticCode\":null,\"result\":{\"kind\":\"AXIS_TICKS\",\"ticks\":["
            + "{\"priceRaw\":600000,\"ratioBits\":1032862129},"
            + "{\"priceRaw\":800000,\"ratioBits\":1052002333},"
            + "{\"priceRaw\":1000000,\"ratioBits\":1059209447},"
            + "{\"priceRaw\":1200000,\"ratioBits\":1063935423}]}}",
        PriceChartPreviewTransportV1.calculateJson(
            "{\"operation\":\"AXIS_TICKS\",\"minimumRaw\":550000,"
                + "\"maximumRaw\":1260000,\"maximumTicks\":5}"));
    assertEquals(200_000L, PriceChartAxisScaleV1.niceStep(550_000L, 1_260_000L, 5));
    List<PriceChartAxisScaleV1.TickV1> ticks = PriceChartAxisScaleV1.ticks(550_000L, 1_260_000L, 5);
    assertEquals(4, ticks.size());
    assertEquals(1_032_862_129, Float.floatToRawIntBits(ticks.get(0).ratio()));
    assertEquals(1_063_935_423, Float.floatToRawIntBits(ticks.get(3).ratio()));

    List<PriceChartAxisScaleV1.TickV1> high =
        PriceChartAxisScaleV1.ticks(Long.MAX_VALUE / 2L, Long.MAX_VALUE - 1L, 5);
    assertEquals(5, high.size());
    assertEquals(5_000_000_000_000_000_000L, high.get(0).priceRaw());
    assertEquals(1_034_711_600, Float.floatToRawIntBits(high.get(0).ratio()));
    assertEquals(9_000_000_000_000_000_000L, high.get(4).priceRaw());
    assertEquals(1_064_540_593, Float.floatToRawIntBits(high.get(4).ratio()));
  }

  private static void verifyAxisModel() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(12);
    List<PriceChartAxisModelV1.AxisTickV1> ticks = PriceChartAxisModelV1.project(candles, 2, 11, 5);
    assertEquals(5, ticks.size());
    assertEquals("2:7202:2,4:7204:1,6:7206:0,8:7208:2,10:7210:1", axisTicksText(ticks));
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":\"AXIS_MODEL\","
            + "\"diagnosticCode\":\"SXB-PRICE-CHART-AXIS-MODEL-CANDLE\",\"result\":null}",
        PriceChartPreviewTransportV1.calculateJson(
            "{\"operation\":\"AXIS_MODEL\",\"candles\":[null,{\"dayId\":7202,\"tick\":2}],"
                + "\"startIndex\":0,\"endExclusive\":2,\"maximumTicks\":2}"));
  }

  private static void verifyProjectedSeries() {
    String projected =
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"PROJECTED_SERIES\",\"samples\":["
                + "{\"dayId\":1,\"tick\":0,\"priceRaw\":10,\"marketActivityVolumeUnits\":100},"
                + "{\"dayId\":1,\"tick\":1,\"priceRaw\":12,\"marketActivityVolumeUnits\":200},"
                + "{\"dayId\":2,\"tick\":0,\"priceRaw\":13,\"marketActivityVolumeUnits\":0}],"
                + "\"extremes\":[{\"dayId\":2,\"tick\":0,\"priceRaw\":15}],"
                + "\"period\":\"DAY\",\"maximumPoints\":10}");
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\"PROJECTED_SERIES\","
            + "\"diagnosticCode\":null,\"result\":{\"kind\":\"PROJECTED_SERIES\",\"candles\":["
            + "{\"startDayId\":1,\"startTick\":0,\"endDayId\":1,\"endTick\":1,"
            + "\"open\":10,\"high\":12,\"low\":10,\"close\":12,\"volumeUnits\":300},"
            + "{\"startDayId\":2,\"startTick\":0,\"endDayId\":2,\"endTick\":0,"
            + "\"open\":12,\"high\":15,\"low\":12,\"close\":13,\"volumeUnits\":0}]}}",
        projected);

    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            Arrays.asList(
                new PriceChartProjectedSeriesV1.SampleV1(1L, 0L, 10L, 100L),
                new PriceChartProjectedSeriesV1.SampleV1(1L, 1L, 12L, 200L),
                new PriceChartProjectedSeriesV1.SampleV1(2L, 0L, 13L, 0L)),
            Collections.singletonList(new PriceChartProjectedSeriesV1.ExtremumV1(2L, 0L, 15L)),
            PriceChartPeriodV1.DAY,
            10);
    assertEquals(2, candles.size());
    assertEquals(300L, candles.get(0).volumeUnits());
    assertEquals(15L, candles.get(1).high());
    assertEquals(12L, candles.get(1).open());
  }

  private static void verifyViewports() {
    String created =
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"VIEWPORT_CREATE\","
                + "\"totalPoints\":120,\"preferredVisiblePoints\":40}");
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\"VIEWPORT_CREATE\","
            + "\"diagnosticCode\":null,\"result\":{\"kind\":\"VIEWPORT\","
            + "\"totalPoints\":120,\"configuredVisiblePoints\":40,\"visiblePointCount\":40,"
            + "\"startIndex\":80,\"endExclusive\":120,\"atLatest\":true,"
            + "\"canPanOlder\":true,\"canPanNewer\":false,\"canZoomIn\":true,"
            + "\"canZoomOut\":true}}",
        created);

    PriceChartViewportV1 createdViewport = PriceChartViewportV1.create(120, 40);
    PriceChartViewportV1 zoomed = createdViewport.zoomAt(0.25f, true);
    assertEquals(36, zoomed.visiblePointCount());
    assertEquals(81, zoomed.startIndex());
    assertEquals(117, zoomed.endExclusive());
    assertTrue(!zoomed.isAtLatest());

    List<PriceChartProjectedSeriesV1.CandleV1> daily = dailyCandles(400);
    assertEquals(
        30,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.ONE_MONTH)
            .visiblePointCount());
    assertEquals(
        360,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.ONE_YEAR)
            .visiblePointCount());
  }

  private static void verifyPriceViewport() {
    String initial =
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"PRICE_VIEWPORT_INITIAL\"}");
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"CALCULATED\","
            + "\"operation\":\"PRICE_VIEWPORT_INITIAL\",\"diagnosticCode\":null,"
            + "\"result\":{\"kind\":\"PRICE_VIEWPORT\","
            + "\"zoomBits\":4607182418800017408,\"centerOffsetBits\":0,"
            + "\"automatic\":true}}",
        initial);

    PriceChartPriceViewportV1 viewport = PriceChartPriceViewportV1.initial();
    PriceChartPriceViewportV1 zoomed = viewport.zoomAt(0.25f, true, 10_000L, 20_000L);
    PriceChartPriceViewportV1.RangeV1 range = zoomed.apply(10_000L, 20_000L);
    assertEquals(10_326L, range.minimum());
    assertEquals(19_022L, range.maximum());
    assertEquals(8_696L, range.span());

    String zoomedJson =
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"PRICE_VIEWPORT_ZOOM_AT\","
                + "\"zoomBits\":4607182418800017408,\"centerOffsetBits\":0,"
                + "\"anchorRatioBits\":1048576000,\"zoomIn\":true,"
                + "\"baseMinimum\":10000,\"baseMaximum\":20000}");
    assertTrue(zoomedJson.contains("\"zoomBits\":4607857958744122982"));
    assertTrue(zoomedJson.contains("\"centerOffsetBits\":-4638511807512159977"));
  }

  private static void verifyOverlaysAndEventMarkers() {
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            "eq.current",
            1L,
            20L,
            Arrays.asList(
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current", PriceChartOverlayProjectionV1.Kind.BUY_FILL, 101L, 1L, 20L, "b"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current", PriceChartOverlayProjectionV1.Kind.BUY_FILL, 100L, 1L, 19L, "a"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_SELL,
                    120L,
                    -1L,
                    -1L,
                    "sell"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_BUY,
                    90L,
                    -1L,
                    -1L,
                    "buy"),
                new PriceChartOverlayProjectionV1.InputV1(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                    105L,
                    -1L,
                    -1L,
                    "mark")));
    assertEquals(5, overlays.size());
    assertEquals("mark", overlays.get(0).sourceId());
    assertEquals("buy", overlays.get(1).sourceId());
    assertEquals("sell", overlays.get(2).sourceId());
    assertEquals("a", overlays.get(3).sourceId());
    assertEquals(OptionalLong.of(0L), overlays.get(4).ageTicks());

    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectedSeriesV1.project(
            Arrays.asList(
                new PriceChartProjectedSeriesV1.SampleV1(10L, 0L, 100L, 1L),
                new PriceChartProjectedSeriesV1.SampleV1(11L, 0L, 101L, 1L),
                new PriceChartProjectedSeriesV1.SampleV1(12L, 0L, 102L, 1L)),
            PriceChartPeriodV1.DAY,
            8);
    List<PriceChartEventMarkerProjectionV1.MarkerV1> markers =
        PriceChartEventMarkerProjectionV1.project(
            candles,
            Arrays.asList(
                new PriceChartEventMarkerProjectionV1.InputV1(10L, 20L, "news-a"),
                new PriceChartEventMarkerProjectionV1.InputV1(12L, -5L, "news-b"),
                new PriceChartEventMarkerProjectionV1.InputV1(12L, 15L, "news-c")));
    assertEquals(2, markers.size());
    assertEquals(2, markers.get(1).count());
    assertEquals(10L, markers.get(1).netPressureBps());
  }

  private static void verifyRenderSeries() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = sequentialCandles(25);
    PriceChartRenderSeriesV1 series =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.NONE);
    assertEquals(25, series.closes().size());
    assertEquals(100L, series.minimumRaw());
    assertEquals(124L, series.maximumRaw());
    assertEquals(62L, series.renderMinimumRaw());
    assertEquals(162L, series.renderMaximumRaw());
    assertEquals(100L, series.priceSpanRaw());
    assertTrue(series.macd() == null);
    assertTrue(series.kdj() == null);

    PriceChartRenderSeriesV1 macd =
        PriceChartRenderSeriesV1.build(candles, PriceChartIndicatorV1.MACD);
    assertTrue(macd.macd() != null);
    assertTrue(macd.kdj() == null);

    PriceChartRenderSeriesV1 visible =
        PriceChartRenderSeriesV1.buildVisible(
            sequentialCandles(40), 20, 30, PriceChartIndicatorV1.NONE);
    assertEquals(10, visible.closes().size());
    assertTrue(visible.movingAverage20().get(0).isPresent());
  }

  private static void verifyProjectionRequestFailures() {
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
            + "\"operation\":\"PROJECTED_SERIES\","
            + "\"diagnosticCode\":\"SXB-PRICE-CHART-PROJECTION-SAMPLES-NULL\","
            + "\"result\":null}",
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"PROJECTED_SERIES\",\"samples\":null,"
                + "\"extremes\":[],\"period\":\"DAY\",\"maximumPoints\":1}"));
    assertEquals(
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,"
            + "\"diagnosticCode\":\"SXB-PRICE-CHART-PROJECTION-REQUEST\","
            + "\"result\":null}",
        PriceChartProjectionPreviewTransportV1.calculateJson(
            "{\"operation\":\"PROJECTED_SERIES\",\"extremes\":[],"
                + "\"period\":\"DAY\",\"maximumPoints\":1}"));
  }

  private static List<Long> increasing(int count) {
    List<Long> result = new ArrayList<Long>(count);
    for (int index = 1; index <= count; index++) {
      result.add(Long.valueOf((long) index * 100L));
    }
    return result;
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(count);
    for (int index = 0; index < count; index++) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(7200L + index, index % 3, 10_000L + index));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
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

  private static String axisTicksText(List<PriceChartAxisModelV1.AxisTickV1> ticks) {
    StringBuilder output = new StringBuilder();
    for (PriceChartAxisModelV1.AxisTickV1 tick : ticks) {
      if (output.length() > 0) {
        output.append(',');
      }
      output
          .append(tick.candleIndex())
          .append(':')
          .append(tick.dayId())
          .append(':')
          .append(tick.tick());
    }
    return output.toString();
  }

  private static void assertEquals(Object expected, Object actual) {
    checks++;
    if (!expected.equals(actual)) {
      throw new AssertionError("expected=" + expected + " actual=" + actual);
    }
  }

  private static void assertTrue(boolean condition) {
    checks++;
    if (!condition) {
      throw new AssertionError("condition was false");
    }
  }
}
