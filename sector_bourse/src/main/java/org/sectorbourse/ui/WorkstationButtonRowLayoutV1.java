/*
 * 职责：按已测量的首选/最小按钮宽度分配同一行的最终矩形。
 * 输入/输出：有限可用宽度、间距和两组宽度输出不可变位置与宽度。
 * 不变量：结果不得重叠、不得越出可用宽度；宽度始终为正。
 * 失败语义：非法尺寸拒绝；最小值无法全部容纳时返回 fitsMinimum=false，供调用方切换布局。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 原生工作台单行按钮的纯测量布局。 */
public final class WorkstationButtonRowLayoutV1 {
  private WorkstationButtonRowLayoutV1() {}

  /** 根据首选和最小宽度返回一行布局。 */
  public static LayoutV1 fit(
      float startX,
      float availableWidth,
      float gap,
      float[] preferredWidths,
      float[] minimumWidths) {
    requireFinite(startX, "startX");
    requireFinite(availableWidth, "availableWidth");
    requireFinite(gap, "gap");
    if (availableWidth <= 0f || gap < 0f) {
      throw new IllegalArgumentException("availableWidth must be positive and gap non-negative");
    }
    Objects.requireNonNull(preferredWidths, "preferredWidths");
    Objects.requireNonNull(minimumWidths, "minimumWidths");
    if (preferredWidths.length == 0 || preferredWidths.length != minimumWidths.length) {
      throw new IllegalArgumentException("width arrays must have the same non-zero length");
    }
    int count = preferredWidths.length;
    float[] widths = new float[count];
    float[] preferred = new float[count];
    float[] minimum = new float[count];
    float preferredTotal = gap * Math.max(0, count - 1);
    float minimumTotal = gap * Math.max(0, count - 1);
    for (int index = 0; index < count; index++) {
      float preferredWidth = preferredWidths[index];
      float minimumWidth = minimumWidths[index];
      if (!Float.isFinite(preferredWidth)
          || !Float.isFinite(minimumWidth)
          || preferredWidth <= 0f
          || minimumWidth <= 0f
          || minimumWidth > preferredWidth) {
        throw new IllegalArgumentException("button widths must be positive and ordered");
      }
      preferred[index] = preferredWidth;
      minimum[index] = minimumWidth;
      preferredTotal += preferredWidth;
      minimumTotal += minimumWidth;
    }

    boolean fitsMinimum = minimumTotal <= availableWidth;
    if (preferredTotal <= availableWidth) {
      System.arraycopy(preferred, 0, widths, 0, count);
      return create(startX, gap, widths, preferredTotal, true);
    }
    if (!fitsMinimum) {
      float usable = Math.max(count, availableWidth - gap * Math.max(0, count - 1));
      for (int index = 0; index < count; index++) {
        widths[index] = usable / count;
      }
      return create(startX, gap, widths, availableWidth, false);
    }

    float preferredCapacity = preferredTotal - minimumTotal;
    float overflow = preferredTotal - availableWidth;
    float shrinkRatio = preferredCapacity <= 0f ? 1f : overflow / preferredCapacity;
    shrinkRatio = Math.max(0f, Math.min(1f, shrinkRatio));
    for (int index = 0; index < count; index++) {
      widths[index] = preferred[index] - (preferred[index] - minimum[index]) * shrinkRatio;
    }
    return create(startX, gap, widths, availableWidth, true);
  }

  private static LayoutV1 create(
      float startX, float gap, float[] widths, float usedWidth, boolean fitsMinimum) {
    float[] positions = new float[widths.length];
    float cursor = startX;
    for (int index = 0; index < widths.length; index++) {
      positions[index] = cursor;
      cursor += widths[index] + gap;
    }
    return new LayoutV1(positions, widths, usedWidth, fitsMinimum);
  }

  private static void requireFinite(float value, String name) {
    if (!Float.isFinite(value)) {
      throw new IllegalArgumentException(name + " must be finite");
    }
  }

  /** 单行按钮的不可变位置和宽度。 */
  public static final class LayoutV1 {
    private final float[] positions;
    private final float[] widths;
    private final float usedWidth;
    private final boolean fitsMinimum;

    private LayoutV1(float[] positions, float[] widths, float usedWidth, boolean fitsMinimum) {
      this.positions = positions;
      this.widths = widths;
      this.usedWidth = usedWidth;
      this.fitsMinimum = fitsMinimum;
    }

    public int size() {
      return widths.length;
    }

    public float position(int index) {
      return positions[index];
    }

    public float width(int index) {
      return widths[index];
    }

    public float usedWidth() {
      return usedWidth;
    }

    public boolean fitsMinimum() {
      return fitsMinimum;
    }
  }
}
