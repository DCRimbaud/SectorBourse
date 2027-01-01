/*
 * 职责：把父级 bounds 和 padding 转换为确定性的整数内容区。
 * 边界：只做边界算术，不扩大父尺寸、不写节点状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** framework 容器共享的内容区整数边界计算。 */
final class UiBoxes {
  /**
   * 装甲组件文字最小水平安全边距。
   *
   * <p>共享装甲边框的外圈与倒角会占用约 2–3.5px，若文字紧贴节点外边界，实机缩放后就会压到边框或 被 clip
   * 吃掉笔画。这里把最小安全边距冻结为布局常量，按钮、芯片和行组件统一读取，不再由页面 分别猜 2、3、4px。
   */
  static final int ARMOR_TEXT_INSET = 6;

  /** 小型芯片在有限宽度内保留的折中安全边距，仍须大于外圈实色环带。 */
  static final int ARMOR_TEXT_INSET_COMPACT = 4;

  /** 带完整边框的独立行组件使用的宽水平安全边距。 */
  static final int ARMOR_TEXT_INSET_WIDE = 8;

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

  /**
   * 只缩进水平方向的内容区。
   *
   * <p>按钮和行组件通常按完整节点高度做垂直居中，垂直 padding 由调用方单独负责；若误用统一 {@link #contentBox(UiRect, int)}
   * 会把固定高度按钮的文本行压扁。本方法保留原始 y/height，仅计算 左右安全边距，供共享装甲控件在测量、布局和绘制三处使用同一结果。
   */
  static Box horizontalContentBox(UiRect bounds, int horizontalPadding) {
    int x = Math.round(bounds.x());
    int y = Math.round(bounds.y());
    int width = Math.max(0, Math.round(bounds.width()));
    int height = Math.max(0, Math.round(bounds.height()));
    int inset = Math.min(Math.max(0, horizontalPadding), width / 2);
    return new Box(x + inset, y, width - inset * 2, height);
  }

  /** 返回给定宽度约束扣除左右安全边距后的可用文本宽度。 */
  static int horizontalContentLimit(MeasureSpec spec, int horizontalPadding) {
    if (spec.mode() == MeasureSpec.Mode.UNSPECIFIED) {
      return Integer.MAX_VALUE;
    }
    int inset = Math.min(Math.max(0, horizontalPadding), spec.size() / 2);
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
