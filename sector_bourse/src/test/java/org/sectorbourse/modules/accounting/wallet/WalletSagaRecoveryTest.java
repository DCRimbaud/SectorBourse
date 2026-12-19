/*
 * 职责：基于快照的重新加载恢复和意图冲突测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.ACCOUNT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.WALLET_INTENT_ID;
import static org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures.credits;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.RecoveryDecision;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaResult;

/** 基于快照的重新加载恢复和意图冲突测试。 */
class WalletSagaRecoveryTest {
  @Test
  void recoveryStatusProjectsPreparedIntentAndRecoversByOriginalIdentity() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    context.journal.save(prepared(context, command, credits(20L)));

    java.util.List<WalletRecoveryStatusV1> statuses = context.service.recoveryStatuses();

    assertEquals(1, statuses.size());
    assertEquals(WALLET_INTENT_ID, statuses.get(0).walletIntentId());
    assertEquals(RecoveryDecision.NOT_APPLIED, statuses.get(0).recoveryDecision());
    assertTrue(statuses.get(0).automaticRecoveryAllowed());

    WalletSagaResult result = context.service.recover(WALLET_INTENT_ID);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertTrue(context.service.recoveryStatuses().isEmpty());
  }

  @Test
  void blockedRecoveryStatusCannotResumeWalletOrLedger() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    context.journal.save(prepared(context, command, credits(20L)));
    context.wallet.setBalance(95L);

    WalletRecoveryStatusV1 status = context.service.recoveryStatuses().get(0);
    WalletSagaResult result = context.service.recover(WALLET_INTENT_ID);

    assertEquals(RecoveryDecision.RECOVERY_BLOCKED, status.recoveryDecision());
    assertFalse(status.automaticRecoveryAllowed());
    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void journalEnumerationFailureIsExplicitlyUnavailable() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.journal.failFindAll(true);

    WalletRecoverySnapshotV1 snapshot = context.service.recoverySnapshot();

    assertFalse(snapshot.available());
    assertEquals("wallet-journal-unavailable", snapshot.diagnosticCode().get());
    assertTrue(snapshot.statuses().isEmpty());
    assertFalse(snapshot.normalWalletOperationsAllowed());
  }

  @Test
  void multipleBlockingIntentsDisableRecoveryAndNormalWalletWrites() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand first =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletSagaCommand second =
        WalletSagaCommand.deposit("wallet-second-blocking", ACCOUNT_ID, credits(10L), 2L);
    context.journal.save(prepared(context, first, credits(20L)));
    context.journal.save(prepared(context, second, credits(10L)));

    WalletRecoverySnapshotV1 snapshot = context.service.recoverySnapshot();
    WalletSagaResult result = context.service.recover(WALLET_INTENT_ID);

    assertTrue(snapshot.available());
    assertEquals(2, snapshot.statuses().size());
    assertFalse(snapshot.normalWalletOperationsAllowed());
    assertFalse(snapshot.statuses().get(0).automaticRecoveryAllowed());
    assertEquals(
        "wallet-multiple-pending-sagas", snapshot.statuses().get(0).diagnosticCode().get());
    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertEquals("wallet-multiple-pending-sagas", result.diagnosticCode().get());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void unchangedPreSnapshotClassifiesNotAppliedAndExplicitRetryMayApplyOnce() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared = prepared(context, command, credits(20L));
    context.journal.save(prepared);

    assertEquals(RecoveryDecision.NOT_APPLIED, context.service.recoveryDecision(WALLET_INTENT_ID));
    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void exactPostSnapshotFinalizesWithoutWalletCall() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared = prepared(context, command, credits(20L));
    context.journal.save(prepared);
    context.wallet.applyExact(ACCOUNT_ID, prepared.expectedWalletDelta(), prepared.actionId());

    assertEquals(
        RecoveryDecision.FINALIZE_WITHOUT_WALLET_CALL,
        context.service.recoveryDecision(WALLET_INTENT_ID));
    WalletSagaResult result = WalletSagaTestFixtures.service(context).execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @ParameterizedTest
  @MethodSource("intermediateStates")
  void intermediateDurableStatesRequireLedgerContinuation(SagaState state) throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletIntent intent = intermediateIntent(context, state);
    context.journal.save(intent);

    assertEquals(
        RecoveryDecision.PENDING_LEDGER_CONTINUATION,
        context.service.recoveryDecision(WALLET_INTENT_ID));
  }

  @ParameterizedTest
  @MethodSource("terminalStates")
  void terminalStatesClassifyAsAlreadyFinalized(SagaState state) throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.journal.save(terminalIntent(context, state));

    assertEquals(
        RecoveryDecision.ALREADY_FINALIZED, context.service.recoveryDecision(WALLET_INTENT_ID));
  }

  @Test
  void walletAppliedExecutionContinuesWithoutSecondWalletCall() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent applied = intermediateIntent(context, SagaState.WALLET_APPLIED);
    context.journal.save(applied);

    context.wallet.applyExact(ACCOUNT_ID, applied.expectedWalletDelta(), applied.actionId());
    WalletSagaResult result = WalletSagaTestFixtures.service(context).execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void depositCommittedExecutionFinishesWithoutWalletOrDuplicateLedgerWork() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent applied = intermediateIntent(context, SagaState.WALLET_APPLIED);
    context.wallet.applyExact(ACCOUNT_ID, applied.expectedWalletDelta(), applied.actionId());
    context.ledgerPort.commit(WalletSagaTransactions.deposit(applied, credits(20L)));
    WalletIntent deposited = applied.withState(SagaState.DEPOSIT_COMMITTED);
    context.journal.save(deposited);

    WalletSagaResult result = WalletSagaTestFixtures.service(context).execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void repaymentCommittedExecutionFinishesWithoutWalletOrDuplicateLedgerWork() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedLiability(
        context.ledger, AccountCode.DEBT, credits(20L), "seed-debt", 1L);
    WalletIntent applied =
        WalletIntent.prepared(
                WalletSagaCommand.repayLiabilities(
                    WALLET_INTENT_ID,
                    ACCOUNT_ID,
                    org.sectorbourse.modules.accounting.wallet.WalletSagaTestFixtures
                        .REPAYMENT_INTENT_ID,
                    credits(20L),
                    2L),
                credits(20L),
                context.wallet.observe(ACCOUNT_ID),
                Money.zero())
            .withObservedDelta(credits(20L));
    context.wallet.applyExact(ACCOUNT_ID, applied.expectedWalletDelta(), applied.actionId());
    context.ledgerPort.commit(WalletSagaTransactions.deposit(applied, credits(20L)));
    context.ledgerPort.commit(WalletSagaTransactions.debtRepayment(applied, credits(20L)));
    WalletIntent repaid =
        applied.withState(SagaState.DEPOSIT_COMMITTED).withState(SagaState.REPAYMENT_COMMITTED);
    context.journal.save(repaid);

    WalletSagaResult result =
        WalletSagaTestFixtures.service(context)
            .execute(
                WalletSagaCommand.repayLiabilities(
                    WALLET_INTENT_ID,
                    ACCOUNT_ID,
                    WalletSagaTestFixtures.REPAYMENT_INTENT_ID,
                    credits(20L),
                    2L));

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(
        java.util.Arrays.asList(
            LedgerTransactionKind.DEPOSIT, LedgerTransactionKind.DEBT_REPAYMENT),
        context.ledgerPort.committedKinds());
  }

  @Test
  void unknownSnapshotLocksRecoveryAndNeverCallsWalletOrLedger() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared = prepared(context, command, credits(20L));
    context.journal.save(prepared);
    context.wallet.setBalance(95L);

    assertEquals(
        RecoveryDecision.RECOVERY_BLOCKED, context.service.recoveryDecision(WALLET_INTENT_ID));
    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertEquals(SagaState.RECOVERY_REQUIRED, result.intent().get().state());
    assertEquals("wallet-snapshot-mismatch", result.diagnosticCode().get());
    WalletRecoverySnapshotV1 lockedSnapshot = context.service.recoverySnapshot();
    assertEquals(1, lockedSnapshot.statuses().size());
    assertEquals(SagaState.RECOVERY_REQUIRED, lockedSnapshot.statuses().get(0).state());
    assertEquals(
        RecoveryDecision.RECOVERY_BLOCKED, lockedSnapshot.statuses().get(0).recoveryDecision());
    assertFalse(lockedSnapshot.statuses().get(0).automaticRecoveryAllowed());
    assertFalse(result.recoveryReasonCode().isPresent());
    assertFalse(result.ledgerErrorCode().isPresent());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void withdrawalDebitedSnapshotAllowsWalletContinuation() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(
        context.ledger, credits(50L), "seed-recovery-withdrawal-cash", 1L);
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

    WalletRecoveryStatusV1 status = context.service.recoverySnapshot().statuses().get(0);

    assertEquals(SagaState.WITHDRAWAL_DEBITED, status.state());
    assertEquals(RecoveryDecision.PENDING_WALLET_CONTINUATION, status.recoveryDecision());
    assertTrue(status.automaticRecoveryAllowed());
    assertEquals(0, context.wallet.applyCalls());

    WalletSagaResult recovered = context.service.recover(WALLET_INTENT_ID);
    WalletSagaResult replay = context.service.execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, recovered.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(120L), context.wallet.balance());
    assertEquals(2, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(WalletSagaOutcome.COMPLETED, replay.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(credits(120L), context.wallet.balance());
  }

  @Test
  void withdrawalDebitedWithoutLedgerTransactionFailsClosed() throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 2L);
    WalletIntent debited =
        WalletIntent.prepared(
                command, credits(20L), context.wallet.observe(ACCOUNT_ID), Money.zero())
            .withState(SagaState.WITHDRAWAL_DEBITED);
    context.journal.save(debited);

    WalletRecoveryStatusV1 status = context.service.recoverySnapshot().statuses().get(0);

    assertEquals(RecoveryDecision.RECOVERY_BLOCKED, status.recoveryDecision());
    assertFalse(status.automaticRecoveryAllowed());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void genericRecoveryLockSaveFailureReportsPersistenceFailureAndOriginalTrigger()
      throws Exception {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared = prepared(context, command, credits(20L));
    context.journal.save(prepared);
    context.wallet.setBalance(95L);
    context.journal.failOnSave(2);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertEquals("wallet-recovery-save-failed", result.diagnosticCode().get());
    assertEquals("wallet-snapshot-mismatch", result.recoveryReasonCode().get());
    assertEquals(SagaState.RECOVERY_REQUIRED, result.intent().get().state());
    assertEquals(SagaState.PREPARED, context.journal.find(WALLET_INTENT_ID).get().state());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void walletThrowAfterMutationRequiresReloadAndNeverDebitsTwice() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.wallet.failNextApplyAfterMutation();
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult first = context.service.execute(command);

    assertEquals(WalletSagaOutcome.WALLET_CALL_FAILED, first.outcome());
    assertEquals(RecoveryDecision.FINALIZE_WITHOUT_WALLET_CALL, first.recoveryDecision().get());
    assertEquals(SagaState.PREPARED, first.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());

    WalletSagaResult second = WalletSagaTestFixtures.service(context).execute(command);

    assertEquals(WalletSagaOutcome.COMPLETED, second.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void reusedIntentIdentityWithDifferentBusinessPayloadIsRejected() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand original =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    assertEquals(WalletSagaOutcome.COMPLETED, context.service.execute(original).outcome());
    WalletSagaCommand conflicting =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(21L), 2L);

    WalletSagaResult result = context.service.execute(conflicting);

    assertEquals(WalletSagaOutcome.INTENT_CONFLICT, result.outcome());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void observationFailureBeforePreparedDoesNotCreateIntentOrWalletCall() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.wallet.failNextObserve();
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.OBSERVATION_FAILED, result.outcome());
    assertEquals(0, context.wallet.applyCalls());
    assertTrue(!context.journal.find(WALLET_INTENT_ID).isPresent());
  }

  @Test
  void pendingIntentBlocksNewAccountSagaAfterObservedSaveFailure() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    context.ledgerPort.failNext(LedgerTransactionKind.DEPOSIT);
    WalletSagaCommand firstCommand =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult first = context.service.execute(firstCommand);

    assertEquals(WalletSagaOutcome.LEDGER_RETRY_REQUIRED, first.outcome());
    assertEquals(SagaState.WALLET_APPLIED, first.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());

    WalletSagaCommand secondCommand =
        WalletSagaCommand.deposit("wallet-intent-2", ACCOUNT_ID, credits(10L), 2L);
    WalletSagaResult second = context.service.execute(secondCommand);

    assertEquals(WalletSagaOutcome.ACCOUNT_SAGA_PENDING, second.outcome());
    assertEquals(WALLET_INTENT_ID, second.intent().get().walletIntentId());
    assertEquals(SagaState.PREPARED, second.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertTrue(context.journal.findAllCalls() >= 1);
  }

  @Test
  void deterministicLedgerRejectionPersistsRecoveryAndBlocksFurtherWork() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(1L), "seed-late", 5L);
    WalletSagaCommand staleCommand =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult rejected = context.service.execute(staleCommand);

    assertEquals(WalletSagaOutcome.LEDGER_REJECTED, rejected.outcome());
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, rejected.ledgerErrorCode().get());
    assertEquals(SagaState.RECOVERY_REQUIRED, rejected.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());

    WalletSagaResult sameIntentRetry = context.service.execute(staleCommand);
    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, sameIntentRetry.outcome());
    assertEquals(1, context.wallet.applyCalls());

    WalletSagaCommand newCommand =
        WalletSagaCommand.deposit("wallet-intent-2", ACCOUNT_ID, credits(10L), 6L);
    WalletSagaResult blocked = context.service.execute(newCommand);

    assertEquals(WalletSagaOutcome.ACCOUNT_SAGA_PENDING, blocked.outcome());
    assertEquals(WALLET_INTENT_ID, blocked.intent().get().walletIntentId());
    assertEquals(SagaState.RECOVERY_REQUIRED, blocked.intent().get().state());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void deterministicLedgerRejectionCodeSurvivesServiceReconstruction() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(1L), "seed-late", 5L);
    WalletSagaCommand staleCommand =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult first = context.service.execute(staleCommand);
    WalletSagaResult reloaded = WalletSagaTestFixtures.service(context).execute(staleCommand);

    assertEquals(WalletSagaOutcome.LEDGER_REJECTED, first.outcome());
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, first.ledgerErrorCode().get());
    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, reloaded.outcome());
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, reloaded.ledgerErrorCode().get());
    assertEquals("wallet-ledger-rejected", reloaded.diagnosticCode().get());
    assertEquals(
        LedgerErrorCode.NON_MONOTONIC_TICK,
        context.journal.find(WALLET_INTENT_ID).get().ledgerRejectionCode().get());
  }

  @Test
  void failedRecoveryLockSaveStillRetainsLedgerErrorAndAccountWriteLock() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaTestFixtures.seedCash(context.ledger, credits(1L), "seed-late", 5L);
    context.journal.failOnSave(2);
    WalletSagaCommand staleCommand =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);

    WalletSagaResult rejected = context.service.execute(staleCommand);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, rejected.outcome());
    assertEquals(LedgerErrorCode.NON_MONOTONIC_TICK, rejected.ledgerErrorCode().get());
    assertEquals(SagaState.RECOVERY_REQUIRED, rejected.intent().get().state());
    assertEquals(SagaState.PREPARED, context.journal.find(WALLET_INTENT_ID).get().state());
    assertFalse(context.journal.find(WALLET_INTENT_ID).get().ledgerRejectionCode().isPresent());

    WalletSagaCommand newCommand =
        WalletSagaCommand.deposit("wallet-intent-2", ACCOUNT_ID, credits(10L), 6L);
    WalletSagaResult blocked = context.service.execute(newCommand);

    assertEquals(WalletSagaOutcome.ACCOUNT_SAGA_PENDING, blocked.outcome());
    assertEquals(WALLET_INTENT_ID, blocked.intent().get().walletIntentId());
    assertEquals(1, context.wallet.applyCalls());
    assertEquals(1, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void commandForDifferentBoundAccountIsRejectedBeforeAnyWork() {
    WalletSagaTestFixtures.TestContext context = WalletSagaTestFixtures.context(100L);
    WalletSagaCommand command =
        WalletSagaCommand.deposit("other-intent", "other-account", credits(20L), 1L);

    WalletSagaResult result = context.service.execute(command);

    assertEquals(WalletSagaOutcome.ACCOUNT_MISMATCH, result.outcome());
    assertEquals(0, context.wallet.applyCalls());
    assertEquals(0, context.ledger.snapshot(ACCOUNT_ID).transactionCount());
    assertEquals(0, context.journal.findAllCalls());
  }

  private static WalletIntent prepared(
      WalletSagaTestFixtures.TestContext context,
      WalletSagaCommand command,
      Money expectedDeposit) {
    try {
      return WalletIntent.prepared(
          command, expectedDeposit, context.wallet.observe(ACCOUNT_ID), Money.zero());
    } catch (Exception exception) {
      throw new AssertionError(exception);
    }
  }

  private static WalletIntent intermediateIntent(
      WalletSagaTestFixtures.TestContext context, SagaState state) throws Exception {
    WalletSagaCommand command =
        state == SagaState.REPAYMENT_COMMITTED
            ? WalletSagaCommand.repayLiabilities(
                WALLET_INTENT_ID,
                ACCOUNT_ID,
                WalletSagaTestFixtures.REPAYMENT_INTENT_ID,
                credits(20L),
                1L)
            : WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared =
        WalletIntent.prepared(
            command, credits(20L), context.wallet.observe(ACCOUNT_ID), Money.zero());
    switch (state) {
      case WALLET_APPLIED:
        return prepared.withObservedDelta(credits(20L));
      case DEPOSIT_COMMITTED:
        return prepared.withObservedDelta(credits(20L)).withState(SagaState.DEPOSIT_COMMITTED);
      case REPAYMENT_COMMITTED:
        return prepared
            .withObservedDelta(credits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.REPAYMENT_COMMITTED);
      default:
        throw new IllegalArgumentException("Unsupported intermediate state: " + state);
    }
  }

  private static Stream<Arguments> intermediateStates() {
    return Stream.of(
        Arguments.of(SagaState.WALLET_APPLIED),
        Arguments.of(SagaState.DEPOSIT_COMMITTED),
        Arguments.of(SagaState.REPAYMENT_COMMITTED));
  }

  private static WalletIntent terminalIntent(
      WalletSagaTestFixtures.TestContext context, SagaState state) {
    WalletSagaCommand command =
        WalletSagaCommand.deposit(WALLET_INTENT_ID, ACCOUNT_ID, credits(20L), 1L);
    WalletIntent prepared = prepared(context, command, credits(20L));
    switch (state) {
      case COMPLETED:
        return prepared
            .withObservedDelta(credits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.COMPLETED);
      case PARTIALLY_APPLIED:
        return prepared
            .withObservedDelta(credits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.PARTIALLY_APPLIED);
      case FAILED_NO_SIDE_EFFECT:
        return prepared.withState(SagaState.FAILED_NO_SIDE_EFFECT);
      default:
        throw new IllegalArgumentException("Unsupported terminal state: " + state);
    }
  }

  private static Stream<Arguments> terminalStates() {
    return Stream.of(
        Arguments.of(SagaState.COMPLETED),
        Arguments.of(SagaState.PARTIALLY_APPLIED),
        Arguments.of(SagaState.FAILED_NO_SIDE_EFFECT));
  }
}
