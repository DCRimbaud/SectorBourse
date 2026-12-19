/*
 * 职责：携带单个节点一次测量产生的非负宽高。
 * 边界：结果是父布局决策输入，不包含屏幕坐标、脏区或绘制状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 以逻辑像素表示的单节点不可变测量结果。 */
public final class MeasureResult {
  private final int width;
  private final int height;

  private MeasureResult(int width, int height) {
    if (width < 0 || height < 0) {
      throw new IllegalArgumentException("measured dimensions must be non-negative");
    }
    this.width = width;
    this.height = height;
  }

  /** 创建测量结果。 */
  public static MeasureResult of(int width, int height) {
    return new MeasureResult(width, height);
  }

  /** 返回零尺寸测量结果。 */
  public static MeasureResult zero() {
    return of(0, 0);
  }

  /** 返回测量宽度。 */
  public int width() {
    return width;
  }

  /** 返回测量高度。 */
  public int height() {
    return height;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MeasureResult)) {
      return false;
    }
    MeasureResult that = (MeasureResult) other;
    return width == that.width && height == that.height;
  }

  @Override
  public int hashCode() {
    return 31 * width + height;
  }

  @Override
  public String toString() {
    return width + "x" + height;
  }
}
