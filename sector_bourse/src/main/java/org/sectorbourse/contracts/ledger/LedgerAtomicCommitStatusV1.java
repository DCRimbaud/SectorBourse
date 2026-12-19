// 原子账本提交的四种稳定结果：已提交、载荷完全相同的幂等重放、
// 已完全回滚的拒绝，以及无法证明回滚完成、需要恢复的状态。

package org.sectorbourse.contracts.ledger;

/** 一次不可分割的账本与所有者发布回调的稳定结果。 */
public enum LedgerAtomicCommitStatusV1 {
  /** 每个事务和回调持有的引用都恰好发布了一次。 */
  COMMITTED,

  /** 每个请求的事务都已提交，且载荷完全相同。 */
  REPLAYED,

  /** 校验或回调发布失败，所有可观察状态均已恢复。 */
  REJECTED,

  /** 至少一个所有者可能已变更，且无法证明已完成回滚。 */
  RECOVERY_REQUIRED
}
