/*
 * 职责：把行情列表的可用宽度转换为名称、周期涨跌和迷你图列的确定性像素范围。
 * 边界：只做布局算术，不测量字体、不读取行情，也不创建 UI 控件。
 * 不变量：所有列始终位于输入行宽内；名称列优先保留可读宽度，涨跌列不依赖比例字体空格。
 */
package org.sectorbourse.ui;

/** 行情表头与数据行共享的列布局。 */
public final class MarketWatchColumnLayoutV1 {
  private static final float COLUMN_GAP = 4f;
  private static final float MIN_NAME_WIDTH = 40f;
  private static final float MIN_CHANGE_WIDTH = 56f;
  private static final float MAX_CHANGE_WIDTH = 80f;

  private MarketWatchColumnLayoutV1() {}

  /** 解析一行像素宽度；迷你图列从右侧扣除，名称和涨跌列按像素对齐。 */
  public static Layout resolve(float rowWidth, float sparklineWidth) {
    if (!Float.isFinite(rowWidth)
        || !Float.isFinite(sparklineWidth)
        || rowWidth <= 0f
        || sparklineWidth < 0f) {
      throw new IllegalArgumentException("market row widths must be finite and positive");
    }
    float safeSparklineWidth = Math.min(rowWidth, sparklineWidth);
    float contentWidth = Math.max(1f, rowWidth - safeSparklineWidth);
    float changeWidth =
        Math.min(
            Math.min(MAX_CHANGE_WIDTH, Math.max(MIN_CHANGE_WIDTH, contentWidth * 0.28f)),
            Math.max(1f, contentWidth - COLUMN_GAP - 1f));
    float nameWidth = Math.max(1f, contentWidth - changeWidth - COLUMN_GAP);
    if (nameWidth < MIN_NAME_WIDTH && contentWidth > COLUMN_GAP + 2f) {
      nameWidth = Math.max(1f, contentWidth * 0.52f);
      changeWidth = Math.max(1f, contentWidth - nameWidth - COLUMN_GAP);
    }
    float changeLeft = nameWidth + COLUMN_GAP;
    return new Layout(
        rowWidth, contentWidth, nameWidth, changeLeft, changeWidth, safeSparklineWidth);
  }

  /** 不可变的列范围，坐标均为行内左对齐像素。 */
  public static final class Layout {
    private final float rowWidth;
    private final float contentWidth;
    private final float nameWidth;
    private final float changeLeft;
    private final float changeWidth;
    private final float sparklineWidth;

    private Layout(
        float rowWidth,
        float contentWidth,
        float nameWidth,
        float changeLeft,
        float changeWidth,
        float sparklineWidth) {
      this.rowWidth = rowWidth;
      this.contentWidth = contentWidth;
      this.nameWidth = nameWidth;
      this.changeLeft = changeLeft;
      this.changeWidth = changeWidth;
      this.sparklineWidth = sparklineWidth;
    }

    public float rowWidth() {
      return rowWidth;
    }

    public float contentWidth() {
      return contentWidth;
    }

    public float nameWidth() {
      return nameWidth;
    }

    public float changeLeft() {
      return changeLeft;
    }

    public float changeWidth() {
      return changeWidth;
    }

    public float sparklineWidth() {
      return sparklineWidth;
    }
  }
}
