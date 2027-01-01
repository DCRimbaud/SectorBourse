/*
 * 职责：沿圆角浮窗轮廓绘制静态浅边与顺时针点亮进度，用于悬停停留两秒的锁定反馈。
 * 数据流：调用方传入布局矩形、圆角、0..1 进度和主题边框/焦点颜色；本类不读取业务状态、不创建节点。
 * 边界：焦点环属于交互状态而非数据编码，只使用主题 border/focus token，不占用涨跌或警告语义色。
 * 失败语义：非正尺寸、非法圆角或非有限进度直接忽略，避免在缩放边界上生成反向或越界线段。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 悬停卡锁环的共享矢量描边器。 */
final class UiPerimeterProgressV1 {
  private static final int CORNER_STEPS = 6;
  private static final float GLOW_WIDTH = 3.4f;
  private static final float CORE_WIDTH = 1.25f;

  private UiPerimeterProgressV1() {}

  /**
   * 绘制基础细边和从左上顺时针推进的高亮环。
   *
   * <p>高亮先用较宽低透明度线形成克制光晕，再叠一条细亮芯；进度由真实圆角周长等分， 不会用改变卡片尺寸或布局来模拟动画。
   */
  static void paint(
      UiRenderContext context,
      UiRect bounds,
      float radius,
      float progress,
      int baseBorderArgb,
      int activeArgb) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !Float.isFinite(radius)
        || !Float.isFinite(progress)
        || progress <= 0f) {
      return;
    }
    float safeRadius =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    UiRoundedGlassPaintV1.focusRing(context, bounds, baseBorderArgb, 0.28f, 1f, safeRadius);
    float clamped = Math.min(1f, progress);
    List<UiRect> points = perimeterPoints(bounds, safeRadius);
    if (points.size() < 2) {
      return;
    }
    int totalSegments = points.size() - 1;
    float scaled = clamped * totalSegments;
    int fullSegments = Math.min(totalSegments, (int) Math.floor(scaled));
    float partial = scaled - fullSegments;
    List<UiRenderContext.LineSegment> lit =
        new ArrayList<UiRenderContext.LineSegment>(Math.min(totalSegments, fullSegments + 1));
    for (int index = 0; index < fullSegments; index++) {
      UiRect from = points.get(index);
      UiRect to = points.get(index + 1);
      lit.add(new UiRenderContext.LineSegment(from.x(), from.y(), to.x(), to.y()));
    }
    if (partial > 0.001f && fullSegments < totalSegments) {
      UiRect from = points.get(fullSegments);
      UiRect to = points.get(fullSegments + 1);
      float endX = from.x() + (to.x() - from.x()) * partial;
      float endY = from.y() + (to.y() - from.y()) * partial;
      lit.add(new UiRenderContext.LineSegment(from.x(), from.y(), endX, endY));
    }
    if (!lit.isEmpty()) {
      context.drawLines(lit, activeArgb, GLOW_WIDTH, 0.20f);
      context.drawLines(lit, activeArgb, CORE_WIDTH, 0.96f);
    }
  }

  private static List<UiRect> perimeterPoints(UiRect bounds, float radius) {
    float left = bounds.x();
    float top = bounds.y();
    float right = bounds.right();
    float bottom = bounds.bottom();
    List<UiRect> points = new ArrayList<UiRect>(4 * CORNER_STEPS + 5);
    // 坐标复用不可变 UiRect 仅作为 (x,y,0,0) 点载体，避免为动画临时定义额外 point 类型。
    addPoint(points, left + radius, top);
    addPoint(points, right - radius, top);
    appendArc(points, right - radius, top + radius, radius, -90f, 0f);
    addPoint(points, right, bottom - radius);
    appendArc(points, right - radius, bottom - radius, radius, 0f, 90f);
    addPoint(points, left + radius, bottom);
    appendArc(points, left + radius, bottom - radius, radius, 90f, 180f);
    addPoint(points, left, top + radius);
    appendArc(points, left + radius, top + radius, radius, 180f, 270f);
    return Collections.unmodifiableList(points);
  }

  private static void appendArc(
      List<UiRect> points,
      float centerX,
      float centerY,
      float radius,
      float startDeg,
      float endDeg) {
    for (int step = 1; step <= CORNER_STEPS; step++) {
      double angle = Math.toRadians(startDeg + (endDeg - startDeg) * step / (float) CORNER_STEPS);
      addPoint(
          points,
          centerX + (float) Math.cos(angle) * radius,
          centerY + (float) Math.sin(angle) * radius);
    }
  }

  private static void addPoint(List<UiRect> points, float x, float y) {
    points.add(UiRect.of(x, y, 0f, 0f));
  }
}
