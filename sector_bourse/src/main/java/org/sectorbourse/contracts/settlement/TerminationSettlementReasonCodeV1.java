// 纯现金终止结算批次的稳定失败/递延原因码枚举，共 22 个值。
// 覆盖围栏失效、代次过期、生命周期与哈希不匹配、计划/报价/头寸/现金证据闭包失败、预算不足、溢出、幂等冲突及账本拒绝。
// RECOVERY_REQUIRED 表示所有者可能已变更且无法证明完整回滚，需人工恢复。

package org.sectorbourse.contracts.settlement;

/** 单个 NPC 长仓纯现金终止批次的稳定原因。 */
public enum TerminationSettlementReasonCodeV1 {
  /** 命令、预算或代次围栏无效。 */
  INVALID_COMMAND,

  /** 预期的保存代次已过期。 */
  STALE_GENERATION,

  /** NPC 公司生命周期状态不可用。 */
  COMPANY_UNAVAILABLE,

  /** 公司不处于所需的退市审查生命周期。 */
  ILLEGAL_LIFECYCLE,

  /** 观测到的公司状态哈希与命令围栏不一致。 */
  COMPANY_STATE_MISMATCH,

  /** 终止事件不可用。 */
  TERMINATION_EVENT_UNAVAILABLE,

  /** 终止事件未对命令和计划形成闭包。 */
  TERMINATION_EVENT_MISMATCH,

  /** 执行计划不可用。 */
  PLAN_UNAVAILABLE,

  /** 执行计划未签发，或不再对其价格记录形成闭包。 */
  PLAN_NOT_ISSUED,

  /** 绑定的价格记录不可用或未经认证。 */
  PRICE_RECORD_MISMATCH,

  /** 公共已提交市场时钟已过期或未绑定该标的。 */
  STALE_MARKET_CLOCK,

  /** 已提交的流动性报价未对计划、记录或市场证据形成闭包。 */
  TERMINATION_QUOTE_MISMATCH,

  /** 已提交的流动性报价被延迟、已过期或代次过期。 */
  STALE_TERMINATION_QUOTE,

  /** 命令结算日与已提交时钟或报价不匹配。 */
  SETTLEMENT_DAY_MISMATCH,

  /** 被终止标的上仍存在至少一个活跃订单。 */
  ACTIVE_ORDERS,

  /** 该标的不存在已提交的正长仓头寸。 */
  NO_POSITION,

  /** 头寸批次版本或载荷证据未形成闭包。 */
  POSITION_EVIDENCE_MISMATCH,

  /** 已提交的现金账户证据未形成闭包。 */
  CASH_EVIDENCE_MISMATCH,

  /** 执行队列未对已提交批次和计划形成闭包。 */
  QUEUE_MISMATCH,

  /** 当前正现金预算无法结算一个完整单位。 */
  NO_LIQUIDITY,

  /** 某项经检查的数量、金额、比率或哈希计算发生溢出。 */
  OVERFLOW,

  /** 同一幂等标识被复用于不同的命令载荷。 */
  IDEMPOTENCY_CONFLICT,

  /** 原子账本所有者拒绝了完整批次。 */
  LEDGER_REJECTED,

  /** 至少一个所有者可能已变更，且无法证明完整回滚。 */
  RECOVERY_REQUIRED
}
