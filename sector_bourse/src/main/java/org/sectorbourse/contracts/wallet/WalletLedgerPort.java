// 钱包 saga 编排访问唯一主账本的窄端口，只提供提交、读余额与幂等查询三种能力。
// 不变量：不暴露钱包变更与余额设置器；commit 依赖主账本幂等规则，同一事务重放返回重放结果。
// 失败语义：账本无法给出可靠结果时抛出 WalletSagaPortException，调用方不得猜测提交状态。

package org.sectorbourse.contracts.wallet;

import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 从钱包 saga 编排到唯一主账本的窄端口。
 *
 * <p>该端口刻意不暴露任何钱包变更操作，也不提供账户余额设置器。生产 装配可以适配现有账本服务，而无需创建另一个账本实现。
 */
public interface WalletLedgerPort {
  /**
   * 通过主账本幂等规则提交一笔已提交的账本事务。
   *
   * @param transaction 候选已提交事务
   * @return 已提交、重放或被拒绝的结果
   * @throws WalletSagaPortException 如果主账本无法返回可靠结果
   */
  LedgerCommitResult commit(LedgerTransaction transaction) throws WalletSagaPortException;

  /**
   * 从主账本读取一个带符号的借方减贷方余额。
   *
   * @param accountId 适配器使用的账户上下文
   * @param accountCode 要读取的账户
   * @return 带符号的借方减贷方余额
   * @throws WalletSagaPortException 如果余额无法可靠读取
   */
  Money netDebit(String accountId, AccountCode accountCode) throws WalletSagaPortException;

  /**
   * 测试某个确定性事务标识是否已经提交或重放。
   *
   * @param accountId 适配器使用的账户上下文
   * @param transactionId 稳定的事务标识
   * @return 主账本是否包含该确切的已提交事务
   * @throws WalletSagaPortException 如果已提交证据无法可靠读取
   */
  boolean hasCommittedTransaction(String accountId, String transactionId)
      throws WalletSagaPortException;
}
