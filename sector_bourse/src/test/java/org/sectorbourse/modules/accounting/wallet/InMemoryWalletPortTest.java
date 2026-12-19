/*
 * 职责：Action-id 幂等性和本地钱包拒绝测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** Action-id 幂等性和本地钱包拒绝测试。 */
class InMemoryWalletPortTest {
  @Test
  void sameActionAndDeltaDebitOnlyOnce() throws Exception {
    Map<String, Money> balances = new HashMap<String, Money>();
    balances.put(ACCOUNT_ID, credits(100L));
    InMemoryWalletPort wallet = new InMemoryWalletPort(balances);

    wallet.applyExact(ACCOUNT_ID, credits(20L).negated(), "action-1");
    wallet.applyExact(ACCOUNT_ID, credits(20L).negated(), "action-1");

    assertEquals(credits(80L), wallet.observe(ACCOUNT_ID).balance());
  }

  @Test
  void conflictingActionReuseAndInsufficientFundsAreRejected() {
    Map<String, Money> balances = new HashMap<String, Money>();
    balances.put(ACCOUNT_ID, credits(10L));
    InMemoryWalletPort wallet = new InMemoryWalletPort(balances);

    assertThrows(
        WalletSagaPortException.class,
        () -> wallet.applyExact(ACCOUNT_ID, credits(20L).negated(), "unaffordable"));
    try {
      wallet.applyExact(ACCOUNT_ID, credits(5L).negated(), "action-1");
    } catch (WalletSagaPortException exception) {
      throw new AssertionError(exception);
    }
    assertThrows(
        WalletSagaPortException.class,
        () -> wallet.applyExact(ACCOUNT_ID, credits(6L).negated(), "action-1"));
  }

  @Test
  void ledgerWalletAdapterRejectsDifferentAccount() {
    InMemoryLedgerWalletPort ledgerPort =
        new InMemoryLedgerWalletPort(
            new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE), ACCOUNT_ID);

    assertThrows(
        WalletSagaPortException.class,
        () -> ledgerPort.netDebit("other-account", AccountCode.CASH_FREE));
  }

  @Test
  void boundAdaptersKeepSharedLedgerAccountsIsolatedAndRejectCrossAccountCommit() throws Exception {
    String accountA = "account-a";
    String accountB = "account-b";
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryLedgerWalletPort ledgerA = new InMemoryLedgerWalletPort(ledger, accountA);
    InMemoryLedgerWalletPort ledgerB = new InMemoryLedgerWalletPort(ledger, accountB);

    LedgerTransaction fundingA = funding(accountA, "funding-a", 1L, 10L);
    LedgerTransaction fundingB = funding(accountB, "funding-b", 1L, 20L);
    assertEquals(LedgerCommitResult.committed(fundingA), ledgerA.commit(fundingA));
    assertEquals(credits(10L), ledgerA.netDebit(accountA, AccountCode.CASH_FREE));
    assertEquals(Money.zero(), ledgerB.netDebit(accountB, AccountCode.CASH_FREE));

    assertEquals(LedgerCommitResult.committed(fundingB), ledgerB.commit(fundingB));
    assertEquals(credits(10L), ledgerA.netDebit(accountA, AccountCode.CASH_FREE));
    assertEquals(credits(20L), ledgerB.netDebit(accountB, AccountCode.CASH_FREE));

    assertThrows(WalletSagaPortException.class, () -> ledgerA.commit(fundingB));
  }

  private static LedgerTransaction funding(
      String accountId, String transactionId, long tick, long wholeCredits) {
    Money amount = credits(wholeCredits);
    return new LedgerTransaction(
        transactionId,
        accountId,
        "idem/" + transactionId,
        tick,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        null,
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }
}
