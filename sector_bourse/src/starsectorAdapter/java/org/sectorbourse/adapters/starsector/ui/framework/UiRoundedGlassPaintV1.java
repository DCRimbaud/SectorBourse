/*
 * 职责：提供共享的圆角/装甲切角填充与描边原语，并保留旧高光入口以兼容调用方。
 * 输入/输出：逻辑矩形、语义色、透明度和角部尺度输出扁平色面或描边。
 * 不变量：面板使用交错装甲切角，圆形/胶囊数据控件继续使用圆角；颜色全部来自主题 token。
 * 边界：只调用共享 UiRenderContext，不读取业务状态、字体、游戏对象或宿主实现。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 共享 retained 组件的扁平圆角绘制原语；浅色主题不绘制玻璃高光或棱镜流光。 */
final class UiRoundedGlassPaintV1 {
  static final float CARD_RADIUS = 14f;
  // 浅色主题背景与白色面板明度接近，1px、低不透明度描边在实际游戏缩放下会直接消失。
  // 统一设置可读的最小边框宽度，调用方仍可通过更大的 lineWidth 表达焦点或模态层级。
  private static final float MIN_OUTLINE_WIDTH = 1.5f;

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

  /**
   * 绘制内部带单个圆角舷窗开口的切角装甲面板。
   *
   * <p>外轮廓与普通切角卡片共用同一大切角/小切角公式，内孔保留舷窗真实圆角；边界非法或尺寸不足时 由渲染后端退化为完整切角填充，调用方无需自行拼矩形补片。
   */
  static void fillArmorWithRoundedHole(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float radius,
      UiRect hole,
      float holeRadius) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    context.fillChamferedWithRoundedHole(
        bounds, large, small, large, small, hole, holeRadius, argb, clamp01(opacity));
  }

  /**
   * 绘制内部避让至多两个矩形舷窗安全带的切角背板。
   *
   * <p>安全孔只覆盖需要真实透明的开口区域；底板其余部分仍使用交错切角几何和同一透明度，不把每个 开口周围拆成多张独立卡片，避免阴影与边界重复叠加。
   */
  static void fillArmorWithRectHoles(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float radius,
      UiRect firstHole,
      UiRect secondHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    context.fillChamferedWithRectHoles(
        bounds, large, small, large, small, firstHole, secondHole, argb, clamp01(opacity));
  }

  /** 计算装甲面板大切角；上限与原版风格命令栏按钮一致，避免大面板过度削角。 */
  static float armorLargeCut(UiRect bounds, float requestedRadius) {
    if (bounds == null || !bounds.isPositive() || !(requestedRadius > 0f)) {
      return 0f;
    }
    // 按钮等矮控件仍按高度 22% 自动收紧切角；卡片和一级面板不再被旧 7px 硬顶压成近似圆角矩形。
    float heightBudget = Math.max(2f, Math.min(16f, bounds.height() * 0.22f));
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
    // 凹槽只画一次预混色面；不再叠第二层同形透明填充，避免边缘看起来像双层便签。
    int grooveSurface =
        TradingWorkstationPaletteV1.mixRgb(grooveFill(colors), colors.border(), 0.055f);
    fillPanel(context, bounds, grooveSurface, 1f, radius);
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
        bounds,
        Math.max(0f, radius),
        argb,
        Math.max(MIN_OUTLINE_WIDTH, lineWidth),
        clamp01(opacity));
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
        Math.max(MIN_OUTLINE_WIDTH, lineWidth),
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
    outlineChamfered(
        context,
        bounds,
        large,
        small,
        large,
        small,
        argb,
        opacity,
        Math.max(MIN_OUTLINE_WIDTH, lineWidth));
  }

  /**
   * 绘制带真实厚度的装甲容器：蓝色外沿、亮色倒角、深色内槽与内嵌面板依次收进。
   *
   * <p>只允许页面一级容器和模态框调用，调用方不再提前铺满整个背景。三层都是有宽度的实色 环带而非三道等粗细线，外沿到面层形成清楚的凹凸关系；二级卡片、列表行和按钮继续使用
   * 单层填充与单条轮廓，防止整页都长成多层便签。
   */
  static void fillArmorLayered(
      UiRenderContext context, UiRect bounds, int faceArgb, float faceOpacity, float radius) {
    if (context == null || bounds == null || !bounds.isPositive() || !(faceOpacity > 0f)) {
      return;
    }
    if (bounds.width() <= TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND * 3f
        || bounds.height() <= TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND * 3f) {
      fillArmor(context, bounds, faceArgb, faceOpacity, radius);
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    int outerArgb = colors.focus();
    int highlightArgb =
        colors.isDarkMode()
            ? TradingWorkstationPaletteV1.mixRgb(
                outerArgb, TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT, 0.34f)
            : TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT;
    int channelArgb =
        TradingWorkstationPaletteV1.mixRgb(
            TradingWorkstationPaletteV1.ARMOR_SHADE,
            outerArgb,
            colors.isDarkMode() ? 0.42f : 0.32f);
    fillArmorLayer(context, bounds, large, small, outerArgb, 1f);
    UiRect highlightBounds = inset(bounds, TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND);
    fillArmorLayer(
        context,
        highlightBounds,
        large - TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND * 2f,
        small - TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND * 2f,
        highlightArgb,
        colors.isDarkMode() ? 0.78f : 0.90f);
    UiRect channelBounds =
        inset(
            bounds,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND
                + TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND);
    fillArmorLayer(
        context,
        channelBounds,
        large
            - (TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND
                    + TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND)
                * 2f,
        small
            - (TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND
                    + TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND)
                * 2f,
        channelArgb,
        0.98f);
    UiRect faceBounds = inset(bounds, TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND);
    fillArmorLayer(
        context,
        faceBounds,
        large - TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND * 2f,
        small - TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND * 2f,
        faceArgb,
        clamp01(faceOpacity));
  }

  /** 按给定切角提交一层实色装甲环带，负切角在内部层退化为直边而不产生自交。 */
  private static void fillArmorLayer(
      UiRenderContext context, UiRect bounds, float large, float small, int argb, float opacity) {
    if (bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    float limit = Math.min(bounds.width(), bounds.height());
    float safeLarge = Math.max(0f, Math.min(large, limit * 0.45f));
    float safeSmall = Math.max(0f, Math.min(small, limit * 0.30f));
    context.fillChamfered(
        bounds, safeLarge, safeSmall, safeLarge, safeSmall, argb, clamp01(opacity));
  }

  private static UiRect inset(UiRect bounds, float inset) {
    return UiRect.of(
        bounds.x() + inset,
        bounds.y() + inset,
        Math.max(1f, bounds.width() - inset * 2f),
        Math.max(1f, bounds.height() - inset * 2f));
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
