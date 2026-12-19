/*
 * 职责：明确的先债务后贷款偿还、优先级和重试测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.REPAYMENT_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;

/** 明确的先债务后贷款偿还、优先级和重试测试。 */
class WalletSagaRepaymentTest {
  @Test
  void depositsThenRepaysDebtBeforeLoanUsingSeparateLedgerTransactions() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(30L), "seed-debt", 1L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.MARGIN_LOAN, credits(40L), "seed-loan", 2L);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(100L), 3L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(SagaState.COMPLETED, result.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(0L), context.wallet.balance());
    assertEquals(
        Arrays.asList(
            LedgerTransactionKind.DEPOSIT,
            LedgerTransactionKind.DEBT_REPAYMENT,
            LedgerTransactionKind.LOAN_REPAYMENT),
        context.ledgerPort.committedKinds());
    assertEquals(Money.zero(), liability(context, AccountCode.DEBT));
    assertEquals(Money.zero(), liability(context, AccountCode.MARGIN_LOAN));
    assertEquals(
        credits(30L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
  }

  @Test
  void mandatoryObligationShrinksWalletDebitAndLeavesReservedCash() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(100L), "seed-debt", 1L);
    context.obligations.set(credits(20L));
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(100L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.PARTIALLY_APPLIED, result.outcome());
    assertEquals(SagaState.PARTIALLY_APPLIED, result.intent().get().state());
    assertEquals(credits(80L), result.intent().get().expectedDeposit());
    assertEquals(credits(80L), result.intent().get().observedDelta().get());
    assertEquals(credits(20L), context.wallet.balance());
    assertEquals(
        credits(20L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(credits(40L), liability(context, AccountCode.DEBT));
    assertEquals(
        Arrays.asList(LedgerTransactionKind.DEPOSIT, LedgerTransactionKind.DEBT_REPAYMENT),
        context.ledgerPort.committedKinds());
  }

  @Test
  void priorityObligationThatConsumesAllProspectiveCashRejectsWithoutSideEffect() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(100L), "seed-debt", 1L);
    context.obligations.set(credits(100L));
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(50L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.DEFERRED_BY_PRIORITY_OBLIGATION, result.outcome());
    assertFalse(result.intent().isPresent());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledgerPort.committedKinds().size());
    assertEquals(credits(100L), context.wallet.balance());
  }

  @Test
  void observedAmountAboveDebtRemainsCashFree() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(20L), "seed-debt", 1L);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(50L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(credits(50L), result.intent().get().observedDelta().get());
    assertEquals(Money.zero(), liability(context, AccountCode.DEBT));
    assertEquals(
        credits(30L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
  }

  @Test
  void doesNotRepayLoanWhileDebtStillHasPrincipal() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(100L), "seed-debt", 1L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.MARGIN_LOAN, credits(50L), "seed-loan", 2L);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(50L), 3L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(credits(50L), liability(context, AccountCode.DEBT));
    assertEquals(credits(50L), liability(context, AccountCode.MARGIN_LOAN));
    assertEquals(
        Arrays.asList(LedgerTransactionKind.DEPOSIT, LedgerTransactionKind.DEBT_REPAYMENT),
        context.ledgerPort.committedKinds());
  }

  @Test
  void debtRepaymentFailureRetriesWithoutSecondWalletDebit() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(30L), "seed-debt", 1L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.MARGIN_LOAN, credits(40L), "seed-loan", 2L);
    context.ledgerPort.failNext(LedgerTransactionKind.DEBT_REPAYMENT);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(100L), 3L);

    WalletSagaResult first = context.service.execute(command);

    assertEquals(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, first.outcome());
    assertEquals(SagaState.DEPOSIT_COMMITTED, first.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(Arrays.asList(LedgerTransactionKind.DEPOSIT), context.ledgerPort.committedKinds());

    context.ledgerPort.clearFailures();
    WalletSagaService reloaded = WalletSagaTestFixtures.service(context);
    WalletSagaResult second = reloaded.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, second.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(Money.zero(), liability(context, AccountCode.DEBT));
    assertEquals(Money.zero(), liability(context, AccountCode.MARGIN_LOAN));
    assertEquals(4, context.ledgerPort.committedKinds().size());
  }

  @Test
  void loanRepaymentFailureReplaysCommittedDebtWithoutDuplicatePosting() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(30L), "seed-debt", 1L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.MARGIN_LOAN, credits(40L), "seed-loan", 2L);
    context.ledgerPort.failNext(LedgerTransactionKind.LOAN_REPAYMENT);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(100L), 3L);

    WalletSagaResult first = context.service.execute(command);

    assertEquals(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, first.outcome());
    assertEquals(Money.zero(), liability(context, AccountCode.DEBT));
    assertEquals(credits(40L), liability(context, AccountCode.MARGIN_LOAN));

    context.ledgerPort.clearFailures();
    WalletSagaResult second = WalletSagaTestFixtures.service(context).execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, second.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(Money.zero(), liability(context, AccountCode.DEBT));
    assertEquals(Money.zero(), liability(context, AccountCode.MARGIN_LOAN));
    assertEquals(4, context.ledgerPort.committedKinds().size());
  }

  @Test
  void noLiabilityDoesNotCreatePreparedIntentOrCallWallet() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            WALLET_INTENT_ID, ACCOUNT_ID, REPAYMENT_INTENT_ID, credits(50L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.NOTHING_TO_REPAY, result.outcome());
    assertEquals(0, context.wallet.applyCalls());
    assertFalse(context.journal.find(WALLET_INTENT_ID).isPresent());
  }

  private static Money liability(
      WalletSagaTestFixtures.TestContext context, AccountCode accountCode) {
    return context.ledger.accountProjection(ACCOUNT_ID).balanceOf(accountCode).netDebit().negated();
  }
}
