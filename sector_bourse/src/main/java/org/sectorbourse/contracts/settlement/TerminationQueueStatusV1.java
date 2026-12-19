// 单个账户终止队列的执行状态枚举，共五种。
// QUEUED/PARTIALLY_SETTLED/SETTLED 描述批次结算进度，DEFERRED 表示等待预算、样本或人工修复。
// FENCED 表示证据不再闭合，队列此后不得变更。

package org.sectorbourse.contracts.settlement;

/** 单个账户终止队列的稳定执行状态。 */
public enum TerminationQueueStatusV1 {
  /** 不存在已提交的现金结算批次。 */
  QUEUED,

  /** 在剩余数量仍为正的情况下至少提交了一个批次。 */
  PARTIALLY_SETTLED,

  /** 每个结算前单元均已结算。 */
  SETTLED,

  /** 队列正在等待预算、样本或操作员修复。 */
  DEFERRED,

  /** 证据不再闭合，队列不得变更。 */
  FENCED
}
