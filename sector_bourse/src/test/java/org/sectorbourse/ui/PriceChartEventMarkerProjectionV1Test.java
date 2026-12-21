/*
 * 测试职责：验证真实事件按日映射到周期蜡烛、同日聚合和越界跳过。
 * 失败不变量：不生成假事件，不越界，不对压力值做价格解释。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PriceChartEventMarkerProjectionV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void eventsAggregateIntoTheirDailyBuckets() {
    List<PriceChartEventMarkerProjectionV1.MarkerV1> markers =
        PriceChartEventMarkerProjectionV1.project(
            candles(),
            Arrays.asList(
                new PriceChartEventMarkerProjectionV1.InputV1(10L, 20L, "news-a"),
                new PriceChartEventMarkerProjectionV1.InputV1(12L, -5L, "news-b"),
                new PriceChartEventMarkerProjectionV1.InputV1(12L, 15L, "news-c"),
                new PriceChartEventMarkerProjectionV1.InputV1(99L, 100L, "outside")));

    assertEquals(2, markers.size());
    assertEquals(0, markers.get(0).candleIndex());
    assertEquals(1, markers.get(0).count());
    assertEquals(20L, markers.get(0).netPressureBps());
    assertEquals(2, markers.get(1).candleIndex());
    assertEquals(2, markers.get(1).count());
    assertEquals(10L, markers.get(1).netPressureBps());
  }

  @Test
  void emptyInputsProduceNoFabricatedMarkers() {
    assertTrue(
        PriceChartEventMarkerProjectionV1.project(
                candles(), Collections.<PriceChartEventMarkerProjectionV1.InputV1>emptyList())
            .isEmpty());
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles() {
    return PriceChartProjectedSeriesV1.project(
        Arrays.asList(
            new PriceChartProjectedSeriesV1.SampleV1(10L, 0L, 100L, 1L),
            new PriceChartProjectedSeriesV1.SampleV1(11L, 0L, 101L, 1L),
            new PriceChartProjectedSeriesV1.SampleV1(12L, 0L, 102L, 1L)),
        PriceChartPeriodV1.DAY,
        8);
  }
}
