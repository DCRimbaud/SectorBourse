/*
 * 测试职责：验证单行按钮在首选宽度、缩放到最小宽度和无法容纳时的确定性结果。
 * 失败不变量：按钮不得重叠、不得越界，宽度不得低于可用最小值或变成非正数。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkstationButtonRowLayoutV1Test {
  @Test
  void keepsPreferredWidthsWhenTheyFit() {
    WorkstationButtonRowLayoutV1.LayoutV1 layout =
        WorkstationButtonRowLayoutV1.fit(
            10f, 200f, 4f, new float[] {50f, 60f, 70f}, new float[] {40f, 42f, 44f});

    assertEquals(10f, layout.position(0), 0.0001f);
    assertEquals(64f, layout.position(1), 0.0001f);
    assertEquals(128f, layout.position(2), 0.0001f);
    assertEquals(50f, layout.width(0), 0.0001f);
    assertEquals(60f, layout.width(1), 0.0001f);
    assertEquals(70f, layout.width(2), 0.0001f);
    assertTrue(layout.fitsMinimum());
  }

  @Test
  void shrinksNoButtonBelowItsMinimum() {
    WorkstationButtonRowLayoutV1.LayoutV1 layout =
        WorkstationButtonRowLayoutV1.fit(
            0f, 150f, 5f, new float[] {60f, 60f, 60f}, new float[] {40f, 40f, 40f});

    assertTrue(layout.fitsMinimum());
    for (int index = 0; index < layout.size(); index++) {
      assertTrue(layout.width(index) >= 40f);
      if (index > 0) {
        assertTrue(layout.position(index) >= layout.position(index - 1) + layout.width(index - 1));
      }
    }
  }

  @Test
  void reportsWhenEvenMinimumWidthsCannotFit() {
    WorkstationButtonRowLayoutV1.LayoutV1 layout =
        WorkstationButtonRowLayoutV1.fit(
            0f, 80f, 5f, new float[] {50f, 50f, 50f}, new float[] {40f, 40f, 40f});

    assertFalse(layout.fitsMinimum());
    assertTrue(layout.width(0) > 0f);
  }

  @Test
  void rejectsMalformedWidthInputs() {
    assertThrows(
        IllegalArgumentException.class,
        () -> WorkstationButtonRowLayoutV1.fit(0f, 100f, 4f, new float[] {10f}, new float[] {20f}));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            WorkstationButtonRowLayoutV1.fit(
                Float.NaN, 100f, 4f, new float[] {10f}, new float[] {5f}));
  }
}
