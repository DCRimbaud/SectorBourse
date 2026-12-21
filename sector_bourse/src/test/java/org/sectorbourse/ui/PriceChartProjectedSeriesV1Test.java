/*
 * 测试职责：验证 tick/5日/日/周/月周期聚合、顺序校验和输出上限。
 * 边界：纯值测试，不依赖游戏或 UI。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PriceChartProjectedSeriesV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void tickAndDayPeriodsPreserveCommittedOhlc() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        Arrays.asList(sample(1, 0, 10), sample(1, 1, 12), sample(1, 2, 9), sample(2, 0, 13));

    List<PriceChartProjectedSeriesV1.CandleV1> ticks =
        PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.TICK, 10);
    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, 10);

    assertEquals(4, ticks.size());
    assertEquals(10, ticks.get(1).open());
    assertEquals(12, ticks.get(1).high());
    assertEquals(10, ticks.get(1).low());
    assertEquals(12, ticks.get(1).close());
    assertEquals(2, days.size());
    assertEquals(10, days.get(0).open());
    assertEquals(12, days.get(0).high());
    assertEquals(9, days.get(0).low());
    assertEquals(9, days.get(0).close());
    assertEquals(9, days.get(1).open());
    assertEquals(13, days.get(1).high());
    assertEquals(9, days.get(1).low());
    assertEquals(13, days.get(1).close());
  }

  @Test
  void singleSampleDaysUseThePreviousCommittedCloseAsOpen() {
    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.project(
            Arrays.asList(sample(10, 0, 100), sample(11, 0, 103), sample(12, 0, 99)),
            PriceChartPeriodV1.DAY,
            10);

    assertEquals(100, days.get(0).open());
    assertEquals(100, days.get(1).open());
    assertEquals(103, days.get(1).close());
    assertEquals(103, days.get(1).high());
    assertEquals(100, days.get(1).low());
    assertEquals(103, days.get(2).open());
    assertEquals(99, days.get(2).close());
    assertEquals(103, days.get(2).high());
    assertEquals(99, days.get(2).low());
  }

  @Test
  void committedFillExtremesExtendDailyHighLowWithoutChangingOpenOrClose() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        Arrays.asList(sample(10, 0, 100), sample(11, 0, 103), sample(12, 0, 99));
    List<PriceChartProjectedSeriesV1.ExtremumV1> extremes =
        Arrays.asList(
            new PriceChartProjectedSeriesV1.ExtremumV1(11, 0, 110),
            new PriceChartProjectedSeriesV1.ExtremumV1(11, 0, 95),
            new PriceChartProjectedSeriesV1.ExtremumV1(12, 0, 104),
            new PriceChartProjectedSeriesV1.ExtremumV1(99, 0, 999));

    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            samples, extremes, PriceChartPeriodV1.DAY, 10);

    assertEquals(3, days.size());
    assertEquals(100, days.get(0).high());
    assertEquals(100, days.get(0).low());
    assertEquals(100, days.get(1).open());
    assertEquals(103, days.get(1).close());
    assertEquals(110, days.get(1).high());
    assertEquals(95, days.get(1).low());
    assertEquals(103, days.get(2).open());
    assertEquals(99, days.get(2).close());
    assertEquals(104, days.get(2).high());
    assertEquals(99, days.get(2).low());

    List<PriceChartProjectedSeriesV1.CandleV1> weeks =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            samples, extremes, PriceChartPeriodV1.WEEK, 10);
    assertEquals(1, weeks.size());
    assertEquals(100, weeks.get(0).open());
    assertEquals(99, weeks.get(0).close());
    assertEquals(110, weeks.get(0).high());
    assertEquals(95, weeks.get(0).low());
  }

  @Test
  void invalidExtremumFailsClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PriceChartProjectedSeriesV1.ExtremumV1(-1, 0, 10));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PriceChartProjectedSeriesV1.ExtremumV1(1, -1, 10));
    assertThrows(
        IllegalArgumentException.class, () -> new PriceChartProjectedSeriesV1.ExtremumV1(1, 0, 0));
  }

  @Test
  void weekAndMonthBucketsUseGameDays() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        Arrays.asList(
            sample(0, 0, 10),
            sample(5, 1, 11),
            sample(6, 1, 12),
            sample(7, 0, 13),
            sample(30, 0, 20));

    assertEquals(
        3, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.FIVE_DAY, 10).size());
    assertEquals(
        3, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.WEEK, 10).size());
    assertEquals(
        2, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.MONTH, 10).size());
    assertEquals(
        1, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.QUARTER, 10).size());
    assertEquals(
        1, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.HALF_YEAR, 10).size());
    assertEquals(
        1, PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.YEAR, 10).size());
  }

  @Test
  void candleBucketsSumModelActivityVolumeWithoutInventingMissingValues() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        Arrays.asList(
            new PriceChartProjectedSeriesV1.SampleV1(1, 0, 10, 100),
            new PriceChartProjectedSeriesV1.SampleV1(1, 1, 12, 200),
            new PriceChartProjectedSeriesV1.SampleV1(2, 0, 13, 0));

    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, 10);

    assertEquals(300L, days.get(0).volumeUnits());
    assertEquals(0L, days.get(1).volumeUnits());
    assertEquals(
        0L,
        PriceChartProjectedSeriesV1.project(
                Arrays.asList(sample(1, 0, 10)), PriceChartPeriodV1.DAY, 10)
            .get(0)
            .volumeUnits());
  }

  @Test
  void activityVolumeAggregationSaturatesAtLongMaxInsteadOfCrashing() {
    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.project(
            Arrays.asList(
                new PriceChartProjectedSeriesV1.SampleV1(1, 0, 10, Long.MAX_VALUE),
                new PriceChartProjectedSeriesV1.SampleV1(1, 1, 11, 1)),
            PriceChartPeriodV1.DAY,
            10);

    assertEquals(Long.MAX_VALUE, days.get(0).volumeUnits());
  }

  @Test
  void activityVolumeIsPerBucketNotRunningCumulativeCounter() {
    List<PriceChartProjectedSeriesV1.CandleV1> days =
        PriceChartProjectedSeriesV1.project(
            Arrays.asList(
                new PriceChartProjectedSeriesV1.SampleV1(1, 0, 10, 120),
                new PriceChartProjectedSeriesV1.SampleV1(2, 0, 11, 35),
                new PriceChartProjectedSeriesV1.SampleV1(3, 0, 12, 180)),
            PriceChartPeriodV1.DAY,
            10);

    assertEquals(120L, days.get(0).volumeUnits());
    assertEquals(35L, days.get(1).volumeUnits());
    assertEquals(180L, days.get(2).volumeUnits());
  }

  @Test
  void unorderedOrInvalidInputsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartProjectedSeriesV1.project(
                Arrays.asList(sample(1, 1, 10), sample(1, 0, 11)), PriceChartPeriodV1.TICK, 10));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartProjectedSeriesV1.project(
                Arrays.asList(sample(1, 0, 10)), PriceChartPeriodV1.TICK, 0));
  }

  private static PriceChartProjectedSeriesV1.SampleV1 sample(long day, long tick, long priceRaw) {
    return new PriceChartProjectedSeriesV1.SampleV1(day, tick, priceRaw);
  }
}
