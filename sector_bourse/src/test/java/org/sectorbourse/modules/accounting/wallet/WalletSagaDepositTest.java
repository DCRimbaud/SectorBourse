/*
 * 职责：离线钱包传奇的存款成功、耐用性和重试测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;

/** 离线钱包传奇的存款成功、耐用性和重试测试。 */
class WalletSagaDepositTest {
  @Test
  void persistsPreparedBeforeWalletAndCommitsStandaloneDeposit() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(50L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(SagaState.COMPLETED, result.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(50L), context.wallet.balance());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(
        LedgerTransactionKind.DEPOSIT,
        context.ledger.snapshot(ACCOUNT_ID).transactions().get(0).kind());
    assertEquals(
        credits(50L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        credits(50L).negated(),
        context
            .ledger
            .accountProjection(ACCOUNT_ID)
            .balanceOf(AccountCode.EXTERNAL_FLEET)
            .netDebit());

    List<WalletIntent> saved = context.journal.savedIntents();
    assertEquals(SagaState.PREPARED, saved.get(0).state());
    assertEquals(SagaState.COMPLETED, saved.get(saved.size() - 1).state());
    assertEquals(
        Arrays.asList(WalletPersistenceScopeV1.JOURNAL_ONLY), context.journal.saveScopes());
    assertEquals(1, context.journal.saveCalls());
    assertEquals(1, context.journal.terminalCacheSaves());
  }

  @Test
  void freezesAllRequiredIntentEvidence() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(25L), 7L);

    WalletIntent intent = context.service.execute(command).intent().get();

    assertEquals(WALLET_INTENT_ID, intent.walletIntentId());
    assertEquals(ACCOUNT_ID, intent.accountId());
    assertEquals(credits(25L).negated(), intent.expectedWalletDelta());
    assertEquals(credits(25L), intent.expectedDeposit());
    assertEquals(credits(25L), intent.observedDelta().get());
    assertFalse(intent.actionId().isEmpty());
    assertFalse(intent.depositTransactionId().isEmpty());
    assertFalse(intent.repaymentTransactionId().isEmpty());
    assertFalse(intent.compensationId().isEmpty());
    assertEquals(credits(100L), intent.preWalletSnapshot().balance());
    assertEquals(credits(75L), intent.postWalletSnapshot().balance());
  }

  @Test
  void preparedSaveFailureNeverCallsWalletOrLedger() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.journal.failOnSave(1);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(50L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.PREPARED_SAVE_FAILED, result.outcome());
    assertFalse(result.intent().isPresent());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertFalse(context.journal.find(WALLET_INTENT_ID).isPresent());
  }

  @Test
  void explicitWalletRejectionWithUnchangedSnapshotClosesWithoutSideEffect() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.wallet.failNextApplyBeforeMutation();
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(50L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, result.outcome());
    assertEquals(SagaState.FAILED_NO_SIDE_EFFECT, result.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(100L), context.wallet.balance());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void depositLedgerFailureRetriesOriginalKeysWithoutSecondWalletCall() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.ledgerPort.failNext(LedgerTransactionKind.DEPOSIT);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(30L), 1L);

    WalletSagaResult first = context.service.execute(command);

    assertEquals(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, first.outcome());
    assertEquals(SagaState.WALLET_APPLIED, first.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());

    context.ledgerPort.clearFailures();
    WalletSagaService reloaded = WalletSagaTestFixtures.service(context);
    WalletSagaResult second = reloaded.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, second.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void ordinaryDepositDoesNotNetExistingDebt() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(30L), "seed-debt", 1L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(50L), 2L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(
        credits(50L),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        credits(30L).negated(),
        context.ledger.accountProjection(ACCOUNT_ID).balanceOf(AccountCode.DEBT).netDebit());
    assertEquals(
        java.util.Arrays.asList(LedgerTransactionKind.DEPOSIT),
        context.ledgerPort.committedKinds());
  }
}
