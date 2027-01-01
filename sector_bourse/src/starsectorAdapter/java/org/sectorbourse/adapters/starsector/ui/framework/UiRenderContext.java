/*
 * 职责：向框架绘制阶段暴露已解析主题和成对 clip push/pop。
 * 边界：绘制上下文不读取外部配置、业务状态或游戏可变对象；动画时间由宿主按帧提供。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;

/** 由 Starsector 渲染后端实现的最小绘制与文本度量上下文。 */
public interface UiRenderContext extends UiTextMeasureContext {
  /** 一条逻辑坐标线段；所有坐标都位于当前裁剪和调用节点局部空间。 */
  final class LineSegment {
    private final float x1;
    private final float y1;
    private final float x2;
    private final float y2;

    public LineSegment(float x1, float y1, float x2, float y2) {
      if (!Float.isFinite(x1)
          || !Float.isFinite(y1)
          || !Float.isFinite(x2)
          || !Float.isFinite(y2)) {
        throw new IllegalArgumentException("line segment coordinates must be finite");
      }
      this.x1 = x1;
      this.y1 = y1;
      this.x2 = x2;
      this.y2 = y2;
    }

    public float x1() {
      return x1;
    }

    public float y1() {
      return y1;
    }

    public float x2() {
      return x2;
    }

    public float y2() {
      return y2;
    }
  }

  /** 返回当前已解析主题；绘制阶段不得读取外部配置。 */
  UiTheme theme();

  /** 返回当前帧统一的动画时间；测试与离屏对照必须固定该值以保证可重复。 */
  default long animationTimeNanos() {
    return System.nanoTime();
  }

  /** 旧绘制后端在接通宿主字体前使用保守回退宽度。 */
  @Override
  default float textWidth(String text, String fontKey) {
    return UiTextMeasureContext.FALLBACK.textWidth(text, fontKey);
  }

  /** 绘制一个纯色矩形；实现负责把逻辑坐标转换为宿主坐标。 */
  default void fill(UiRect bounds, int argb, float opacity) {}

  /** 绘制一批同色矩形；默认退化为逐矩形调用，支持批处理的宿主应只切换一次 GL/Graphics 状态。 */
  default void fillBatch(List<UiRect> bounds, int argb, float opacity) {
    if (bounds == null) {
      return;
    }
    for (UiRect rect : bounds) {
      fill(rect, argb, opacity);
    }
  }

  /** 绘制一个圆角填充；默认退化到矩形以兼容只实现基础原语的后端。 */
  default void fillRounded(UiRect bounds, float radius, int argb, float opacity) {
    fill(bounds, argb, opacity);
  }

  /**
   * 绘制一个带圆角内孔的圆角面板区域。
   *
   * <p>用于保留真实透明舷窗、观察窗或其他必须透出底层场景的开口。正式 OpenGL 与 Java2D 后端都以圆角轮廓相减，不能用矩形开孔代替；默认实现仅作测试桩退化，会填满外轮廓，
   * 因而结构与文本证据不能把它当作透明开孔证据。
   */
  default void fillRoundedWithHole(
      UiRect outerBounds,
      float outerRadius,
      UiRect holeBounds,
      float holeRadius,
      int argb,
      float opacity) {
    fillRounded(outerBounds, outerRadius, argb, opacity);
  }

  /**
   * 绘制“切角外轮廓减去单个圆角内孔”的实心面板。
   *
   * <p>订单卡片和分批执行面板本身改为切角装甲后，仍需在内部保留真实透明舷窗；该原语把外层四角切角 与内层圆孔交给同一套几何实现，避免调用方退回圆角矩形，也避免用矩形开孔切掉舷窗金属框圆角。
   * 默认测试桩只退化到完整切角面板；正式 OpenGL 与 Java2D 后端必须实现真实扣孔。
   */
  default void fillChamferedWithRoundedHole(
      UiRect outerBounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      UiRect holeBounds,
      float holeRadius,
      int argb,
      float opacity) {
    fillChamfered(
        outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, opacity);
  }

  /**
   * 绘制“切角外轮廓减去至多两个矩形安全孔”的实心底板。
   *
   * <p>订单页最外层背板同时避让列表和执行面板中的两处舷窗，孔内必须真实透出底层场景；安全孔本身是 已按金属框外沿扩展的轴对齐矩形，因此不需要圆角采样。任一孔无效时按剩余有效孔绘制，两个孔都
   * 无效时退化为完整切角面板；正式 OpenGL 与 Java2D 后端必须支持透明扣孔。
   */
  default void fillChamferedWithRectHoles(
      UiRect outerBounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      UiRect firstHole,
      UiRect secondHole,
      int argb,
      float opacity) {
    fillChamfered(
        outerBounds, topLeftCut, topRightCut, bottomRightCut, bottomLeftCut, argb, opacity);
  }

  /**
   * 绘制四角各自独立切角的实心装甲轮廓。
   *
   * <p>命令栏按钮、舷窗入口和关闭键共享同一几何，避免预览用 Path2D、实机却退化成圆角矩形。 切角按左上、右上、右下、左下顺时针传入；旧测试桩默认退化为圆角，正式两个后端必须实现。
   */
  default void fillChamfered(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float opacity) {
    float cut =
        Math.max(
            0f,
            Math.max(Math.max(topLeftCut, topRightCut), Math.max(bottomRightCut, bottomLeftCut)));
    fillRounded(bounds, Math.min(cut * 0.5f, 7f), argb, opacity);
  }

  /**
   * 绘制环形扇区，供资产构成等多分类图表复用。
   *
   * <p>角度以 12 点钟方向为 0 度并顺时针增长；默认空实现只用于不支持曲线的测试桩， 正式 OpenGL 与 Java2D 后端必须覆盖，避免预览和生产出现不同图形。
   */
  default void fillRingArc(
      float centerX,
      float centerY,
      float innerRadius,
      float outerRadius,
      float startDegrees,
      float sweepDegrees,
      int argb,
      float opacity) {}

  /** 在当前裁剪内绘制一条线段；坐标原点为节点左上方。 */
  default void drawLine(
      float x1, float y1, float x2, float y2, int argb, float width, float opacity) {}

  /** 绘制一批同色线段；默认退化为逐线段调用，支持批处理的宿主应共享一次状态切换。 */
  default void drawLines(List<LineSegment> lines, int argb, float width, float opacity) {
    if (lines == null) {
      return;
    }
    for (LineSegment line : lines) {
      drawLine(line.x1(), line.y1(), line.x2(), line.y2(), argb, width, opacity);
    }
  }

  /** 绘制一个矩形边框；实现负责边框宽度和逻辑坐标转换。 */
  default void stroke(UiRect bounds, int argb, float borderWidth, float opacity) {}

  /** 绘制一个圆角边框；默认退化到矩形边框以兼容旧后端。 */
  default void strokeRounded(
      UiRect bounds, float radius, int argb, float borderWidth, float opacity) {
    stroke(bounds, argb, borderWidth, opacity);
  }

  /** 绘制与 {@link #fillChamfered} 完全同形的切角边框。 */
  default void strokeChamfered(
      UiRect bounds,
      float topLeftCut,
      float topRightCut,
      float bottomRightCut,
      float bottomLeftCut,
      int argb,
      float borderWidth,
      float opacity) {
    float cut =
        Math.max(
            0f,
            Math.max(Math.max(topLeftCut, topRightCut), Math.max(bottomRightCut, bottomLeftCut)));
    strokeRounded(bounds, Math.min(cut * 0.5f, 7f), argb, borderWidth, opacity);
  }

  /**
   * 在逻辑矩形内绘制单行文本。
   *
   * <p>水平对齐由后端按字体真实宽度解析；调用方不得再用空格或固定字符数模拟列。
   *
   * @param text 已由共享排版器确定的行
   * @param bounds 单行逻辑边界
   * @param fontKey 后端字体键
   * @param argb 文本 ARGB
   * @param opacity 额外透明度
   * @param alignment 水平对齐
   */
  default void drawText(
      String text,
      UiRect bounds,
      String fontKey,
      int argb,
      float opacity,
      UiTextAlignment alignment) {}

  /**
   * 尝试绘制纹理并返回宿主是否真正接受该资源。
   *
   * <p>品牌、图标和可选装饰可据此使用纯文本回退，而不是在空纹理上继续绘制或崩溃。
   */
  default boolean drawSpriteIfAvailable(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {
    drawSprite(resourceKey, bounds, tintArgb, opacity, fitMode);
    return true;
  }

  /**
   * 绘制纹理。
   *
   * @param resourceKey 宿主资源键
   * @param bounds 逻辑目标矩形
   * @param tintArgb 染色 ARGB；白色表示保持原色
   * @param opacity 额外透明度
   * @param fitMode 拉伸或保持宽高比
   */
  default void drawSprite(
      String resourceKey, UiRect bounds, int tintArgb, float opacity, UiTexture.FitMode fitMode) {}

  /** 带混合模式的纹理绘制；默认实现忽略混合模式以保持后端兼容。 */
  default void drawSprite(
      String resourceKey,
      UiRect bounds,
      int tintArgb,
      float opacity,
      UiTexture.FitMode fitMode,
      UiBlendMode blendMode) {
    drawSprite(resourceKey, bounds, tintArgb, opacity, fitMode);
  }

  /**
   * 绘制九宫格纹理。
   *
   * @param resourceKey 宿主资源键
   * @param bounds 逻辑目标矩形
   * @param slices 四边切片
   * @param tintArgb 染色 ARGB
   * @param opacity 额外透明度
   */
  default void drawNinePatch(
      String resourceKey, UiRect bounds, UiInsets slices, int tintArgb, float opacity) {
    drawNinePatch(resourceKey, bounds, slices, tintArgb, opacity, UiBlendMode.NORMAL);
  }

  /** 带混合模式的九宫格绘制；默认实现退化为拉伸纹理。 */
  default void drawNinePatch(
      String resourceKey,
      UiRect bounds,
      UiInsets slices,
      int tintArgb,
      float opacity,
      UiBlendMode blendMode) {
    drawSprite(resourceKey, bounds, tintArgb, opacity, UiTexture.FitMode.STRETCH, blendMode);
  }

  /** 压入乘法透明度，供淡入淡出和模态遮罩使用；默认实现保持兼容。 */
  default void pushOpacity(float opacity) {}

  /** 弹出最近压入的乘法透明度。 */
  default void popOpacity() {}

  /** 压入逻辑裁剪矩形；实现必须保存并恢复之前的裁剪状态。 */
  void pushClip(UiRect clip);

  /**
   * 压入由滚动视口拥有的裁剪矩形。
   *
   * <p>滚动列表允许下一行在视口边界只露出一部分，这是可继续滚动的正常状态；证据后端可据此区分
   * “滚动视口裁出未完全进入视野的行”与“节点自身边界过小导致文字削切”。默认实现与普通裁剪完全一致。
   */
  default void pushScrollClip(UiRect clip) {
    pushClip(clip);
  }

  /** 弹出最近压入的逻辑裁剪矩形。 */
  void popClip();

  /** 当前逻辑裁剪是否与给定边界有正面积交集；默认兼容不感知裁剪的后端。 */
  default boolean intersectsClip(UiRect bounds) {
    return true;
  }

  /**
   * 返回当前后端已知的逻辑裁剪矩形；没有活动裁剪或后端不暴露裁剪时返回 {@code null}。
   *
   * <p>返回的 {@link UiRect} 不可变，只读快照可直接用于屏外剔除，不要求调用方再构造临时的平移矩形。 不认识裁剪的后端保留默认 {@code null}，调用方仍需回退到
   * {@link #intersectsClip(UiRect)}，不能假设整个视口都可见。
   */
  default UiRect currentClipBounds() {
    return null;
  }
}
