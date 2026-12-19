// 钱包 saga 的持久化生命周期状态机，状态推进只能由 saga 服务实现的转换规则执行。
// 不变量：isTerminal
// 判定的终态（COMPLETED、PARTIALLY_APPLIED、FAILED_NO_SIDE_EFFECT、RECOVERY_REQUIRED）绝不允许再发起任何钱包调用。
// blocksAccount 将全部未完成状态与 RECOVERY_REQUIRED 一并视为账户级写锁，阻止同一账户启动新的钱包 saga。
// 失败语义：RECOVERY_REQUIRED 对自身 intent 是终态，但作为账户锁保持生效，直到显式的外部恢复将其解除。

package org.sectorbourse.contracts.wallet;

/**
 * 单个钱包 saga 的持久化生命周期状态。
 *
 * <p>只有由 saga 服务实现的转换规则才能推进一个 intent。终态 绝不允许再发起任何钱包调用。
 */
public enum SagaState {
  /** Intent 已持久化，但尚无任何钱包副作用被持久化确认。 */
  PREPARED,

  /** 提现账本借记已提交，但外部钱包尚未入账。 */
  WITHDRAWAL_DEBITED,

  /** 确切的钱包资金变动已被观察并持久化记录。 */
  WALLET_APPLIED,

  /** 独立的外部到现金的充值事务已提交。 */
  DEPOSIT_COMMITTED,

  /** 独立的现金到外部的提现事务已提交。 */
  WITHDRAWAL_COMMITTED,

  /** 每一笔所需的显式负债偿还事务均已提交。 */
  REPAYMENT_COMMITTED,

  /** 请求的钱包金额已全额生效，且所有必需步骤均已完成。 */
  COMPLETED,

  /** 钱包实际生效金额少于显式命令金额；不允许任何自动后续操作。 */
  PARTIALLY_APPLIED,

  /** 不存在任何钱包副作用，且该 intent 已关闭。 */
  FAILED_NO_SIDE_EFFECT,

  /** 快照证据无法证明可以安全继续；该 intent 已被写锁定。 */
  RECOVERY_REQUIRED;

  /**
   * 测试此状态是否针对后续钱包调用关闭该 saga。
   *
   * @return 对于成功、部分、失败或锁定的终态返回 {@code true}
   */
  public boolean isTerminal() {
    return this == COMPLETED
        || this == PARTIALLY_APPLIED
        || this == FAILED_NO_SIDE_EFFECT
        || this == RECOVERY_REQUIRED;
  }

  /**
   * 测试此状态是否阻止针对同一账户启动另一个钱包 saga。
   *
   * <p>{@link #RECOVERY_REQUIRED} 对其自身的 intent 是终态，但有意保持为 账户级写锁，直到显式的外部恢复将其解除。
   *
   * @return 对于 pending、部分提交或恢复锁定状态返回 {@code true}
   */
  public boolean blocksAccount() {
    return this == PREPARED
        || this == WITHDRAWAL_DEBITED
        || this == WALLET_APPLIED
        || this == DEPOSIT_COMMITTED
        || this == WITHDRAWAL_COMMITTED
        || this == REPAYMENT_COMMITTED
        || this == RECOVERY_REQUIRED;
  }
}
