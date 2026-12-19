// 单个执行意图的确定性风险排序枚举，声明顺序即从高到低的执行优先级。
// RISK_REDUCTION 必须先于普通活动执行，TERMINATION_ELIGIBLE 次之，NORMAL 为正常玩家订单流程。

package org.sectorbourse.contracts.execution;

/**
 * 单个执行意图的确定性风险排序。
 *
 * <p>声明顺序即从最高到最低的执行优先级顺序。
 */
public enum OrderRiskPriority {
  /** 必须先于普通活动执行的风险降低型执行。 */
  RISK_REDUCTION,

  /** 普通订单之前的可终止库存。 */
  TERMINATION_ELIGIBLE,

  /** 正常的玩家订单流程。 */
  NORMAL
}
