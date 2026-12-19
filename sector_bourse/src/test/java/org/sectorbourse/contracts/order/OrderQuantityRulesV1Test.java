/*
 * 测试职责：锁定 UI、运行时和执行器共用的整数股数量规则。
 * 边界：纯契约测试，不启动游戏进程、不读取存档，也不使用可变夹具。
 * 最近修改：2026-12-06。
 */
package org.sectorbourse.contracts.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;

class OrderQuantityRulesV1Test {
  @Test
  void buysUseBoardLotsAndSellsMayUseAnyPositiveWholeShareCount() {
    assertFalse(OrderQuantityRulesV1.isValidQuantity(OrderSide.BUY, 1L, 100L));
    assertTrue(OrderQuantityRulesV1.isValidQuantity(OrderSide.BUY, 100L, 100L));
    assertTrue(OrderQuantityRulesV1.isValidQuantity(OrderSide.SELL, 1L, 100L));
    assertFalse(OrderQuantityRulesV1.isValidQuantity(OrderSide.SELL, 0L, 100L));
  }

  @Test
  void quickBuyQuantitiesRoundUpWhileSellQuantitiesStayExact() {
    assertEquals(100L, OrderQuantityRulesV1.normalizeRequestedQuantity(OrderSide.BUY, 1L, 100L));
    assertEquals(200L, OrderQuantityRulesV1.normalizeRequestedQuantity(OrderSide.BUY, 101L, 100L));
    assertEquals(1L, OrderQuantityRulesV1.normalizeRequestedQuantity(OrderSide.SELL, 1L, 100L));
  }

  @Test
  void executableBuyRoundsDownToLotsButExecutableSellKeepsPartialOddLots() {
    assertEquals(
        100L, OrderQuantityRulesV1.executableQuantity(OrderSide.BUY, 199L, 199L, 199L, 100L));
    assertEquals(
        99L, OrderQuantityRulesV1.executableQuantity(OrderSide.SELL, 99L, 199L, 199L, 100L));
  }

  @Test
  void maximumBuyQuantityAlwaysReturnsAnExecutableBoardLotMultiple() {
    assertEquals(44_400L, OrderQuantityRulesV1.maximumBuyQuantity(44_444L, 100L));
    assertEquals(0L, OrderQuantityRulesV1.maximumBuyQuantity(99L, 100L));
    assertEquals(0L, OrderQuantityRulesV1.maximumBuyQuantity(-5L, 100L));
    assertTrue(
        OrderQuantityRulesV1.isValidQuantity(
            OrderSide.BUY, OrderQuantityRulesV1.maximumBuyQuantity(44_444L, 100L), 100L));
  }
}
