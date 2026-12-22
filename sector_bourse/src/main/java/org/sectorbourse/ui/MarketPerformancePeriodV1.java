/*
 * 职责：声明行情表可切换的收益观察周期、本地化键与按钮轮转顺序。
 * 边界：周期只控制已提交价格投影和本地显示，不改变市场 tick、订单或持久化权威状态。
 */
package org.sectorbourse.ui;

/** 行情表收益观察周期。 */
public enum MarketPerformancePeriodV1 {
  WEEK("sxb.ui.market.period.week"),
  MONTH("sxb.ui.market.period.month"),
  QUARTER("sxb.ui.market.period.quarter"),
  HALF_YEAR("sxb.ui.market.period.half_year"),
  YEAR("sxb.ui.market.period.year");

  private final String labelKey;

  MarketPerformancePeriodV1(String labelKey) {
    this.labelKey = UiResourceKey.require(labelKey);
  }

  public String labelKey() {
    return labelKey;
  }

  /** 返回单按钮点击后的下一个周期。 */
  public MarketPerformancePeriodV1 next() {
    MarketPerformancePeriodV1[] values = values();
    return values[(ordinal() + 1) % values.length];
  }
}
