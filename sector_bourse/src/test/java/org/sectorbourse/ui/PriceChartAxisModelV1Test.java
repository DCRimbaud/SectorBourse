/*
 * 测试职责：验证轴模型 ABI135 的 null 蜡烛序列化、不可变锚点重建、失败映射和响应严格性。
 * 边界：锚点舍入与重复索引跳过算法由 Rust 冻结向量验证。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;

class PriceChartAxisModelV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void serializesNullableCandlesAndRebuildsImmutableAxisTicks() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(3);
    List<PriceChartProjectedSeriesV1.CandleV1> withNull =
        new ArrayList<PriceChartProjectedSeriesV1.CandleV1>();
    withNull.add(null);
    withNull.add(candles.get(0));
    AtomicReference<String> captured = new AtomicReference<String>();

    List<PriceChartAxisModelV1.AxisTickV1> ticks =
        PriceChartCalculationNativeAdapterV1.projectAxisModel(
            withNull,
            1,
            2,
            1,
            request -> {
              captured.set(request);
              return PriceChartTestSupportV1.success(
                  "AXIS_MODEL",
                  "{\"kind\":\"AXIS_MODEL\",\"ticks\":["
                      + "{\"candleIndex\":1,\"dayId\":10,\"tick\":0}]}");
            });

    assertEquals(
        "{\"operation\":\"AXIS_MODEL\",\"candles\":[null,{\"dayId\":10,\"tick\":0}],"
            + "\"startIndex\":1,\"endExclusive\":2,\"maximumTicks\":1}",
        captured.get());
    assertEquals(1, ticks.size());
    assertEquals(1, ticks.get(0).candleIndex());
    assertEquals(10L, ticks.get(0).dayId());
    assertEquals(0L, ticks.get(0).tick());
    assertThrows(UnsupportedOperationException.class, () -> ticks.add(ticks.get(0)));
  }

  @Test
  void mapsWindowAndCandleFailuresAndRejectsMalformedResponses() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(3);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(
                candles,
                0,
                4,
                3,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-WINDOW")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(
                candles,
                0,
                3,
                0,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS")));
    NullPointerException missingCandle =
        assertThrows(
            NullPointerException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.projectAxisModel(
                    candles,
                    0,
                    3,
                    2,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-CANDLE")));
    assertEquals("candle", missingCandle.getMessage());

    String valid =
        PriceChartTestSupportV1.success(
            "AXIS_MODEL",
            "{\"kind\":\"AXIS_MODEL\",\"ticks\":["
                + "{\"candleIndex\":0,\"dayId\":10,\"tick\":0}]}");
    String[] malformed = {
      valid.replace("\"tick\":0", "\"tick\":0,\"tick\":1"),
      valid.replace("\"dayId\":10", "\"dayId\":10,\"extra\":0"),
      valid.replace("\"candleIndex\":0", "\"candleIndex\":1.5"),
      valid.replace("\"ticks\":[", "\"ticks\":[null,"),
      valid.replace("\"kind\":\"AXIS_MODEL\"", "\"kind\":\"AXIS_TICKS\""),
      valid.replace("\"operation\":\"AXIS_MODEL\"", "\"operation\":\"MACD\""),
      valid.replace("\"diagnosticCode\":null", "\"diagnosticCode\":\"SXB-X\""),
    };
    for (String response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.projectAxisModel(
                  candles, 0, 3, 1, request -> response),
          response);
    }
    assertTrue(
        PriceChartCalculationNativeAdapterV1.axisModelRequest(candles, 0, 3, 3)
            .contains("\"dayId\":10"));
    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(null, 0, 1, 1, request -> valid));
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (int index = 0; index < count; index++) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(10L + index, 0L, 10_000L + index * Price.SCALE));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }
}
