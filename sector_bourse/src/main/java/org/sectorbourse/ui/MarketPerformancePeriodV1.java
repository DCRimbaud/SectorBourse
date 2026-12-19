/*
 * 职责：声明行情表可切换的收益观察周期及对应回看交易日数。
 * 边界：周期只控制已提交价格投影和本地显示，不改变市场 tick、订单或持久化权威状态。
 */
package org.sectorbourse.ui;

/** 行情表收益观察周期。 */
public enum MarketPerformancePeriodV1 {
  WEEK("sxb.ui.market.period.week", 7),
  MONTH("sxb.ui.market.period.month", 30),
  QUARTER("sxb.ui.market.period.quarter", 90),
  HALF_YEAR("sxb.ui.market.period.half_year", 180),
  YEAR("sxb.ui.market.period.year", 365);

  private final String labelKey;
  private final int lookbackDays;

  MarketPerformancePeriodV1(String labelKey, int lookbackDays) {
    this.labelKey = UiResourceKey.require(labelKey);
    if (lookbackDays < 1) {
      throw new IllegalArgumentException("lookbackDays must be positive");
    }
    this.lookbackDays = lookbackDays;
  }

  public String labelKey() {
    return labelKey;
  }

  public int lookbackDays() {
    return lookbackDays;
  }

  /** 返回单按钮点击后的下一个周期。 */
  public MarketPerformancePeriodV1 next() {
    MarketPerformancePeriodV1[] values = values();
    return values[(ordinal() + 1) % values.length];
  }
}
