/*
 * 职责：声明交易图表副图指标。
 * 边界：只控制展示，不改变市场或图表历史。
 */
package org.sectorbourse.ui;

/** 图表技术指标。 */
public enum PriceChartIndicatorV1 {
  NONE,
  MACD,
  KDJ
}
