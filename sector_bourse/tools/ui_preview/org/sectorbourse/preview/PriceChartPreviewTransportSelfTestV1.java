/*
 * 测试职责：直接核对预览 ABI135 夹具与 Rust 冻结向量，并经过生产 Java 薄适配器验证解析闭环。
 * 边界：只编译并运行于 tools/ui_preview，不加载 DLL、不启动游戏、不写任何预览 PNG。
 */
package org.sectorbourse.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartAxisScaleV1;
import org.sectorbourse.ui.PriceChartMovingAverageV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;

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
