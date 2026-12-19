/*
 * 职责：离线钱包传奇的提款成功、现金保护和重试测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.RecoveryDecision;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;

/** 离线钱包传奇的提款成功、现金保护和重试测试。 */
class WalletSagaWithdrawalTest {
  @Test
  void withdrawalIncreasesWalletAndCommitsReversedLedgerPostings() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(80L), "seed-withdraw-cash", 1L);
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(50L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(SagaState.COMPLETED, result.intent().get().state());
    assertEquals(credits(50L), result.intent().get().expectedWalletDelta());
    assertEquals(credits(50L), result.intent().get().observedTransfer().get());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(150L), context.wallet.balance());
    assertEquals(2, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(
        java.util.Arrays.asList(LedgerTransactionKind.WITHDRAWAL),
        context.ledgerPort.committedKinds());
    assertEquals(
        credits(30L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        credits(30L).negated(),
        context
            .ledger
            .accountProjection(ACCOUNT_ID)
            .balanceOf(AccountCode.EXTERNAL_FLEET)
            .netDebit());

    List<WalletIntent> saved = context.journal.savedIntents();
    assertEquals(SagaState.PREPARED, saved.get(0).state());
    assertEquals(SagaState.COMPLETED, saved.get(saved.size() - 1).state());
    assertEquals(1, context.journal.saveCalls());
    assertEquals(1, context.journal.terminalCacheSaves());
  }

  @Test
  void mandatoryObligationReducesWithdrawalToPartialApplication() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(100L), "seed-obligation-cash", 1L);
    context.obligations.set(credits(30L));
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(80L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.PARTIALLY_APPLIED, result.outcome());
    assertEquals(SagaState.PARTIALLY_APPLIED, result.intent().get().state());
    assertEquals(credits(70L), result.intent().get().expectedTransfer());
    assertEquals(credits(170L), context.wallet.balance());
    assertEquals(
        credits(30L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
  }

  @Test
  void noCashAboveMandatoryObligationRejectsWithoutIntentOrWalletCall() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(20L), "seed-locked-cash", 1L);
    context.obligations.set(credits(20L));

    WalletSagaResult result =
        context.service.execute(
            WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(10L), 2L));

    assertEquals(WalletSagaOutcome.INSUFFICIENT_WITHDRAWABLE_CASH, result.outcome());
    assertFalse(result.intent().isPresent());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertFalse(context.journal.find(WALLET_INTENT_ID).isPresent());
  }

  @Test
  void durableWithdrawalDebitClassifiesWalletContinuation() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(50L), "seed-debited-cash", 1L);
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 2L);
    WalletIntent prepared =
        WalletIntent.prepared(
            command, credits(20L), context.wallet.observe(ACCOUNT_ID), Money.zero());
    assertTrue(
        context
            .ledgerPort
            .commit(WalletSagaTransactions.withdrawal(prepared, credits(20L)))
            .accepted());
    WalletIntent debited = prepared.withState(SagaState.WITHDRAWAL_DEBITED);
    context.journal.save(debited);

    assertEquals(
        RecoveryDecision.PENDING_WALLET_CONTINUATION,
        context.service.recoveryDecision(WALLET_INTENT_ID));
  }

  @Test
  void walletRejectionAfterLedgerDebitKeepsSafeRecoverableState() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(50L), "seed-reject-cash", 1L);
    context.wallet.failNextApplyBeforeMutation();

    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 2L);
    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.WALLET_CALL_FAILED, result.outcome());
    assertEquals(SagaState.WITHDRAWAL_DEBITED, result.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(100L), context.wallet.balance());
    assertEquals(2, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(
        credits(30L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());

    WalletSagaResult retried = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, retried.outcome());
    assertEquals(2, context.wallet.applyCalls());
    assertEquals(credits(120L), context.wallet.balance());
    assertEquals(2, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void withdrawalLedgerFailureRetriesWithoutSecondWalletCredit() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(80L), "seed-retry-cash", 1L);
    context.ledgerPort.failNext(LedgerTransactionKind.WITHDRAWAL);
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(40L), 2L);

    WalletSagaResult first = context.service.execute(command);

    assertEquals(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, first.outcome());
    assertEquals(SagaState.PREPARED, first.intent().get().state());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(credits(100L), context.wallet.balance());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(RecoveryDecision.NOT_APPLIED, context.service.recoveryDecision(WALLET_INTENT_ID));

    context.ledgerPort.clearFailures();
    WalletSagaService reloaded = WalletSagaTestFixtures.service(context);
    WalletSagaResult second = reloaded.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, second.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(140L), context.wallet.balance());
    assertEquals(2, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(
        java.util.Arrays.asList(LedgerTransactionKind.WITHDRAWAL),
        context.ledgerPort.committedKinds());
  }
}
