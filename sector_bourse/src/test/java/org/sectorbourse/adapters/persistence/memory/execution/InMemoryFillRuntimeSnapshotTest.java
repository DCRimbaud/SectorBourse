/*
 * 测试职责：验证 fill-runtime 直接快照、恢复和篡改检测。
 * 边界：只安装完整市场、journal、归因和 ledger 闭包，不执行成交。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** fill-runtime 直接快照与恢复测试。 */
class InMemoryFillRuntimeSnapshotTest {
  @Test
  void fillSnapshotRestoresMarketHistoryJournalAttributionAndLedgerEvidence() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime source =
        new InMemoryFillStagedCommitRuntime(
            scenario.ledgerPort,
            scenario.beforeMarket,
            scenario.mutationBarrier,
            null,
            scenario.context.impactTransitionPolicy(),
            null,
            null,
            TestMarketPriceTransitionPortV1.INSTANCE);
    assertEquals(FillStagedCommitStatusV1.COMMITTED, source.commit(scenario.context).status());

    RuntimeFillSnapshotV1 snapshot = source.captureSnapshot();
    assertEquals(2, snapshot.marketHistory().size());
    assertEquals(1, snapshot.records().size());
    FillStagedCommitRecordV1 record = snapshot.records().get(0);

    InMemoryFillStagedCommitRuntime restored =
        InMemoryFillStagedCommitRuntime.restoreSnapshot(
            scenario.ledgerPort,
            snapshot,
            scenario.mutationBarrier,
            null,
            null,
            TestMarketPriceTransitionPortV1.INSTANCE);

    assertEquals(snapshot, restored.captureSnapshot());
    assertNotNull(restored.findJournalEntry(record.journalEntry().journalIdempotencyKey()).get());
    assertEquals(
        record.attributionRecord(),
        restored.findAttribution(record.attributionRecord().participantImpactRecordId()).get());
    assertEquals(record, restored.findRecord(record.journalEntry().journalIdempotencyKey()).get());
    assertEquals(record, restored.findRecordByFillId(record.fillId()).get());
    assertEquals(
        record.ledgerTransaction(),
        restored
            .findCommittedTransaction(
                record.accountId(), record.ledgerTransaction().transactionId())
            .get());
    assertEquals(FillStagedCommitStatusV1.REPLAYED, restored.commit(scenario.context).status());
  }

  @Test
  void fillSnapshotRestoreRejectsMissingCommittedLedgerTransaction() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime source = committedRuntime(scenario);
    RuntimeFillSnapshotV1 snapshot = source.captureSnapshot();
    InMemoryLedgerStaging emptyLedger =
        new InMemoryLedgerStaging(
            new InMemoryLedgerService(
                scenario.mutationBarrier, TestLedgerSnapshotDigestPortV1.INSTANCE),
            scenario.context.generationId(),
            scenario.mutationBarrier);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            InMemoryFillStagedCommitRuntime.restoreSnapshot(
                emptyLedger,
                snapshot,
                scenario.mutationBarrier,
                null,
                null,
                TestMarketPriceTransitionPortV1.INSTANCE));
  }

  @Test
  void fillSnapshotRejectsPolicyAndMarketHistoryTamper() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime source = committedRuntime(scenario);
    RuntimeFillSnapshotV1 snapshot = source.captureSnapshot();
    FillImpactTransitionPolicyV1 changedPolicy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(999_999L),
            RateBps.ofMinorUnits(20L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            scenario.context.impactTransitionPolicy().mathAlgorithmVersion());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSnapshotV1(snapshot.marketHistory(), snapshot.records(), changedPolicy));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSnapshotV1(
                Collections.singletonList(snapshot.marketHistory().get(0)),
                snapshot.records(),
                snapshot.impactTransitionPolicy()));
  }

  @Test
  void marketOnlyTickAdvanceIsSnapshotAndVersionTamperRejected() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime source = committedRuntime(scenario);
    FillStagedCommitMarketStateV1 advanced = source.advanceSnapshotToNextTick().get();
    RuntimeFillSnapshotV1 snapshot = source.captureSnapshot();
    assertEquals(3, snapshot.marketHistory().size());
    assertEquals(1, snapshot.records().size());

    LiquidityDayState nextDay = advanced.dayState();
    LiquidityDayState tamperedDay =
        nextDay.withProgress(
            nextDay.dailyPlayerConsumed(),
            nextDay.tickCursor(),
            nextDay.lastCommittedFillSeq(),
            Math.addExact(nextDay.stateVersion(), 1L));
    FillStagedCommitMarketStateV1 tampered =
        new FillStagedCommitMarketStateV1(
            advanced.snapshot(),
            tamperedDay,
            advanced.impactState(),
            advanced.instrumentStatus(),
            advanced.availability(),
            advanced.executablePrice());
    List<FillStagedCommitMarketStateV1> tamperedHistory =
        new ArrayList<FillStagedCommitMarketStateV1>(snapshot.marketHistory());
    tamperedHistory.set(2, tampered);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSnapshotV1(
                tamperedHistory, snapshot.records(), snapshot.impactTransitionPolicy()));

    FillStagedCommitMarketStateV1 changedPrice =
        withCleanMark(advanced, Math.addExact(advanced.snapshot().cleanMark().raw(), 1L));
    List<FillStagedCommitMarketStateV1> changedPriceHistory =
        new ArrayList<FillStagedCommitMarketStateV1>(snapshot.marketHistory());
    changedPriceHistory.set(2, changedPrice);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RuntimeFillSnapshotV1(
                changedPriceHistory, snapshot.records(), snapshot.impactTransitionPolicy()));
  }

  @Test
  void marketOnlyTickAdvanceProducesDeterministicNonFlatPricePath() {
    FillStagedCommitTestFixture.Scenario firstScenario =
        FillStagedCommitTestFixture.validScenario();
    FillStagedCommitTestFixture.Scenario secondScenario =
        FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime first = committedRuntime(firstScenario);
    InMemoryFillStagedCommitRuntime second = committedRuntime(secondScenario);
    FillStagedCommitMarketStateV1 before = first.currentMarketState().get();

    FillStagedCommitMarketStateV1 firstAdvanced = first.advanceSnapshotToNextTick().get();
    FillStagedCommitMarketStateV1 secondAdvanced = second.advanceSnapshotToNextTick().get();

    assertEquals(firstAdvanced.snapshot().cleanMark(), secondAdvanced.snapshot().cleanMark());
    assertEquals(firstAdvanced.snapshot().bid(), secondAdvanced.snapshot().bid());
    assertEquals(firstAdvanced.snapshot().ask(), secondAdvanced.snapshot().ask());
    assertNotEquals(before.snapshot().cleanMark(), firstAdvanced.snapshot().cleanMark());
    assertTrue(firstAdvanced.snapshot().bid().compareTo(firstAdvanced.snapshot().cleanMark()) <= 0);
    assertTrue(firstAdvanced.snapshot().cleanMark().compareTo(firstAdvanced.snapshot().ask()) <= 0);
    assertEquals(firstAdvanced.snapshot().cleanMark(), firstAdvanced.executablePrice());
  }

  @Test
  void marketOnlyTickAdvanceUsesInjectedPriceTransitionWithoutJavaFallback() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    AtomicBoolean invoked = new AtomicBoolean();
    FillStagedMarketStatePort.PriceTransitionPortV1 injected =
        new FillStagedMarketStatePort.PriceTransitionPortV1() {
          @Override
          public FillStagedMarketStatePort.PriceTransitionV1 transition(
              String instrumentId,
              String generationId,
              long dayId,
              long nextTick,
              long currentCleanMarkRaw,
              long tickBudgetUnits,
              long spreadBps,
              long effectiveSpreadBps) {
            throw new AssertionError("ABI103 must not be invoked directly by the lane owner");
          }

          @Override
          public ImpactState transitionImpact(
              FillImpactTransitionPolicyV1 policy,
              ImpactState beforeState,
              OrderSide side,
              Quantity fillQuantity,
              Quantity baseVolumeAtOpen,
              String participantInputHash,
              String fillId,
              long tick,
              long fillSequence,
              RateBps realizedPermanentImpact,
              long nextStateVersion) {
            return TestMarketPriceTransitionPortV1.INSTANCE.transitionImpact(
                policy,
                beforeState,
                side,
                fillQuantity,
                baseVolumeAtOpen,
                participantInputHash,
                fillId,
                tick,
                fillSequence,
                realizedPermanentImpact,
                nextStateVersion);
          }

          @Override
          public FillStagedCommitMarketStateV1 transitionFillState(
              FillStagedCommitMarketStateV1 before,
              long beforeBudgetTick,
              Quantity afterTickConsumed,
              Quantity afterDayConsumed,
              long fillSequence,
              ImpactState afterImpactState) {
            return TestMarketPriceTransitionPortV1.INSTANCE.transitionFillState(
                before,
                beforeBudgetTick,
                afterTickConsumed,
                afterDayConsumed,
                fillSequence,
                afterImpactState);
          }

          @Override
          public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick(
              FillStagedCommitMarketStateV1 before) {
            invoked.set(true);
            FillStagedCommitMarketStateV1 template =
                TestMarketPriceTransitionPortV1.INSTANCE
                    .advanceSnapshotToNextTick(before)
                    .orElseThrow(AssertionError::new);
            LiquiditySnapshot old = before.snapshot();
            LiquiditySnapshot progressed = template.snapshot();
            LiquiditySnapshot snapshot =
                LiquiditySnapshot.create(
                    old.schemaVersion(),
                    old.canonicalEncodingVersion(),
                    old.instrumentId(),
                    progressed.tick(),
                    old.dayId(),
                    old.generationId(),
                    Price.ofRaw(100_321L),
                    Price.ofRaw(99_000L),
                    Price.ofRaw(101_000L),
                    old.spreadBps(),
                    old.effectiveSpreadBps(),
                    old.lotSizeUnits(),
                    old.baseVolumeAtOpen(),
                    progressed.tickBudget(),
                    old.dailyPlayerBudget(),
                    old.dailyPlayerConsumed(),
                    old.permanentImpact(),
                    old.temporaryImpactCapBps(),
                    old.permanentImpactCapBps(),
                    old.inventoryPressureBps(),
                    old.inventoryPressureCapBps(),
                    old.impactStateVersion(),
                    old.impactStateHash(),
                    old.liquidityPolicyVersion(),
                    old.liquidityPolicyHash(),
                    old.marketBaseSnapshotHash(),
                    old.participantOpenInputId(),
                    old.participantOpenInputHash(),
                    old.participantLiquidityInputId(),
                    old.participantLiquidityInputHash(),
                    progressed.stateVersion());
            return Optional.of(
                new FillStagedCommitMarketStateV1(
                    snapshot,
                    template.dayState(),
                    before.impactState(),
                    before.instrumentStatus(),
                    before.availability(),
                    Price.ofRaw(100_321L),
                    before.participantContext()));
          }
        };
    InMemoryFillStagedCommitRuntime runtime =
        new InMemoryFillStagedCommitRuntime(
            scenario.ledgerPort,
            scenario.beforeMarket,
            scenario.mutationBarrier,
            null,
            scenario.context.impactTransitionPolicy(),
            null,
            null,
            injected);
    assertEquals(FillStagedCommitStatusV1.COMMITTED, runtime.commit(scenario.context).status());

    FillStagedCommitMarketStateV1 advanced = runtime.advanceSnapshotToNextTick().get();

    assertTrue(invoked.get());
    assertEquals(Price.ofRaw(100_321L), advanced.snapshot().cleanMark());
    assertEquals(Price.ofRaw(99_000L), advanced.snapshot().bid());
    assertEquals(Price.ofRaw(101_000L), advanced.snapshot().ask());
    assertEquals(Price.ofRaw(100_321L), advanced.executablePrice());
  }

  private static InMemoryFillStagedCommitRuntime committedRuntime(
      FillStagedCommitTestFixture.Scenario scenario) {
    InMemoryFillStagedCommitRuntime runtime =
        new InMemoryFillStagedCommitRuntime(
            scenario.ledgerPort,
            scenario.beforeMarket,
            scenario.mutationBarrier,
            null,
            scenario.context.impactTransitionPolicy(),
            null,
            null,
            TestMarketPriceTransitionPortV1.INSTANCE);
    assertEquals(FillStagedCommitStatusV1.COMMITTED, runtime.commit(scenario.context).status());
    return runtime;
  }

  /** 创建一个仅 clean mark 改变、其余字段相同的纯市场状态。 */
  private static FillStagedCommitMarketStateV1 withCleanMark(
      FillStagedCommitMarketStateV1 state, long cleanMarkRaw) {
    LiquiditySnapshot snapshot = state.snapshot();
    LiquiditySnapshot changed =
        LiquiditySnapshot.create(
            snapshot.schemaVersion(),
            snapshot.canonicalEncodingVersion(),
            snapshot.instrumentId(),
            snapshot.tick(),
            snapshot.dayId(),
            snapshot.generationId(),
            Price.ofRaw(cleanMarkRaw),
            snapshot.bid(),
            snapshot.ask(),
            snapshot.spreadBps(),
            snapshot.effectiveSpreadBps(),
            snapshot.lotSizeUnits(),
            snapshot.baseVolumeAtOpen(),
            snapshot.tickBudget(),
            snapshot.dailyPlayerBudget(),
            snapshot.dailyPlayerConsumed(),
            snapshot.permanentImpact(),
            snapshot.temporaryImpactCapBps(),
            snapshot.permanentImpactCapBps(),
            snapshot.inventoryPressureBps(),
            snapshot.inventoryPressureCapBps(),
            snapshot.impactStateVersion(),
            snapshot.impactStateHash(),
            snapshot.liquidityPolicyVersion(),
            snapshot.liquidityPolicyHash(),
            snapshot.marketBaseSnapshotHash(),
            snapshot.participantOpenInputId(),
            snapshot.participantOpenInputHash(),
            snapshot.participantLiquidityInputId(),
            snapshot.participantLiquidityInputHash(),
            snapshot.stateVersion());
    return new FillStagedCommitMarketStateV1(
        changed,
        state.dayState(),
        state.impactState(),
        state.instrumentStatus(),
        state.availability(),
        state.executablePrice());
  }
}
