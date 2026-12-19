/*
 * 职责：由现有 Stage 1A 内存账本服务支持的钱包账本端口。 适配器将每个提交和幂等性决策委托给 。 它拒绝另一个帐户拥有的交易，将读取范围限制到其绑定帐户，从不缓存 平衡，并且永远不会暴露第二个可写账本。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletLedgerPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;

/**
 * 由现有 Stage 1A 内存账本服务支持的钱包账本端口。
 *
 * <p>适配器将每个提交和幂等性决策委托给 {@link InMemoryLedgerService}。 它拒绝另一个帐户拥有的交易，将读取范围限制到其绑定帐户，从不缓存
 * 平衡，并且永远不会暴露第二个可写账本。
 */
public final class InMemoryLedgerWalletPort implements WalletLedgerPort {
  /** 适配器使用的单一权威离线分类帐。 */
  private final InMemoryLedgerService ledger;

  /** 仅此离线分类帐适配器可能公开的帐户。 */
  private final String supportedAccountId;

  /**
   * 创建一个绑定到一个显式帐户的钱包分类帐适配器。
   *
   * @param ledger 权威离线账本 适配器可读写的 @param supportedAccountId 帐户
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果账户身份为空
   */
  public InMemoryLedgerWalletPort(InMemoryLedgerService ledger, String supportedAccountId) {
    this.ledger = Objects.requireNonNull(ledger, "ledger");
    this.supportedAccountId = Objects.requireNonNull(supportedAccountId, "supportedAccountId");
    if (supportedAccountId.isEmpty()) {
      throw new IllegalArgumentException("supportedAccountId must not be empty");
    }
  }

  /**
   * 将一项账户范围的交易委托给权威的主分类账。
   *
   * @param transaction 候选人提交的交易
   * @return 提交、重播或拒绝账本结果
   * @throws WalletSagaPortException 如果交易属于另一个账户或主账户 ledger 引发意外失败
   */
  @Override
  public LedgerCommitResult commit(LedgerTransaction transaction) throws WalletSagaPortException {
    Objects.requireNonNull(transaction, "transaction");
    if (!supportedAccountId.equals(transaction.accountId())) {
      throw new WalletSagaPortException(
          "Wallet ledger adapter cannot commit for account " + transaction.accountId());
    }
    try {
      return ledger.commit(transaction);
    } catch (RuntimeException exception) {
      throw new WalletSagaPortException("Main ledger commit failed unexpectedly", exception);
    }
  }

  /**
   * 从权威主分类账中读取借方-贷方余额。 saga 使用的 @param accountId 帐户上下文
   *
   * @param accountCode 帐户读取
   * @return 签署的借方减去贷方余额
   * @throws WalletSagaPortException 如果账户未绑定此适配器或余额 无法读取
   */
  @Override
  public Money netDebit(String accountId, AccountCode accountCode) throws WalletSagaPortException {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(accountCode, "accountCode");
    if (!supportedAccountId.equals(accountId)) {
      throw new WalletSagaPortException(
          "Wallet ledger adapter is bound to a different account: " + supportedAccountId);
    }
    try {
      return ledger.accountProjection(supportedAccountId).balanceOf(accountCode).netDebit();
    } catch (RuntimeException exception) {
      throw new WalletSagaPortException("Main ledger balance read failed unexpectedly", exception);
    }
  }

  /**
   * 读取一项账户范围的账本交易是否已存在。 saga 使用的 @param accountId 帐户上下文
   *
   * @param transactionId 稳定的交易身份
   * @return 是否提交了确切的事务
   * @throws WalletSagaPortException 如果账户未绑定或无法读取证据
   */
  @Override
  public boolean hasCommittedTransaction(String accountId, String transactionId)
      throws WalletSagaPortException {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(transactionId, "transactionId");
    if (!supportedAccountId.equals(accountId)) {
      throw new WalletSagaPortException(
          "Wallet ledger adapter is bound to a different account: " + supportedAccountId);
    }
    try {
      return ledger.findCommittedTransaction(supportedAccountId, transactionId).isPresent();
    } catch (RuntimeException exception) {
      throw new WalletSagaPortException("Main ledger transaction lookup failed", exception);
    }
  }
}
