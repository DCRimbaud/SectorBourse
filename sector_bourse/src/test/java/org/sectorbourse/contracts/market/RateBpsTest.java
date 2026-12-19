/*
 * 职责：验证完整基点构造器不会把配置中的“20 bps”误写成原始单位 20。
 * 边界：只测试定点利率转换，不涉及市场状态或 UI。
 */
package org.sectorbourse.contracts.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RateBpsTest {
  @Test
  void wholeBpsUsesTheDocumentedRawScale() {
    assertEquals(200_000L, RateBps.ofBps(20L).minorUnits());
    assertEquals(0L, RateBps.ofBps(0L).minorUnits());
  }

  @Test
  void wholeBpsRejectsOverflow() {
    assertThrows(ArithmeticException.class, () -> RateBps.ofBps(Long.MAX_VALUE));
  }
}
