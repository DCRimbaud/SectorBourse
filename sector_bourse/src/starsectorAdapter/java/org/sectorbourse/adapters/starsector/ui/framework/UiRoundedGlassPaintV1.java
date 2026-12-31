/*
 * 职责：提供浅色扁平主题下共享的圆角填充与描边原语，并保留旧高光入口为空操作以兼容调用方。
 * 输入/输出：逻辑矩形、语义色、透明度和圆角半径输出扁平圆角填充或描边。
 * 不变量：不引入渐变、发光、棱镜或玻璃层；颜色和透明度全部来自调用方与主题 token。
 * 边界：只调用共享 UiRenderContext，不读取业务状态、字体、游戏对象或宿主实现。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 共享 retained 组件的扁平圆角绘制原语；浅色主题不绘制玻璃高光或棱镜流光。 */
final class UiRoundedGlassPaintV1 {
  static final float CARD_RADIUS = 14f;

  private UiRoundedGlassPaintV1() {}

  static float controlRadius(UiRenderContext context) {
    return Math.max(0f, context.theme().borders().controlRadius());
  }

  static float panelRadius(UiRenderContext context) {
    return Math.max(0f, context.theme().borders().panelRadius());
  }

  static float modalRadius(UiRenderContext context) {
    return Math.max(0f, context.theme().borders().modalRadius());
  }

  static void fill(UiRenderContext context, UiRect bounds, int argb, float opacity, float radius) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    context.fillRounded(bounds, Math.max(0f, radius), argb, clamp01(opacity));
  }

  /** 绘制四角独立切角的装甲实心轮廓；后端不支持时自动退化为圆角。 */
  static void fillChamfered(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    context.fillChamfered(
        bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, clamp01(opacity));
  }

  static void fillPanel(
      UiRenderContext context, UiRect bounds, int argb, float opacity, float radius) {
    fill(context, bounds, argb, opacity, radius);
  }

  /** 绘制成组按钮的浅灰凹槽：浅轨道底、轻压暗和 1px 内缘。 */
  static void groove(UiRenderContext context, UiRect bounds, float radius) {
    if (context == null || bounds == null || !bounds.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    // 凹槽先保持近白底，再用极淡边线表达内陷；叠太多蓝灰会再次出现“脏面板”。
    fillPanel(context, bounds, colors.rail(), 1f, radius);
    fillPanel(context, bounds, colors.border(), 0.055f, radius);
    outlinePanel(context, bounds, colors.border(), 0.24f, 1f, radius);
  }

  static void outline(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float lineWidth,
      float radius) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !(opacity > 0f)
        || !(lineWidth > 0f)) {
      return;
    }
    context.strokeRounded(
        bounds, Math.max(0f, radius), argb, Math.max(1f, lineWidth), clamp01(opacity));
  }

  /** 绘制与装甲实心轮廓同形的切角边框。 */
  static void outlineChamfered(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity,
      float lineWidth) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !(opacity > 0f)
        || !(lineWidth > 0f)) {
      return;
    }
    context.strokeChamfered(
        bounds,
        topLeftCut,
        topRightCut,
        bottomRightCut,
        bottomLeftCut,
        argb,
        Math.max(1f, lineWidth),
        clamp01(opacity));
  }

  static void outlinePanel(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float lineWidth,
      float radius) {
    outline(context, bounds, argb, opacity, lineWidth, radius);
  }

  static void fillCircle(
      UiRenderContext context,
      float centerX,
      float centerY,
      float radius,
      int argb,
      float opacity) {
    if (!(radius > 0f)) {
      return;
    }
    float size = radius * 2f;
    fill(
        context,
        UiRect.hostBounds(centerX - radius, centerY - radius, size, size),
        argb,
        opacity,
        radius);
  }

  static void outlineCircle(
      UiRenderContext context,
      float centerX,
      float centerY,
      float radius,
      int argb,
      float opacity,
      float lineWidth) {
    if (!(radius > 0f) || !(lineWidth > 0f)) {
      return;
    }
    float size = radius * 2f;
    outline(
        context,
        UiRect.hostBounds(centerX - radius, centerY - radius, size, size),
        argb,
        opacity,
        lineWidth,
        radius);
  }

  /** 在圆角安全带内绘制克制的顶部天光和底部短反射，用于 hover 与面板收边。 */
  static void paintGlassSheen(
      UiRenderContext context,
      UiRect bounds,
      int accent,
      int info,
      int warm,
      float opacity,
      float radius) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !(opacity > 0f)
        || bounds.width() < 24f
        || bounds.height() < 18f) {
      return;
    }
    float strength = clamp01(opacity);
    float effectiveRadius =
        Math.max(0f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    float inset = Math.min(effectiveRadius, bounds.width() * 0.25f);
    float left = bounds.x() + inset;
    float right = bounds.right() - inset;
    float run = Math.max(0f, right - left);
    if (run <= 1f) {
      return;
    }
    float tint = Math.min(28f, run * 0.32f);
    fill(
        context,
        UiRect.of(left + 1f, bounds.y() + 1.25f, Math.max(1f, tint), 1.5f),
        info,
        strength * 0.11f,
        1f);
    fill(
        context,
        UiRect.of(
            Math.max(left + 2f, right - tint), bounds.y() + 1.25f, Math.max(1f, tint * 0.7f), 1.5f),
        warm,
        strength * 0.075f,
        1f);
    fill(
        context,
        UiRect.of(left + 3f, bounds.bottom() - 2f, Math.max(1f, Math.min(run * 0.42f, 30f)), 1.25f),
        accent,
        strength * 0.085f,
        1f);
  }

  /** 面板和悬浮条共享克制的收边高光，不再绘制流动棱镜或重发光层。 */
  static void paintGlassAccents(
      UiRenderContext context,
      UiRect bounds,
      int accent,
      int info,
      int warm,
      float opacity,
      float radius) {
    paintGlassSheen(context, bounds, accent, info, warm, opacity * 0.90f, radius);
  }

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }
}
