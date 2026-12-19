// 权威订单快照过滤器枚举：ALL、ACTIVE、TERMINAL。
// ACTIVE 仅含非终态订单，TERMINAL 仅含终态订单，用于订单读取边界的范围选择。

package org.sectorbourse.contracts.runtime;

/** 权威订单快照过滤器。 */
public enum CashTradingOrderScopeV1 {
  /** 包含活跃订单和终态订单。 */
  ALL,

  /** 仅包含非终态订单。 */
  ACTIVE,

  /** 仅包含终态订单。 */
  TERMINAL
}
