/*
 * 职责：验证单一日流动性池的饱和冲击、分批不变性和大小资金成本差异。
 * 边界：只使用纯整数合同，不启动游戏、UI、持久化或真实存档。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.modules.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.market.LiquidityImpactCostV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;

class LiquidityImpactCostV1Test {
  private static final long BASE_VOLUME = 3_000_000L;
  private static final RateBps NO_PRESSURE = RateBps.ofMinorUnits(0L);

  @Test
  void oneThirdOfDailyLiquidityProducesAboutTwoPercentPressure() {
    long pressure =
        LiquidityImpactCostV1.pressureAfterFill(NO_PRESSURE, 1_000_000L, BASE_VOLUME, OrderSide.BUY)
            .minorUnits();
    assertTrue(Math.abs(pressure - RateBps.ofBps(200L).minorUnits()) <= 100L);
  }

  @Test
  void consumingDailyLiquidityProducesAboutFourPercentPressure() {
    assertEquals(
        RateBps.ofBps(400L),
        LiquidityImpactCostV1.pressureAfterFill(
            NO_PRESSURE, BASE_VOLUME, BASE_VOLUME, OrderSide.BUY));
  }

  @Test
  void splitOrdersProduceTheSameCumulativePressure() {
    RateBps first =
        LiquidityImpactCostV1.pressureAfterFill(
            NO_PRESSURE, BASE_VOLUME / 2L, BASE_VOLUME, OrderSide.BUY);
    RateBps split =
        LiquidityImpactCostV1.pressureAfterFill(
            first, BASE_VOLUME / 2L, BASE_VOLUME, OrderSide.BUY);
    RateBps single =
        LiquidityImpactCostV1.pressureAfterFill(
            NO_PRESSURE, BASE_VOLUME, BASE_VOLUME, OrderSide.BUY);

    assertTrue(Math.abs(single.minorUnits() - split.minorUnits()) <= 1L);
  }

  @Test
  void largeOrdersPayMuchMoreAverageImpactThanSmallOrders() {
    RateBps smallNext =
        LiquidityImpactCostV1.pressureAfterFill(
            NO_PRESSURE, BASE_VOLUME / 100L, BASE_VOLUME, OrderSide.BUY);
    RateBps largeNext =
        LiquidityImpactCostV1.pressureAfterFill(
            NO_PRESSURE, BASE_VOLUME, BASE_VOLUME, OrderSide.BUY);
    RateBps smallAverage = LiquidityImpactCostV1.averageExecutionImpact(NO_PRESSURE, smallNext);
    RateBps largeAverage = LiquidityImpactCostV1.averageExecutionImpact(NO_PRESSURE, largeNext);

    assertTrue(largeAverage.minorUnits() > smallAverage.minorUnits() * 20L);
    assertTrue(
        LiquidityImpactCostV1.impactedPrice(Price.ofRaw(100_000L), OrderSide.BUY, largeAverage)
                .raw()
            > Price.ofRaw(100_000L).raw());
    assertTrue(
        LiquidityImpactCostV1.impactedPrice(Price.ofRaw(100_000L), OrderSide.SELL, largeAverage)
                .raw()
            < Price.ofRaw(100_000L).raw());
  }
}
