// 稳定的机器可读账本失败代码枚举，与区域设置无关。
// 覆盖事务校验（状态、ID/幂等键冲突、时间倒退、借贷不平衡、重复分录）、
// 现金控制与审计围栏违规、负现金子账户、定点溢出，以及暂存代次/版本不匹配、
// 过期、丢弃、原子发布失败与重入等暂存与发布阶段错误。
// 面向用户文本须由展示层解析，禁止将本地化消息持久化到账本结果。

package org.sectorbourse.contracts.ledger;

/**
 * 稳定的机器可读账本失败代码。
 *
 * <p>代码与区域设置无关，可安全用于诊断、恢复决策和测试。面向用户的 文本必须由展示层解析，而不是将本地化消息持久化到 账本结果中。
 */
public enum LedgerErrorCode {
  /** 未提供事务。 */
  NULL_TRANSACTION,

  /** 只有已提交的事务才能进入 Stage 1A 账本。 */
  INVALID_TRANSACTION_STATUS,

  /** 相同的事务标识已对应不同的载荷。 */
  TRANSACTION_ID_CONFLICT,

  /** 相同的幂等键已对应不同的事务。 */
  IDEMPOTENCY_KEY_CONFLICT,

  /** 新事务会使模拟时间倒退。 */
  NON_MONOTONIC_TICK,

  /** 事务的借方与贷方总额不相等。 */
  UNBALANCED_TRANSACTION,

  /** 事务包含完全重复的记账分录。 */
  DUPLICATE_POSTING,

  /** 某个记账金额、借贷方向、数量或可选字段无效。 */
  INVALID_POSTING,

  /** {@code CASH_CONTROL} 作为具体的账本行出现。 */
  CASH_CONTROL_POSTING_FORBIDDEN,

  /** 终止标识元数据不完整或不一致。 */
  INVALID_AUDIT_FENCE,

  /** 现金子账户将变为负数。 */
  NEGATIVE_CASH_SUBACCOUNT,

  /** 聚合记账分录将超出支持的定点精度范围。 */
  ACCOUNTING_OVERFLOW,

  /** 暂存请求针对的保存代次与当前围栏不同。 */
  STAGING_GENERATION_MISMATCH,

  /** 暂存请求针对的已提交账户分区版本不同。 */
  STAGING_VERSION_MISMATCH,

  /** 已准备的候选在其最终发布之前已过期。 */
  STAGING_STALE,

  /** 已准备的候选在提交之前被丢弃。 */
  STAGING_DISCARDED,

  /** 原子发布回调在任何所有者被提交之前失败。 */
  ATOMIC_PUBLICATION_REJECTED,

  /** 原子发布无法证明每个所有者都已被恢复。 */
  ATOMIC_RECOVERY_REQUIRED,

  /** 在其自身的原子发布回调内部尝试了账本变更。 */
  ATOMIC_REENTRANT_OPERATION,

  /** 提供了 null 的暂存令牌。 */
  NULL_STAGING_TOKEN,

  /** 实现不认识该暂存令牌。 */
  UNKNOWN_STAGING_TOKEN
}
