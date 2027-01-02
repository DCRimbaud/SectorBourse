/*
 * 职责：提供共享的圆角/装甲切角填充与描边原语，并集中实现按钮、卡片、凹槽和输入框的实体装甲边缘。
 * 输入/输出：逻辑矩形、语义色、透明度和角部尺度输出单层数据面、双层凹槽或带实心厚度的组件装甲面。
 * 不变量：外圈、金属倒角、暗槽和面层都沿切角平行内缩并保持实体厚度；上层斜边只叠加在下层实色内，颜色全部来自主题 token。
 * 边界：只调用共享 UiRenderContext，不读取业务状态、字体、游戏对象或宿主实现。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 共享 retained 组件的切角实体装甲绘制原语；浅色主题不绘制玻璃高光或棱镜流光。 */
final class UiRoundedGlassPaintV1 {
  static final float CARD_RADIUS = 14f;
  // 浅色主题背景与白色面板明度接近，1px、低不透明度描边在实际游戏缩放下会直接消失。
  // 统一设置可读的最小边框宽度，调用方仍可通过更大的 lineWidth 表达焦点或模态层级。
  private static final float MIN_OUTLINE_WIDTH = 1.5f;

  // 组件装甲由外沿、金属倒角、暗槽三圈实体环带包围面层，刻意不是三道等粗细线：
  // 亮色外沿锁定轮廓，银蓝倒角承接面层；底边比顶边更厚，模拟板材下沿厚度。尺寸保持逻辑像素，
  // 实机 OpenGL 与离线 Java2D 读取同一常量，避免预览和实机分别“调厚一点”。
  private static final float PLATE_OUTER_SIDE = 2.20f;
  private static final float PLATE_OUTER_TOP = 1.80f;
  private static final float PLATE_OUTER_BOTTOM = 2.70f;
  private static final float PLATE_BEVEL_SIDE = 2.35f;
  private static final float PLATE_BEVEL_TOP = 2.00f;
  private static final float PLATE_BEVEL_BOTTOM = 2.85f;
  // 倒角总厚度中略多于一半留给金属面，其余是独立暗槽；暗槽低于约 0.8px 时会因抗锯齿
  // 与面层混成浅灰线，玩家仍只会看到一根粗蓝线，因此份额作为共享几何常量固定，不在各页面微调。
  private static final float METALLIC_BEVEL_SHARE = 0.58f;

  // 图表浮签最小只有 14–16px；装甲环带仍从该高度开始按比例压缩，
  // 因而页签、状态签、表头与图表小签都不会退回“单层平涂 + 一条细框”，同时不吞掉字形。
  private static final float MIN_PLATE_HEIGHT = 14f;
  private static final float MIN_PLATE_WIDTH = 24f;
  private static final float MIN_SOLID_PANEL_OPACITY = 0.90f;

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
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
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
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    context.fillChamfered(
        bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, clamp01(opacity));
  }

  static void fillPanel(
      UiRenderContext context, UiRect bounds, int argb, float opacity, float radius) {
    fillPanel(context, bounds, argb, opacity, radius, 0, 0f);
  }

  /**
   * 绘制常规卡片或内嵌面板的实体装甲底板。
   *
   * <p>外圈用冷青装甲边锁定轮廓，内层依次为金属倒角、深色内槽和真实面层。 四段都是连续实心凸八边形而不是重复描边；环带随高度从 0.5 到 1 倍收窄，因此 14–32px
   * 的小签、表头与徽章也能保留清楚厚度，缩放到 1366×768 时不会退化成一条稍粗的蓝线。 选中或悬停只替换外圈混色，不再另叠第二道轮廓。
   */
  static void fillPanel(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float radius,
      int accentArgb,
      float accentOpacity) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    if (!supportsArmorPlate(bounds) || opacity < MIN_SOLID_PANEL_OPACITY) {
      fillArmor(context, bounds, argb, opacity, radius);
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    float scale = plateScale(bounds.height());
    int rim = panelRimColor(colors);
    if (accentOpacity > 0f && accentArgb != 0) {
      rim = TradingWorkstationPaletteV1.mixRgb(rim, accentArgb, clamp01(accentOpacity));
    }
    fillBeveledChamfered(
        context,
        bounds,
        large,
        small,
        large,
        small,
        argb,
        opacity,
        rim,
        panelBevelColor(colors),
        PLATE_OUTER_SIDE * scale,
        PLATE_OUTER_TOP * scale,
        PLATE_OUTER_BOTTOM * scale,
        PLATE_BEVEL_SIDE * scale,
        PLATE_BEVEL_TOP * scale,
        PLATE_BEVEL_BOTTOM * scale);
  }

  /**
   * 绘制交错切角的装甲面板：左上/右下大切角，右上/左下小切角。
   *
   * <p>切角由面板高度与调用方给出的圆角预算共同限制，避免小控件自交或大面板退化成斜八边形。 卡片、面板、页签凹槽和输入框使用这一轮廓；按钮与滑动高亮复用同一切角公式，保证预览与
   * 实机都呈现原版那种“小圆角 + 切角”的混合几何，而不是所有矩形控件都画成胶囊。
   */
  static void fillArmor(
      UiRenderContext context, UiRect bounds, int argb, float opacity, float radius) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    // 入口已经做过一次裁剪判定，这里直接提交后端，避免长列表每帧对同一矩形重复查询 clip。
    context.fillChamfered(bounds, large, small, large, small, argb, clamp01(opacity));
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
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    context.fillChamferedWithRoundedHole(
        bounds, large, small, large, small, hole, holeRadius, argb, clamp01(opacity));
  }

  /**
   * 绘制带圆角舷窗开口的实体装甲面板。
   *
   * <p>订单页等主体容器也需要和卡片一致的装甲厚度，但开口会让普通整块叠层穿帮。这里让外圈、金属倒角、暗槽和面层
   * 各自使用同一套切角外轮廓，并把内孔逐层按环带厚度向外扩，使开口四周也留下连续的金属包边。缩进后的孔若被 面板边界夹紧，渲染后端会安全退化为无孔层，不把透明区扩展到容器之外。
   */
  static void fillPanelWithRoundedHole(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float radius,
      UiRect hole,
      float holeRadius) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    if (!supportsArmorPlate(bounds)
        || opacity < MIN_SOLID_PANEL_OPACITY
        || hole == null
        || !hole.isPositive()) {
      fillArmorWithRoundedHole(context, bounds, argb, opacity, radius, hole, holeRadius);
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    fillBeveledChamferedWithRoundedHole(
        context,
        bounds,
        large,
        small,
        large,
        small,
        argb,
        opacity,
        panelRimColor(colors),
        panelBevelColor(colors),
        hole,
        holeRadius);
  }

  /**
   * 绘制带真实圆形舷窗开口的实体装甲面板。
   *
   * <p>舷窗内容由底层 Campaign 渲染，面板本身必须把外框安全带以外的区域完整挖空，否则后绘制的 不透明面板会盖住舷窗，只留下一个空白矩形。这里统一按 {@link
   * TradingWorkstationPortholeV1} 的外框偏移和圆角公式扩大裁空范围，再把扩大后的孔交给四层实体结构绘制；开口越界或尺寸过小时
   * 安全退化为完整面板，绝不把透明区域切到节点边界之外。
   */
  static void fillPanelWithPortholeOpening(
      UiRenderContext context,
      UiRect bounds,
      float armorRadius,
      int fill,
      float opacity,
      UiRect openingHole) {
    if (context == null || bounds == null || !bounds.isPositive() || !(opacity > 0f)) {
      return;
    }
    if (openingHole == null || !openingHole.isPositive()) {
      fillPanel(context, bounds, fill, opacity, armorRadius);
      return;
    }
    // 舷窗外框最外圈会覆盖到孔边缘之外，裁空必须连同这段框宽一起让出；
    // 多留 0.5px 是给 OpenGL 像素取整的容差，避免实机缩放时框外露出面板细边。
    float clearance = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET + 0.5f;
    UiRect cutout =
        UiRect.of(
            openingHole.x() - clearance,
            openingHole.y() - clearance,
            openingHole.width() + clearance * 2f,
            openingHole.height() + clearance * 2f);
    if (cutout.x() < bounds.x()
        || cutout.y() < bounds.y()
        || cutout.right() > bounds.right()
        || cutout.bottom() > bounds.bottom()) {
      // 容器高度不足时宁可暂时不显示舷窗，也不能让扣孔越出装甲板，破坏外轮廓或切掉邻接卡片。
      fillPanel(context, bounds, fill, opacity, armorRadius);
      return;
    }
    float cutoutRadius =
        TradingWorkstationPortholeV1.openingRadius(openingHole.width(), openingHole.height())
            + clearance;
    fillPanelWithRoundedHole(context, bounds, fill, opacity, armorRadius, cutout, cutoutRadius);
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
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    context.fillChamferedWithRectHoles(
        bounds, large, small, large, small, firstHole, secondHole, argb, clamp01(opacity));
  }

  /**
   * 绘制带至多两个透明安全带开孔的实体装甲面板。
   *
   * <p>三个连续实心层均扣除同一组矩形孔，且内层孔按外圈与倒角厚度向外扩展，保证孔边仍有可见装甲环带。 所有扩展后的孔都在当前层边界内夹紧，调用方无需了解当前缩放或环带宽度。
   */
  static void fillPanelWithRectHoles(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float radius,
      UiRect firstHole,
      UiRect secondHole) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    boolean hasFirst = firstHole != null && firstHole.isPositive();
    boolean hasSecond = secondHole != null && secondHole.isPositive();
    if (!supportsArmorPlate(bounds)
        || opacity < MIN_SOLID_PANEL_OPACITY
        || (!hasFirst && !hasSecond)) {
      fillArmorWithRectHoles(context, bounds, argb, opacity, radius, firstHole, secondHole);
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    fillBeveledChamferedWithRectHoles(
        context,
        bounds,
        large,
        small,
        large,
        small,
        argb,
        opacity,
        panelRimColor(colors),
        panelBevelColor(colors),
        firstHole,
        secondHole);
  }

  /**
   * 绘制按钮与外层点选控件的实体装甲面。
   *
   * <p>按钮不能用“平涂 + 细框”冒充层次：外圈先按面色亮度生成更深的轮廓，再用一条金属倒角环带过渡到真实按钮面。
   * 底边留得比顶边厚，让按钮看起来像一块被托起的飞船面板；选中、悬停和按压只改变外圈强调混色，文字仍叠在调用方 传入的 {@code faceArgb}
   * 上，因此既有对比度公式不需要重算。极矮控件按高度收窄环带，避免厚度吃掉按钮文字行。
   */
  static void fillArmorControl(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int faceArgb,
      float faceOpacity,
      int accentArgb,
      float accentOpacity) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !(faceOpacity > 0f)
        || !context.intersectsClip(bounds)) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float compactScale = plateScale(bounds.height());
    // 按钮是截图中被箭头指出的细线来源：旧参数在 32px 高度下只留下约 1px 的中间倒角，
    // 斜切边经过抗锯齿后只剩一根亮丝。这里把外沿和受光/压暗倒角加厚成实体台阶；
    // 内部仍再切出一圈压暗槽，因此外观是“蓝外沿—金属倒角—内槽—按钮面”，不是加粗蓝线。
    float outerSide = 1.90f * compactScale;
    float outerTop = 1.65f * compactScale;
    float outerBottom = 2.45f * compactScale;
    float bevelSide = 2.05f * compactScale;
    float bevelTop = 1.80f * compactScale;
    float bevelBottom = 2.55f * compactScale;
    if (bounds.height() < outerTop + bevelTop + outerBottom + bevelBottom + 6f) {
      fillChamfered(
          context,
          bounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          faceArgb,
          faceOpacity);
      return;
    }
    int rim = controlRimColor(colors, faceArgb);
    if (accentOpacity > 0f && accentArgb != 0) {
      rim = TradingWorkstationPaletteV1.mixRgb(rim, accentArgb, clamp01(accentOpacity));
    }
    fillBeveledChamfered(
        context,
        bounds,
        topLeftCut,
        topRightCut,
        bottomRightCut,
        bottomLeftCut,
        faceArgb,
        faceOpacity,
        rim,
        controlBevelColor(colors, faceArgb),
        outerSide,
        outerTop,
        outerBottom,
        bevelSide,
        bevelTop,
        bevelBottom);
  }

  /**
   * 绘制输入框、搜索框和分组凹槽的内嵌装甲面。
   *
   * <p>凹槽与按钮相反：先铺较暗的完整结构色，再把真实输入面缩进到里面，形成被壳体包住的下沉感。 焦点的 {@code edgeArgb} 只影响外圈混色，不再额外叠一条 1px
   * 描边；这样实机字体变粗或缩放后边框也不会 出现“双线框”。不可见裁剪区直接退出，长列表滚动时为屏外输入框省掉多余多边形提交。
   */
  static void fillRecessedControl(
      UiRenderContext context,
      UiRect bounds,
      int faceArgb,
      float faceOpacity,
      float radius,
      int edgeArgb) {
    if (!canPaint(context, bounds) || !(faceOpacity > 0f)) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    float rimWidth = Math.max(1.35f, Math.min(1.85f, bounds.height() * 0.085f));
    int rim =
        edgeArgb == 0
            ? TradingWorkstationPaletteV1.mixRgb(colors.border(), colors.surface(), 0.28f)
            : TradingWorkstationPaletteV1.mixRgb(colors.border(), edgeArgb, 0.68f);
    fillBeveledChamfered(
        context,
        bounds,
        large,
        small,
        large,
        small,
        faceArgb,
        faceOpacity,
        rim,
        rim,
        rimWidth,
        rimWidth + 0.35f,
        Math.max(0.8f, rimWidth - 0.25f),
        0f,
        0f,
        0f);
  }

  /** 计算装甲面板大切角；上限与原版风格命令栏按钮一致，避免大面板过度削角。 */
  static float armorLargeCut(UiRect bounds, float requestedRadius) {
    if (bounds == null || !bounds.isPositive() || !(requestedRadius > 0f)) {
      return 0f;
    }
    // 按钮等矮控件按高度 30% 自动收紧切角；卡片和一级面板不再被旧 7px 硬顶压成近似圆角矩形。
    float heightBudget = Math.max(2f, Math.min(18f, bounds.height() * 0.30f));
    return Math.max(0f, Math.min(requestedRadius, heightBudget));
  }

  /** 计算与大切角配对的小切角；大切角为 0 时退化为纯直边矩形。 */
  static float armorSmallCut(float largeCut) {
    if (!(largeCut > 0f)) {
      return 0f;
    }
    return Math.max(1f, Math.min(3.4f, largeCut * 0.32f));
  }

  /** 绘制成组按钮的浅灰凹槽：暗结构外圈包住浅轨道底，形成真实下沉槽。 */
  static void groove(UiRenderContext context, UiRect bounds, float radius) {
    if (!canPaint(context, bounds)) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    int grooveSurface =
        TradingWorkstationPaletteV1.mixRgb(grooveFill(colors), colors.border(), 0.055f);
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    int rim =
        TradingWorkstationPaletteV1.mixRgb(
            grooveSurface, colors.border(), colors.isDarkMode() ? 0.58f : 0.46f);
    fillBeveledChamfered(
        context,
        bounds,
        large,
        small,
        large,
        small,
        grooveSurface,
        1f,
        rim,
        rim,
        1.35f,
        1.30f,
        1.15f,
        0f,
        0f,
        0f);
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
    if (!canPaint(context, bounds) || !(opacity > 0f) || !(lineWidth > 0f)) {
      return;
    }
    context.strokeRounded(
        bounds,
        Math.max(0f, radius),
        argb,
        Math.max(MIN_OUTLINE_WIDTH, lineWidth),
        clamp01(opacity));
  }

  /** 非数据图形专用的语义焦点环；仅由共享交互状态节点调用，避免组件散落裸圆角描边。 */
  static void focusRing(
      UiRenderContext context,
      UiRect bounds,
      int argb,
      float opacity,
      float lineWidth,
      float radius) {
    if (!canPaint(context, bounds) || !(opacity > 0f) || !(lineWidth > 0f)) {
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
    if (!canPaint(context, bounds) || !(opacity > 0f) || !(lineWidth > 0f)) {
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
    if (!canPaint(context, bounds) || !(opacity > 0f) || !(lineWidth > 0f)) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    context.strokeChamfered(
        bounds,
        large,
        small,
        large,
        small,
        argb,
        Math.max(MIN_OUTLINE_WIDTH, lineWidth),
        clamp01(opacity));
  }

  /**
   * 只给已绘制组件的边缘补一圈有厚度的悬停装甲带，不覆盖中间正文或子控件。
   *
   * <p>悬停层往往在子节点之后绘制。若用整块填充或 1px 描边，前者会盖住文字，后者又退回玩家否决过的“细线框”。 这里用“切角外轮廓减去内缩圆角孔”一次性提交 2–3px
   * 实心环带，中心保持透明，适合命令栏槽位和浮层命中反馈。
   */
  static void highlightArmorRim(
      UiRenderContext context, UiRect bounds, float radius, int argb, float opacity) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float band = Math.max(1.8f, Math.min(3.2f, bounds.height() * 0.11f));
    if (bounds.width() <= band * 2f + 2f || bounds.height() <= band * 2f + 2f) {
      return;
    }
    float large = armorLargeCut(bounds, radius);
    float small = armorSmallCut(large);
    UiRect inner = inset(bounds, band);
    float innerRadius = Math.max(0f, radius - band);
    context.fillChamferedWithRoundedHole(
        bounds, large, small, large, small, inner, innerRadius, argb, clamp01(opacity));
  }

  /**
   * 绘制带真实厚度的装甲容器：蓝色外沿、亮色倒角、深色内槽与内嵌面板依次收进。
   *
   * <p>只允许页面一级容器和模态框调用，调用方不再提前铺满整个背景。四层都是有宽度的实色环带而非多道等粗细线， 外沿到面层形成清楚的凹凸关系；二级卡片、按钮、表头与标签改由 {@link
   * #fillPanel} / {@link #fillArmorControl} 生成较轻的外沿、方向倒角、暗槽和面层，数据面则继续单层填充，三种层级不会全部长成同一种厚度。
   */
  static void fillArmorLayered(
      UiRenderContext context, UiRect bounds, int faceArgb, float faceOpacity, float radius) {
    if (!canPaint(context, bounds) || !(faceOpacity > 0f)) {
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
    int outerArgb = colors.isDarkMode() ? colors.focus() : panelRimColor(colors);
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
    float highlightLarge =
        insetCut(
            large,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND);
    float highlightSmall =
        insetCut(
            small,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND);
    fillArmorLayer(
        context,
        highlightBounds,
        highlightLarge,
        highlightSmall,
        highlightArgb,
        colors.isDarkMode() ? 0.78f : 0.90f);
    UiRect channelBounds =
        inset(
            bounds,
            TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND
                + TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND);
    float channelLarge =
        insetCut(
            highlightLarge,
            TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND);
    float channelSmall =
        insetCut(
            highlightSmall,
            TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND);
    fillArmorLayer(context, channelBounds, channelLarge, channelSmall, channelArgb, 0.98f);
    UiRect faceBounds = inset(bounds, TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND);
    // 外圈、亮带、暗槽和面层都按同一平均法向厚度平行内缩；各层斜边落在下层实色内部，
    // 既不会因共线抗锯齿露出背景白缝，也能让倒角处的装甲层次连续绕角。
    float faceLarge =
        insetFaceCut(
            channelLarge,
            TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND);
    float faceSmall =
        insetFaceCut(
            channelSmall,
            TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND,
            TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND);
    fillArmorLayer(context, faceBounds, faceLarge, faceSmall, faceArgb, clamp01(faceOpacity));
  }

  /**
   * 绘制带真实舷窗开口的一级页面装甲，并与宿主壳层保持同一厚度和切角。
   *
   * <p>宿主在存在舷窗时只能用单色圆环给底层腾出透明区，无法同时画出四段厚度；如果 retained 页面再调用 {@link
   * #fillPanelWithPortholeOpening}，卡片级环带会覆盖页面级装甲，实机就会变成 细边或“框套框”。这里显式复用 {@link
   * TradingWorkstationChromeV1} 的页面级宽度与切角，外圈、 倒角、暗槽和面层统一内缩并对同一个舷窗安全带扩孔，使实机、预览和宿主壳层只呈现一套一级边框。
   *
   * <p>无开口时退化为页面级无孔装甲；开口越过边界、尺寸不足或任一层无法在边界内保持孔形时关闭 开孔并完整绘制面板，宁可暂时遮住舷窗也不向面板外裁出透明缺口。
   */
  static void fillArmorLayeredWithPortholeOpening(
      UiRenderContext context,
      UiRect bounds,
      int faceArgb,
      float faceOpacity,
      float radius,
      UiRect openingHole) {
    if (!canPaint(context, bounds) || !(faceOpacity > 0f)) {
      return;
    }
    if (openingHole == null || !openingHole.isPositive()) {
      fillHostLayeredArmor(context, bounds, faceArgb, faceOpacity, radius, null, 0f);
      return;
    }
    float clearance = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET + 0.5f;
    UiRect cutout =
        UiRect.of(
            openingHole.x() - clearance,
            openingHole.y() - clearance,
            openingHole.width() + clearance * 2f,
            openingHole.height() + clearance * 2f);
    if (cutout.x() < bounds.x()
        || cutout.y() < bounds.y()
        || cutout.right() > bounds.right()
        || cutout.bottom() > bounds.bottom()) {
      // 开口越界时不能把透明区切到一级面板外轮廓之外；完整面板优先于坏孔。
      fillHostLayeredArmor(context, bounds, faceArgb, faceOpacity, radius, null, 0f);
      return;
    }
    float cutoutRadius =
        TradingWorkstationPortholeV1.openingRadius(openingHole.width(), openingHole.height())
            + clearance;
    fillHostLayeredArmor(context, bounds, faceArgb, faceOpacity, radius, cutout, cutoutRadius);
  }

  /**
   * 用宿主工作台的一级几何绘制四层实体装甲，并可选裁出圆角舷窗。
   *
   * <p>几何必须读取 {@link TradingWorkstationChromeV1#panelLargeCut}，不能用卡片原语的 {@link
   * #armorLargeCut}；两者在大面板上分别产生 12px 与 18px 切角，混用会在角落露出旧壳层。
   * 所有层都在同一坐标系内按法向厚度平行内缩，孔也按同样厚度逐层外扩，避免共线抗锯齿白缝。
   */
  private static void fillHostLayeredArmor(
      UiRenderContext context,
      UiRect bounds,
      int faceArgb,
      float faceOpacity,
      float radius,
      UiRect hole,
      float holeRadius) {
    UiTheme.Colors colors = context.theme().colors();
    int outerArgb = colors.isDarkMode() ? colors.focus() : panelRimColor(colors);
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
    float width = bounds.width();
    float height = bounds.height();
    float large = TradingWorkstationChromeV1.panelLargeCut(width, height, radius);
    if (large <= 0.5f) {
      // 极小面板无法形成有效切角，退化为圆角面层且仍遵守同一开口规则。
      if (hole != null && hole.isPositive()) {
        context.fillRoundedWithHole(
            bounds, Math.max(0f, radius), hole, holeRadius, faceArgb, clamp01(faceOpacity));
      } else {
        context.fillRounded(bounds, Math.max(0f, radius), faceArgb, clamp01(faceOpacity));
      }
      return;
    }
    float small = TradingWorkstationChromeV1.panelSmallCut(large, 0f);
    float outerBand = TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND;
    float highlightBand = TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND;
    float channelBand = TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND;
    float totalBand = TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND;
    UiRect highlightBounds = inset(bounds, outerBand);
    float highlightLarge =
        TradingWorkstationChromeV1.insetArmorRingCut(large, outerBand, outerBand);
    float highlightSmall =
        TradingWorkstationChromeV1.insetArmorRingCut(small, outerBand, outerBand);
    float channelInset = outerBand + highlightBand;
    UiRect channelBounds = inset(bounds, channelInset);
    float channelLarge =
        TradingWorkstationChromeV1.insetArmorRingCut(highlightLarge, highlightBand, highlightBand);
    float channelSmall =
        TradingWorkstationChromeV1.insetArmorRingCut(highlightSmall, highlightBand, highlightBand);
    UiRect faceBounds = inset(bounds, totalBand);
    float faceLarge =
        TradingWorkstationChromeV1.insetArmorFaceCut(channelLarge, channelBand, channelBand);
    float faceSmall =
        TradingWorkstationChromeV1.insetArmorFaceCut(channelSmall, channelBand, channelBand);

    UiRect highlightHole = null;
    UiRect channelHole = null;
    UiRect faceHole = null;
    if (hole != null && hole.isPositive()) {
      highlightHole = expandHoleWithin(hole, outerBand, outerBand, outerBand, highlightBounds);
      channelHole =
          highlightHole == null
              ? null
              : expandHoleWithin(
                  highlightHole, highlightBand, highlightBand, highlightBand, channelBounds);
      faceHole =
          channelHole == null
              ? null
              : expandHoleWithin(channelHole, channelBand, channelBand, channelBand, faceBounds);
      if (highlightHole == null || channelHole == null || faceHole == null) {
        // 任何一层不能保持孔形时就关闭整块开孔，禁止外圈已挖空而面层重新盖死。
        hole = null;
      }
    }
    fillHostLayeredArmorLayer(context, bounds, large, small, outerArgb, 1f, hole, holeRadius);
    fillHostLayeredArmorLayer(
        context,
        highlightBounds,
        highlightLarge,
        highlightSmall,
        highlightArgb,
        colors.isDarkMode()
            ? TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_DARK
            : TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_LIGHT,
        hole == null ? null : highlightHole,
        holeRadius + outerBand);
    fillHostLayeredArmorLayer(
        context,
        channelBounds,
        channelLarge,
        channelSmall,
        channelArgb,
        TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_ALPHA,
        hole == null ? null : channelHole,
        holeRadius + channelInset);
    fillHostLayeredArmorLayer(
        context,
        faceBounds,
        faceLarge,
        faceSmall,
        faceArgb,
        clamp01(faceOpacity),
        hole == null ? null : faceHole,
        holeRadius + totalBand);
  }

  /** 提交一级装甲的一层实心轮廓；有孔时使用共享圆角孔原语并夹紧切角避免自交。 */
  private static void fillHostLayeredArmorLayer(
      UiRenderContext context,
      UiRect bounds,
      float large,
      float small,
      int argb,
      float opacity,
      UiRect hole,
      float holeRadius) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float limit = Math.min(bounds.width(), bounds.height());
    float safeLarge = Math.max(0f, Math.min(large, limit * 0.45f));
    float safeSmall = Math.max(0f, Math.min(small, limit * 0.30f));
    if (hole != null && hole.isPositive()) {
      context.fillChamferedWithRoundedHole(
          bounds,
          safeLarge,
          safeSmall,
          safeLarge,
          safeSmall,
          hole,
          Math.max(0f, holeRadius),
          argb,
          clamp01(opacity));
      return;
    }
    context.fillChamfered(
        bounds, safeLarge, safeSmall, safeLarge, safeSmall, argb, clamp01(opacity));
  }

  /** 按给定切角提交一层实色装甲环带，负切角在内部层退化为直边而不产生自交。 */
  private static void fillArmorLayer(
      UiRenderContext context, UiRect bounds, float large, float small, int argb, float opacity) {
    if (!canPaint(context, bounds) || !(opacity > 0f)) {
      return;
    }
    float limit = Math.min(bounds.width(), bounds.height());
    float safeLarge = Math.max(0f, Math.min(large, limit * 0.45f));
    float safeSmall = Math.max(0f, Math.min(small, limit * 0.30f));
    context.fillChamfered(
        bounds, safeLarge, safeSmall, safeLarge, safeSmall, argb, clamp01(opacity));
  }

  /**
   * 把外轮廓、金属倒角、压暗内槽和真实面层依次向内缩进，生成有实体厚度的切角装甲板。
   *
   * <p>倒角缩进量按相邻两条边的平均法向厚度推导平行切角，避免外层与内层在斜边上共线；四角允许分别退化到直角，
   * 但任何仍有切角的层都必须落在下层实色内部，防止覆盖率抗锯齿叠出背景白缝。当倒角带厚度为零时，只提交外圈 和面层两段，供凹槽与输入框复用而没有多余的一层薄膜。
   */
  private static void fillBeveledChamfered(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int faceArgb,
      float faceOpacity,
      int rimArgb,
      int bevelArgb,
      float outerSide,
      float outerTop,
      float outerBottom,
      float bevelSide,
      float bevelTop,
      float bevelBottom) {
    if (context == null
        || bounds == null
        || !bounds.isPositive()
        || !(faceOpacity > 0f)
        || !context.intersectsClip(bounds)) {
      return;
    }
    float safeOuterSide = Math.max(0f, outerSide);
    float safeOuterTop = Math.max(0f, outerTop);
    float safeOuterBottom = Math.max(0f, outerBottom);
    float safeBevelSide = Math.max(0f, bevelSide);
    float safeBevelTop = Math.max(0f, bevelTop);
    float safeBevelBottom = Math.max(0f, bevelBottom);
    float totalSide = safeOuterSide + safeBevelSide;
    float totalTop = safeOuterTop + safeBevelTop;
    float totalBottom = safeOuterBottom + safeBevelBottom;
    if (bounds.width() <= totalSide * 2f + 4f || bounds.height() <= totalTop + totalBottom + 4f) {
      context.fillChamfered(
          bounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          faceArgb,
          clamp01(faceOpacity));
      return;
    }
    // 第一层是完整轮廓的实心外圈；它不会被后续细描边盖住，缩放后仍是一条有厚度的结构边。
    context.fillChamfered(
        bounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, rimArgb, 0.98f);
    UiRect bevelBounds = insetAsymmetric(bounds, safeOuterSide, safeOuterTop, safeOuterBottom);
    float bevelTopLeft = insetCut(topLeftCut, safeOuterSide, safeOuterTop);
    float bevelTopRight = insetCut(topRightCut, safeOuterSide, safeOuterTop);
    float bevelBottomRight = insetCut(bottomRightCut, safeOuterSide, safeOuterBottom);
    float bevelBottomLeft = insetCut(bottomLeftCut, safeOuterSide, safeOuterBottom);
    if (safeBevelSide <= 0f && safeBevelTop <= 0f && safeBevelBottom <= 0f) {
      // 凹槽只需要“暗结构圈 + 内面”两段；直接把真实面铺满已经缩进的内框，避免额外叠第三层。
      // 内面仍按同一平行内缩公式收进，避免与外圈共线后在斜边抗锯齿时露出背景白缝。
      context.fillChamfered(
          bevelBounds,
          insetFaceCut(topLeftCut, safeOuterSide, safeOuterTop),
          insetFaceCut(topRightCut, safeOuterSide, safeOuterTop),
          insetFaceCut(bottomRightCut, safeOuterSide, safeOuterBottom),
          insetFaceCut(bottomLeftCut, safeOuterSide, safeOuterBottom),
          faceArgb,
          clamp01(faceOpacity));
      return;
    }
    // 防复发：不要把整段内缩都涂成单一金属倒角，否则浅色主题贴到白底仍会像“粗一点的蓝线”。
    // 同一总厚度拆成金属倒角与暗槽两种实体环带：外沿、倒角、暗槽、面层各占独立宽度。
    // 倒角上若再叠方向性多边形，会与暗槽边或外轮廓共线并在抗锯齿处露出白弧；这里只使用
    // 严格嵌套的实心层，既保留装甲厚度，也让每层斜边只与下层混合。
    float metallicSide = safeBevelSide * METALLIC_BEVEL_SHARE;
    float metallicTop = safeBevelTop * METALLIC_BEVEL_SHARE;
    float metallicBottom = safeBevelBottom * METALLIC_BEVEL_SHARE;
    float channelSide = safeBevelSide - metallicSide;
    float channelTop = safeBevelTop - metallicTop;
    float channelBottom = safeBevelBottom - metallicBottom;
    context.fillChamfered(
        bevelBounds,
        bevelTopLeft,
        bevelTopRight,
        bevelBottomRight,
        bevelBottomLeft,
        bevelArgb,
        0.98f);
    UiRect channelBounds = insetAsymmetric(bevelBounds, metallicSide, metallicTop, metallicBottom);
    float channelTopLeft = insetCut(bevelTopLeft, metallicSide, metallicTop);
    float channelTopRight = insetCut(bevelTopRight, metallicSide, metallicTop);
    float channelBottomRight = insetCut(bevelBottomRight, metallicSide, metallicBottom);
    float channelBottomLeft = insetCut(bevelBottomLeft, metallicSide, metallicBottom);
    context.fillChamfered(
        channelBounds,
        channelTopLeft,
        channelTopRight,
        channelBottomRight,
        channelBottomLeft,
        armorChannelColor(context.theme().colors(), bevelArgb),
        0.98f);
    UiRect faceBounds = insetAsymmetric(channelBounds, channelSide, channelTop, channelBottom);
    float faceTopLeft = insetFaceCut(channelTopLeft, channelSide, channelTop);
    float faceTopRight = insetFaceCut(channelTopRight, channelSide, channelTop);
    float faceBottomRight = insetFaceCut(channelBottomRight, channelSide, channelBottom);
    float faceBottomLeft = insetFaceCut(channelBottomLeft, channelSide, channelBottom);
    context.fillChamfered(
        faceBounds,
        faceTopLeft,
        faceTopRight,
        faceBottomRight,
        faceBottomLeft,
        faceArgb,
        clamp01(faceOpacity));
  }

  private static void fillBeveledChamferedWithRoundedHole(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int faceArgb,
      float faceOpacity,
      int rimArgb,
      int bevelArgb,
      UiRect hole,
      float holeRadius) {
    float outerSide = PLATE_OUTER_SIDE;
    float outerTop = PLATE_OUTER_TOP;
    float outerBottom = PLATE_OUTER_BOTTOM;
    float bevelSide = PLATE_BEVEL_SIDE;
    float bevelTop = PLATE_BEVEL_TOP;
    float bevelBottom = PLATE_BEVEL_BOTTOM;
    float metallicSide = bevelSide * METALLIC_BEVEL_SHARE;
    float metallicTop = bevelTop * METALLIC_BEVEL_SHARE;
    float metallicBottom = bevelBottom * METALLIC_BEVEL_SHARE;
    float channelSide = bevelSide - metallicSide;
    float channelTop = bevelTop - metallicTop;
    float channelBottom = bevelBottom - metallicBottom;
    UiRect bevelBounds = insetAsymmetric(bounds, outerSide, outerTop, outerBottom);
    UiRect bevelHole = expandHoleWithin(hole, outerSide, outerTop, outerBottom, bevelBounds);
    UiRect channelBounds = insetAsymmetric(bevelBounds, metallicSide, metallicTop, metallicBottom);
    UiRect channelHole =
        bevelHole == null
            ? null
            : expandHoleWithin(bevelHole, metallicSide, metallicTop, metallicBottom, channelBounds);
    UiRect faceBounds = insetAsymmetric(channelBounds, channelSide, channelTop, channelBottom);
    UiRect faceHole =
        channelHole == null
            ? null
            : expandHoleWithin(channelHole, channelSide, channelTop, channelBottom, faceBounds);
    if (bevelHole == null || channelHole == null || faceHole == null) {
      // 任何一层无法在内缩后的边界里保持开口时，整块一次性退化为完整装甲板，不能先画外圈再盖成实心块。
      fillBeveledChamfered(
          context,
          bounds,
          topLeftCut,
          topRightCut,
          bottomRightCut,
          bottomLeftCut,
          faceArgb,
          faceOpacity,
          rimArgb,
          bevelArgb,
          outerSide,
          outerTop,
          outerBottom,
          bevelSide,
          bevelTop,
          bevelBottom);
      return;
    }
    context.fillChamferedWithRoundedHole(
        bounds,
        topLeftCut,
        topRightCut,
        bottomRightCut,
        bottomLeftCut,
        hole,
        holeRadius,
        rimArgb,
        0.98f);
    float holeRadiusOnBevel = holeRadius + outerSide;
    float bevelTopLeft = insetCut(topLeftCut, outerSide, outerTop);
    float bevelTopRight = insetCut(topRightCut, outerSide, outerTop);
    float bevelBottomRight = insetCut(bottomRightCut, outerSide, outerBottom);
    float bevelBottomLeft = insetCut(bottomLeftCut, outerSide, outerBottom);
    context.fillChamferedWithRoundedHole(
        bevelBounds,
        bevelTopLeft,
        bevelTopRight,
        bevelBottomRight,
        bevelBottomLeft,
        bevelHole,
        holeRadiusOnBevel,
        bevelArgb,
        0.98f);
    float channelTopLeft = insetCut(bevelTopLeft, metallicSide, metallicTop);
    float channelTopRight = insetCut(bevelTopRight, metallicSide, metallicTop);
    float channelBottomRight = insetCut(bevelBottomRight, metallicSide, metallicBottom);
    float channelBottomLeft = insetCut(bevelBottomLeft, metallicSide, metallicBottom);
    float holeRadiusOnChannel = holeRadiusOnBevel + metallicSide;
    context.fillChamferedWithRoundedHole(
        channelBounds,
        channelTopLeft,
        channelTopRight,
        channelBottomRight,
        channelBottomLeft,
        channelHole,
        holeRadiusOnChannel,
        armorChannelColor(context.theme().colors(), bevelArgb),
        0.98f);
    float faceTopLeft = insetFaceCut(channelTopLeft, channelSide, channelTop);
    float faceTopRight = insetFaceCut(channelTopRight, channelSide, channelTop);
    float faceBottomRight = insetFaceCut(channelBottomRight, channelSide, channelBottom);
    float faceBottomLeft = insetFaceCut(channelBottomLeft, channelSide, channelBottom);
    float holeRadiusOnFace = holeRadiusOnChannel + channelSide;
    context.fillChamferedWithRoundedHole(
        faceBounds,
        faceTopLeft,
        faceTopRight,
        faceBottomRight,
        faceBottomLeft,
        faceHole,
        holeRadiusOnFace,
        faceArgb,
        clamp01(faceOpacity));
  }

  private static void fillBeveledChamferedWithRectHoles(
      UiRenderContext context,
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int faceArgb,
      float faceOpacity,
      int rimArgb,
      int bevelArgb,
      UiRect firstHole,
      UiRect secondHole) {
    float outerSide = PLATE_OUTER_SIDE;
    float outerTop = PLATE_OUTER_TOP;
    float outerBottom = PLATE_OUTER_BOTTOM;
    float bevelSide = PLATE_BEVEL_SIDE;
    float bevelTop = PLATE_BEVEL_TOP;
    float bevelBottom = PLATE_BEVEL_BOTTOM;
    float metallicSide = bevelSide * METALLIC_BEVEL_SHARE;
    float metallicTop = bevelTop * METALLIC_BEVEL_SHARE;
    float metallicBottom = bevelBottom * METALLIC_BEVEL_SHARE;
    float channelSide = bevelSide - metallicSide;
    float channelTop = bevelTop - metallicTop;
    float channelBottom = bevelBottom - metallicBottom;
    context.fillChamferedWithRectHoles(
        bounds,
        topLeftCut,
        topRightCut,
        bottomRightCut,
        bottomLeftCut,
        firstHole,
        secondHole,
        rimArgb,
        0.98f);
    UiRect bevelBounds = insetAsymmetric(bounds, outerSide, outerTop, outerBottom);
    UiRect bevelFirst = expandHoleWithin(firstHole, outerSide, outerTop, outerBottom, bevelBounds);
    UiRect bevelSecond =
        expandHoleWithin(secondHole, outerSide, outerTop, outerBottom, bevelBounds);
    context.fillChamferedWithRectHoles(
        bevelBounds,
        insetCut(topLeftCut, outerSide, outerTop),
        insetCut(topRightCut, outerSide, outerTop),
        insetCut(bottomRightCut, outerSide, outerBottom),
        insetCut(bottomLeftCut, outerSide, outerBottom),
        bevelFirst,
        bevelSecond,
        bevelArgb,
        0.98f);
    UiRect channelBounds = insetAsymmetric(bevelBounds, metallicSide, metallicTop, metallicBottom);
    UiRect channelFirst =
        expandHoleWithin(bevelFirst, metallicSide, metallicTop, metallicBottom, channelBounds);
    UiRect channelSecond =
        expandHoleWithin(bevelSecond, metallicSide, metallicTop, metallicBottom, channelBounds);
    UiRect faceBounds = insetAsymmetric(channelBounds, channelSide, channelTop, channelBottom);
    UiRect faceFirst =
        expandHoleWithin(channelFirst, channelSide, channelTop, channelBottom, faceBounds);
    UiRect faceSecond =
        expandHoleWithin(channelSecond, channelSide, channelTop, channelBottom, faceBounds);
    float bevelTopLeft = insetCut(topLeftCut, outerSide, outerTop);
    float bevelTopRight = insetCut(topRightCut, outerSide, outerTop);
    float bevelBottomRight = insetCut(bottomRightCut, outerSide, outerBottom);
    float bevelBottomLeft = insetCut(bottomLeftCut, outerSide, outerBottom);
    float channelTopLeft = insetCut(bevelTopLeft, metallicSide, metallicTop);
    float channelTopRight = insetCut(bevelTopRight, metallicSide, metallicTop);
    float channelBottomRight = insetCut(bevelBottomRight, metallicSide, metallicBottom);
    float channelBottomLeft = insetCut(bevelBottomLeft, metallicSide, metallicBottom);
    float faceTopLeft = insetFaceCut(channelTopLeft, channelSide, channelTop);
    float faceTopRight = insetFaceCut(channelTopRight, channelSide, channelTop);
    float faceBottomRight = insetFaceCut(channelBottomRight, channelSide, channelBottom);
    float faceBottomLeft = insetFaceCut(channelBottomLeft, channelSide, channelBottom);
    context.fillChamferedWithRectHoles(
        channelBounds,
        channelTopLeft,
        channelTopRight,
        channelBottomRight,
        channelBottomLeft,
        channelFirst,
        channelSecond,
        armorChannelColor(context.theme().colors(), bevelArgb),
        0.98f);
    context.fillChamferedWithRectHoles(
        faceBounds,
        faceTopLeft,
        faceTopRight,
        faceBottomRight,
        faceBottomLeft,
        faceFirst,
        faceSecond,
        faceArgb,
        clamp01(faceOpacity));
  }

  /**
   * 内槽色必须比金属阴面更深，才能把白色面层从外框中切出来。
   *
   * <p>如果继续使用同一条蓝色外沿或金属倒角色，暗槽在浅色主题下会和面板面层糊平，玩家看到的仍只是 “一根较粗的蓝线”。这里只混合现有装甲阴影 token，不读取警告或涨跌语义色。
   */
  private static int armorChannelColor(UiTheme.Colors colors, int bevelArgb) {
    if (!colors.isDarkMode() && TradingWorkstationPaletteV1.relativeLuminance(bevelArgb) < 0.34d) {
      // 深青选中面的暗槽继续向暗墨色收口，保持面层最深、倒角较浅的凸起关系。
      return TradingWorkstationPaletteV1.mixRgb(bevelArgb, colors.text(), 0.66f);
    }
    return TradingWorkstationPaletteV1.mixRgb(
        bevelArgb, TradingWorkstationPaletteV1.ARMOR_SHADE, colors.isDarkMode() ? 0.90f : 0.82f);
  }

  private static UiRect expandHoleWithin(
      UiRect hole, float side, float top, float bottom, UiRect bounds) {
    if (hole == null || !hole.isPositive() || bounds == null || !bounds.isPositive()) {
      return null;
    }
    float left = Math.max(bounds.x() + 1f, hole.x() - Math.max(0f, side));
    float topY = Math.max(bounds.y() + 1f, hole.y() - Math.max(0f, top));
    float right = Math.min(bounds.right() - 1f, hole.right() + Math.max(0f, side));
    float bottomY = Math.min(bounds.bottom() - 1f, hole.bottom() + Math.max(0f, bottom));
    if (right <= left + 1f || bottomY <= topY + 1f) {
      return null;
    }
    return UiRect.of(left, topY, right - left, bottomY - topY);
  }

  private static boolean supportsArmorPlate(UiRect bounds) {
    return bounds != null
        && bounds.isPositive()
        && bounds.width() >= MIN_PLATE_WIDTH
        && bounds.height() >= MIN_PLATE_HEIGHT;
  }

  /**
   * 返回组件装甲环带的尺寸比例。
   *
   * <p>32px 及以上的卡片使用完整 1 倍厚度；22px 状态签约收窄到 0.69 倍，14–16px 图表浮签压到 0.5 倍。
   * 这样外圈与倒角始终能形成可辨认的实体台阶，又不会因为环带侵入小字号字形而造成截断。
   */
  private static float plateScale(float height) {
    return Math.max(0.50f, Math.min(1f, height / 32f));
  }

  /** 裁剪区与目标不相交时直接失败返回，避免滚动长列表在屏外仍生成四层实心多边形。 */
  private static boolean canPaint(UiRenderContext context, UiRect bounds) {
    return context != null
        && bounds != null
        && bounds.isPositive()
        && context.intersectsClip(bounds);
  }

  /**
   * 外圈按模式读取独立装甲色阶。
   *
   * <p>浅色主题直接采用冷青装甲强边，与玩家确认过的原版白色飞船边框一致；深色主题把焦点蓝压进背景形成低亮蓝青硬边，既不刺眼，也不读取涨跌或警告语义色。
   */
  private static int panelRimColor(UiTheme.Colors colors) {
    if (colors.isDarkMode()) {
      return TradingWorkstationPaletteV1.mixRgb(colors.background(), colors.focus(), 0.42f);
    }
    return TradingWorkstationPaletteV1.mixRgb(
        TradingWorkstationPaletteV1.ARMOR_LIGHT, colors.surface(), 0.12f);
  }

  /** 卡片倒角带采用银蓝金属过渡：浅色足够亮以形成第二层台阶，深色保持清晰但不变成霓虹。 */
  private static int panelBevelColor(UiTheme.Colors colors) {
    if (colors.isDarkMode()) {
      return TradingWorkstationPaletteV1.mixRgb(colors.border(), colors.focus(), 0.46f);
    }
    return TradingWorkstationPaletteV1.mixRgb(
        TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT,
        TradingWorkstationPaletteV1.ARMOR_SHADE,
        0.55f);
  }

  /**
   * 按钮外圈按面层明度与色度选择材质方向。
   *
   * <p>深色按钮压向装甲阴影，保持语义色本体；浅色中性按钮使用与卡片相同的冷青外沿，避免白按钮只剩灰线；浅色彩色按钮则沿自身色相压暗，防止红绿操作按钮被蓝边染脏。三条路径都只派生当前面层的结构边，不改变文字对比度。
   */
  private static int controlRimColor(UiTheme.Colors colors, int faceArgb) {
    double luminance = TradingWorkstationPaletteV1.relativeLuminance(faceArgb);
    if (luminance < 0.34d) {
      // 深色按钮面（含浅色主题中的选中青色面）必须向暗墨色压出外圈；
      // 浅色主题的 ARMOR_SHADE 本身是中灰蓝，直接混入会把外圈抬亮并与深色面打架。
      int shadeTarget =
          colors.isDarkMode() ? TradingWorkstationPaletteV1.ARMOR_SHADE : colors.text();
      return TradingWorkstationPaletteV1.mixRgb(
          faceArgb, shadeTarget, colors.isDarkMode() ? 0.42f : 0.34f);
    }
    if (isChromatic(faceArgb)) {
      return TradingWorkstationPaletteV1.mixRgb(
          faceArgb,
          colors.isDarkMode() ? colors.background() : TradingWorkstationPaletteV1.ARMOR_SHADE,
          colors.isDarkMode() ? 0.44f : 0.38f);
    }
    return colors.isDarkMode()
        ? TradingWorkstationPaletteV1.mixRgb(
            colors.focus(), TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT, 0.24f)
        : panelRimColor(colors);
  }

  /** 按钮倒角复用卡片银蓝金属带并轻微带入面层色，彩色按钮不会出现生硬白边，深色按钮也不会丢层级。 */
  private static int controlBevelColor(UiTheme.Colors colors, int faceArgb) {
    double luminance = TradingWorkstationPaletteV1.relativeLuminance(faceArgb);
    if (luminance < 0.34d) {
      // 深色面只做低比例同色系提亮；浅色主题若混入 38% 白色，选中按钮的倒角会
      // 变成近白浅环，与中央深青面形成刺眼反差。深色主题继续用焦点蓝轻提亮。
      return TradingWorkstationPaletteV1.mixRgb(
          faceArgb,
          colors.isDarkMode() ? colors.focus() : colors.surface(),
          colors.isDarkMode() ? 0.38f : 0.16f);
    }
    return TradingWorkstationPaletteV1.mixRgb(
        panelBevelColor(colors), faceArgb, colors.isDarkMode() ? 0.18f : 0.22f);
  }

  private static boolean isChromatic(int argb) {
    int red = (argb >>> 16) & 0xff;
    int green = (argb >>> 8) & 0xff;
    int blue = argb & 0xff;
    int maximum = Math.max(red, Math.max(green, blue));
    int minimum = Math.min(red, Math.min(green, blue));
    return maximum - minimum >= 30;
  }

  private static UiRect insetAsymmetric(
      UiRect bounds, float sideInset, float topInset, float bottomInset) {
    float side = Math.max(0f, sideInset);
    float top = Math.max(0f, topInset);
    float bottom = Math.max(0f, bottomInset);
    return UiRect.of(
        bounds.x() + side,
        bounds.y() + top,
        Math.max(1f, bounds.width() - side * 2f),
        Math.max(1f, bounds.height() - top - bottom));
  }

  /**
   * 返回常规装甲面板内部可安全放置文字与数据的最小内容区。
   *
   * <p>fillPanel 的外沿与金属倒角都会压到 bounds 内部，且底边有意比顶边更厚；调用方若仍按 0–4px
   * 内边距直接排字，实机缩放后会与框线粘连。这里把当前高度对应的两层几何厚度加上 1px 视觉呼吸量 统一扣除，使卡片排版与绘制共用同一尺寸来源，后续调整装甲厚度时也不会留下页面级手工补丁。
   */
  static UiRect panelTextSafeBounds(UiRect bounds) {
    if (bounds == null || !bounds.isPositive()) {
      return UiRect.EMPTY;
    }
    float scale = plateScale(bounds.height());
    float side = (PLATE_OUTER_SIDE + PLATE_BEVEL_SIDE) * scale + 1f;
    float top = (PLATE_OUTER_TOP + PLATE_BEVEL_TOP) * scale + 1f;
    float bottom = (PLATE_OUTER_BOTTOM + PLATE_BEVEL_BOTTOM) * scale + 1f;
    return insetAsymmetric(bounds, side, top, bottom);
  }

  private static float insetCut(float cut, float horizontalInset, float verticalInset) {
    return TradingWorkstationChromeV1.insetArmorRingCut(cut, horizontalInset, verticalInset);
  }

  private static float insetFaceCut(float cut, float horizontalInset, float verticalInset) {
    return TradingWorkstationChromeV1.insetArmorFaceCut(cut, horizontalInset, verticalInset);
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

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }
}
