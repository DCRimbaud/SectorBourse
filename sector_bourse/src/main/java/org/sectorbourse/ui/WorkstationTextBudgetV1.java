/*
 * 职责：计算工作台文本和控件可用的水平像素预算与固定高度可容纳行数。
 * 不变量：宽度永远不超过有限父容器且保留至少 1px；行数始终为正且不虚报剩余高度。
 * 边界：只处理布局算术，不测量字体、不读取行情，也不生成 UI 控件。
 */
package org.sectorbourse.ui;

/** 防止窄栏以“最小宽度”反向撑出父容器的共享文本预算。 */
public final class WorkstationTextBudgetV1 {
  private WorkstationTextBudgetV1() {}

  /** 返回扣除水平内边距后的可用宽度；父容器过窄时夹到 1px。 */
  public static float availableWidth(float containerWidth, float horizontalInsets) {
    if (!Float.isFinite(containerWidth) || !Float.isFinite(horizontalInsets)) {
      throw new IllegalArgumentException("text budget inputs must be finite");
    }
    if (containerWidth <= 0f || horizontalInsets < 0f) {
      return 1f;
    }
    return Math.max(1f, containerWidth - horizontalInsets);
  }

  /** 返回固定高度可容纳的文本行数；高度不足一行时仍保留一行供截断。 */
  public static int maximumLines(float availableHeight, float lineHeight) {
    if (!Float.isFinite(availableHeight) || !Float.isFinite(lineHeight) || lineHeight <= 0f) {
      throw new IllegalArgumentException(
          "line budget inputs must be finite with positive lineHeight");
    }
    if (availableHeight <= 0f) {
      return 1;
    }
    double lines = Math.floor(availableHeight / lineHeight);
    if (lines >= Integer.MAX_VALUE) {
      return Integer.MAX_VALUE;
    }
    return Math.max(1, (int) lines);
  }
}
