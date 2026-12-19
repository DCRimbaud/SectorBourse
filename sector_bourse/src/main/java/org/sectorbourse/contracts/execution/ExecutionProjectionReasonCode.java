// 执行投影结果的稳定原因码枚举。
// FILLED 为全部成交；LIQUIDITY_STALL 为预算或最小交易单位取整导致零成交；PENDING_TRIGGER/PENDING_PROTECTION
// 为止损未触发或报价超出保护范围。
// REMAINDER_ACTIVE/REMAINDER_CANCELLED 为部分成交后剩余量保持活跃或取消；DAY_EXPIRED 为日有效余量到期失效。

package org.sectorbourse.contracts.execution;

/** 单次执行投影结果的稳定原因。 */
public enum ExecutionProjectionReasonCode {
  /** 请求的数量已全部提议用于执行。 */
  FILLED,

  /** 由于所有可用预算或最小交易单位取整结果为零，任何数量都无法执行。 */
  LIQUIDITY_STALL,

  /** 尚未触发基本止损条件。 */
  PENDING_TRIGGER,

  /** 已触发的订单或限价，其报价超出其保护范围。 */
  PENDING_PROTECTION,

  /** 部分成交后仍有数量保持活跃，等待后续 tick。 */
  REMAINDER_ACTIVE,

  /** 部分成交后取消其剩余数量。 */
  REMAINDER_CANCELLED,

  /** 当日有效的剩余数量到期未完成而失效。 */
  DAY_EXPIRED
}
