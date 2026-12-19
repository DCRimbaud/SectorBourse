// 钱包 Saga 单次执行尝试的稳定结果分类，覆盖成功、部分应用、无还款义务、资金不足等业务终态。
// 同时枚举适配器失败语义：无副作用失败、PREPARED 保存失败、钱包调用不确定、观察与日志失败、账本重试与拒绝。
// 还包含恢复与冲突分类：需要快照对账、账户 Saga 占用、账户不匹配、意图标识冲突。
// 不变量：分类必须能唯一确定恢复策略，不确定的外部副作用不得映射为确定性拒绝。

package org.sectorbourse.contracts.wallet;

/** 单次钱包 saga 执行尝试的稳定结果分类。 */
public enum WalletSagaOutcome {
  /** 已按请求的全部金额完成存款、取款或显式还款。 */
  COMPLETED,

  /** 由于可用资金或优先义务，钱包实际执行的金额少于命令请求的金额。 */
  PARTIALLY_APPLIED,

  /** 所有请求的负债已为零，无需任何钱包变动。 */
  NOTHING_TO_REPAY,

  /** 强制性义务消耗了全部潜在的自愿还款现金。 */
  DEFERRED_BY_PRIORITY_OBLIGATION,

  /** 在强制性义务保护之后，没有可用的自由交换现金。 */
  INSUFFICIENT_WITHDRAWABLE_CASH,

  /** 钱包调用失败，且直接观察证明钱包未发生变动。 */
  FAILED_NO_SIDE_EFFECT,

  /** PREPARED 无法持久化，因此未尝试任何钱包调用。 */
  PREPARED_SAVE_FAILED,

  /** 钱包调用结果不确定，需要在重载时进行快照对账。 */
  WALLET_CALL_FAILED,

  /** 必需的观察失败，且未提交任何账本事务。 */
  OBSERVATION_FAILED,

  /** 无法保存持久的钱包观察结果，因此账本工作必须停止。 */
  OBSERVED_SAVE_FAILED,

  /** 日志操作在 PREPARED 保存边界之外失败。 */
  JOURNAL_FAILURE,

  /** 使用相同的确定性事务标识重试账本进度是安全的。 */
  LEDGER_RETRY_REQUIRED,

  /** 快照证据无法证明可以安全继续。 */
  RECOVERY_REQUIRED,

  /** 在钱包已发生变动之后，账本确定性地拒绝了某个事务。 */
  LEDGER_REJECTED,

  /** 另一个非终态的钱包 saga 占用同一账户。 */
  ACCOUNT_SAGA_PENDING,

  /** 该命令或存储的意图不属于服务绑定的账户。 */
  ACCOUNT_MISMATCH,

  /** 复用的钱包意图标识与原始命令不匹配。 */
  INTENT_CONFLICT
}
