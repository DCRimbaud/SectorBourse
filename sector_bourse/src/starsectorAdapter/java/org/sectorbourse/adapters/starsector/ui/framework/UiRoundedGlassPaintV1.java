/*
 * 职责：提供共享的圆角/装甲切角填充与描边原语，并保留旧高光入口以兼容调用方。
 * 输入/输出：逻辑矩形、语义色、透明度和角部尺度输出扁平色面或描边。
 * 不变量：面板使用交错装甲切角，圆形/胶囊数据控件继续使用圆角；颜色全部来自主题 token。
 * 边界：只调用共享 UiRenderContext，不读取业务状态、字体、游戏对象或宿主实现。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.TradingWorkstationPaletteV1;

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
    fillArmor(context, bounds, argb, opacity, radius);
  }

  /**
   * 绘制交错切角的装甲面板：左上/右下大切角，右上/左下小切角。
   *
   * <p>切角由面板高度与调用方给出的圆角预算共同限制，避免小控件自交或大面板退化成斜八边形。 卡片、面板、页签凹槽和输入框使用这一轮廓；按钮与滑动高亮复用同一切角公式，保证预览与
   * 实机都呈现原版那种“小圆角 + 切角”的混合几何，而不是所有矩形控件都画成胶囊。
   */
  static void fillArmor(
      UiRenderContext context, UiRect bounds, int argb, float opacity, float radius) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    fillChamfered(context, bounds, large, small, large, small, argb, opacity);
  }

  /** 计算装甲面板大切角；上限与原版风格命令栏按钮一致，避免大面板过度削角。 */
  static float armorLargeCut(UiRect bounds, float requestedRadius) {
    if (bounds == null || !bounds.isPositive() || !(requestedRadius > 0f)) {
      return 0f;
    }
    float heightBudget = Math.max(2f, Math.min(7f, bounds.height() * 0.22f));
    return Math.max(0f, Math.min(requestedRadius, heightBudget));
  }

  /** 计算与大切角配对的小切角；大切角为 0 时退化为纯直边矩形。 */
  static float armorSmallCut(float largeCut) {
    if (!(largeCut > 0f)) {
      return 0f;
    }
    return Math.max(1f, Math.min(3f, largeCut * 0.45f));
  }

  /** 绘制成组按钮的浅灰凹槽：浅轨道底、轻压暗和 1px 内缘。 */
  static void groove(UiRenderContext context, UiRect bounds, float radius) {
    if (context == null || bounds == null || !bounds.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    // 深色主题的凹槽改用原版暗青底，让未选页签也像原版的分段按钮，而不是灰底胶囊槽。
    fillPanel(context, bounds, grooveFill(colors), 1f, radius);
    fillPanel(context, bounds, colors.border(), 0.055f, radius);
    outlinePanel(context, bounds, colors.border(), 0.24f, 1f, radius);
  }

  /** 返回分段按钮轨道的实际底色；文字对比度必须在这块底色上计算，而非沿用通用 rail。 */
  static int grooveFill(UiTheme.Colors colors) {
    if (colors.isDarkMode()) {
      return TradingWorkstationPaletteV1.mixRgb(colors.rail(), colors.primaryAction(), 0.22f);
    }
    // 浅色主题的 NAV/rail 接近白色；至少混入 12% 原版按钮蓝，轨道和未选页签才能在实机清晰分型。
    return TradingWorkstationPaletteV1.mixRgb(colors.rail(), colors.primaryAction(), 0.12f);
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
    outlineArmor(context, bounds, argb, opacity, lineWidth, radius);
  }

  /** 与 {@link #fillArmor} 同形的装甲面板描边。 */
  static void outlineArmor(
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
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    outlineChamfered(context, bounds, large, small, large, small, argb, opacity, lineWidth);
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
