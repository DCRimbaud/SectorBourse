/*
 * 测试职责：验证 MACD/KDJ 的窗口、方向、空值和非法输入。
 * 边界：纯收盘价序列测试，不依赖游戏或 UI。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceChartTechnicalIndicatorsV1Test {
  @Test
  void macdStartsWithA26SampleWarmupAndDetectsRisingCloses() {
    List<Long> closes = increasing(40);
    PriceChartTechnicalIndicatorsV1.MacdSeries series =
        PriceChartTechnicalIndicatorsV1.macd(closes);

    assertFalse(series.dif().get(24).isPresent());
    assertTrue(series.dif().get(25).isPresent());
    assertTrue(series.dif().get(39).getAsLong() > 0L);
    assertTrue(series.histogram().get(39).isPresent());
  }

  @Test
  void kdjProducesPositiveHighSeriesAfterWarmup() {
    PriceChartTechnicalIndicatorsV1.KdjSeries series =
        PriceChartTechnicalIndicatorsV1.kdj(increasing(20));

    assertFalse(series.k().get(7).isPresent());
    assertTrue(series.k().get(8).isPresent());
    assertTrue(series.k().get(19).getAsLong() > 5_000L);
    assertTrue(series.j().get(19).getAsLong() > series.k().get(19).getAsLong());
  }

  @Test
  void invalidInputsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartTechnicalIndicatorsV1.macd(Arrays.asList(10L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartTechnicalIndicatorsV1.kdj(Arrays.asList(10L, -1L)));
  }

  private static List<Long> increasing(int count) {
    List<Long> values = new ArrayList<Long>(count);
    for (int index = 1; index <= count; index++) {
      values.add((long) index * 100L);
    }
    return values;
  }
}
