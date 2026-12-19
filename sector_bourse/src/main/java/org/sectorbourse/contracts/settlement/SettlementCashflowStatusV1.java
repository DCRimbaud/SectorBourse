// 单个终止结算现金流的稳定状态枚举，当前仅有COMMITTED。
// COMMITTED表示该现金流及其账本事务已恰好提交一次。

package org.sectorbourse.contracts.settlement;

/** 单个终止结算现金流的稳定状态。 */
public enum SettlementCashflowStatusV1 {
  /** 该现金流及其账本事务已恰好提交一次。 */
  COMMITTED
}
