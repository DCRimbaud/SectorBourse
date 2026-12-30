/*
 * 职责：把工作站局部矩形转换为 OpenGL framebuffer 像素裁剪框，统一内容缩放与屏幕缩放。
 * 边界：只做纯几何换算和边界夹紧，不读取游戏对象、不提交 GL 状态，也不修改任何 UI 节点。
 * 失败语义：非有限尺寸、空矩形、非法缩放或零显示尺寸返回 EMPTY，调用方应跳过本次 scissor 写入。
 */
package org.sectorbourse.ui;

/** 交易工作站局部坐标到 framebuffer scissor 的唯一几何换算。 */
public final class TradingWorkstationScissorV1 {
  /** 无效输入或完全位于屏幕外时的空裁剪框。 */
  public static final TradingWorkstationScissorV1 EMPTY =
      new TradingWorkstationScissorV1(0, 0, 0, 0);

  private final int x;
  private final int y;
  private final int width;
  private final int height;

  private TradingWorkstationScissorV1(int x, int y, int width, int height) {
    this.x = x;
    this.y = y;
    this.width = width;
    this.height = height;
  }

  /**
   * 将工作站局部矩形换成 framebuffer 左下原点裁剪框。
   *
   * <p>`hostTop` 是宿主面板的 OpenGL 顶部坐标（`position.y + position.height`）；局部的 `top`/`bottom` 仍使用 y 向下的 UI
   * 坐标。局部坐标先乘 `contentScale` 映射到宿主逻辑坐标， 再乘 `framebufferScale` 映射到真实像素。scissor 不经过 GL
   * 投影矩阵，因此这两步缺一不可。
   */
  public static TradingWorkstationScissorV1 fromLocalRect(
      float hostLeft,
      float hostTop,
      float contentScale,
      float localLeft,
      float localTop,
      float localRight,
      float localBottom,
      float framebufferScale,
      int displayWidth,
      int displayHeight) {
    if (!Float.isFinite(hostLeft)
        || !Float.isFinite(hostTop)
        || !Float.isFinite(contentScale)
        || !Float.isFinite(localLeft)
        || !Float.isFinite(localTop)
        || !Float.isFinite(localRight)
        || !Float.isFinite(localBottom)
        || !Float.isFinite(framebufferScale)
        || contentScale <= 0f
        || framebufferScale <= 0f
        || displayWidth <= 0
        || displayHeight <= 0
        || localRight <= localLeft
        || localBottom <= localTop) {
      return EMPTY;
    }
    float hostRight = hostLeft + localRight * contentScale;
    float hostLeftScaled = hostLeft + localLeft * contentScale;
    float hostTopPixel = (hostTop - localTop * contentScale) * framebufferScale;
    float hostBottomPixel = (hostTop - localBottom * contentScale) * framebufferScale;
    float left = hostLeftScaled * framebufferScale;
    float right = hostRight * framebufferScale;

    int clampedLeft = clamp(Math.round(left), 0, displayWidth);
    int clampedRight = clamp(Math.round(right), 0, displayWidth);
    int clampedBottom = clamp(Math.round(hostBottomPixel), 0, displayHeight);
    int clampedTop = clamp(Math.round(hostTopPixel), 0, displayHeight);
    if (clampedRight <= clampedLeft || clampedTop <= clampedBottom) {
      return EMPTY;
    }
    return new TradingWorkstationScissorV1(
        clampedLeft, clampedBottom, clampedRight - clampedLeft, clampedTop - clampedBottom);
  }

  public boolean isPositive() {
    return width > 0 && height > 0;
  }

  public int x() {
    return x;
  }

  public int y() {
    return y;
  }

  public int width() {
    return width;
  }

  public int height() {
    return height;
  }

  private static int clamp(int value, int minimum, int maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
