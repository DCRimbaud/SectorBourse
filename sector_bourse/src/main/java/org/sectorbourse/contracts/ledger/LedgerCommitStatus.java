// 账本单次提交的三种稳定结果类别：新提交、幂等重放、拒绝。
// 幂等重放返回原始事务且不改变余额；拒绝时账本状态保持不变。

package org.sectorbourse.contracts.ledger;

/**
 * 单次账本提交的稳定结果类别。
 *
 * <p>重放成功，返回原始事务且不改变余额。
 */
public enum LedgerCommitStatus {
  /** 新事务已原子性地追加。 */
  COMMITTED,

  /** 已存在完全相同的事务，直接返回且未做任何变更。 */
  IDEMPOTENT_REPLAY,

  /** 提交被拒绝，账本状态未发生任何变化。 */
  REJECTED
}
