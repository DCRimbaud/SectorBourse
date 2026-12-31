/*
 * 测试职责：保护共享滚动条对宿主滚轮单位的归一化与单次档位上限。
 * 失败诊断：优先检查 ±1/±120 是否映射到同一行数，再检查异常值、零值和超大滚轮不会越界。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class UiScrollbarV1Test {
  @Test
  void wheelRowsNormalizesHostNotchesAndCapsBurstMagnitude() {
    assertEquals(-2, UiScrollbarV1.wheelRows(1f, 2));
    assertEquals(2, UiScrollbarV1.wheelRows(-1f, 2));
    assertEquals(-2, UiScrollbarV1.wheelRows(120f, 2));
    assertEquals(2, UiScrollbarV1.wheelRows(-120f, 2));
    assertEquals(-4, UiScrollbarV1.wheelRows(240f, 2));
    assertEquals(16, UiScrollbarV1.wheelRows(-10000f, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(0f, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(Float.NaN, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(1f, 0));
  }
}
