/*
 * 职责：为共享 UI 的环形扇区提供与主题、宿主无关的像素弦高采样规则。
 * 输入/输出：逻辑外半径、绘制内容缩放和扫角输出闭合环带所需的分段数。
 * 边界：不读取业务、不创建几何缓存、不依赖 OpenGL 或 Java2D，实机与测试可直接复用。
 * 失败语义：调用方负责拒绝非法半径与近零扫角；极端半径由分段上限保护性能。
 */
package org.sectorbourse.ui;

/** 环形资产图分段预算；把逻辑半径映射为屏幕像素后控制折线误差。 */
public final class UiRingArcGeometryV1 {
  // 三角带填充本身没有硬件多边形抗锯齿，轮廓线负责边缘覆盖，分段密度负责控制折线偏差。
  // 0.08px 弦高在 1x/2x 缩放下都低于单像素，360 段上限则保证极端半径不会拖慢 UI 帧。
  public static final float TARGET_SAGITTA_PIXELS = 0.08f;
  public static final int MAX_SEGMENTS = 360;
  public static final int MIN_SEGMENTS = 2;

  private UiRingArcGeometryV1() {}

  /**
   * 计算任意缩放下的环弧分段数。
   *
   * <p>圆弧相邻顶点与圆心形成等腰三角形，半角 {@code t} 对应的弦高为 {@code r(1-cos t)}。 由目标弦高反推最大半角后再覆盖整段扫角，小半径保持轻量，高 DPI
   * 大半径也能同步加密。
   */
  public static int segmentCount(float outerRadius, float contentScale, float sweepDegrees) {
    if (!Float.isFinite(outerRadius)
        || !Float.isFinite(contentScale)
        || !Float.isFinite(sweepDegrees)
        || outerRadius <= 0f
        || contentScale <= 0f
        || Math.abs(sweepDegrees) < 0.01f) {
      return MIN_SEGMENTS;
    }
    double radiusPixels = Math.max(1d, outerRadius * contentScale);
    double clampedSagitta = Math.min(TARGET_SAGITTA_PIXELS, radiusPixels * 0.5d);
    double maximumHalfAngle = Math.acos(Math.max(-1d, 1d - clampedSagitta / radiusPixels));
    double maximumStep = Math.max(1.0e-5d, maximumHalfAngle * 2d);
    double sweepRadians = Math.toRadians(Math.min(360d, Math.abs(sweepDegrees)));
    int requested = (int) Math.ceil(sweepRadians / maximumStep);
    return Math.max(MIN_SEGMENTS, Math.min(MAX_SEGMENTS, requested));
  }
}
