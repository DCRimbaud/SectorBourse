/*
 * 测试职责：验证窄栏文本预算不会超过父容器，并拒绝非有限布局输入。
 * 失败不变量：任何可用宽度都必须大于零且不超过父宽度。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkstationTextBudgetV1Test {
  @Test
  void availableWidthTracksTheContainerInsteadOfInflatingToAnOldMinimum() {
    assertEquals(216f, WorkstationTextBudgetV1.availableWidth(240f, 24f), 0.0001f);
    assertEquals(236f, WorkstationTextBudgetV1.availableWidth(260f, 24f), 0.0001f);
    assertEquals(96f, WorkstationTextBudgetV1.availableWidth(120f, 24f), 0.0001f);
  }

  @Test
  void everyPositiveResultFitsAndRemainsDrawable() {
    for (int width = 0; width <= 512; width++) {
      float available = WorkstationTextBudgetV1.availableWidth(width, 28f);
      assertTrue(available > 0f);
      if (width > 0) {
        assertTrue(available <= width);
      }
    }
  }

  @Test
  void invalidInputsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> WorkstationTextBudgetV1.availableWidth(Float.NaN, 8f));
    assertThrows(
        IllegalArgumentException.class,
        () -> WorkstationTextBudgetV1.availableWidth(100f, Float.POSITIVE_INFINITY));
    assertEquals(1f, WorkstationTextBudgetV1.availableWidth(10f, -1f), 0.0001f);
  }

  @Test
  void fixedHeightNeverClaimsMoreLinesThanCanFit() {
    assertEquals(1, WorkstationTextBudgetV1.maximumLines(12f, 16f));
    assertEquals(1, WorkstationTextBudgetV1.maximumLines(16f, 16f));
    assertEquals(2, WorkstationTextBudgetV1.maximumLines(34f, 16f));
    assertEquals(3, WorkstationTextBudgetV1.maximumLines(50f, 16f));
    assertEquals(Integer.MAX_VALUE, WorkstationTextBudgetV1.maximumLines(1e20f, 1f));
  }

  @Test
  void invalidLineBudgetsAreRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> WorkstationTextBudgetV1.maximumLines(Float.NaN, 16f));
    assertThrows(
        IllegalArgumentException.class,
        () -> WorkstationTextBudgetV1.maximumLines(20f, Float.POSITIVE_INFINITY));
    assertThrows(
        IllegalArgumentException.class, () -> WorkstationTextBudgetV1.maximumLines(20f, 0f));
  }
}
