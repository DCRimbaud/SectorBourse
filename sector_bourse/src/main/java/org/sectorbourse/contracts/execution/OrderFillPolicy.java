// 枚举一次 tick 之后剩余订单数量的显式处理方式。
// PARTIAL_CANCEL 部分成交后取消剩余；REMAINING_ACTIVE 经保护性重校验后保留至后续 tick；DAY 当日有效、未完成时到期失效。

package org.sectorbourse.contracts.execution;

/** 对一次 tick 之后仍剩余的订单数量的显式处理。 */
public enum OrderFillPolicy {
  /** 部分成交后取消任何剩余数量。 */
  PARTIAL_CANCEL,

  /** 在保护性重新校验后，保留任何剩余数量以便在后续 tick 中继续有效。 */
  REMAINING_ACTIVE,

  /** 当日有效的投影，未完成时到期失效。 */
  DAY
}
