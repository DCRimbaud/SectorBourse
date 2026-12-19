/*
 * 职责：把父级 bounds 和 padding 转换为确定性的整数内容区。
 * 边界：只做边界算术，不扩大父尺寸、不写节点状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** framework 容器共享的内容区整数边界计算。 */
final class UiBoxes {
  private UiBoxes() {}

  static Box contentBox(UiRect bounds, int padding) {
    int x = Math.round(bounds.x());
    int y = Math.round(bounds.y());
    int width = Math.max(0, Math.round(bounds.width()));
    int height = Math.max(0, Math.round(bounds.height()));
    int horizontalInset = Math.min(Math.max(0, padding), width / 2);
    int verticalInset = Math.min(Math.max(0, padding), height / 2);
    return new Box(
        x + horizontalInset,
        y + verticalInset,
        width - horizontalInset * 2,
        height - verticalInset * 2);
  }

  static int contentLimit(MeasureSpec spec, int padding) {
    if (spec.mode() == MeasureSpec.Mode.UNSPECIFIED) {
      return Integer.MAX_VALUE;
    }
    int inset = Math.min(Math.max(0, padding), spec.size() / 2);
    return Math.max(0, spec.size() - inset * 2);
  }

  static int safeAdd(int left, int right) {
    long value = (long) Math.max(0, left) + Math.max(0, right);
    return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
  }

  static int gapTotal(int gap, int count) {
    if (count <= 1) {
      return 0;
    }
    long total = (long) Math.max(0, gap) * (count - 1);
    return total >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
  }

  static final class Box {
    private final int x;
    private final int y;
    private final int width;
    private final int height;

    private Box(int x, int y, int width, int height) {
      this.x = x;
      this.y = y;
      this.width = Math.max(0, width);
      this.height = Math.max(0, height);
    }

    int x() {
      return x;
    }

    int y() {
      return y;
    }

    int width() {
      return width;
    }

    int height() {
      return height;
    }

    int right() {
      return x + width;
    }

    int bottom() {
      return y + height;
    }

    boolean isPositive() {
      return width > 0 && height > 0;
    }

    boolean contains(float pointX, float pointY) {
      return pointX >= x && pointX <= right() && pointY >= y && pointY <= bottom();
    }

    UiRect toRect() {
      return UiRect.of(x, y, width, height);
    }
  }
}
