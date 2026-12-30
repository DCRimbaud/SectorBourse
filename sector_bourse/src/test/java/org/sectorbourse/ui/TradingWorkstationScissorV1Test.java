/*
 * 测试职责：锁定工作站局部矩形到 framebuffer scissor 的内容缩放、屏幕缩放与边界夹紧。
 * 失败诊断：高 DPI 下舷窗挖孔错位时，先比较本轮换算是否遗漏 framebufferScale 或夹紧范围。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TradingWorkstationScissorV1Test {
  @Test
  void appliesContentScaleAndFramebufferScaleBeforeRounding() {
    TradingWorkstationScissorV1 scissor =
        TradingWorkstationScissorV1.fromLocalRect(
            100f, 500f, 0.75f, 10f, 20f, 110f, 60f, 2f, 1920, 1080);

    assertTrue(scissor.isPositive());
    assertEquals(215, scissor.x());
    assertEquals(910, scissor.y());
    assertEquals(150, scissor.width());
    assertEquals(60, scissor.height());
  }

  @Test
  void unscaledFramebufferMatchesLegacyLogicalConversion() {
    TradingWorkstationScissorV1 scissor =
        TradingWorkstationScissorV1.fromLocalRect(
            50f, 720f, 1f, 10f, 20f, 110f, 60f, 1f, 1280, 720);

    assertEquals(60, scissor.x());
    assertEquals(660, scissor.y());
    assertEquals(100, scissor.width());
    assertEquals(40, scissor.height());
  }

  @Test
  void clipsPartiallyOffscreenRectAndRejectsDegenerateInputs() {
    TradingWorkstationScissorV1 clipped =
        TradingWorkstationScissorV1.fromLocalRect(
            10f, 100f, 1f, -50f, -20f, 50f, 20f, 1f, 100, 100);
    assertTrue(clipped.isPositive());
    assertEquals(0, clipped.x());
    assertEquals(80, clipped.y());
    assertEquals(60, clipped.width());
    assertEquals(20, clipped.height());

    assertFalse(
        TradingWorkstationScissorV1.fromLocalRect(0f, 0f, 1f, 10f, 10f, 10f, 20f, 1f, 100, 100)
            .isPositive());
    assertFalse(
        TradingWorkstationScissorV1.fromLocalRect(0f, 0f, 1f, 10f, 10f, 20f, 20f, 0f, 100, 100)
            .isPositive());
  }
}
