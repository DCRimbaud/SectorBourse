/*
 * 职责：用于钱包转账和独立还款的确定性交易构建器。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 */
package org.sectorbourse.modules.accounting.wallet;

import java.util.Arrays;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletIntent;

/** 用于钱包转账和独立还款的确定性交易构建器。 */
final class WalletSagaTransactions {
  /** 创建无状态事务助手。 */
  private WalletSagaTransactions() {}

  static LedgerTransaction deposit(WalletIntent intent, Money amount) {
    // 第 1A 阶段现金子账户属于正常借方，因此存款必须借方 CASH_FREE 并贷方
    // 外部交易对手。在发布任何状态之前，颠倒这些线条将被拒绝。
    return transaction(
        intent.depositTransactionId(),
        "wallet-deposit/" + intent.walletIntentId(),
        intent,
        LedgerTransactionKind.DEPOSIT,
        LedgerPosting.debit(AccountCode.CASH_FREE, amount),
        LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount));
  }

  static LedgerTransaction withdrawal(WalletIntent intent, Money amount) {
    return transaction(
        intent.depositTransactionId(),
        "wallet-withdrawal/" + intent.walletIntentId(),
        intent,
        LedgerTransactionKind.WITHDRAWAL,
        LedgerPosting.debit(AccountCode.EXTERNAL_FLEET, amount),
        LedgerPosting.credit(AccountCode.CASH_FREE, amount));
  }

  static LedgerTransaction debtRepayment(WalletIntent intent, Money amount) {
    String repaymentIntentId =
        intent
            .repaymentIntentId()
            .orElseThrow(() -> new IllegalStateException("Repayment intent identity is missing"));
    return transaction(
        intent.repaymentTransactionId(),
        "debt-repayment/" + repaymentIntentId + "/" + intent.depositTransactionId(),
        intent,
        LedgerTransactionKind.DEBT_REPAYMENT,
        LedgerPosting.debit(AccountCode.DEBT, amount),
        LedgerPosting.credit(AccountCode.CASH_FREE, amount));
  }

  static LedgerTransaction loanRepayment(WalletIntent intent, Money amount) {
    String repaymentIntentId =
        intent
            .repaymentIntentId()
            .orElseThrow(() -> new IllegalStateException("Repayment intent identity is missing"));
    return transaction(
        intent.loanRepaymentTransactionId(),
        "loan-repayment/" + repaymentIntentId + "/" + intent.repaymentTransactionId(),
        intent,
        LedgerTransactionKind.LOAN_REPAYMENT,
        LedgerPosting.debit(AccountCode.MARGIN_LOAN, amount),
        LedgerPosting.credit(AccountCode.CASH_FREE, amount));
  }

  private static LedgerTransaction transaction(
      String transactionId,
      String idempotencyKey,
      WalletIntent intent,
      LedgerTransactionKind kind,
      LedgerPosting debit,
      LedgerPosting credit) {
    return new LedgerTransaction(
        transactionId,
        intent.accountId(),
        idempotencyKey,
        intent.ledgerTick(),
        kind,
        LedgerStatus.COMMITTED,
        intent.actionId(),
        null,
        Arrays.asList(debit, credit));
  }
}
