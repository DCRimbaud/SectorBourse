/*
 * 职责：声明行情表可切换的收益观察周期、本地化键与按钮轮转顺序。
 * 边界：周期只控制已提交价格投影和本地显示，不改变市场 tick、订单或持久化权威状态。
 */
package org.sectorbourse.ui;

/**
 * 行情表收益观察周期。
 *
 * <p>枚举顺序就是左侧行情轨道的按钮轮转顺序；新增值必须同步 Rust ABI 名称、 本地化文案和 偏好恢复逻辑，不能只在这里追加而让持久化值变成未知名称。
 */
public enum MarketPerformancePeriodV1 {
  WEEK("sxb.ui.market.period.week"),
  MONTH("sxb.ui.market.period.month"),
  QUARTER("sxb.ui.market.period.quarter"),
  HALF_YEAR("sxb.ui.market.period.half_year"),
  YEAR("sxb.ui.market.period.year"),
  /** 三年窗口；Rust 侧按 1095 个自然日取参考价，历史不足时沿用最早已提交样本。 */
  THREE_YEAR("sxb.ui.market.period.three_year"),
  /**
   * 开局至今。
   *
   * <p>不设固定回看天数，直接以该市场最早保留下来的已提交价格作为参考价； 对后上市的公司，这个起点就是它上市后的首个价格。
   */
  SINCE_START("sxb.ui.market.period.since_start");

  private final String labelKey;

  MarketPerformancePeriodV1(String labelKey) {
    this.labelKey = UiResourceKey.require(labelKey);
  }

  public String labelKey() {
    return labelKey;
  }

  /**
   * 返回单按钮点击后的下一个周期。
   *
   * <p>末项循环回周周期；新增周期放在中间也不会破坏旧存档里已保存的枚举名， 因为持久化使用的是 {@link #name()} 而不是 ordinal。
   */
  public MarketPerformancePeriodV1 next() {
    MarketPerformancePeriodV1[] values = values();
    return values[(ordinal() + 1) % values.length];
  }
}
