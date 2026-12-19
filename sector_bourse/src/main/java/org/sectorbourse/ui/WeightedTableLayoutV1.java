/*
 * 职责：按权重和最小像素宽度计算原生表格的列宽。
 * 输入输出：总宽度、列权重和最小宽度产生不可变列宽；不读取行内容或字体。
 * 边界：列数必须一致且为正，极端窄宽度按最小宽度等比例收缩。
 * 失败语义：非有限宽度、负权重、非正最小宽度或长度不一致立即拒绝。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import java.util.Arrays;

/** 通用权重表格列模型。 */
public final class WeightedTableLayoutV1 {
  private WeightedTableLayoutV1() {}

  public static LayoutV1 compute(float availableWidth, float[] weights, float[] minimumWidths) {
    if (!Float.isFinite(availableWidth) || availableWidth <= 0f) {
      throw new IllegalArgumentException("availableWidth must be positive and finite");
    }
    if (weights == null || minimumWidths == null || weights.length == 0) {
      throw new IllegalArgumentException("weights and minimumWidths must be non-empty");
    }
    if (weights.length != minimumWidths.length) {
      throw new IllegalArgumentException("weights and minimumWidths must have the same length");
    }
    float weightTotal = 0f;
    float minimumTotal = 0f;
    for (int index = 0; index < weights.length; index++) {
      if (!Float.isFinite(weights[index]) || weights[index] < 0f) {
        throw new IllegalArgumentException("weights must be finite and non-negative");
      }
      if (!Float.isFinite(minimumWidths[index]) || minimumWidths[index] <= 0f) {
        throw new IllegalArgumentException("minimumWidths must be finite and positive");
      }
      weightTotal += weights[index];
      minimumTotal += minimumWidths[index];
    }
    if (weightTotal <= 0f) {
      throw new IllegalArgumentException("weights must have a positive total");
    }
    float usable = Math.max(weights.length, availableWidth);
    float[] widths = new float[weights.length];
    for (int index = 0; index < widths.length; index++) {
      widths[index] = Math.max(minimumWidths[index], usable * weights[index] / weightTotal);
    }
    if (minimumTotal > usable) {
      float scale = usable / minimumTotal;
      for (int index = 0; index < widths.length; index++) {
        widths[index] = minimumWidths[index] * scale;
      }
      return new LayoutV1(widths);
    }
    float excess = sum(widths) - usable;
    if (excess > 0f) {
      float shrinkable = 0f;
      for (int index = 0; index < widths.length; index++) {
        shrinkable += widths[index] - minimumWidths[index];
      }
      if (shrinkable > 0f) {
        float ratio = Math.min(1f, excess / shrinkable);
        for (int index = 0; index < widths.length; index++) {
          widths[index] -= (widths[index] - minimumWidths[index]) * ratio;
        }
      }
    }
    return new LayoutV1(widths);
  }

  private static float sum(float[] values) {
    float total = 0f;
    for (float value : values) {
      total += value;
    }
    return total;
  }

  /** 不可变列宽结果。 */
  public static final class LayoutV1 {
    private final float[] widths;

    private LayoutV1(float[] widths) {
      this.widths = widths.clone();
    }

    public int columnCount() {
      return widths.length;
    }

    public float width(int column) {
      if (column < 0 || column >= widths.length) {
        throw new IllegalArgumentException("column is outside the layout");
      }
      return widths[column];
    }

    public float totalWidth() {
      return sum(widths);
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof LayoutV1 && Arrays.equals(widths, ((LayoutV1) other).widths);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(widths);
    }
  }
}
