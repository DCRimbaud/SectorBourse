/*
 * 职责：用于分类账合约和重放测试的共享不可变交易构建器。
 * 边界：Fixture 不进入生产 JAR，提供确定性输入且不得泄漏共享可变状态。
 */
package org.sectorbourse.modules.accounting;

import java.util.Arrays;
import java.util.List;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;

/** 用于分类账合约和重放测试的共享不可变交易构建器。 */
final class LedgerTestFixtures {
  /** 单账户分类账测试使用的默认固定账户。 */
  static final String ACCOUNT_ID = "account-stage1";

  /** 创建无状态夹具助手。 */
  private LedgerTestFixtures() {}

  static LedgerTransaction transaction(
      String transactionId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerPosting... postings) {
    return transaction(transactionId, idempotencyKey, tick, kind, Arrays.asList(postings));
  }

  static LedgerTransaction transaction(
      String transactionId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      List<LedgerPosting> postings) {
    return transaction(
        ACCOUNT_ID, transactionId, idempotencyKey, tick, kind, LedgerStatus.COMMITTED, postings);
  }

  static LedgerTransaction transaction(
      String accountId,
      String transactionId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerStatus status,
      List<LedgerPosting> postings) {
    return new LedgerTransaction(
        transactionId, accountId, idempotencyKey, tick, kind, status, null, null, postings);
  }

  static LedgerTransaction transaction(
      String transactionId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerStatus status,
      List<LedgerPosting> postings) {
    return transaction(ACCOUNT_ID, transactionId, idempotencyKey, tick, kind, status, postings);
  }

  static LedgerTransaction cashFunding(String transactionId, long tick, Money amount) {
    return cashFunding(ACCOUNT_ID, transactionId, tick, amount);
  }

  static LedgerTransaction cashFunding(
      String accountId, String transactionId, long tick, Money amount) {
    return transactionForAccount(
        accountId,
        transactionId,
        "idem/" + transactionId,
        tick,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerPosting.debit(AccountCode.CASH_FREE, amount),
        LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount));
  }

  static LedgerTransaction transactionForAccount(
      String accountId,
      String transactionId,
      String idempotencyKey,
      long tick,
      LedgerTransactionKind kind,
      LedgerPosting... postings) {
    return transaction(
        accountId,
        transactionId,
        idempotencyKey,
        tick,
        kind,
        LedgerStatus.COMMITTED,
        Arrays.asList(postings));
  }

  static LedgerTransaction cashReclassification(
      String transactionId,
      long tick,
      AccountCode debitAccount,
      AccountCode creditAccount,
      Money amount) {
    return transaction(
        transactionId,
        "idem/" + transactionId,
        tick,
        LedgerTransactionKind.CASH_RECLASSIFICATION,
        LedgerPosting.debit(debitAccount, amount),
        LedgerPosting.credit(creditAccount, amount));
  }

  static List<LedgerPosting> postings(LedgerPosting... postings) {
    return Arrays.asList(postings);
  }

  static Money debitTotal(LedgerTransaction transaction) {
    Money total = Money.zero();
    for (LedgerPosting posting : transaction.postings()) {
      total = total.plus(posting.debit());
    }
    return total;
  }

  static Money creditTotal(LedgerTransaction transaction) {
    Money total = Money.zero();
    for (LedgerPosting posting : transaction.postings()) {
      total = total.plus(posting.credit());
    }
    return total;
  }
}
