/*
 * 职责：钱包日志适配器的耐用性和恢复锁定测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.accounting.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalDurabilityPort;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.contracts.wallet.WalletSnapshot;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** 钱包日志适配器的耐用性和恢复锁定测试。 */
class DurableWalletSagaJournalTest {
  private static final String ACCOUNT_ID = WalletSagaTestFixtures.ACCOUNT_ID;
  private static final String INTENT_ID = "wallet-durable-1";

  @Test
  void persistsChangedIntentBeforeSaveReturns() throws Exception {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    DurableWalletSagaJournal journal = journal(checkpoint);
    WalletIntent intent = prepared(INTENT_ID, 20L, 1L);

    journal.save(intent);

    assertEquals(1, checkpoint.calls);
    assertEquals(1, checkpoint.lastSnapshot.get().intents().size());
    assertEquals(intent, journal.find(INTENT_ID).get());
  }

  @Test
  void identicalReplacementDoesNotCreateAnotherGeneration() throws Exception {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    DurableWalletSagaJournal journal = journal(checkpoint);
    WalletIntent intent = prepared(INTENT_ID, 20L, 1L);

    journal.save(intent);
    journal.save(intent);

    assertEquals(1, checkpoint.calls);
  }

  @Test
  void terminalCacheEscalatesNextJournalOnlyCheckpointToAccountsAndJournal() throws Exception {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    DurableWalletSagaJournal journal = journal(checkpoint);
    WalletIntent first = prepared(INTENT_ID, 20L, 1L);

    journal.save(first, WalletPersistenceScopeV1.JOURNAL_ONLY);
    journal.saveTerminalRecoverable(
        first
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.COMPLETED));
    journal.save(prepared("wallet-durable-2", 10L, 2L), WalletPersistenceScopeV1.JOURNAL_ONLY);

    assertEquals(
        Arrays.asList(
            WalletPersistenceScopeV1.JOURNAL_ONLY, WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL),
        checkpoint.scopes);
  }

  @Test
  void checkpointFailureLatchesReadsWritesAndSnapshots() {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    checkpoint.failNext = true;
    DurableWalletSagaJournal journal = journal(checkpoint);

    assertThrows(WalletSagaPortException.class, () -> journal.save(prepared(INTENT_ID, 20L, 1L)));
    assertTrue(journal.isWriteLocked());
    assertThrows(WalletSagaPortException.class, () -> journal.find(INTENT_ID));
    assertThrows(WalletSagaPortException.class, journal::findAll);
    assertThrows(IllegalStateException.class, journal::snapshot);
  }

  @Test
  void checkpointFailurePreventsWalletAndLedgerSideEffects() {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    checkpoint.failNext = true;
    DurableWalletSagaJournal journal = journal(checkpoint);
    WalletSagaTestFixtures.ScriptedWalletPort wallet =
        new WalletSagaTestFixtures.ScriptedWalletPort(100L);
    InMemoryLedgerService ledger =
        new InMemoryLedgerService(TestLedgerSnapshotDigestPortV1.INSTANCE);
    WalletSagaTestFixtures.seedCash(ledger, Money.ofCredits(1L), "durable-seed", 0L);
    int transactionCountBefore = ledger.snapshot(ACCOUNT_ID).transactionCount();
    WalletSagaService service =
        new WalletSagaService(
            wallet,
            journal,
            new InMemoryLedgerWalletPort(ledger, ACCOUNT_ID),
            ignored -> Money.zero(),
            ACCOUNT_ID);

    WalletSagaResult result =
        service.execute(WalletSagaCommand.deposit(INTENT_ID, ACCOUNT_ID, Money.ofCredits(20L), 1L));
    assertEquals(
        WalletSagaOutcome.PREPARED_SAVE_FAILED,
        result.outcome(),
        result.diagnosticCode().orElse("missing diagnostic"));
    assertEquals(0, wallet.applyCalls());
    assertEquals(transactionCountBefore, ledger.snapshot(ACCOUNT_ID).transactionCount());
  }

  @Test
  void restoresInitialSnapshotWithoutCreatingAnewCheckpoint() throws Exception {
    RecordingCheckpoint checkpoint = new RecordingCheckpoint();
    WalletIntent intent = prepared(INTENT_ID, 20L, 1L);
    DurableWalletSagaJournal journal =
        new DurableWalletSagaJournal(
            new WalletSagaJournalSnapshotV1(Collections.singletonList(intent)), checkpoint);

    assertEquals(intent, journal.find(INTENT_ID).get());
    assertEquals(0, checkpoint.calls);
  }

  private static DurableWalletSagaJournal journal(RecordingCheckpoint checkpoint) {
    return new DurableWalletSagaJournal(
        new WalletSagaJournalSnapshotV1(Collections.<WalletIntent>emptyList()), checkpoint);
  }

  private static WalletIntent prepared(String intentId, long amount, long tick) {
    return WalletIntent.prepared(
        WalletSagaCommand.deposit(intentId, ACCOUNT_ID, Money.ofCredits(amount), tick),
        Money.ofCredits(amount),
        new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
        Money.zero());
  }

  /** 具有一次性故障注入的确定性检查点记录器。 */
  private static final class RecordingCheckpoint implements WalletSagaJournalDurabilityPort {
    private int calls;
    private boolean failNext;
    private Optional<WalletSagaJournalSnapshotV1> lastSnapshot = Optional.empty();
    private final List<WalletPersistenceScopeV1> scopes = new ArrayList<WalletPersistenceScopeV1>();

    @Override
    public void checkpoint(WalletSagaJournalSnapshotV1 snapshot, WalletPersistenceScopeV1 scope)
        throws WalletSagaPortException {
      calls++;
      if (failNext) {
        failNext = false;
        throw new WalletSagaPortException("injected wallet-journal checkpoint failure");
      }
      lastSnapshot = Optional.of(snapshot);
      scopes.add(scope);
    }
  }
}
