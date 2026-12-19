// 定义钱包意图恢复分类的六种确定性判定结果。
// 恢复流程依据当前快照与冻结的前值、后置边界的匹配情况选择分支；RECOVERY_BLOCKED 表示快照与任一边界均不匹配且不存在安全的自动操作。

package org.sectorbourse.contracts.wallet;

/** 针对持久化钱包意图的确定性恢复分类。 */
public enum RecoveryDecision {
  /** 当前钱包快照与冻结的应用前值完全匹配。 */
  NOT_APPLIED,

  /** 当前钱包快照与冻结的预期后置值完全匹配。 */
  FINALIZE_WITHOUT_WALLET_CALL,

  /** 当前快照与任一边界均不匹配，且不存在安全的自动操作。 */
  RECOVERY_BLOCKED,

  /** 持久化钱包证据已存在，仅需完成剩余的账本延续操作。 */
  PENDING_LEDGER_CONTINUATION,

  /** 持久化提现账本借记已存在，仅外部钱包贷记处于待处理状态。 */
  PENDING_WALLET_CONTINUATION,

  /** 该意图处于关闭状态，无需任何自动钱包或账本延续操作。 */
  ALREADY_FINALIZED;
}
