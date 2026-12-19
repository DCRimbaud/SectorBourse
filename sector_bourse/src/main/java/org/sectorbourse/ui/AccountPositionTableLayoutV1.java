/*
 * 职责：为账户持仓表计算六个真实像素列宽度。
 * 输入输出：可用表格宽度产生公司、数量、均价、最新价、市值和盈亏列宽；不读取业务行数据。
 * 边界：只保证列宽非负且总宽受输入约束，不负责字体渲染、排序或点击命中。
 * 失败语义：非有限或非正宽度直接拒绝；极窄宽度按最小列宽等比例收缩，避免列宽溢出父容器。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import java.util.Arrays;
import java.util.Objects;

/** 账户持仓表的响应式列宽模型。 */
public final class AccountPositionTableLayoutV1 {
  public static final int COLUMN_COUNT = 6;
  public static final float FRAME_WIDTH_ALLOWANCE = 8f;

  private static final float[] WEIGHTS = {0.30f, 0.09f, 0.13f, 0.11f, 0.19f, 0.18f};
  private static final float[] MINIMUM_WIDTHS = {120f, 42f, 54f, 48f, 70f, 64f};

  private AccountPositionTableLayoutV1() {}

  public static LayoutV1 compute(float availableWidth) {
    if (!Float.isFinite(availableWidth) || availableWidth <= 0f) {
      throw new IllegalArgumentException("availableWidth must be positive and finite");
    }
    float usableWidth = Math.max(COLUMN_COUNT, availableWidth - FRAME_WIDTH_ALLOWANCE);
    float[] widths = new float[COLUMN_COUNT];
    float minimumTotal = 0f;
    for (int index = 0; index < COLUMN_COUNT; index++) {
      widths[index] = Math.max(MINIMUM_WIDTHS[index], usableWidth * WEIGHTS[index]);
      minimumTotal += MINIMUM_WIDTHS[index];
    }
    if (minimumTotal > usableWidth) {
      float scale = usableWidth / minimumTotal;
      for (int index = 0; index < COLUMN_COUNT; index++) {
        widths[index] = MINIMUM_WIDTHS[index] * scale;
      }
      return new LayoutV1(widths);
    }

    float excess = sum(widths) - usableWidth;
    if (excess > 0f) {
      float shrinkable = 0f;
      for (int index = 0; index < COLUMN_COUNT; index++) {
        shrinkable += widths[index] - MINIMUM_WIDTHS[index];
      }
      if (shrinkable > 0f) {
        float ratio = Math.min(1f, excess / shrinkable);
        for (int index = 0; index < COLUMN_COUNT; index++) {
          widths[index] -= (widths[index] - MINIMUM_WIDTHS[index]) * ratio;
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
        throw new IllegalArgumentException("column must be inside 0..5");
      }
      return widths[column];
    }

    public float totalWidth() {
      return sum(widths);
    }

    public float companyWidth() {
      return width(0);
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof LayoutV1 && Arrays.equals(widths, ((LayoutV1) other).widths);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(widths);
    }

    @Override
    public String toString() {
      return "AccountPositionTableLayoutV1" + Objects.toString(widths);
    }
  }
}
