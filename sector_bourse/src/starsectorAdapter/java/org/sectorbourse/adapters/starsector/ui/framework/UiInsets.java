/*
 * 职责：描述四边内边距和九宫格切片。
 * 边界：只保存有限非负逻辑像素，不读取资源或业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 不可变的四边内边距，可用于内容缩进和九宫格切片。 */
public final class UiInsets {
  /** 零边距常量。 */
  public static final UiInsets ZERO = new UiInsets(0f, 0f, 0f, 0f);

  private final float left;
  private final float top;
  private final float right;
  private final float bottom;

  /** 创建四边边距；所有值必须有限且非负。 */
  public UiInsets(float left, float top, float right, float bottom) {
    this.left = requireNonNegative(left, "left");
    this.top = requireNonNegative(top, "top");
    this.right = requireNonNegative(right, "right");
    this.bottom = requireNonNegative(bottom, "bottom");
  }

  /** 创建四边相等边距。 */
  public static UiInsets uniform(float value) {
    return new UiInsets(value, value, value, value);
  }

  public float left() {
    return left;
  }

  public float top() {
    return top;
  }

  public float right() {
    return right;
  }

  public float bottom() {
    return bottom;
  }

  public float horizontal() {
    return left + right;
  }

  public float vertical() {
    return top + bottom;
  }

  public boolean isZero() {
    return left == 0f && top == 0f && right == 0f && bottom == 0f;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiInsets)) {
      return false;
    }
    UiInsets that = (UiInsets) other;
    return Float.compare(left, that.left) == 0
        && Float.compare(top, that.top) == 0
        && Float.compare(right, that.right) == 0
        && Float.compare(bottom, that.bottom) == 0;
  }

  @Override
  public int hashCode() {
    int result = Float.floatToIntBits(left);
    result = 31 * result + Float.floatToIntBits(top);
    result = 31 * result + Float.floatToIntBits(right);
    result = 31 * result + Float.floatToIntBits(bottom);
    return result;
  }

  private static float requireNonNegative(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f) {
      throw new IllegalArgumentException(label + " must be finite and non-negative");
    }
    return value;
  }
}
