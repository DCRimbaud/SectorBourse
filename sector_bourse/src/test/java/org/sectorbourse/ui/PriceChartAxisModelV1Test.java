/*
 * 职责：验证图表时间轴锚点覆盖可见窗口、顺序稳定且不越界。
 * 边界：只测试纯投影模型，不模拟游戏日历或原生文本测量。
 * 最近修改：2026-12-06。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceChartAxisModelV1Test {
  @Test
  void anchorsAlwaysCoverVisibleWindowEndpoints() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(12);

    List<PriceChartAxisModelV1.AxisTickV1> ticks = PriceChartAxisModelV1.project(candles, 2, 11, 5);

    assertEquals(5, ticks.size());
    assertEquals(2, ticks.get(0).candleIndex());
    assertEquals(10, ticks.get(ticks.size() - 1).candleIndex());
    assertEquals(2, ticks.get(0).dayId());
    assertEquals(10, ticks.get(ticks.size() - 1).dayId());
    for (int index = 1; index < ticks.size(); index++) {
      assertTrue(ticks.get(index - 1).candleIndex() < ticks.get(index).candleIndex());
    }
  }

  @Test
  void requestedTickCountIsBoundedByVisibleSamples() {
    List<PriceChartAxisModelV1.AxisTickV1> ticks =
        PriceChartAxisModelV1.project(candles(4), 1, 3, 8);

    assertEquals(2, ticks.size());
    assertEquals(1, ticks.get(0).candleIndex());
    assertEquals(2, ticks.get(1).candleIndex());
  }

  @Test
  void invalidWindowAndTickCountAreRejected() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(4);

    assertThrows(
        IllegalArgumentException.class, () -> PriceChartAxisModelV1.project(candles, 0, 4, 0));
    assertThrows(
        IllegalArgumentException.class, () -> PriceChartAxisModelV1.project(candles, 2, 2, 3));
    assertThrows(
        IllegalArgumentException.class, () -> PriceChartAxisModelV1.project(candles, 0, 5, 3));
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (int day = 0; day < count; day++) {
      samples.add(new PriceChartProjectedSeriesV1.SampleV1(day, 0L, 10_000L + day));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }
}
