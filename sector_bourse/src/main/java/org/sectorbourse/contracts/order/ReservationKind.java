// 枚举 ReservationKind 定义现金与保证金多头预占用途。
// OPEN_CASH_BUY 预占可用现金，OPEN_MARGIN_LONG 占用影子保证金容量，CLOSE_LONG 预占持有多头，
// CLOSE_SHORT 预占回补现金并锁定空头数量。
// 不变量：OPEN_MARGIN_LONG 和 OPEN_SHORT 的保证金本金不得进入现金冻结。

package org.sectorbourse.contracts.order;

/** 现金与保证金多头预占用途。 */
public enum ReservationKind {
  /** 为现金买入预占可用现金。 */
  OPEN_CASH_BUY,

  /** 为保证金多头开仓预占影子容量。 */
  OPEN_MARGIN_LONG,

  /** 为股票空头开仓预占借券额度、影子容量和费用缓冲。 */
  OPEN_SHORT,

  /** 为现金卖出预占已持有的多头数量。 */
  CLOSE_LONG,

  /** 为买入回补空头预占现金并锁定空头数量。 */
  CLOSE_SHORT
}
