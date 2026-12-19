// 分阶段成交提交的稳定顶层结果枚举。
// COMMITTED 表示所有参与候选已在逻辑最终节发布；REPLAYED 表示同一成交已提交并返回原始记录；REJECTED 表示未发布任何已提交状态。

package org.sectorbourse.contracts.execution.fill;

/** 一次分阶段填充提交的稳定顶层结果。 */
public enum FillStagedCommitStatusV1 {
  /** 所有参与的候选都在进程内的逻辑最终节中发布。 */
  COMMITTED,

  /** 相同的填充已提交，并返回了原始记录。 */
  REPLAYED,

  /** 没有已提交的填充状态被发布。 */
  REJECTED
}
