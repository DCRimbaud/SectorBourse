// 组件候选的生命周期状态：已准备（私有）、已提交（公开且保留原始结果）、已丢弃、已拒绝。
// 后三种状态均不产生公开状态变更，用于协调器判定候选是否已发布。

package org.sectorbourse.contracts.execution.fill;

/** 单个组件候选的稳定生命周期状态。 */
public enum FillStagedComponentStatusV1 {
  /** 该候选为私有状态，已准备好进入协调器的最终部分。 */
  PREPARED,

  /** 该候选已发布，其原始结果被保留。 */
  COMMITTED,

  /** 该私有候选被丢弃，未发生公开状态变更。 */
  DISCARDED,

  /** 该操作被拒绝，未发生公开状态变更。 */
  REJECTED
}
