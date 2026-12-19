/*
 * 测试职责：验证 K 线右轴 1/2/5 整档步长、刻度范围、比例与非法输入。
 * 边界：只测试纯价格轴数学，不依赖字体、OpenGL、游戏或运行时。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;

class PriceChartAxisScaleV1Test {
  @Test
  void niceStepUsesOneTwoFiveSeriesAndProducesReadableTicks() {
    long minimum = 55L * Price.SCALE;
    long maximum = 126L * Price.SCALE;

    long step = PriceChartAxisScaleV1.niceStep(minimum, maximum, 5);
    List<PriceChartAxisScaleV1.TickV1> ticks = PriceChartAxisScaleV1.ticks(minimum, maximum, 5);

    assertEquals(20L * Price.SCALE, step);
    assertEquals(4, ticks.size());
    assertEquals(60L * Price.SCALE, ticks.get(0).priceRaw());
    assertEquals(80L * Price.SCALE, ticks.get(1).priceRaw());
    assertEquals(100L * Price.SCALE, ticks.get(2).priceRaw());
    assertEquals(120L * Price.SCALE, ticks.get(3).priceRaw());
    for (PriceChartAxisScaleV1.TickV1 tick : ticks) {
      assertEquals(0L, tick.priceRaw() % step);
      assertTrue(tick.priceRaw() >= minimum && tick.priceRaw() <= maximum);
      assertTrue(tick.ratio() >= 0f && tick.ratio() <= 1f);
    }
    assertTrue(ticks.get(0).ratio() < ticks.get(1).ratio());
    assertTrue(ticks.get(1).ratio() < ticks.get(2).ratio());
    assertTrue(ticks.get(2).ratio() < ticks.get(3).ratio());
  }

  @Test
  void narrowRangeStillProducesDeterministicPositiveStep() {
    long minimum = 100L * Price.SCALE;
    long maximum = 104L * Price.SCALE;

    List<PriceChartAxisScaleV1.TickV1> ticks = PriceChartAxisScaleV1.ticks(minimum, maximum, 7);

    assertEquals(5, ticks.size());
    for (int index = 0; index < ticks.size(); index++) {
      assertEquals(minimum + index * Price.SCALE, ticks.get(index).priceRaw());
    }
  }

  @Test
  void tightMaximumTickBudgetFailsClosedToAvailableMultiple() {
    long minimum = 51L * Price.SCALE;
    long maximum = 149L * Price.SCALE;

    List<PriceChartAxisScaleV1.TickV1> ticks = PriceChartAxisScaleV1.ticks(minimum, maximum, 3);

    assertEquals(1, ticks.size());
    assertEquals(100L * Price.SCALE, ticks.get(0).priceRaw());
  }

  @Test
  void invalidRangeAndNonPositiveBudgetAreRejected() {
    assertThrows(IllegalArgumentException.class, () -> PriceChartAxisScaleV1.niceStep(0L, 10L, 5));
    assertThrows(IllegalArgumentException.class, () -> PriceChartAxisScaleV1.niceStep(10L, 10L, 5));
    assertThrows(IllegalArgumentException.class, () -> PriceChartAxisScaleV1.ticks(1L, 2L, 0));
  }
}
