/*
 * 职责：原子提交、冲突、预测和现金保护服务测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerCommitStatus;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 原子提交、冲突、预测和现金保护服务测试。 */
class InMemoryLedgerServiceTest {
  @Test
  void fullLedgerSnapshotRestoresAllAccountsAndSupportsFurtherCommit() {
    InMemoryLedgerService source =
        new InMemoryLedgerService(
            new ReentrantMutationBarrierV1(), TestLedgerSnapshotDigestPortV1.INSTANCE);
    source.commit(LedgerTestFixtures.cashFunding("funding-a-1", 1L, Money.ofCredits(100L)));
    source.commit(LedgerTestFixtures.cashFunding("funding-a-2", 2L, Money.ofCredits(50L)));
    source.commit(
        LedgerTestFixtures.transactionForAccount(
            "account-b",
            "funding-b-1",
            "idem/funding-b-1",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(25L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(25L))));

    RuntimeLedgerSnapshotV1 snapshot = source.captureSnapshot();
    InMemoryLedgerService restored =
        InMemoryLedgerService.restoreSnapshot(
            new ReentrantMutationBarrierV1(), snapshot, TestLedgerSnapshotDigestPortV1.INSTANCE);

    assertEquals(snapshot, restored.captureSnapshot());
    assertEquals(
        source.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactions(),
        restored.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactions());
    assertEquals(
        source.snapshot(LedgerTestFixtures.ACCOUNT_ID).ledgerHash(),
        restored.snapshot(LedgerTestFixtures.ACCOUNT_ID).ledgerHash());
    assertEquals(
        source.snapshot("account-b").transactions(), restored.snapshot("account-b").transactions());
    assertEquals(
        LedgerCommitStatus.COMMITTED,
        restored
            .commit(LedgerTestFixtures.cashFunding("funding-a-3", 3L, Money.ofCredits(10L)))
            .status());
  }

  @Test
  void fullLedgerSnapshotRestoreRejectsNonCanonicalTransactionOrder() {
    InMemoryLedgerService source =
        new InMemoryLedgerService(
            new ReentrantMutationBarrierV1(), TestLedgerSnapshotDigestPortV1.INSTANCE);
    source.commit(LedgerTestFixtures.cashFunding("funding-1", 1L, Money.ofCredits(10L)));
    source.commit(LedgerTestFixtures.cashFunding("funding-2", 2L, Money.ofCredits(10L)));
    Map<String, List<LedgerTransaction>> reversed =
        new LinkedHashMap<String, List<LedgerTransaction>>();
    for (Map.Entry<String, List<LedgerTransaction>> entry :
        source.captureSnapshot().transactionsByAccount().entrySet()) {
      List<LedgerTransaction> transactions = new ArrayList<LedgerTransaction>(entry.getValue());
      java.util.Collections.reverse(transactions);
      reversed.put(entry.getKey(), transactions);
    }
    RuntimeLedgerSnapshotV1 tampered = new RuntimeLedgerSnapshotV1(reversed);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            InMemoryLedgerService.restoreSnapshot(
                new ReentrantMutationBarrierV1(),
                tampered,
                TestLedgerSnapshotDigestPortV1.INSTANCE));
  }

  @Test
  void fullLedgerSnapshotRestoreRejectsDuplicateCanonicalTransactionOrder() {
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("funding-1", 1L, Money.ofCredits(10L));
    List<LedgerTransaction> duplicate = new ArrayList<LedgerTransaction>();
    duplicate.add(transaction);
    duplicate.add(transaction);
    RuntimeLedgerSnapshotV1 tampered =
        new RuntimeLedgerSnapshotV1(
            Collections.singletonMap(LedgerTestFixtures.ACCOUNT_ID, duplicate));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            InMemoryLedgerService.restoreSnapshot(
                new ReentrantMutationBarrierV1(),
                tampered,
                TestLedgerSnapshotDigestPortV1.INSTANCE));
  }

  @Test
  void unboundDigestPortFailsClosedForCommitSnapshotAndRestore() {
    InMemoryLedgerService ledger = new InMemoryLedgerService();
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(10L));

    assertThrows(IllegalStateException.class, () -> ledger.commit(transaction));
    assertFalse(
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .isPresent());
    assertThrows(IllegalStateException.class, () -> ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID));
    assertThrows(
        IllegalStateException.class, () -> ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID));

    RuntimeLedgerSnapshotV1 snapshot =
        new RuntimeLedgerSnapshotV1(
            Collections.singletonMap(
                LedgerTestFixtures.ACCOUNT_ID, Collections.singletonList(transaction)));
    assertThrows(
        IllegalStateException.class,
        () -> InMemoryLedgerService.restoreSnapshot(new ReentrantMutationBarrierV1(), snapshot));
  }

  @Test
  void commitsCashFreezeReclassificationWithoutChangingCashTotal() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    assertEquals(
        LedgerCommitStatus.COMMITTED,
        ledger
            .commit(LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(100L)))
            .status());

    LedgerTransaction freeze =
        LedgerTestFixtures.cashReclassification(
            "freeze",
            2L,
            AccountCode.CASH_RESERVED_ORDER,
            AccountCode.CASH_FREE,
            Money.ofCredits(30L));
    assertEquals(LedgerCommitStatus.COMMITTED, ledger.commit(freeze).status());

    AccountProjection projection = ledger.accountProjection(LedgerTestFixtures.ACCOUNT_ID);
    assertEquals(Money.ofCredits(70L), projection.balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.ofCredits(30L), projection.balanceOf(AccountCode.CASH_RESERVED_ORDER).netDebit());
    assertEquals(Money.ofCredits(100L), projection.cashSubaccountTotal());
  }

  @Test
  void commitsStockPurchaseWithFeeUsingInstrumentQuantityAndMemo() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(1000L)));
    Money positionValue = Money.ofMinorUnits(1000000L);
    Money fee = Money.ofMinorUnits(5000L);
    LedgerPosting position =
        new LedgerPosting(
            AccountCode.LONG_POSITION,
            positionValue,
            Money.zero(),
            "stock:TEST",
            10L,
            null,
            0,
            "trade.position");
    LedgerPosting feeExpense =
        new LedgerPosting(
            AccountCode.FEE_EXPENSE, fee, Money.zero(), null, 0L, null, 0, "trade.fee");
    LedgerTransaction purchase =
        LedgerTestFixtures.transaction(
            "buy",
            "idem/buy",
            2L,
            LedgerTransactionKind.TRADE_SETTLEMENT,
            position,
            feeExpense,
            LedgerPosting.credit(AccountCode.CASH_FREE, positionValue.plus(fee)));

    assertEquals(LedgerCommitStatus.COMMITTED, ledger.commit(purchase).status());

    AccountProjection projection = ledger.accountProjection(LedgerTestFixtures.ACCOUNT_ID);
    assertEquals(positionValue, projection.balanceOf(AccountCode.LONG_POSITION).netDebit());
    assertEquals(fee, projection.balanceOf(AccountCode.FEE_EXPENSE).netDebit());
    assertEquals(
        Money.ofCredits(1000L).minus(positionValue).minus(fee),
        projection.balanceOf(AccountCode.CASH_FREE).netDebit());
  }

  @Test
  void explicitRoundingPostingKeepsTransactionBalanced() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(100L)));
    LedgerTransaction rounding =
        LedgerTestFixtures.transaction(
            "rounding",
            "idem/rounding",
            2L,
            LedgerTransactionKind.ROUNDING_ADJUSTMENT,
            new LedgerPosting(
                AccountCode.LONG_POSITION,
                Money.ofMinorUnits(100001L),
                Money.zero(),
                "stock:TEST",
                1L,
                null,
                0,
                "rounding.position"),
            LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofMinorUnits(100000L)),
            LedgerPosting.credit(AccountCode.ROUNDING, Money.ofMinorUnits(1L)));

    LedgerCommitResult result = ledger.commit(rounding);

    assertEquals(LedgerCommitStatus.COMMITTED, result.status());
    assertEquals(LedgerTestFixtures.debitTotal(rounding), LedgerTestFixtures.creditTotal(rounding));
    assertEquals(
        Money.ofMinorUnits(1L),
        ledger
            .accountProjection(LedgerTestFixtures.ACCOUNT_ID)
            .balanceOf(AccountCode.ROUNDING)
            .credit());
  }

  @Test
  void exactReplayReturnsOriginalTransactionAndAddsNoEntry() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction transaction =
        LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(10L));
    ledger.commit(transaction);

    LedgerCommitResult replay = ledger.commit(transaction);

    assertEquals(LedgerCommitStatus.IDEMPOTENT_REPLAY, replay.status());
    assertSame(transaction, replay.transaction().get());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    assertSame(
        transaction,
        ledger
            .findByIdempotencyKey(LedgerTestFixtures.ACCOUNT_ID, transaction.idempotencyKey())
            .get());
    assertSame(
        transaction,
        ledger
            .findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, transaction.transactionId())
            .get());
  }

  @Test
  void idempotencyKeyConflictDoesNotPartiallyWrite() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction first = LedgerTestFixtures.cashFunding("first", 1L, Money.ofCredits(10L));
    ledger.commit(first);
    String hashBefore = ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID);

    LedgerTransaction conflicting =
        LedgerTestFixtures.transaction(
            "second",
            first.idempotencyKey(),
            2L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    LedgerCommitResult result = ledger.commit(conflicting);

    assertEquals(LedgerCommitStatus.REJECTED, result.status());
    assertEquals(LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT, result.error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    assertEquals(hashBefore, ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID));
    assertFalse(ledger.findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, "second").isPresent());
  }

  @Test
  void transactionIdConflictDoesNotPartiallyWrite() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction first = LedgerTestFixtures.cashFunding("same-id", 1L, Money.ofCredits(10L));
    ledger.commit(first);
    String hashBefore = ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID);

    LedgerTransaction conflicting =
        LedgerTestFixtures.transaction(
            first.transactionId(),
            "different-idem",
            2L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    LedgerCommitResult result = ledger.commit(conflicting);

    assertEquals(LedgerCommitStatus.REJECTED, result.status());
    assertEquals(LedgerErrorCode.TRANSACTION_ID_CONFLICT, result.error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
    assertEquals(hashBefore, ledger.ledgerHash(LedgerTestFixtures.ACCOUNT_ID));
    assertFalse(
        ledger.findByIdempotencyKey(LedgerTestFixtures.ACCOUNT_ID, "different-idem").isPresent());
  }

  @Test
  void serviceRejectsPreparedTransactionAndNegativeCashWithoutMutation() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction prepared =
        LedgerTestFixtures.transaction(
            "prepared",
            "idem/prepared",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.PREPARED,
            LedgerTestFixtures.postings(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1L)),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L))));

    assertEquals(
        LedgerErrorCode.INVALID_TRANSACTION_STATUS, ledger.commit(prepared).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());

    LedgerTransaction negativeCash =
        LedgerTestFixtures.transaction(
            "negative-cash",
            "idem/negative-cash",
            1L,
            LedgerTransactionKind.WITHDRAWAL,
            LedgerPosting.debit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)),
            LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(1L)));
    assertEquals(
        LedgerErrorCode.NEGATIVE_CASH_SUBACCOUNT, ledger.commit(negativeCash).error().get().code());
    assertEquals(0, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void serviceRejectsNonMonotonicTickWithoutMutation() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding("later", 5L, Money.ofCredits(10L)));

    LedgerCommitResult result =
        ledger.commit(LedgerTestFixtures.cashFunding("earlier", 4L, Money.ofCredits(10L)));

    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, result.error().get().code());
    assertEquals(1, ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactionCount());
  }

  @Test
  void cashSubaccountsReconcileWithControlBalanceAndProjectionIsReadOnly() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding("funding", 1L, Money.ofCredits(500L)));
    ledger.commit(
        LedgerTestFixtures.cashReclassification(
            "reserve",
            2L,
            AccountCode.CASH_RESERVED_ORDER,
            AccountCode.CASH_FREE,
            Money.ofCredits(125L)));
    ledger.commit(
        LedgerTestFixtures.cashReclassification(
            "short",
            3L,
            AccountCode.CASH_RESTRICTED_SHORT,
            AccountCode.CASH_FREE,
            Money.ofCredits(75L)));
    ledger.commit(
        LedgerTestFixtures.cashReclassification(
            "holdback",
            4L,
            AccountCode.CASH_SETTLEMENT_HOLDBACK,
            AccountCode.CASH_FREE,
            Money.ofCredits(50L)));
    ledger.commit(
        LedgerTestFixtures.cashReclassification(
            "payable",
            5L,
            AccountCode.CASH_PAYABLE_RESERVE,
            AccountCode.CASH_FREE,
            Money.ofCredits(25L)));

    AccountProjection projection = ledger.accountProjection(LedgerTestFixtures.ACCOUNT_ID);
    Money expectedControl = Money.ofCredits(500L);

    assertEquals(expectedControl, projection.cashSubaccountTotal());
    assertTrue(projection.cashSubaccountConservationDelta(expectedControl).isZero());
    assertEquals(AccountCode.values().length, projection.balances().size());
    assertTrue(projection.balanceOf(AccountCode.CASH_CONTROL).isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> projection.balances().clear());
  }

  @Test
  void rejectsCandidateCashSubaccountAggregateOverflowBeforePublishingIndexes() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    Money maximum = Money.ofMinorUnits(Long.MAX_VALUE);
    ledger.commit(LedgerTestFixtures.cashFunding("fund-maximum", 1L, maximum));
    LedgerSnapshot before = ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID);

    LedgerTransaction overflow =
        LedgerTestFixtures.transaction(
            "reserve-maximum",
            "idem/reserve-maximum",
            2L,
            LedgerTransactionKind.DEPOSIT,
            LedgerPosting.debit(AccountCode.CASH_RESERVED_ORDER, maximum),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, maximum));
    LedgerCommitResult result = ledger.commit(overflow);
    LedgerSnapshot after = ledger.snapshot(LedgerTestFixtures.ACCOUNT_ID);

    assertEquals(LedgerCommitStatus.REJECTED, result.status());
    assertEquals(LedgerErrorCode.ACCOUNTING_OVERFLOW, result.error().get().code());
    assertEquals(before.ledgerHash(), after.ledgerHash());
    assertEquals(before.transactionCount(), after.transactionCount());
    assertEquals(before.accountProjection().balances(), after.accountProjection().balances());
    assertFalse(
        ledger.findByTransactionId(LedgerTestFixtures.ACCOUNT_ID, "reserve-maximum").isPresent());
  }

  @Test
  void accountPartitionsKeepProjectionHashAndTickIndependent() {
    String accountA = "account-a";
    String accountB = "account-b";
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    LedgerTransaction fundingA =
        LedgerTestFixtures.cashFunding(accountA, "funding-a", 10L, Money.ofCredits(100L));
    assertEquals(LedgerCommitStatus.COMMITTED, ledger.commit(fundingA).status());
    String hashA = ledger.ledgerHash(accountA);

    LedgerTransaction fundingB =
        LedgerTestFixtures.cashFunding(accountB, "funding-b", 1L, Money.ofCredits(40L));
    assertEquals(LedgerCommitStatus.COMMITTED, ledger.commit(fundingB).status());

    assertEquals(hashA, ledger.ledgerHash(accountA));
    assertEquals(1, ledger.snapshot(accountA).transactionCount());
    assertEquals(1, ledger.snapshot(accountB).transactionCount());
    assertEquals(
        Money.ofCredits(100L),
        ledger.accountProjection(accountA).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.ofCredits(40L),
        ledger.accountProjection(accountB).balanceOf(AccountCode.CASH_FREE).netDebit());

    LedgerTransaction staleA =
        LedgerTestFixtures.cashFunding(accountA, "stale-a", 9L, Money.ofCredits(1L));
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, ledger.commit(staleA).error().get().code());
    LedgerTransaction laterB =
        LedgerTestFixtures.cashFunding(accountB, "later-b", 11L, Money.ofCredits(1L));
    assertEquals(LedgerCommitStatus.COMMITTED, ledger.commit(laterB).status());
  }

  @Test
  void emptyLedgerHashesAreAccountDomainSeparatedAndStable() {
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);

    String accountAHash = ledger.ledgerHash("account-a");
    String accountBHash = ledger.ledgerHash("account-b");

    assertNotEquals(accountAHash, accountBHash);
    assertEquals("e3a0d6bed97f5106284ee3363ccb1dee2d408fdef87edb6155f84fadfda4527c", accountAHash);
    assertEquals("88af91bdd5ef5b61a88edd61305adb9b60ed5703fce3aa98426e45a155ea56e8", accountBHash);
  }

  @Test
  void transactionAndIdempotencyIdentitiesRemainGlobalAcrossAccounts() {
    String accountA = "account-a";
    String accountB = "account-b";
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding(accountA, "shared-id", 1L, Money.ofCredits(10L)));

    LedgerTransaction sameTransactionId =
        LedgerTestFixtures.transactionForAccount(
            accountB,
            "shared-id",
            "different-idempotency",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    assertEquals(
        LedgerErrorCode.TRANSACTION_ID_CONFLICT,
        ledger.commit(sameTransactionId).error().get().code());

    LedgerTransaction sameIdempotencyKey =
        LedgerTestFixtures.transactionForAccount(
            accountB,
            "different-transaction-id",
            "idem/shared-id",
            1L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(20L)),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(20L)));
    assertEquals(
        LedgerErrorCode.IDEMPOTENCY_KEY_CONFLICT,
        ledger.commit(sameIdempotencyKey).error().get().code());
    assertEquals(0, ledger.snapshot(accountB).transactionCount());
  }

  @Test
  void negativeCashValidationIsScopedToTheTransactionAccount() {
    String accountA = "account-a";
    String accountB = "account-b";
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    ledger.commit(LedgerTestFixtures.cashFunding(accountA, "funding-a", 1L, Money.ofCredits(100L)));
    LedgerTransaction overdraftB =
        LedgerTestFixtures.transactionForAccount(
            accountB,
            "overdraft-b",
            "idem/overdraft-b",
            1L,
            LedgerTransactionKind.WITHDRAWAL,
            LedgerPosting.debit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)),
            LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(1L)));

    assertEquals(
        LedgerErrorCode.NEGATIVE_CASH_SUBACCOUNT, ledger.commit(overdraftB).error().get().code());
    assertEquals(
        Money.ofCredits(100L),
        ledger.accountProjection(accountA).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(0, ledger.snapshot(accountB).transactionCount());
  }
}
