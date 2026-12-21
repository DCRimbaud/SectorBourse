// 由外部磁盘证据推导出的下次加载裁决枚举。
// ADOPT 采纳已验证候选；REPLAY 保留旧根并要求幂等重放；DISCARD 保留旧根并丢弃候选；RECOVERY_REQUIRED 表示证据不安全、业务写入冻结。

package org.sectorbourse.contracts.save;

/** 由外部磁盘证据推导出的下次加载决策。 */
public enum SaveAdjudicationDecisionV1 {
  /** 采用已完全验证的候选作为当前状态。 */
  ADOPT,

  /** 保留完整的旧根，并要求从该持久化基线进行幂等重放。 */
  REPLAY,

  /** 保留完整的旧根，并丢弃未确认的候选且不进行重放。 */
  DISCARD,

  /** 证据或回滚不安全，业务写入必须保持冻结。 */
  RECOVERY_REQUIRED
}
