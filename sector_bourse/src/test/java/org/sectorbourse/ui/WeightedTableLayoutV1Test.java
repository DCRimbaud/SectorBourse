/*
 * 职责：验证通用权重表格列宽在正常、窄屏和非法输入下的边界。
 * 输入输出：宽度、权重、最小宽度产生确定列宽。
 * 边界：不验证 Starsector 引擎渲染。
 * 失败语义：列宽溢出或非法参数未拒绝都会使测试失败。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class WeightedTableLayoutV1Test {
  @Test
  void distributesWidthByWeights() {
    WeightedTableLayoutV1.LayoutV1 layout =
        WeightedTableLayoutV1.compute(
            600f, new float[] {0.6f, 0.2f, 0.2f}, new float[] {120f, 50f, 60f});

    assertEquals(360f, layout.width(0), 0.01f);
    assertEquals(120f, layout.width(1), 0.01f);
    assertEquals(120f, layout.width(2), 0.01f);
    assertEquals(600f, layout.totalWidth(), 0.01f);
  }

  @Test
  void narrowWidthScalesMinimumColumnsInsideBounds() {
    WeightedTableLayoutV1.LayoutV1 layout =
        WeightedTableLayoutV1.compute(150f, new float[] {0.5f, 0.5f}, new float[] {100f, 100f});

    assertEquals(150f, layout.totalWidth(), 0.01f);
    assertEquals(layout.width(0), layout.width(1), 0.01f);
  }

  @Test
  void invalidInputsFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> WeightedTableLayoutV1.compute(0f, new float[] {1f}, new float[] {10f}));
    assertThrows(
        IllegalArgumentException.class,
        () -> WeightedTableLayoutV1.compute(100f, new float[] {1f}, new float[] {10f, 20f}));
  }
}
