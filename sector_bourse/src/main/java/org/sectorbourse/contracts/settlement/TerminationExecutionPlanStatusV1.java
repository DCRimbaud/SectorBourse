// 终止执行计划的仅追加状态枚举，仅含两个值
// ISSUED 表示计划可被停止后的现金结算批次引用；CANCELLED_BY_AUDIT 表示在任何已提交批次之前被审计取消
// 状态迁移只允许 ISSUED 到 CANCELLED_BY_AUDIT，且取消前不得存在已提交批次

package org.sectorbourse.contracts.settlement;

/** 稳定的仅追加终止执行计划状态。 */
public enum TerminationExecutionPlanStatusV1 {
  /** 该计划可能被停止后的现金结算批次引用。 */
  ISSUED,

  /** 该计划在任何已提交批次之前被审计取消。 */
  CANCELLED_BY_AUDIT
}
