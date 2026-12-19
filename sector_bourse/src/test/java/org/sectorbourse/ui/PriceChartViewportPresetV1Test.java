/*
 * 测试职责：验证 1月/3月/1年/全部 仅改变可见窗口，不增删或改写已投影 K 线。
 * 边界：使用确定性日线/周线样本，不访问游戏或运行时。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;

class PriceChartViewportPresetV1Test {
  @Test
  void dailyPresetsWindowTheLatestThirtyNinetyAndThreeSixtyDays() {
    List<PriceChartProjectedSeriesV1.CandleV1> daily = project(400, PriceChartPeriodV1.DAY);

    assertEquals(
        30,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.ONE_MONTH)
            .visiblePointCount());
    assertEquals(
        90,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.THREE_MONTHS)
            .visiblePointCount());
    assertEquals(
        360,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.ONE_YEAR)
            .visiblePointCount());
    assertEquals(
        400,
        PriceChartViewportPresetV1.resolve(daily, PriceChartViewportPresetV1.RangeV1.ALL)
            .visiblePointCount());
    assertEquals(400, daily.size());
  }

  @Test
  void weeklyMonthPresetClampsToReadableMinimumWithoutCreatingSamples() {
    List<PriceChartProjectedSeriesV1.CandleV1> weekly = project(400, PriceChartPeriodV1.WEEK);

    PriceChartViewportV1 oneMonth =
        PriceChartViewportPresetV1.resolve(weekly, PriceChartViewportPresetV1.RangeV1.ONE_MONTH);

    assertEquals(weekly.size(), oneMonth.totalPoints());
    assertEquals(PriceChartViewportV1.MIN_VISIBLE_POINTS, oneMonth.visiblePointCount());
    assertEquals(weekly.size(), oneMonth.endExclusive());
  }

  @Test
  void emptySeriesStaysAtZeroWindow() {
    PriceChartViewportV1 viewport =
        PriceChartViewportPresetV1.resolve(
            Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList(),
            PriceChartViewportPresetV1.RangeV1.ALL);

    assertEquals(0, viewport.totalPoints());
    assertEquals(0, viewport.visiblePointCount());
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> project(
      int count, PriceChartPeriodV1 period) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(count);
    for (int index = 0; index < count; index++) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              7200L + index, 0L, (90L + index % 17L) * Price.SCALE, 100L + index));
    }
    return PriceChartProjectedSeriesV1.project(samples, period, count);
  }
}
