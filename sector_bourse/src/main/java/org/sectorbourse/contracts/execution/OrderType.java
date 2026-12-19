// MVP 可执行订单类型枚举：MARKET、LIMIT、BASIC_STOP。
// MARKET 按当前受保护方向报价执行，LIMIT 仅在限价满足时执行，BASIC_STOP 由止损价触发并强制附带保护边界。

package org.sectorbourse.contracts.execution;

/** MVP 可执行订单类型。 */
public enum OrderType {
  /** 以当前受保护方向的报价执行。 */
  MARKET,

  /** 仅当当前方向报价满足限价时才执行。 */
  LIMIT,

  /** 由止损价触发并强制执行所附带的保护边界。 */
  BASIC_STOP
}
