/*
 * 测试职责：验证 StateStore 容量告警和超额边界稳定。
 * 失败不变量：80% 开始警告，超过硬上限必须 EXCEEDED，非法输入拒绝。
 */
package org.sectorbourse.contracts.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PersistenceBudgetStatusV1Test {
  @Test
  void classifiesWarningAndHardLimitAtExactBoundaries() {
    assertEquals(
        PersistenceBudgetStatusV1.NORMAL,
        PersistenceBudgetStatusV1.classify(3_199_999L, 4_000_000L));
    assertEquals(
        PersistenceBudgetStatusV1.WARNING,
        PersistenceBudgetStatusV1.classify(3_200_000L, 4_000_000L));
    assertEquals(
        PersistenceBudgetStatusV1.WARNING,
        PersistenceBudgetStatusV1.classify(4_000_000L, 4_000_000L));
    assertEquals(
        PersistenceBudgetStatusV1.EXCEEDED,
        PersistenceBudgetStatusV1.classify(4_000_001L, 4_000_000L));
  }

  @Test
  void rejectsInvalidCapacityArguments() {
    assertThrows(
        IllegalArgumentException.class, () -> PersistenceBudgetStatusV1.classify(-1L, 4_000_000L));
    assertThrows(IllegalArgumentException.class, () -> PersistenceBudgetStatusV1.classify(0L, 0L));
  }
}
