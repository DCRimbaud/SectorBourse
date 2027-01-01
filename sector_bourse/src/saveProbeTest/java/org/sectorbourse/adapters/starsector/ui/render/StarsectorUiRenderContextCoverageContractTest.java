/*
 * 测试职责：锁定固管 OpenGL 覆盖率羽化带在不同 framebuffer 缩放下的宽度与 45° 法向对称关系。
 * 边界：只验证纯数值公式，不创建 OpenGL 上下文，也不把离屏结果冒充游戏内像素证据。
 * 失败语义：若公式重新乘入 contentScale 或偏移算错，切角会重新出现硬阶梯或变成模糊宽边。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StarsectorUiRenderContextCoverageContractTest {
  @Test
  void coverageFeatherBandAlwaysSpansOnePhysicalFramebufferPixel() {
    assertEquals(1f, StarsectorChamferCoverageV1.featherWidthForScale(1f), 0.0001f);
    assertEquals(0.5f, StarsectorChamferCoverageV1.featherWidthForScale(2f), 0.0001f);
    assertEquals(0.25f, StarsectorChamferCoverageV1.featherWidthForScale(4f), 0.0001f);
    assertEquals(
        0.25f,
        StarsectorChamferCoverageV1.featherWidthForScale(8f),
        0.0001f,
        "异常超大缩放必须夹到 4 倍，避免覆盖率带缩成零宽");
    assertEquals(
        2f,
        StarsectorChamferCoverageV1.featherWidthForScale(0.25f),
        0.0001f,
        "异常超小缩放必须夹到 0.5 倍，避免把羽化带扩成整块透明边");
    assertEquals(
        2f,
        StarsectorChamferCoverageV1.featherWidthForScale(Float.NaN),
        0.0001f,
        "非法缩放按 fail-closed 0.5 倍区间处理");
  }

  @Test
  void chamferBandIsSymmetricAboutOriginalFortyFiveDegreeEdge() {
    float feather = StarsectorChamferCoverageV1.featherWidthForScale(1f);
    float axisShift = StarsectorChamferCoverageV1.diagonalShift(feather);
    float perpendicularHalfBand = (float) (axisShift / Math.sqrt(2d));
    assertEquals(0.5f, perpendicularHalfBand, 0.0001f);
    assertEquals(feather, perpendicularHalfBand * 2f, 0.0001f, "内沿与外沿各退半个物理像素后必须覆盖刚好一个像素");
    assertEquals(0f, StarsectorChamferCoverageV1.diagonalShift(-1f), 0.0001f);
    assertEquals(0f, StarsectorChamferCoverageV1.diagonalShift(Float.NaN), 0.0001f);
  }
}
