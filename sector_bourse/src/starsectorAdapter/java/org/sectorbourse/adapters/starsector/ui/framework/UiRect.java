/*
 * 职责：提供不可变逻辑矩形、裁剪、包含、相交和平移计算。
 * 边界：自由坐标构造仅限包内布局；普通组件只读父级分配的 bounds。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 以逻辑像素表示的不可变 UI 矩形边界。 */
public final class UiRect {
  /** 位于原点的零尺寸边界。 */
  public static final UiRect EMPTY = new UiRect(0f, 0f, 0f, 0f);

  private final float x;
  private final float y;
  private final float width;
  private final float height;

  private UiRect(float x, float y, float width, float height) {
    requireFinite(x, "x");
    requireFinite(y, "y");
    requireFinite(width, "width");
    requireFinite(height, "height");
    if (width < 0f || height < 0f) {
      throw new IllegalArgumentException("rect dimensions must be non-negative");
    }
    this.x = x;
    this.y = y;
    this.width = width;
    this.height = height;
  }

  /** 创建由父布局分配的矩形；仅框架包内可调用，避免普通组件自由指定坐标。 */
  static UiRect of(float x, float y, float width, float height) {
    return new UiRect(x, y, width, height);
  }

  /** 供绘制宿主编排命令使用的显式矩形；普通组件仍不得自行写坐标。 */
  public static UiRect hostBounds(float x, float y, float width, float height) {
    return of(x, y, width, height);
  }

  /** 创建位于原点的根视口矩形。 */
  public static UiRect viewport(float width, float height) {
    return of(0f, 0f, width, height);
  }

  /** 返回左边界。 */
  public float x() {
    return x;
  }

  /** 返回上边界。 */
  public float y() {
    return y;
  }

  /** 返回非负宽度。 */
  public float width() {
    return width;
  }

  /** 返回非负高度。 */
  public float height() {
    return height;
  }

  /** 返回右边界。 */
  public float right() {
    return x + width;
  }

  /** 返回下边界。 */
  public float bottom() {
    return y + height;
  }

  /** 判断矩形是否具有正面积。 */
  public boolean isPositive() {
    return width > 0f && height > 0f;
  }

  /** 按右、下边界半开区间判断逻辑坐标点是否位于矩形内。 */
  public boolean contains(float pointX, float pointY) {
    return pointX >= x && pointY >= y && pointX < right() && pointY < bottom();
  }

  /** 返回向四边内缩后的矩形；内缩量超过半宽或半高时保持零尺寸且不越界。 */
  public UiRect inset(float amount) {
    if (amount < 0f) {
      throw new IllegalArgumentException("inset must be non-negative");
    }
    float horizontal = Math.min(amount, width * 0.5f);
    float vertical = Math.min(amount, height * 0.5f);
    float nextWidth = Math.max(0f, width - horizontal * 2f);
    float nextHeight = Math.max(0f, height - vertical * 2f);
    return new UiRect(x + horizontal, y + vertical, nextWidth, nextHeight);
  }

  /** 返回平移后的矩形；仅框架布局包内使用。 */
  UiRect translated(float deltaX, float deltaY) {
    return new UiRect(x + deltaX, y + deltaY, width, height);
  }

  /** 返回两个矩形的交集；无交集时返回零尺寸矩形。 */
  public UiRect intersection(UiRect other) {
    if (other == null) {
      return EMPTY;
    }
    float left = Math.max(x, other.x);
    float top = Math.max(y, other.y);
    float nextRight = Math.min(right(), other.right());
    float nextBottom = Math.min(bottom(), other.bottom());
    return new UiRect(left, top, Math.max(0f, nextRight - left), Math.max(0f, nextBottom - top));
  }

  /** 返回覆盖两个矩形的最小矩形。 */
  UiRect union(UiRect other) {
    if (other == null) {
      return this;
    }
    float left = Math.min(x, other.x);
    float top = Math.min(y, other.y);
    float nextRight = Math.max(right(), other.right());
    float nextBottom = Math.max(bottom(), other.bottom());
    return new UiRect(left, top, nextRight - left, nextBottom - top);
  }

  /** 判断两个矩形是否重叠或共边。 */
  boolean touchesOrIntersects(UiRect other) {
    if (other == null) {
      return false;
    }
    return x <= other.right() && other.x <= right() && y <= other.bottom() && other.y <= bottom();
  }

  /** 判断两个正面积矩形是否重叠。 */
  public boolean intersects(UiRect other) {
    if (other == null || !isPositive() || !other.isPositive()) {
      return false;
    }
    return x < other.right() && other.x < right() && y < other.bottom() && other.y < bottom();
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiRect)) {
      return false;
    }
    UiRect that = (UiRect) other;
    return Float.compare(x, that.x) == 0
        && Float.compare(y, that.y) == 0
        && Float.compare(width, that.width) == 0
        && Float.compare(height, that.height) == 0;
  }

  @Override
  public int hashCode() {
    int result = Float.floatToIntBits(x);
    result = 31 * result + Float.floatToIntBits(y);
    result = 31 * result + Float.floatToIntBits(width);
    result = 31 * result + Float.floatToIntBits(height);
    return result;
  }

  @Override
  public String toString() {
    return "UiRect(" + x + "," + y + "," + width + "," + height + ")";
  }

  private static void requireFinite(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value)) {
      throw new IllegalArgumentException(label + " must be finite");
    }
  }
}
