// 钱包 Saga 日志：按意图身份追加完整生命周期证据。
// 日志哈希绑定有序意图和终态；已提交日志不得覆盖，恢复读取必须保持原顺序。
package org.sectorbourse.contracts.wallet;

import java.util.List;
import java.util.Optional;

/**
 * 用于不可变钱包 saga 意图的持久化追加-替换日志。
 *
 * <p>每次保存都会原子性地用相同 {@code walletIntentId} 替换已存储的意图。一次保存 如果抛出异常，必须保持之前的持久化值完好无损。实现可以将此契约 映射到
 * generation 日志适配器上，但不得将钱包状态存储到第二个账本中。
 */
public interface WalletSagaJournal {
  /**
   * 查找单个钱包意图的最新持久化值。
   *
   * @param walletIntentId 稳定的钱包 saga 标识
   * @return 存在时的持久化意图
   * @throws WalletSagaPortException 如果日志无法被可靠读取
   */
  Optional<WalletIntent> find(String walletIntentId) throws WalletSagaPortException;

  /**
   * 原子性地保存或替换单个不可变钱包意图。
   *
   * @param intent 要持久化的意图
   * @throws WalletSagaPortException 如果新值无法被持久化
   */
  void save(WalletIntent intent) throws WalletSagaPortException;

  /**
   * 按明确业务域范围保存意图；未提供范围时等价于完整账户与 journal 保存。
   *
   * @param intent 要持久化的意图
   * @param scope 本次持久化范围
   * @throws WalletSagaPortException 如果新值无法被持久化
   */
  default void save(WalletIntent intent, WalletPersistenceScopeV1 scope)
      throws WalletSagaPortException {
    save(intent);
  }

  /**
   * 保存可从持久 PREPARED 证据重建的成功终态，不要求额外生成 checkpoint。
   *
   * <p>实现必须只在外部钱包和账本动作均具备幂等证据时使用。默认实现为兼容旧日志执行普通保存。
   *
   * @param intent COMPLETED 或 PARTIALLY_APPLIED 终态
   * @throws WalletSagaPortException 如果日志无法更新
   */
  default void saveTerminalRecoverable(WalletIntent intent) throws WalletSagaPortException {
    save(intent);
  }

  /**
   * 按稳定的钱包意图顺序返回所有持久化意图。
   *
   * @return 不可变意图列表
   * @throws WalletSagaPortException 如果日志无法被可靠读取
   */
  List<WalletIntent> findAll() throws WalletSagaPortException;
}
