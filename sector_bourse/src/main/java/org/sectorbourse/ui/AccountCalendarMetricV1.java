/*
 * 职责：定义账户交易日历单元格与汇总金额的展示单位。
 * 边界：只选择金额或百分比呈现，不改变账本数值，也不决定基准资产。
 * 失败语义：未知动作后缀返回 null，调用方保留当前指标模式。
 */
package org.sectorbourse.ui;

/** 账户交易日历的金额/百分比指标模式。 */
public enum AccountCalendarMetricV1 {
  AMOUNT("amount"),
  PERCENT("percent");

  private final String id;

  AccountCalendarMetricV1(String id) {
    this.id = id;
  }

  public String id() {
    return id;
  }

  public static AccountCalendarMetricV1 fromId(String id) {
    if (id == null) {
      return null;
    }
    String normalized = id.trim().toLowerCase(java.util.Locale.ROOT);
    for (AccountCalendarMetricV1 value : values()) {
      if (value.id.equals(normalized)) {
        return value;
      }
    }
    return null;
  }
}
