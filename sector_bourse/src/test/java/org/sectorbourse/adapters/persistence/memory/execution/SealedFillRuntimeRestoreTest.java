/*
 * 测试职责：验证 single-lane 与 portfolio 从 sealed v5 恢复近期窗口、保留归档并禁止普通捕获丢前缀。
 * 边界：只构造进程内真实 committed fill，不切换生产 mapper，也不读取正式存档。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitParticipantV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3PermitV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillRecordSealV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** sealed fill runtime 近期恢复、归档保留与 fail-closed 捕获回归。 */
class SealedFillRuntimeRestoreTest {
  @Test
  void singleLaneRestoreKeepsArchiveAndRejectsTruncatedOrdinaryCapture() {
    RestoreFixture fixture = fiveFillFixture();
    RuntimeFillSnapshotV1 full = fixture.runtime.fillRuntime.captureSnapshot();
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, 4);

    InMemoryFillStagedCommitRuntime restored =
        InMemoryFillStagedCommitRuntime.restoreSealedSnapshot(
            fixture.runtime.staging,
            sealed,
            fixture.runtime.barrier,
            fixture.runtime.lotStore,
            fixture.runtime.stage3Authority,
            TestMarketPriceTransitionPortV1.INSTANCE);

    assertEquals(
        sealed.currentMarketState(),
        restored.currentMarketState().orElseThrow(AssertionError::new));
    assertEquals(sealed.archivedRecords(), restored.archivedRecords());
    RuntimeFillRecordSealV1 archived = sealed.archivedRecords().seals().get(0);
    assertTrue(restored.findArchivedRecord(archived.journalIdempotencyKey()).isPresent());
    assertTrue(restored.findArchivedRecordByFillId(archived.fillId()).isPresent());
    FillStagedCommitRecordV1 retained = sealed.retainedRecords().get(0);
    assertTrue(restored.findRecord(retained.journalEntry().journalIdempotencyKey()).isPresent());
    assertEquals(sealed, restored.captureSealedSnapshot());
    assertThrows(IllegalStateException.class, restored::captureSnapshot);
  }

  @Test
  void portfolioRestoreKeepsLaneArchivesAndRejectsWrongConfiguration() {
    RestoreFixture fixture = fiveFillFixture();
    RuntimeFillSnapshotV1 fullLane = fixture.runtime.fillRuntime.captureSnapshot();
    String instrumentId = fullLane.marketHistory().get(0).snapshot().instrumentId();
    RuntimeFillPortfolioSnapshotV1 fullPortfolio =
        new RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, fullLane));
    RuntimeFillSealedPortfolioSnapshotV1 sealed =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(fullPortfolio, 4);
    MarketRuntimeConfigurationV1 configuration =
        new MarketRuntimeConfigurationV1(instrumentId, false, 1, true, false);

    InMemoryFillStagedCommitRuntimePortfolio restored =
        InMemoryFillStagedCommitRuntimePortfolio.restoreSealedSnapshot(
            fixture.runtime.staging,
            sealed,
            fixture.runtime.barrier,
            fixture.runtime.lotStore,
            fixture.runtime.stage3Authority,
            configuration,
            TestMarketPriceTransitionPortV1.INSTANCE);

    assertEquals(sealed, restored.captureSealedSnapshot());
    assertEquals(sealed.primary().archivedRecords(), restored.archivedRecords(instrumentId));
    assertFalse(restored.archivedRecords(instrumentId).isEmpty());
    assertThrows(IllegalStateException.class, restored::captureSnapshot);
    assertThrows(IllegalArgumentException.class, () -> restored.archivedRecords("unknown-lane"));
    MarketRuntimeConfigurationV1 wrongPrimary =
        new MarketRuntimeConfigurationV1("other-primary", false, 1, true, false);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            InMemoryFillStagedCommitRuntimePortfolio.restoreSealedSnapshot(
                fixture.runtime.staging,
                sealed,
                fixture.runtime.barrier,
                fixture.runtime.lotStore,
                fixture.runtime.stage3Authority,
                wrongPrimary,
                TestMarketPriceTransitionPortV1.INSTANCE));
  }

  @Test
  void restoredArchiveReplaysExactOldRequestAndRejectsArchivedIdentityConflict() {
    RestoreFixture fixture = fiveFillFixture();
    RuntimeFillSnapshotV1 full = fixture.runtime.fillRuntime.captureSnapshot();
    FillStagedCommitRecordV1 original = full.records().get(0);
    assertTrue(original.stage3Evidence().isPresent());
    RuntimeFillSealedSnapshotV1 sealed = RuntimeFillSealedSnapshotV1.fromFull(full, 4);
    assertTrue(sealed.archivedRecords().matches(original));

    InMemoryFillStagedCommitRuntime restored =
        InMemoryFillStagedCommitRuntime.restoreSealedSnapshot(
            fixture.runtime.staging,
            sealed,
            fixture.runtime.barrier,
            fixture.runtime.lotStore,
            fixture.runtime.stage3Authority,
            TestMarketPriceTransitionPortV1.INSTANCE);
    FillStagedCommitParticipantV1 participant = new PassThroughParticipant(fixture.runtime.barrier);

    FillStagedCommitContextV1 exact =
        archivedContext(
            original,
            original.ledgerTransaction(),
            original.journalEntry().journalIdempotencyKey());
    FillStagedCommitStage3PermitV1 exactPermit =
        fixture.runtime.stage3Authority.issuePermit(
            exact, participant, original.stage3Evidence().get());
    FillStagedCommitResultV1 replayed = restored.commitStage3(exactPermit);

    assertEquals(FillStagedCommitStatusV1.REPLAYED, replayed.status());
    assertEquals(original, replayed.record().orElseThrow(AssertionError::new));
    assertEquals(sealed, restored.captureSealedSnapshot());

    LedgerTransaction conflictTransaction =
        copyWithTransactionId(
            original.ledgerTransaction(),
            "conflict-" + original.ledgerTransaction().transactionId());
    FillStagedCommitContextV1 conflict =
        archivedContext(
            original,
            conflictTransaction,
            FillStagedCommitContextV1.canonicalJournalIdempotencyKey(
                original.generationId(),
                original.fillId(),
                conflictTransaction.transactionId(),
                original.attributionRecord().participantImpactRecordId()));
    FillStagedCommitStage3PermitV1 conflictPermit =
        fixture.runtime.stage3Authority.issuePermit(
            conflict, participant, original.stage3Evidence().get());
    FillStagedCommitResultV1 rejected = restored.commitStage3(conflictPermit);

    assertEquals(FillStagedCommitStatusV1.REJECTED, rejected.status());
    assertEquals(Optional.of(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT), rejected.reasonCode());
    assertEquals(sealed, restored.captureSealedSnapshot());
  }

  @Test
  void displayHistoryMergePreservesSameTickStatesAndHandlesBoundedRollover() {
    CommittedPriceSampleV1 before = new CommittedPriceSampleV1(1L, 5L, Price.ofRaw(100_000L), 10L);
    CommittedPriceSampleV1 after = new CommittedPriceSampleV1(1L, 5L, Price.ofRaw(100_001L), 11L);
    CommittedPriceSampleV1 next = new CommittedPriceSampleV1(1L, 5L, Price.ofRaw(100_002L), 12L);
    assertEquals(
        asList(before, after, next),
        InMemoryFillStagedCommitRuntime.mergeDisplaySamples(
            asList(before, after), asList(after, next)));

    List<CommittedPriceSampleV1> fullPersisted =
        sampleRange(0L, 0L, RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES);
    List<CommittedPriceSampleV1> fullCurrent =
        sampleRange(
            RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES + 1L,
            0L,
            RuntimeFillSealedSnapshotV1.MAX_DISPLAY_HISTORY_SAMPLES);
    assertEquals(
        fullCurrent,
        InMemoryFillStagedCommitRuntime.mergeDisplaySamples(fullPersisted, fullCurrent));

    assertThrows(
        IllegalStateException.class,
        () ->
            InMemoryFillStagedCommitRuntime.mergeDisplaySamples(
                sampleRange(0L, 0L, 16), sampleRange(20L, 0L, 8)));
  }

  private static FillStagedCommitContextV1 archivedContext(
      FillStagedCommitRecordV1 record,
      LedgerTransaction transaction,
      String journalIdempotencyKey) {
    FillStagedCommitBudgetStateV1 beforeBudget =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedBefore(),
            record.attributionRecord().dayConsumedBefore(),
            record.beforeMarketState().impactState().lastFillSeq());
    FillStagedCommitBudgetStateV1 afterBudget =
        new FillStagedCommitBudgetStateV1(
            record.attributionRecord().tick(),
            record.attributionRecord().dayId(),
            record.attributionRecord().tickConsumedAfter(),
            record.attributionRecord().dayConsumedAfter(),
            record.afterMarketState().impactState().lastFillSeq());
    return new FillStagedCommitContextV1(
        record.fillId(),
        record.accountId(),
        record.generationId(),
        record.journalEntry().participantLiquidityInputHash(),
        record.journalEntry().marketBaseSnapshotHash(),
        beforeBudget,
        afterBudget,
        record.beforeMarketState(),
        record.afterMarketState().impactState(),
        record.impactTransitionPolicy(),
        record.attributionRecord().fillQuantity(),
        record.attributionRecord().fillPrice(),
        record.fee(),
        record.intent(),
        record.proposal(),
        record.remainderInstruction().orElse(null),
        transaction,
        LedgerPartitionVersion.of(record.journalEntry().expectedLedgerVersion()),
        record.attributionRecord().participantImpactRecordId(),
        journalIdempotencyKey);
  }

  private static LedgerTransaction copyWithTransactionId(
      LedgerTransaction source, String transactionId) {
    return new LedgerTransaction(
        transactionId,
        source.accountId(),
        source.idempotencyKey(),
        source.tick(),
        source.kind(),
        source.status(),
        source.sourceEventId().orElse(null),
        source.sourceBusinessKey().orElse(null),
        source.terminationBatchIdentityHash().orElse(null),
        source.settlementCashflowVersion().orElse(0),
        source.postings());
  }

  private static RestoreFixture fiveFillFixture() {
    CashOrderTestFixture runtime = new CashOrderTestFixture(policy());
    runtime.seedCash(10_000_000L);
    for (int index = 0; index < 5; index++) {
      OrderResultV1 submitted =
          runtime.application.submit(
              runtime.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "restore-order-%02d", index),
                  index));
      OrderV2 order = submitted.orderView().orElseThrow(AssertionError::new).order();
      OrderResultV1 filled =
          runtime.application.processTick(
              runtime.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "restore-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    return new RestoreFixture(runtime);
  }

  private static List<CommittedPriceSampleV1> sampleRange(long firstTick, long dayId, int count) {
    List<CommittedPriceSampleV1> samples = new ArrayList<CommittedPriceSampleV1>(count);
    for (int index = 0; index < count; index++) {
      long tick = Math.addExact(firstTick, index);
      samples.add(new CommittedPriceSampleV1(dayId, tick, Price.ofRaw(100_000L + tick), tick));
    }
    return Collections.unmodifiableList(samples);
  }

  private static List<CommittedPriceSampleV1> asList(CommittedPriceSampleV1... samples) {
    List<CommittedPriceSampleV1> result = new ArrayList<CommittedPriceSampleV1>();
    Collections.addAll(result, samples);
    return result;
  }

  private static OrderReservationPolicyV1 policy() {
    return new OrderReservationPolicyV1(
        "sealed-restore-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class RestoreFixture {
    private final CashOrderTestFixture runtime;

    private RestoreFixture(CashOrderTestFixture runtime) {
      this.runtime = runtime;
    }
  }

  private static final class PassThroughParticipant implements FillStagedCommitParticipantV1 {
    private final MutationBarrierV1 mutationBarrier;

    private PassThroughParticipant(MutationBarrierV1 mutationBarrier) {
      this.mutationBarrier = mutationBarrier;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }

    @Override
    public void publish() {}

    @Override
    public void rollback() {}

    @Override
    public boolean matchesCommittedEvidence(FillStagedCommitContextV1 context) {
      return true;
    }

    @Override
    public Optional<String> recoveryEvidence() {
      return Optional.empty();
    }
  }
}
