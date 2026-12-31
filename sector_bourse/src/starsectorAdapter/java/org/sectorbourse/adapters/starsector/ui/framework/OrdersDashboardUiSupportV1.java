/*
 * 职责：集中订单页多舷窗面板裁空、卡片几何和订单语义软色标签的共享绘制规则。
 * 边界：只接收当前渲染上下文与矩形几何，不读取订单或会话，不分配业务对象。
 * 失败语义：非法矩形或空开口自动退化为普通圆角面板，不向调用方抛绘制异常。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 订单仪表盘专用但无业务状态的 retained 绘制辅助。 */
final class OrdersDashboardUiSupportV1 {
  private OrdersDashboardUiSupportV1() {}

  /**
   * 按圆角外轮廓减去至多两个矩形舷窗安全带绘制面板。
   *
   * <p>订单页的两个开口分别位于列表与分批执行面板，背板同时避开两者；每个子面板通常只避开 一个。外轮廓上下圆角用一次圆角帽加同色矩形补成“只圆上/下边”，中段再按开口纵坐标切成
   * 全宽带与左右两段。所有坐标夹紧到面板内，开口不会穿出圆角外轮廓。
   */
  static void paintPanelWithHoles(
      UiRenderContext context,
      UiRect bounds,
      float radius,
      int fill,
      float opacity,
      int border,
      float borderAlpha,
      UiRect firstHole,
      UiRect secondHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    UiRect one = validHole(firstHole, bounds);
    UiRect two = validHole(secondHole, bounds);
    if (one == null && two == null) {
      UiRoundedGlassPaintV1.fill(context, bounds, fill, opacity, radius);
      if (borderAlpha > 0f) {
        UiRoundedGlassPaintV1.outline(context, bounds, border, borderAlpha, 1f, radius);
      }
      return;
    }
    if (two != null && (one == null || two.y() < one.y())) {
      UiRect swap = one;
      one = two;
      two = swap;
    }
    float r = Math.max(1f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    float topCapEnd = bounds.y() + r * 2f;
    float bottomCapStart = bounds.bottom() - r * 2f;
    // 上帽只圆上角：先画 2r 高的圆角矩形，再用同色矩形盖掉其下圆角。
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(bounds.x(), bounds.y(), bounds.width(), Math.min(bounds.height(), r * 2f)),
        fill,
        opacity,
        r);
    if (bounds.height() > r * 2f) {
      context.fill(
          UiRect.of(bounds.x(), bounds.y() + r, bounds.width(), Math.min(r, bounds.height() - r)),
          fill,
          opacity);
    }
    // 下帽对称处理，保证底边圆角仍在而中段是直角连接。
    if (bounds.height() > r * 2f) {
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(
              bounds.x(),
              Math.max(bounds.y(), bounds.bottom() - r * 2f),
              bounds.width(),
              Math.min(bounds.height(), r * 2f)),
          fill,
          opacity,
          r);
      context.fill(
          UiRect.of(
              bounds.x(),
              bounds.bottom() - r * 2f,
              bounds.width(),
              Math.min(r, bounds.height() - r)),
          fill,
          opacity);
    }

    float cursorY = Math.min(bounds.bottom(), topCapEnd);
    cursorY = fillHoleBand(context, bounds, fill, opacity, cursorY, bottomCapStart, one, two);
    if (cursorY < bottomCapStart) {
      context.fill(
          UiRect.of(bounds.x(), cursorY, bounds.width(), bottomCapStart - cursorY), fill, opacity);
    }
    if (borderAlpha > 0f) {
      UiRoundedGlassPaintV1.outline(context, bounds, border, borderAlpha, 1f, r);
    }
  }

  private static float fillHoleBand(
      UiRenderContext context,
      UiRect bounds,
      int fill,
      float opacity,
      float cursorY,
      float limitY,
      UiRect first,
      UiRect second) {
    UiRect[] ordered = orderedHoles(first, second);
    float y = cursorY;
    for (int index = 0; index < ordered.length; index++) {
      UiRect hole = ordered[index];
      if (hole == null) {
        continue;
      }
      float holeTop = Math.max(y, Math.min(limitY, hole.y()));
      if (holeTop > y + 0.01f) {
        context.fill(UiRect.of(bounds.x(), y, bounds.width(), holeTop - y), fill, opacity);
        y = holeTop;
      }
      float holeBottom = Math.max(y, Math.min(limitY, hole.bottom()));
      if (holeBottom <= y + 0.01f) {
        continue;
      }
      float leftWidth = Math.max(0f, Math.min(bounds.width(), hole.x() - bounds.x()));
      if (leftWidth > 0.01f) {
        context.fill(UiRect.of(bounds.x(), y, leftWidth, holeBottom - y), fill, opacity);
      }
      float rightStart = Math.max(bounds.x(), Math.min(bounds.right(), hole.right()));
      float rightWidth = Math.max(0f, bounds.right() - rightStart);
      if (rightWidth > 0.01f) {
        context.fill(UiRect.of(rightStart, y, rightWidth, holeBottom - y), fill, opacity);
      }
      y = holeBottom;
    }
    if (y < limitY) {
      context.fill(UiRect.of(bounds.x(), y, bounds.width(), limitY - y), fill, opacity);
    }
    return Math.max(y, limitY);
  }

  private static UiRect[] orderedHoles(UiRect first, UiRect second) {
    if (first == null) {
      return new UiRect[] {second, null};
    }
    if (second == null) {
      return new UiRect[] {first, null};
    }
    if (second.y() < first.y()) {
      return new UiRect[] {second, first};
    }
    return new UiRect[] {first, second};
  }

  private static UiRect validHole(UiRect hole, UiRect bounds) {
    if (hole == null || !hole.isPositive() || !bounds.isPositive()) {
      return null;
    }
    return UiRect.of(
        Math.max(bounds.x() + 1f, hole.x()),
        Math.max(bounds.y() + 1f, hole.y()),
        Math.max(
            0f, Math.min(bounds.right() - 1f, hole.right()) - Math.max(bounds.x() + 1f, hole.x())),
        Math.max(
            0f,
            Math.min(bounds.bottom() - 1f, hole.bottom()) - Math.max(bounds.y() + 1f, hole.y())));
  }
}
