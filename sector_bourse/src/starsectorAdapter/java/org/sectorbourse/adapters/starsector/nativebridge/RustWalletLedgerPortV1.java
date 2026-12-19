/*
 * 职责：把钱包 saga 的窄账本端口适配到 Rust 权威现金账本。
 * 输入输出：canonical LedgerTransaction / 账户查询输入；Rust ledger commit 结果与现金余额输出。
 * 不变量：提交身份、tick、余额和 canonical 交易载荷都由 Rust 账本重新校验；Java 不维护第二账本。
 * 线程与生命周期：所有方法只在 Rust live handle owner 线程调用。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import org.sectorbourse.adapters.persistence.memory.RuntimeLedgerSnapshotCodec;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.wallet.WalletLedgerPort;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;

/** Rust live handle 的生产钱包账本端口。 */
public final class RustWalletLedgerPortV1 implements WalletLedgerPort {
  private final RustAuthoritativeCashSessionV1 cashSession;

  /**
   * 创建一个只访问指定 Rust 账户的窄端口。
   *
   * @param cashSession 同 owner 线程的 Rust 现金会话
   */
  public RustWalletLedgerPortV1(RustAuthoritativeCashSessionV1 cashSession) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
  }

  @Override
  public LedgerCommitResult commit(LedgerTransaction transaction) throws WalletSagaPortException {
    Objects.requireNonNull(transaction, "transaction");
    try {
      LiveRuntimeClientV1.LedgerCommitResultV1 result =
          cashSession.commitLedgerTransaction(
              RuntimeLedgerSnapshotCodec.encodeTransaction(transaction));
      if (result.status() == LiveRuntimeClientV1.MutationStatusV1.APPLIED) {
        return LedgerCommitResult.committed(transaction);
      }
      if (result.status() == LiveRuntimeClientV1.MutationStatusV1.REPLAYED) {
        return LedgerCommitResult.replayed(transaction);
      }
      throw new WalletSagaPortException("Rust ledger returned an unsupported commit status");
    } catch (LiveRuntimeClientException failure) {
      throw new WalletSagaPortException(
          "Rust ledger commit failed: " + failure.diagnosticCode(), failure);
    } catch (RuntimeException failure) {
      throw new WalletSagaPortException("Rust ledger commit failed closed", failure);
    }
  }

  @Override
  public Money netDebit(String accountId, AccountCode accountCode) throws WalletSagaPortException {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(accountCode, "accountCode");
    try {
      CashTradingAccountReadViewV1 account = cashSession.readAccount(accountId);
      switch (accountCode) {
        case CASH_FREE:
          return account.cashFree();
        case CASH_RESERVED_ORDER:
          return account.orderReserved();
        case CASH_RESTRICTED_SHORT:
          return account.cashRestrictedShort();
        case CASH_SETTLEMENT_HOLDBACK:
          return account.cashSettlementHoldback();
        case CASH_PAYABLE_RESERVE:
          return account.cashPayableReserve();
        default:
          throw new WalletSagaPortException(
              "Rust wallet port does not expose account code: " + accountCode.name());
      }
    } catch (LiveRuntimeClientException failure) {
      throw new WalletSagaPortException(
          "Rust wallet balance read failed: " + failure.diagnosticCode(), failure);
    } catch (RuntimeException failure) {
      throw new WalletSagaPortException("Rust wallet balance read failed closed", failure);
    }
  }

  @Override
  public boolean hasCommittedTransaction(String accountId, String transactionId)
      throws WalletSagaPortException {
    try {
      return cashSession.hasCommittedTransaction(accountId, transactionId);
    } catch (LiveRuntimeClientException failure) {
      throw new WalletSagaPortException(
          "Rust wallet transaction lookup failed: " + failure.diagnosticCode(), failure);
    } catch (RuntimeException failure) {
      throw new WalletSagaPortException("Rust wallet transaction lookup failed closed", failure);
    }
  }
}
