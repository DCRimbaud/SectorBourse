/*
 * 测试职责：验证 wallet-saga 意图 journal 的 canonical 持久化。
 * 边界：不读取活动钱包，不执行转账或任何 wallet side effect。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletIntent;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;
import org.sectorbourse.contracts.wallet.WalletSnapshot;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletSagaJournal;

/** wallet-saga journal canonical 持久化测试。 */
class WalletIntentJournalCodecTest {
  private static final String ACCOUNT_ID = "player";

  @Test
  void roundTripsEveryDurableWalletStateAndSortsIntents() {
    WalletIntent prepared = prepared("wallet-b", 20L, 1L);
    WalletIntent applied = prepared("wallet-c", 20L, 1L).withObservedDelta(Money.ofCredits(20L));
    WalletIntent depositCommitted =
        prepared("wallet-d", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED);
    WalletIntent completed =
        prepared("wallet-i", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.COMPLETED);
    WalletIntent partial =
        prepared("wallet-j", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withState(SagaState.DEPOSIT_COMMITTED)
            .withState(SagaState.PARTIALLY_APPLIED);
    WalletIntent failed = prepared("wallet-e", 20L, 1L).withState(SagaState.FAILED_NO_SIDE_EFFECT);
    WalletIntent recoveryBeforeApply =
        prepared("wallet-f", 20L, 1L).withRecoveryRequired("wallet-snapshot-mismatch");
    WalletIntent recoveryAfterApply =
        prepared("wallet-g", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withRecoveryRequired("wallet-snapshot-mismatch");
    WalletIntent recoveryWithLedgerRejection =
        prepared("wallet-h", 20L, 1L)
            .withObservedDelta(Money.ofCredits(20L))
            .withLedgerRejection(LedgerErrorCode.NON_MONOTONIC_TICK, "wallet-ledger-rejected");
    WalletIntent repaymentCommitted = repaymentCommitted("wallet-a");
    WalletIntent withdrawalCommitted = withdrawalCommitted("wallet-k");
    WalletIntent withdrawalDebited = withdrawalDebited("wallet-l");
    WalletIntent withdrawalCompleted =
        withdrawalCommitted("wallet-m").withState(SagaState.COMPLETED);
    WalletIntent withdrawalPartial =
        withdrawalCommitted("wallet-n").withState(SagaState.PARTIALLY_APPLIED);

    WalletSagaJournalSnapshotV1 snapshot =
        new WalletSagaJournalSnapshotV1(
            Arrays.asList(
                prepared,
                applied,
                depositCommitted,
                completed,
                partial,
                failed,
                recoveryBeforeApply,
                recoveryAfterApply,
                recoveryWithLedgerRejection,
                repaymentCommitted,
                withdrawalCommitted,
                withdrawalDebited,
                withdrawalCompleted,
                withdrawalPartial));
    String encoded = WalletIntentJournalCodec.encode(snapshot);
    WalletSagaJournalSnapshotV1 decoded = WalletIntentJournalCodec.decode(encoded);

    assertEquals(snapshot, decoded);
    assertEquals("wallet-a", decoded.intents().get(0).walletIntentId());
    assertEquals(14, decoded.intents().size());
  }

  @Test
  void rejectsTamperedSnapshotHashAndIntentPayload() {
    WalletIntent intent = prepared("wallet-a", 20L, 1L);
    String encoded =
        WalletIntentJournalCodec.encode(new WalletSagaJournalSnapshotV1(Arrays.asList(intent)));

    String changedHash =
        encoded.replaceFirst(
            "\"snapshot_hash\":\"sha256:[0-9a-f]{64}\"",
            "\"snapshot_hash\":\"sha256:" + repeat("0", 64) + "\"");
    assertThrows(
        IllegalArgumentException.class, () -> WalletIntentJournalCodec.decode(changedHash));

    String changedAmount =
        encoded.replace(
            "\"expected_deposit_minor_units\":200000", "\"expected_deposit_minor_units\":200001");
    assertThrows(
        IllegalArgumentException.class, () -> WalletIntentJournalCodec.decode(changedAmount));
  }

  @Test
  void rejectsDuplicateWalletIntentIdentities() {
    WalletIntent first = prepared("wallet-a", 20L, 1L);
    WalletIntent second = prepared("wallet-a", 30L, 2L);
    assertThrows(
        IllegalArgumentException.class,
        () -> new WalletSagaJournalSnapshotV1(Arrays.asList(first, second)));
  }

  @Test
  void embeddedWalletJournalRoundTripsInsideGenerationJournal() {
    OpeningBalanceIntentJournalSnapshotV1 opening =
        new OpeningBalanceIntentJournalSnapshotV1(
            "opening-a",
            Collections.<org.sectorbourse.contracts.opening.OpeningBalanceIntentV1>emptyList());
    WalletSagaJournalSnapshotV1 wallet =
        new WalletSagaJournalSnapshotV1(Arrays.asList(prepared("wallet-embedded", 20L, 1L)));
    SectorBourseJournalSnapshotV1 snapshot = new SectorBourseJournalSnapshotV1(opening, wallet);

    String encoded = SectorBourseJournalCodec.encode(snapshot);
    SectorBourseJournalSnapshotV1 decoded = SectorBourseJournalCodec.decode(encoded);

    assertEquals(snapshot, decoded);
    assertEquals(1, decoded.walletJournal().intents().size());
  }

  @Test
  void inMemoryJournalCapturesAndRestoresCanonicalSnapshot() {
    InMemoryWalletSagaJournal journal = new InMemoryWalletSagaJournal();
    WalletIntent first = prepared("wallet-restore-b", 20L, 1L);
    WalletIntent second = prepared("wallet-restore-a", 30L, 2L);
    journal.save(first);
    journal.save(second);

    WalletSagaJournalSnapshotV1 snapshot = journal.snapshot();
    InMemoryWalletSagaJournal restored = new InMemoryWalletSagaJournal(snapshot);

    assertEquals(snapshot, restored.snapshot());
    assertEquals("wallet-restore-a", restored.findAll().get(0).walletIntentId());
  }

  private static WalletIntent prepared(String intentId, long amount, long tick) {
    WalletSagaCommand command =
        WalletSagaCommand.deposit(intentId, ACCOUNT_ID, Money.ofCredits(amount), tick);
    return WalletIntent.prepared(
        command,
        Money.ofCredits(amount),
        new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
        Money.zero());
  }

  private static WalletIntent repaymentCommitted(String intentId) {
    WalletSagaCommand command =
        WalletSagaCommand.repayLiabilities(
            intentId, ACCOUNT_ID, "repayment-" + intentId, Money.ofCredits(20L), 2L);
    return WalletIntent.prepared(
            command,
            Money.ofCredits(20L),
            new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
            Money.zero())
        .withObservedDelta(Money.ofCredits(20L))
        .withState(SagaState.DEPOSIT_COMMITTED)
        .withState(SagaState.REPAYMENT_COMMITTED);
  }

  private static WalletIntent withdrawalCommitted(String intentId) {
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(intentId, ACCOUNT_ID, Money.ofCredits(20L), 2L);
    return WalletIntent.prepared(
            command,
            Money.ofCredits(20L),
            new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
            Money.zero())
        .withObservedDelta(Money.ofCredits(20L))
        .withState(SagaState.WITHDRAWAL_COMMITTED);
  }

  private static WalletIntent withdrawalDebited(String intentId) {
    WalletSagaCommand command =
        WalletSagaCommand.withdraw(intentId, ACCOUNT_ID, Money.ofCredits(20L), 2L);
    return WalletIntent.prepared(
            command,
            Money.ofCredits(20L),
            new WalletSnapshot(ACCOUNT_ID, Money.ofCredits(100L)),
            Money.zero())
        .withState(SagaState.WITHDRAWAL_DEBITED);
  }

  private static String repeat(String value, int count) {
    StringBuilder result = new StringBuilder(value.length() * count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
