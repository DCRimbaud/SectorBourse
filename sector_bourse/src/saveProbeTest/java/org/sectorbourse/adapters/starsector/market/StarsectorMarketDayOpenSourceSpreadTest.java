/*
 * 测试职责：锁定市场开日价差合成中的 ppm→bps 单位、战争风险折算与上限。
 * 边界：纯静态公式测试，不加载游戏或读写存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StarsectorMarketDayOpenSourceSpreadTest {
  @Test
  void liquidityStressUsesPpmToBpsScale() {
    assertEquals(104L, StarsectorMarketDayOpenSource.effectiveSpreadBps(100L, 40_000L, 0L));
  }

  @Test
  void warRiskAndPathologicalStressStayBounded() {
    assertEquals(119L, StarsectorMarketDayOpenSource.effectiveSpreadBps(100L, 40_000L, 30L));
    assertEquals(
        400L, StarsectorMarketDayOpenSource.effectiveSpreadBps(100L, 100_000_000L, 10_000L));
    assertEquals(0L, StarsectorMarketDayOpenSource.effectiveSpreadBps(-5L, -1L, -5L));
  }
}
