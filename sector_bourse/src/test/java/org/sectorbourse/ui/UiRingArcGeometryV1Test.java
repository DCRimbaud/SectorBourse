/*
 * 测试职责：锁定环形资产图的像素弦高采样规则，防止高 DPI 下退回固定粗角度分段。
 * 边界：只验证纯几何计数，不创建 OpenGL 上下文，也不冒充宿主显卡抗锯齿的运行证据。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class UiRingArcGeometryV1Test {
  @Test
  void densityRisesWithRenderedRadiusInsteadOfFixedSevenDegreeSteps() {
    int atOneX = UiRingArcGeometryV1.segmentCount(52f, 1f, 360f);
    int atTwoX = UiRingArcGeometryV1.segmentCount(52f, 2f, 360f);

    // 逻辑半径 52px 在 2x 内容缩放下会成为 104px；旧固定 48 段无法维持亚像素弦高。
    assertTrue(atOneX >= 52, "small ring unexpectedly coarse: " + atOneX);
    assertTrue(atTwoX > atOneX, "high-DPI ring must increase its segment count");
    assertTrue(atTwoX >= 76, "high-DPI ring remains visibly faceted: " + atTwoX);
  }

  @Test
  void densityScalesWithSweepAndClampsExtremeRadii() {
    int full = UiRingArcGeometryV1.segmentCount(104f, 2f, 360f);
    int half = UiRingArcGeometryV1.segmentCount(104f, 2f, 180f);
    int tiny = UiRingArcGeometryV1.segmentCount(20f, 1f, 0.001f);
    int huge = UiRingArcGeometryV1.segmentCount(100000f, 8f, 360f);

    assertTrue(
        half < full && half >= full / 2 - 1, "half arc should use roughly half the segments");
    assertEquals(UiRingArcGeometryV1.MIN_SEGMENTS, tiny);
    assertEquals(UiRingArcGeometryV1.MAX_SEGMENTS, huge);
  }
}
