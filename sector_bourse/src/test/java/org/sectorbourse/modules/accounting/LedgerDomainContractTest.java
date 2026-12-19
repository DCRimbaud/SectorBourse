/*
 * 职责：纯账本合约的结构、精度、审计和不变性测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;

/** 纯账本合约的结构、精度、审计和不变性测试。 */
class LedgerDomainContractTest {
  /** 有效的小写 SHA-256 夹具仅用于练习审计栅栏形状。 */
  private static final String IDENTITY_HASH =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

  @Test
  void moneyUsesFixedPrecisionWithoutFloatingPoint() {
    Money oneCredit = Money.ofCredits(1L);

    assertEquals(Money.MONEY_SCALE, oneCredit.minorUnits());
    assertEquals(0, new BigDecimal("1.0000").compareTo(oneCredit.toBigDecimal()));
    assertEquals(oneCredit, Money.ofMinorUnits(10000L));
  }

  @Test
  void moneyArithmeticRejectsOverflow() {
    Money maximum = Money.ofMinorUnits(Long.MAX_VALUE);

    assertThrows(
        ArithmeticException.class,
        () -> {
          Money result = maximum.plus(Money.ofMinorUnits(1L));
          fail("Expected overflow but produced " + result);
        });
    assertThrows(
        ArithmeticException.class,
        () -> {
          Money result = Money.ofCredits(Long.MAX_VALUE);
          fail("Expected overflow but produced " + result);
        });
  }

  @Test
  void moneySupportsExactArithmeticComparisonAndNegation() {
    Money five = Money.ofCredits(5L);
    Money two = Money.ofCredits(2L);
    Money negativeTwoPointFive = Money.ofMinorUnits(-25000L);

    assertEquals(Money.ofCredits(3L), five.minus(two));
    assertEquals(Money.ofMinorUnits(25000L), negativeTwoPointFive.negated());
    assertEquals(Money.ofMinorUnits(25000L), negativeTwoPointFive.absolute());
    assertTrue(negativeTwoPointFive.compareTo(Money.zero()) < 0);
    assertTrue(five.compareTo(two) > 0);
    assertEquals(0, two.compareTo(Money.ofCredits(2L)));
  }

  @Test
  void moneyFormatsNegativeValuesWithExactFourDigitScale() {
    Money negative = Money.ofMinorUnits(-12345L);

    assertEquals("-1.2345", negative.toString());
    assertEquals(Money.DECIMAL_SCALE, negative.toBigDecimal().scale());
  }

  @Test
  void moneyRejectsLongMinValueNegationAbsoluteAndUnderflow() {
    Money minimum = Money.ofMinorUnits(Long.MIN_VALUE);

    assertThrows(
        ArithmeticException.class,
        () -> {
          Money result = minimum.negated();
          fail("Expected negation overflow but produced " + result);
        });
    assertThrows(
        ArithmeticException.class,
        () -> {
          Money result = minimum.absolute();
          fail("Expected absolute-value overflow but produced " + result);
        });
    assertThrows(
        ArithmeticException.class,
        () -> {
          Money result = minimum.minus(Money.ofMinorUnits(1L));
          fail("Expected subtraction overflow but produced " + result);
        });
    assertEquals("-922337203685477.5808", minimum.toString());
  }

  @Test
  void postingAcceptExactlyOnePositiveSide() {
    LedgerPosting debit = LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(2L));
    LedgerPosting credit = LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(2L));

    assertEquals(Money.ofCredits(2L), debit.debit());
    assertTrue(debit.credit().isZero());
    assertEquals(Money.ofCredits(2L), credit.credit());
    assertTrue(credit.debit().isZero());
  }

  @Test
  void postingRejectsZeroNegativeAndDoubleSidedAmounts() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerPosting(
                AccountCode.CASH_FREE, Money.zero(), Money.zero(), null, 0L, null, 0, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerPosting(
                AccountCode.CASH_FREE,
                Money.ofCredits(-1L),
                Money.zero(),
                null,
                0L,
                null,
                0,
                null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerPosting(
                AccountCode.CASH_FREE,
                Money.ofCredits(1L),
                Money.ofCredits(1L),
                null,
                0L,
                null,
                0,
                null));
  }

  @Test
  void cashControlIsNeverPostable() {
    assertThrows(
        IllegalArgumentException.class,
        () -> LedgerPosting.debit(AccountCode.CASH_CONTROL, Money.ofCredits(1L)));
  }

  @Test
  void transactionRejectsUnbalancedOrDuplicatePosting() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LedgerTestFixtures.transaction(
                "unbalanced",
                "idem/unbalanced",
                1L,
                LedgerTransactionKind.TRADE_SETTLEMENT,
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(9L))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LedgerTestFixtures.transaction(
                "duplicate",
                "idem/duplicate",
                1L,
                LedgerTransactionKind.TRADE_SETTLEMENT,
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofCredits(10L)),
                LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofCredits(10L)),
                LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(20L))));
  }

  @Test
  void transactionRequiresOneValidOwningAccount() {
    assertThrows(
        NullPointerException.class,
        () ->
            new LedgerTransaction(
                "missing-account",
                null,
                "idem/missing-account",
                1L,
                LedgerTransactionKind.OPENING_BALANCE,
                org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
                null,
                null,
                LedgerTestFixtures.postings(
                    LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1L)),
                    LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerTransaction(
                "invalid-account",
                "invalid account",
                "idem/invalid-account",
                1L,
                LedgerTransactionKind.OPENING_BALANCE,
                org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
                null,
                null,
                LedgerTestFixtures.postings(
                    LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(1L)),
                    LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, Money.ofCredits(1L)))));
  }

  @Test
  void transactionCopiesSortsAndProtectsPostingList() {
    LedgerPosting cash = LedgerPosting.credit(AccountCode.CASH_FREE, Money.ofCredits(10L));
    LedgerPosting position = LedgerPosting.debit(AccountCode.LONG_POSITION, Money.ofCredits(10L));
    List<LedgerPosting> mutable = new ArrayList<LedgerPosting>();
    mutable.add(cash);
    mutable.add(position);

    LedgerTransaction transaction =
        LedgerTestFixtures.transaction(
            "immutable", "idem/immutable", 1L, LedgerTransactionKind.TRADE_SETTLEMENT, mutable);
    mutable.clear();

    assertEquals(2, transaction.postings().size());
    assertEquals(AccountCode.CASH_FREE, transaction.postings().get(0).accountCode());
    assertThrows(UnsupportedOperationException.class, () -> transaction.postings().add(position));
  }

  @Test
  void terminationFenceMustBeCanonicalAndRepeatedOnEveryPosting() {
    String source = "sector_bourse.termination-batch/" + IDENTITY_HASH + "/v3";
    LedgerPosting debit =
        new LedgerPosting(
            AccountCode.CASH_FREE,
            Money.ofCredits(5L),
            Money.zero(),
            null,
            0L,
            IDENTITY_HASH,
            3,
            "termination.cash");
    LedgerPosting credit =
        new LedgerPosting(
            AccountCode.REALIZED_PNL,
            Money.zero(),
            Money.ofCredits(5L),
            null,
            0L,
            IDENTITY_HASH,
            3,
            "termination.pnl");

    LedgerTransaction valid =
        new LedgerTransaction(
            "termination",
            LedgerTestFixtures.ACCOUNT_ID,
            "idem/termination",
            10L,
            LedgerTransactionKind.TERMINATION_SETTLEMENT,
            org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
            null,
            source,
            IDENTITY_HASH,
            3,
            LedgerTestFixtures.postings(debit, credit));
    assertEquals(IDENTITY_HASH, valid.terminationBatchIdentityHash().get());
    assertEquals(3, valid.settlementCashflowVersion().getAsInt());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerTransaction(
                "wrong-source",
                LedgerTestFixtures.ACCOUNT_ID,
                "idem/wrong-source",
                10L,
                LedgerTransactionKind.TERMINATION_SETTLEMENT,
                org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
                null,
                "noncanonical",
                IDENTITY_HASH,
                3,
                LedgerTestFixtures.postings(debit, credit)));

    LedgerPosting missingFence =
        LedgerPosting.credit(AccountCode.REALIZED_PNL, Money.ofCredits(5L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LedgerTransaction(
                "missing-fence",
                LedgerTestFixtures.ACCOUNT_ID,
                "idem/missing-fence",
                10L,
                LedgerTransactionKind.TERMINATION_SETTLEMENT,
                org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
                null,
                source,
                IDENTITY_HASH,
                3,
                LedgerTestFixtures.postings(debit, missingFence)));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            LedgerTestFixtures.transaction(
                "missing-complete-fence",
                "idem/missing-complete-fence",
                10L,
                LedgerTransactionKind.TERMINATION_SETTLEMENT,
                LedgerPosting.debit(AccountCode.CASH_FREE, Money.ofCredits(5L)),
                LedgerPosting.credit(AccountCode.REALIZED_PNL, Money.ofCredits(5L))));
  }
}
