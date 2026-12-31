/*
 * 职责：定义账户交易日历的月历与年历两种展示范围。
 * 边界：只保存展示范围，不读写日期窗口、账本或业务数据。
 * 失败语义：未知动作后缀返回 null，避免非法范围悄悄回落到月历。
 */
package org.sectorbourse.ui;

/** 账户交易日历主视图的展示范围。 */
public enum AccountCalendarScopeV1 {
  MONTH("month"),
  YEAR("year");

  private final String id;

  AccountCalendarScopeV1(String id) {
    this.id = id;
  }

  public String id() {
    return id;
  }

  public static AccountCalendarScopeV1 fromId(String id) {
    if (id == null) {
      return null;
    }
    String normalized = id.trim().toLowerCase(java.util.Locale.ROOT);
    for (AccountCalendarScopeV1 value : values()) {
      if (value.id.equals(normalized)) {
        return value;
      }
    }
    return null;
  }
}
