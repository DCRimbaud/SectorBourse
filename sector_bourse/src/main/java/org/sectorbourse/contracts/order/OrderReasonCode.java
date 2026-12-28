// 现金订单生命周期的稳定机器可读原因码枚举。
// 覆盖接受、校验失败、幂等冲突、预占不足、版本过期、终态拒绝等提交与执行阶段原因。
// 枚举值作为跨层契约持久化，新增值只能追加，不得重命名或删除已有项。

package org.sectorbourse.contracts.order;

/** 稳定的、机器可读的现金订单生命周期原因。 */
public enum OrderReasonCode {
  /** 提交或状态转换已被接受。 */
  ACCEPTED,

  /** 输入 DTO 或命令未通过本地校验。 */
  INVALID_COMMAND,

  /** 同一幂等键被复用但携带了不同的载荷。 */
  IDEMPOTENCY_CONFLICT,

  /** 该账户已拥有最大数量的非终态订单。 */
  ACTIVE_ORDER_LIMIT,

  /** 标的生命周期或 tick 可用性阻止了新的执行。 */
  INSTRUMENT_NOT_TRADABLE,

  /** 已提交的可用现金不足以满足请求的预占。 */
  INSUFFICIENT_CASH,

  /** 已提交的未预占手数不足以进行卖出预占。 */
  INSUFFICIENT_POSITION,

  /** 账本暂存拒绝了所需的预占变更。 */
  RESERVATION_REJECTED,

  /** 乐观订单版本与命令栅栏不一致。 */
  STALE_VERSION,

  /** 请求的订单不存在。 */
  ORDER_NOT_FOUND,

  /** 订单已处于终态，不允许再进行任何状态转换。 */
  TERMINAL_ORDER,

  /** 尚未触及基础止损触发条件。 */
  PENDING_TRIGGER,

  /** 限价或止损保护当前阻止执行。 */
  PENDING_PROTECTION,

  /** 当前预算无法再执行一手。 */
  LIQUIDITY_STALL,

  /** 玩家取消了剩余数量。 */
  USER_CANCELLED,

  /** DAY 有效期已结束。 */
  DAY_EXPIRED,

  /** GTD 明确到期时刻已到达。 */
  GTD_EXPIRED,

  /** 止盈条件已达到。 */
  TAKE_PROFIT_TRIGGERED,

  /** 基础止损条件已达到。 */
  BASIC_STOP_TRIGGERED,

  /** 移动止损保护线已命中。 */
  TRAILING_STOP_TRIGGERED,

  /** 移动止损极值已向有利方向推进。 */
  TRAILING_REFERENCE_UPDATED,

  /** OCO 同组另一条腿已触发。 */
  OCO_SIBLING_TRIGGERED,

  /** OCO 同组另一条腿已撤销。 */
  OCO_SIBLING_CANCELLED,

  /** OCO 同组另一条腿已到期。 */
  OCO_SIBLING_EXPIRED,

  /** OCO 同组另一条腿已完成或部分完成后撤销余量。 */
  OCO_SIBLING_FILLED,

  /** 明确游戏时间发生回退。 */
  TIME_REGRESSION,

  /** 调度观测序列发生回退。 */
  OBSERVATION_REGRESSION,

  /** 同一观测序列对应不同载荷。 */
  OBSERVATION_CONFLICT,

  /** 观测账户或标的没有对应订单流。 */
  SCHEDULER_STREAM_MISMATCH,

  /** 同一交易日执行了不同日切命令。 */
  DAY_BOUNDARY_CONFLICT,

  /** 标的在执行前被暂停。 */
  INSTRUMENT_SUSPENDED,

  /** 标的进入退市流程，活跃订单已被取消。 */
  INSTRUMENT_DELISTED,

  /** 请求的数量已全部成交。 */
  COMPLETED,

  /** PARTIAL_CANCEL 取消了未成交的剩余部分。 */
  PARTIAL_CANCEL,

  /** 成交提案或预占经济校验在发布前失败。 */
  FILL_REJECTED,

  /** 账本发布失败，成交未能变为可见。 */
  LEDGER_REJECTED,

  /** 先前已提交的成交被重放，未产生第二次变更。 */
  FILL_REPLAYED,

  /** 跨所有者发布无法被证明已完成。 */
  RECOVERY_REQUIRED,

  /** 可用保证金不足以建立新的保证金订单。 */
  INSUFFICIENT_MARGIN,

  /** 账户仍有未清偿欠款或费用应付，需先清偿后才能继续交易。 */
  ACCOUNT_INDEBTED
}
