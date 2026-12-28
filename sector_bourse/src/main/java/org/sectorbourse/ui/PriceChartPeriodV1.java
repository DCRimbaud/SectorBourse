/*
 * 职责：声明图表周期。
 * 边界：周期控制已提交样本聚合与默认视口宽度，不改变市场数据。
 */
package org.sectorbourse.ui;

/** 图表周期。 */
public enum PriceChartPeriodV1 {
  TICK,
  FIVE_DAY,
  DAY,
  WEEK,
  MONTH,
  QUARTER,
  HALF_YEAR,
  YEAR;

  /** 分时保持最小可读窗口，其余周期恢复默认日线窗口。 */
  public int defaultVisiblePointCount() {
    return this == TICK
        ? PriceChartViewportV1.MIN_VISIBLE_POINTS
        : PriceChartViewportV1.DEFAULT_VISIBLE_POINTS;
  }
}
