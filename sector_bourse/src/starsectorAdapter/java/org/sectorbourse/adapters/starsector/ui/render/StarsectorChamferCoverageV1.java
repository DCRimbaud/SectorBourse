/*
 * 职责：为 Starsector 固定管线 OpenGL 提供带亚像素覆盖率羽化的实心切角多边形填充。
 * 输入/输出：逻辑/屏幕切角矩形、RGBA 颜色与上下透明度写入当前 OpenGL 帧缓冲，不分配对象。
 * 不变量：绘图前完成全部几何合法性校验；失败时不提交任何顶点，调用方可以无副作用回退硬边路径。
 * 边界：只处理切角凸八边形，不拥有业务状态、裁剪、混合模式或主题；调用方负责 GL 状态压栈与恢复。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import org.lwjgl.opengl.GL11;

/**
 * 固管 OpenGL 切角填充的共享覆盖率原语。
 *
 * <p>Starsector 的 UI 运行在不保证 MSAA 的兼容上下文中。旧实现先画硬三角扇，再叠同色 {@code GL_LINE_SMOOTH}
 * 线环：线环只会在硬边外侧加一圈半透明光晕，硬三角扇本身仍是 0/1 二值覆盖，45° 切角在低分辨率或截图中会保留清楚的阶梯边缘。本类把外部几何缩进半个物理像素，
 * 再用一条从外沿透明到内沿实心的渐变梯形带包住每条斜切边，得到与软件抗锯齿一致的覆盖率。
 */
public final class StarsectorChamferCoverageV1 {
  /** 覆盖率带固定覆盖一个物理像素，避免不同组件各自选模糊宽度。 */
  private static final float COVERAGE_PIXELS = 1f;

  /** 45° 斜边半像素法向位移换算到水平/竖直轴位移时的 {@code sqrt(2) / 2}。 */
  private static final float DIAGONAL_FEATHER_SHIFT = 0.70710677f;

  private StarsectorChamferCoverageV1() {}

  /**
   * 把一个物理像素的覆盖率带换算成当前宿主 GL 坐标宽度。
   *
   * <p>几何坐标已经乘过工作台内容缩放，framebuffer 还会再乘宿主 {@code screenScaleMult}；所以 一个屏幕像素对应的 GL 宽度是 {@code 1 /
   * screenScaleMult}，不能再次乘逻辑内容缩放。非法值按 1 倍处理，极值夹到 0.5–4 倍，保证带始终有正宽度且不会吞掉整个小徽章。
   */
  public static float featherWidthForScale(float screenScale) {
    float scale = screenScale;
    if (!Float.isFinite(scale) || scale < 0.5f) {
      scale = 0.5f;
    } else if (scale > 4f) {
      scale = 4f;
    }
    return COVERAGE_PIXELS / scale;
  }

  /**
   * 返回 45° 切角覆盖率带在轴上的端点位移。
   *
   * <p>半带宽 {@code feather / 2} 沿法向换算到斜边端点时要乘 {@code sqrt(2)}，合起来等于 {@code feather * sqrt(2) /
   * 2}。外沿位于原边界外侧半像素，内沿位于内侧半像素，两者关于原切角 线对称，因此既不把边削薄，也不会留下硬边台阶。
   */
  public static float diagonalShift(float feather) {
    return Float.isFinite(feather) && feather > 0f ? feather * DIAGONAL_FEATHER_SHIFT : 0f;
  }

  /**
   * 绘制等透明度切角填充。
   *
   * @return true 表示已提交覆盖率填充；false 表示几何退化，尚未提交任何顶点
   */
  public static boolean fillUniform(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      float red,
      float green,
      float blue,
      float alpha) {
    return fill(
        originX,
        originTop,
        left,
        top,
        right,
        bottom,
        topLeft,
        topRight,
        bottomRight,
        bottomLeft,
        feather,
        red,
        green,
        blue,
        alpha,
        alpha);
  }

  /**
   * 绘制沿 y 轴从 {@code topAlpha} 线性过渡到 {@code bottomAlpha} 的切角填充。
   *
   * <p>旧面板主体的纵向透明渐变直接按顶点高度插值；覆盖率带必须使用同一高度函数，否则半透明 顶部或底部会在斜边出现一圈亮度不同的描边。内缩实心面的每个顶点和羽化带内沿都按局部 y 值 计算
   * alpha，外沿保持 0。
   */
  public static boolean fillVerticalGradient(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    return fill(
        originX,
        originTop,
        left,
        top,
        right,
        bottom,
        topLeft,
        topRight,
        bottomRight,
        bottomLeft,
        feather,
        red,
        green,
        blue,
        topAlpha,
        bottomAlpha);
  }

  /**
   * 计算四条切角在覆盖率内缩后的实际 cut 值，供带孔三角带继续复用原始边界缓冲。
   *
   * <p>外轮廓的轴对齐边界保持不变，只把有效切角各增大 {@link #diagonalShift(float)}，等价于 让 45°
   * 斜边向内退半个物理像素；外沿覆盖率带再把原始切角与内缩切角之间补满。写入前校验四边 不相交且每个 cut 不超过渲染器 0.48 倍短边的硬夹紧值，任何失败都不修改 {@code
   * outCuts}。
   *
   * @param outCuts 长度为 4 的复用输出，顺序为左上、右上、右下、左下
   */
  public static boolean insetCuts(
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      float[] outCuts) {
    if (outCuts == null
        || outCuts.length < 4
        || !Float.isFinite(feather)
        || !(feather > 0.01f)
        || !(width > 0f)
        || !(height > 0f)) {
      return false;
    }
    float shift = diagonalShift(feather);
    boolean featherTopLeft = topLeft > shift + 0.01f;
    boolean featherTopRight = topRight > shift + 0.01f;
    boolean featherBottomRight = bottomRight > shift + 0.01f;
    boolean featherBottomLeft = bottomLeft > shift + 0.01f;
    if (!featherTopLeft && !featherTopRight && !featherBottomRight && !featherBottomLeft) {
      return false;
    }
    float innerTopLeft = topLeft + (featherTopLeft ? shift : 0f);
    float innerTopRight = topRight + (featherTopRight ? shift : 0f);
    float innerBottomRight = bottomRight + (featherBottomRight ? shift : 0f);
    float innerBottomLeft = bottomLeft + (featherBottomLeft ? shift : 0f);
    float cutLimit = Math.min(width, height) * 0.48f;
    if (innerTopLeft > cutLimit
        || innerTopRight > cutLimit
        || innerBottomRight > cutLimit
        || innerBottomLeft > cutLimit) {
      return false;
    }
    if (!(innerTopLeft + innerTopRight < width)
        || !(innerTopRight + innerBottomRight < height)
        || !(innerBottomLeft + innerBottomRight < width)
        || !(innerTopLeft + innerBottomLeft < height)) {
      return false;
    }
    outCuts[0] = innerTopLeft;
    outCuts[1] = innerTopRight;
    outCuts[2] = innerBottomRight;
    outCuts[3] = innerBottomLeft;
    return true;
  }

  /**
   * 只为已经自行绘制了内缩主体的带孔面板提交四条外沿覆盖率梯形。
   *
   * <p>带舷窗或矩形安全带的面板由三角带/分带逻辑填充内部，不能直接调用整块 {@link #fillUniform}。本方法复用同一几何校验与 {@code GL_QUADS}
   * 批次，把原始切角线与内缩切角线之间 的透明度补齐；调用方必须先用 {@link #insetCuts} 得到并提交内缩后的主体。布局无效或无可羽化 切角时不提交顶点并返回 {@code
   * false}。
   */
  public static boolean emitFeatherBand(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    if (!Float.isFinite(originX)
        || !Float.isFinite(originTop)
        || !Float.isFinite(feather)
        || !(feather > 0.01f)
        || !(right > left)
        || !(bottom > top)) {
      return false;
    }
    float shift = diagonalShift(feather);
    boolean featherTopLeft = topLeft > shift + 0.01f;
    boolean featherTopRight = topRight > shift + 0.01f;
    boolean featherBottomRight = bottomRight > shift + 0.01f;
    boolean featherBottomLeft = bottomLeft > shift + 0.01f;
    if (!featherTopLeft && !featherTopRight && !featherBottomRight && !featherBottomLeft) {
      return false;
    }
    float topLeftShift = featherTopLeft ? shift : 0f;
    float topRightShift = featherTopRight ? shift : 0f;
    float bottomRightShift = featherBottomRight ? shift : 0f;
    float bottomLeftShift = featherBottomLeft ? shift : 0f;
    float x0 = left + topLeft + topLeftShift;
    float x1 = right - topRight - topRightShift;
    float y2 = top + topRight + topRightShift;
    float y3 = bottom - bottomRight - bottomRightShift;
    float x4 = right - bottomRight - bottomRightShift;
    float x5 = left + bottomLeft + bottomLeftShift;
    float y6 = bottom - bottomLeft - bottomLeftShift;
    float y7 = top + topLeft + topLeftShift;
    if (!(x0 < x1) || !(y2 < y3) || !(x4 > x5) || !(y6 > y7)) {
      return false;
    }
    emitBand(
        originX,
        originTop,
        left,
        top,
        right,
        bottom,
        topLeft,
        topRight,
        bottomRight,
        bottomLeft,
        shift,
        featherTopLeft,
        featherTopRight,
        featherBottomRight,
        featherBottomLeft,
        red,
        green,
        blue,
        clamp01(topAlpha),
        clamp01(bottomAlpha));
    return true;
  }

  private static boolean fill(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float feather,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    if (!Float.isFinite(originX)
        || !Float.isFinite(originTop)
        || !Float.isFinite(feather)
        || !(feather > 0.01f)
        || !(right > left)
        || !(bottom > top)) {
      return false;
    }
    float shift = diagonalShift(feather);
    boolean featherTopLeft = topLeft > shift + 0.01f;
    boolean featherTopRight = topRight > shift + 0.01f;
    boolean featherBottomRight = bottomRight > shift + 0.01f;
    boolean featherBottomLeft = bottomLeft > shift + 0.01f;
    if (!featherTopLeft && !featherTopRight && !featherBottomRight && !featherBottomLeft) {
      return false;
    }
    float topLeftShift = featherTopLeft ? shift : 0f;
    float topRightShift = featherTopRight ? shift : 0f;
    float bottomRightShift = featherBottomRight ? shift : 0f;
    float bottomLeftShift = featherBottomLeft ? shift : 0f;
    // 内缩实心面的八条边都必须保持正长度；在首个 glBegin 前完成校验，失败时不污染当前 GL 批次。
    float x0 = left + topLeft + topLeftShift;
    float x1 = right - topRight - topRightShift;
    float y2 = top + topRight + topRightShift;
    float y3 = bottom - bottomRight - bottomRightShift;
    float x4 = right - bottomRight - bottomRightShift;
    float x5 = left + bottomLeft + bottomLeftShift;
    float y6 = bottom - bottomLeft - bottomLeftShift;
    float y7 = top + topLeft + topLeftShift;
    if (!(x0 < x1) || !(y2 < y3) || !(x4 > x5) || !(y6 > y7)) {
      return false;
    }
    float safeTopAlpha = clamp01(topAlpha);
    float safeBottomAlpha = clamp01(bottomAlpha);
    GL11.glShadeModel(GL11.GL_SMOOTH);
    // 内缩实心八边形使用逐顶点颜色；当上下 alpha 不同时，平滑着色会在竖直方向线性过渡。
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    emitVertex(
        originX, originTop, x0, top, top, bottom, red, green, blue, safeTopAlpha, safeBottomAlpha);
    emitVertex(
        originX, originTop, x1, top, top, bottom, red, green, blue, safeTopAlpha, safeBottomAlpha);
    emitVertex(
        originX,
        originTop,
        right,
        y2,
        top,
        bottom,
        red,
        green,
        blue,
        safeTopAlpha,
        safeBottomAlpha);
    emitVertex(
        originX,
        originTop,
        right,
        y3,
        top,
        bottom,
        red,
        green,
        blue,
        safeTopAlpha,
        safeBottomAlpha);
    emitVertex(
        originX,
        originTop,
        x4,
        bottom,
        top,
        bottom,
        red,
        green,
        blue,
        safeTopAlpha,
        safeBottomAlpha);
    emitVertex(
        originX,
        originTop,
        x5,
        bottom,
        top,
        bottom,
        red,
        green,
        blue,
        safeTopAlpha,
        safeBottomAlpha);
    emitVertex(
        originX, originTop, left, y6, top, bottom, red, green, blue, safeTopAlpha, safeBottomAlpha);
    emitVertex(
        originX, originTop, left, y7, top, bottom, red, green, blue, safeTopAlpha, safeBottomAlpha);
    emitVertex(
        originX, originTop, x0, top, top, bottom, red, green, blue, safeTopAlpha, safeBottomAlpha);
    GL11.glEnd();
    emitBand(
        originX,
        originTop,
        left,
        top,
        right,
        bottom,
        topLeft,
        topRight,
        bottomRight,
        bottomLeft,
        shift,
        featherTopLeft,
        featherTopRight,
        featherBottomRight,
        featherBottomLeft,
        red,
        green,
        blue,
        safeTopAlpha,
        safeBottomAlpha);
    return true;
  }

  /**
   * 提交四条有效切角的覆盖率梯形；调用方已完成几何校验并确定哪些角需要羽化。
   *
   * <p>四条边共享一次 {@code GL_QUADS}，所以整块装甲或带孔面板只多一次 begin/end，不会把每条边 拆成独立 draw call。外沿使用 alpha=0，内沿通过
   * {@link #emitVertex} 按高度取得最终 alpha。
   */
  private static void emitBand(
      float originX,
      float originTop,
      float left,
      float top,
      float right,
      float bottom,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft,
      float shift,
      boolean featherTopLeft,
      boolean featherTopRight,
      boolean featherBottomRight,
      boolean featherBottomLeft,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    GL11.glShadeModel(GL11.GL_SMOOTH);
    GL11.glBegin(GL11.GL_QUADS);
    if (featherTopLeft) {
      emitFeatherCorner(
          originX,
          originTop,
          left + topLeft - shift,
          top,
          left + topLeft + shift,
          top,
          left,
          top + topLeft + shift,
          left,
          top + topLeft - shift,
          top,
          bottom,
          red,
          green,
          blue,
          topAlpha,
          bottomAlpha);
    }
    if (featherTopRight) {
      emitFeatherCorner(
          originX,
          originTop,
          right - topRight + shift,
          top,
          right - topRight - shift,
          top,
          right,
          top + topRight + shift,
          right,
          top + topRight - shift,
          top,
          bottom,
          red,
          green,
          blue,
          topAlpha,
          bottomAlpha);
    }
    if (featherBottomRight) {
      emitFeatherCorner(
          originX,
          originTop,
          right,
          bottom - bottomRight + shift,
          right,
          bottom - bottomRight - shift,
          right - bottomRight - shift,
          bottom,
          right - bottomRight + shift,
          bottom,
          top,
          bottom,
          red,
          green,
          blue,
          topAlpha,
          bottomAlpha);
    }
    if (featherBottomLeft) {
      emitFeatherCorner(
          originX,
          originTop,
          left,
          bottom - bottomLeft + shift,
          left,
          bottom - bottomLeft - shift,
          left + bottomLeft + shift,
          bottom,
          left + bottomLeft - shift,
          bottom,
          top,
          bottom,
          red,
          green,
          blue,
          topAlpha,
          bottomAlpha);
    }
    GL11.glEnd();
  }

  /**
   * 提交一条覆盖率梯形：外沿两点完全透明，内沿两点使用最终颜色。
   *
   * <p>四顶点按“外 A → 内 A → 内 B → 外 B”排列，整块为凸梯形；两条透明度为零的边与内缩斜边 平行，因此拆成两个三角形后仍共享同一法向覆盖函数，对角线处不会形成接缝或折线。
   */
  private static void emitFeatherCorner(
      float originX,
      float originTop,
      float outerAx,
      float outerAy,
      float innerAx,
      float innerAy,
      float innerBx,
      float innerBy,
      float outerBx,
      float outerBy,
      float top,
      float bottom,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    emitVertex(originX, originTop, outerAx, outerAy, top, bottom, red, green, blue, 0f, 0f);
    emitVertex(
        originX, originTop, innerAx, innerAy, top, bottom, red, green, blue, topAlpha, bottomAlpha);
    emitVertex(
        originX, originTop, innerBx, innerBy, top, bottom, red, green, blue, topAlpha, bottomAlpha);
    emitVertex(originX, originTop, outerBx, outerBy, top, bottom, red, green, blue, 0f, 0f);
  }

  /** 把逻辑 y 向下的顶点翻转到屏幕坐标，并按顶点高度计算纵向透明度。 */
  private static void emitVertex(
      float originX,
      float originTop,
      float localX,
      float localY,
      float top,
      float bottom,
      float red,
      float green,
      float blue,
      float topAlpha,
      float bottomAlpha) {
    float ratio = clamp01((localY - top) / (bottom - top));
    float alpha = clamp01(topAlpha + (bottomAlpha - topAlpha) * ratio);
    GL11.glColor4f(red, green, blue, alpha);
    GL11.glVertex2f(originX + localX, originTop - localY);
  }

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }
}
