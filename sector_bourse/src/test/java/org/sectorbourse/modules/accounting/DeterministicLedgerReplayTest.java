/*
 * 职责：重播执行的两个确定性现金重新分类方向。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;

/** 用于稳定排序、投影和账本哈希的固定种子重放测试。 */
class DeterministicLedgerReplayTest {
  @Test
  void fixedSeedSequenceIsBalancedAndDeterministic() {
    InMemoryLedgerService first = replayFixedSeedSequence(20261201L);
    InMemoryLedgerService second = replayFixedSeedSequence(20261201L);
    LedgerSnapshot firstSnapshot = first.snapshot(LedgerTestFixtures.ACCOUNT_ID);
    LedgerSnapshot secondSnapshot = second.snapshot(LedgerTestFixtures.ACCOUNT_ID);

    assertEquals(366, firstSnapshot.transactionCount());
    for (LedgerTransaction transaction : firstSnapshot.transactions()) {
      assertEquals(
          LedgerTestFixtures.debitTotal(transaction), LedgerTestFixtures.creditTotal(transaction));
    }
    assertEquals(Money.ofCredits(100000L), firstSnapshot.accountProjection().cashSubaccountTotal());
    assertEquals(
        firstSnapshot.accountProjection().balanceOf(AccountCode.CASH_FREE),
        secondSnapshot.accountProjection().balanceOf(AccountCode.CASH_FREE));
    assertEquals(
        firstSnapshot.accountProjection().balanceOf(AccountCode.CASH_RESERVED_ORDER),
        secondSnapshot.accountProjection().balanceOf(AccountCode.CASH_RESERVED_ORDER));
    assertEquals(firstSnapshot.ledgerHash(), secondSnapshot.ledgerHash());
  }

  @Test
  void insertionOrderAtSameTickDoesNotChangeHashOrProjection() {
    LedgerTransaction alpha = LedgerTestFixtures.cashFunding("alpha", 7L, Money.ofCredits(10L));
    LedgerTransaction beta = LedgerTestFixtures.cashFunding("beta", 7L, Money.ofCredits(20L));
    LedgerTransaction gamma = LedgerTestFixtures.cashFunding("gamma", 7L, Money.ofCredits(30L));
    List<LedgerTransaction> forward = new ArrayList<LedgerTransaction>();
    forward.add(alpha);
    forward.add(beta);
    forward.add(gamma);
    List<LedgerTransaction> reverse = new ArrayList<LedgerTransaction>(forward);
    Collections.reverse(reverse);

    InMemoryLedgerService first = commitAll(forward);
    InMemoryLedgerService second = commitAll(reverse);

    assertEquals(
        first.snapshot(LedgerTestFixtures.ACCOUNT_ID).ledgerHash(),
        second.snapshot(LedgerTestFixtures.ACCOUNT_ID).ledgerHash());
    assertEquals(
        first.snapshot(LedgerTestFixtures.ACCOUNT_ID).accountProjection().cashSubaccountTotal(),
        second.snapshot(LedgerTestFixtures.ACCOUNT_ID).accountProjection().cashSubaccountTotal());
    assertEquals(
        first.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactions(),
        second.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactions());
    assertEquals(
        "alpha",
        first.snapshot(LedgerTestFixtures.ACCOUNT_ID).transactions().get(0).transactionId());
  }

  private static InMemoryLedgerService replayFixedSeedSequence(long seed) {
    InMemoryLedgerService ledger = new InMemoryLedgerService();
    LedgerCommitResult funding =
        ledger.commit(LedgerTestFixtures.cashFunding("funding", 0L, Money.ofCredits(100000L)));
    assertTrue(funding.accepted());

    Random random = new Random(seed);
    Money unit = Money.ofCredits(1L);
    long reservedCredits = 0L;
    for (int index = 0; index < 365; index++) {
      CashDirection direction = nextDirection(random, reservedCredits);
      if (direction == CashDirection.FREE_TO_RESERVED) {
        reservedCredits++;
      } else {
        reservedCredits--;
      }
      LedgerTransaction transaction =
          direction == CashDirection.FREE_TO_RESERVED
              ? LedgerTestFixtures.cashReclassification(
                  sequenceId(index),
                  index + 1L,
                  AccountCode.CASH_RESERVED_ORDER,
                  AccountCode.CASH_FREE,
                  unit)
              : LedgerTestFixtures.cashReclassification(
                  sequenceId(index),
                  index + 1L,
                  AccountCode.CASH_FREE,
                  AccountCode.CASH_RESERVED_ORDER,
                  unit);
      LedgerCommitResult result = ledger.commit(transaction);
      assertTrue(result.accepted(), result::toString);
    }
    return ledger;
  }

  private static CashDirection nextDirection(Random random, long reservedCredits) {
    if (reservedCredits == 0L) {
      return CashDirection.FREE_TO_RESERVED;
    }
    if (reservedCredits == 100000L) {
      return CashDirection.RESERVED_TO_FREE;
    }
    return random.nextBoolean() ? CashDirection.FREE_TO_RESERVED : CashDirection.RESERVED_TO_FREE;
  }

  private static String sequenceId(int index) {
    String digits = Integer.toString(1000 + index);
    return "sequence-" + digits.substring(1);
  }

  private static InMemoryLedgerService commitAll(List<LedgerTransaction> transactions) {
    InMemoryLedgerService ledger = new InMemoryLedgerService();
    for (LedgerTransaction transaction : transactions) {
      assertTrue(ledger.commit(transaction).accepted());
    }
    return ledger;
  }

  /** 重播执行的两个确定性现金重新分类方向。 */
  private enum CashDirection {
    FREE_TO_RESERVED,
    RESERVED_TO_FREE
  }
}
