/*
 * 职责：测试仅承诺现金账户重建。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CashAccountEvidenceStatusV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 测试仅承诺现金账户重建。 */
class InMemoryCashAccountReadModelTest {
  @Test
  void snapshotReadsLedgerAndLotsAndDiscardsUncommittedCandidates() {
    ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    InMemoryPositionLotStore lots = new InMemoryPositionLotStore(barrier);
    InMemoryCashAccountReadModel readModel = new InMemoryCashAccountReadModel(ledger, lots);
    ledger.commit(
        new LedgerTransaction(
            "fund",
            "account",
            "fund-idem",
            0L,
            LedgerTransactionKind.OPENING_BALANCE,
            LedgerStatus.COMMITTED,
            null,
            "cash-account-test/funding",
            Arrays.asList(
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(100L)),
                LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(100L)))));
    lots.commitLots(
        "account",
        1L,
        Arrays.asList(new PositionLotV1("lot", "equity:A", 5L, 1L, Money.ofCredits(10L), "fill")));

    assertEquals(Money.ofCredits(50L), readModel.snapshot("account").positionValue());
    assertEquals(Money.ofCredits(100L), readModel.snapshot("account").cashFree());
    CashAccountSnapshotV1 snapshot = readModel.snapshot("account");
    assertEquals(CashAccountEvidenceStatusV1.MATCH, readModel.verifyEvidence(snapshot));
    assertEquals(
        CashAccountEvidenceStatusV1.MISMATCH,
        readModel.verifyEvidence(
            new CashAccountSnapshotV1(
                snapshot.accountId(),
                snapshot.ledgerVersion(),
                repeat('a'),
                snapshot.cash(),
                snapshot.cashFree(),
                snapshot.orderReserved(),
                snapshot.positionValue(),
                snapshot.availableToWithdraw())));
    assertEquals(
        CashAccountEvidenceStatusV1.MISSING_ACCOUNT,
        readModel.verifyEvidence(readModel.snapshot("missing-account")));

    ReentrantMutationBarrierV1 otherBarrier = new ReentrantMutationBarrierV1();
    InMemoryPositionLotStore wrongLots = new InMemoryPositionLotStore(otherBarrier);
    assertThrows(
        IllegalArgumentException.class, () -> new InMemoryCashAccountReadModel(ledger, wrongLots));
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
