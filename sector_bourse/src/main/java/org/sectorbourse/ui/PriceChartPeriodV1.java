/*
 * 职责：声明图表周期。
 * 边界：周期只控制已提交样本聚合，不改变市场数据。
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
  YEAR
}
