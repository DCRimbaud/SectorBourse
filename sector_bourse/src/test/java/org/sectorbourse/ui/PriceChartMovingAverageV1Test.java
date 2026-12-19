/*
 * 测试职责：验证移动平均窗口、空值边界、整数舍入和非法输入。
 * 边界：纯值测试，不依赖 UI 或游戏。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class PriceChartMovingAverageV1Test {
  @Test
  void emitsValuesOnlyAfterACompleteWindow() {
    List<OptionalLong> values =
        PriceChartMovingAverageV1.calculate(Arrays.asList(10L, 20L, 30L, 40L), 3);

    assertFalse(values.get(0).isPresent());
    assertFalse(values.get(1).isPresent());
    assertEquals(20L, values.get(2).getAsLong());
    assertEquals(30L, values.get(3).getAsLong());
  }

  @Test
  void integerAverageRoundsDownWithoutOverflowingTheWindowUpdate() {
    List<OptionalLong> values = PriceChartMovingAverageV1.calculate(Arrays.asList(1L, 2L, 2L), 3);

    assertEquals(1L, values.get(2).getAsLong());
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartMovingAverageV1.calculate(Arrays.asList(1L, -1L), 2));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartMovingAverageV1.calculate(Arrays.asList(1L), 0));
  }
}
