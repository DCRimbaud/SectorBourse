// 钱包 Saga 持久化端口：在钱包和账本副作用前保存意图日志。
// 写入必须可验证且幂等；失败或结果不明不得授权后续外部动作。
package org.sectorbourse.contracts.wallet;

/**
 * 单个完整钱包-saga 日志快照及其持久化范围的边界。
 *
 * <p>成功返回即承诺所提供的快照已被一个已确认的代次覆盖。 任何异常都意味着调用方不得执行下一个钱包或账本副作用。
 */
public interface WalletSagaJournalDurabilityPort {
  /**
   * 持久化一个完整的钱包日志快照。
   *
   * @param snapshot 不可变的钱包日志快照
   * @param scope 本次快照需要更新的业务域范围
   * @throws WalletSagaPortException 如果该代次无法被确认
   */
  void checkpoint(WalletSagaJournalSnapshotV1 snapshot, WalletPersistenceScopeV1 scope)
      throws WalletSagaPortException;
}
