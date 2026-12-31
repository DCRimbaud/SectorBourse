/*
 * 职责：列出订单页活动/历史两种上下文共用的稳定筛选标识。
 * 边界：只描述视图过滤条件，不读取订单、资金或本地化文本。
 * 失败语义：未知标识返回 null，由调用方保留当前筛选并拒绝非法选项。
 */
package org.sectorbourse.ui;

/** 订单仪表盘筛选状态；活动与历史上下文各自只展示适用项。 */
public enum OrdersViewFilterV1 {
  ALL("all"),
  CANCELLABLE("cancellable"),
  BATCHED("batched"),
  PENDING_TRIGGER("pending_trigger"),
  ATTENTION("attention"),
  COMPLETED("completed"),
  CANCELLED("cancelled"),
  EXPIRED("expired");

  private final String id;

  OrdersViewFilterV1(String id) {
    this.id = id;
  }

  public String id() {
    return id;
  }

  public static OrdersViewFilterV1 fromId(String value) {
    if (value == null) {
      return null;
    }
    for (OrdersViewFilterV1 filter : values()) {
      if (filter.id.equals(value)) {
        return filter;
      }
    }
    return null;
  }
}
