// 终止执行批次的稳定状态枚举，当前仅含 COMMITTED。
// COMMITTED 表示批次及其结算现金流已恰好提交一次，是 MVP 阶段唯一合法状态。

package org.sectorbourse.contracts.settlement;

/** 单个终止执行批次的稳定状态。 */
public enum TerminationExecutionBatchStatusV1 {
  /** 该批次及其结算现金流已恰好提交一次。 */
  COMMITTED
}
