/*
 * 测试职责：验证 fill 适配器 staging 可见性、幂等、冲突和 discard。
 * 关键不变量：候选提交前不可见，discard 后不得残留身份索引或覆盖已提交记录。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.sectorbourse.application.execution.fill.FillStagedCommitCoordinator;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStateMutationV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture.Scenario;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

/** fill 适配器的 staging 可见性、幂等、冲突与 discard 测试。 */
class InMemoryFillStagedAdaptersTest {
  @Test
  void everyFillAdapterConstructorRequiresAnExplicitMutationBarrier() {
    assertConstructorsRequireBarrier(InMemoryFillStagedMarketState.class);
    assertConstructorsRequireBarrier(InMemoryFillStagedAttribution.class);
    assertConstructorsRequireBarrier(InMemoryFillStagedJournal.class);
  }

  @Test
  void onlyTheRuntimeIsPublicAndAdaptersCannotBeConstructedByCallers() {
    assertTrue(Modifier.isPublic(InMemoryFillStagedCommitRuntime.class.getModifiers()));
    for (Class<?> adapter :
        new Class<?>[] {
          InMemoryFillStagedMarketState.class,
          InMemoryFillStagedAttribution.class,
          InMemoryFillStagedJournal.class
        }) {
      assertFalse(Modifier.isPublic(adapter.getModifiers()));
      for (Constructor<?> constructor : adapter.getDeclaredConstructors()) {
        assertFalse(Modifier.isPublic(constructor.getModifiers()));
      }
    }
  }

  @Test
  void runtimeRejectsABarrierThatIsNotTheLedgerInstance() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new InMemoryFillStagedCommitRuntime(
                scenario.ledgerPort, scenario.beforeMarket, new ReentrantMutationBarrierV1()));
  }

  @Test
  void runtimeExposesOnlyCommittedReadViewsAndCommitsOneContext() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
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

    assertTrue(runtime.currentMarketState().isPresent());
    assertFalse(runtime.findAttribution(FillStagedCommitTestFixture.IMPACT_RECORD_ID).isPresent());
    assertEquals(FillStagedCommitStatusV1.COMMITTED, runtime.commit(scenario.context).status());
    assertEquals(
        FillStagedCommitTestFixture.IMPACT_RECORD_ID,
        runtime
            .findAttribution(FillStagedCommitTestFixture.IMPACT_RECORD_ID)
            .get()
            .participantImpactRecordId());
    assertTrue(runtime.findJournalEntry(scenario.context.journalIdempotencyKey()).isPresent());
    assertTrue(runtime.findRecord(scenario.context.journalIdempotencyKey()).isPresent());
    assertTrue(
        runtime
            .findCommittedTransaction(
                FillStagedCommitTestFixture.ACCOUNT_ID,
                FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID)
            .isPresent());
  }

  @Test
  void unboundImpactTransitionPortRejectsFillWithoutVisibleMutation() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    InMemoryFillStagedCommitRuntime runtime =
        new InMemoryFillStagedCommitRuntime(
            scenario.ledgerPort, scenario.beforeMarket, scenario.mutationBarrier);

    FillStagedCommitStatusV1 status = runtime.commit(scenario.context).status();

    assertEquals(FillStagedCommitStatusV1.REJECTED, status);
    assertEquals(scenario.beforeMarket, runtime.currentMarketState().get());
    assertEquals(0, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void unboundFillStateTransitionPortRejectsAfterImpactWithoutVisibleMutation() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedMarketStatePort.PriceTransitionPortV1 impactOnly =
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
            throw new AssertionError("price transition must not run for a fill-state-only port");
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
            impactOnly);

    FillStagedCommitStatusV1 status = runtime.commit(scenario.context).status();

    assertEquals(FillStagedCommitStatusV1.REJECTED, status);
    assertEquals(scenario.beforeMarket, runtime.currentMarketState().get());
    assertEquals(0, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void forgedRecordCannotBypassThePackagePrivateJournal() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record =
        scenario.coordinator().commit(scenario.context).record().get();
    InMemoryFillStagedJournal journal = (InMemoryFillStagedJournal) scenario.journal;
    FillStagedCommitRecordV1 forged =
        (FillStagedCommitRecordV1)
            Proxy.newProxyInstance(
                FillStagedCommitRecordV1.class.getClassLoader(),
                new Class<?>[] {FillStagedCommitRecordV1.class},
                (proxy, method, args) -> {
                  if ("journalEntry".equals(method.getName())) {
                    return record.journalEntry();
                  }
                  return null;
                });

    FillStagedComponentResultV1 result = journal.prepare(record.journalEntry(), forged);

    assertEquals(FillStagedComponentStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, result.reasonCode().get());
  }

  @Test
  void marketPrepareIsInvisibleAndRepeatedPayloadReusesTheCandidate() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedMarketStateMutationV1 mutation =
        new FillStagedMarketStateMutationV1(
            scenario.beforeMarket, FillStagedCommitTestFixture.afterMarketState());

    FillStagedComponentResultV1 first = scenario.market.prepare(mutation);
    FillStagedComponentResultV1 second = scenario.market.prepare(mutation);

    assertEquals(FillStagedComponentStatusV1.PREPARED, first.status());
    assertSame(first, second);
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertTrue(first.candidate().isPresent());

    FillStagedComponentResultV1 committed = scenario.market.commit(first.candidate().get());
    assertEquals(FillStagedComponentStatusV1.COMMITTED, committed.status());
    assertEquals(FillStagedCommitTestFixture.afterMarketState(), scenario.market.current().get());
    assertSame(committed, scenario.market.commit(first.candidate().get()));
    assertEquals(FillStagedComponentStatusV1.COMMITTED, scenario.market.prepare(mutation).status());
  }

  @Test
  void attributionPrepareIsPrivateAndRepeatedPayloadIsIdempotent() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record = commitRecord(scenario);
    FillParticipantImpactRecordV1 attribution = record.attributionRecord();

    InMemoryFillStagedAttribution store =
        new InMemoryFillStagedAttribution(scenario.mutationBarrier);
    FillStagedComponentResultV1 first = store.prepare(attribution);
    FillStagedComponentResultV1 second = store.prepare(attribution);

    assertEquals(FillStagedComponentStatusV1.PREPARED, first.status());
    assertSame(first, second);
    assertFalse(store.find(attribution.participantImpactRecordId()).isPresent());
    assertEquals(
        FillStagedComponentStatusV1.COMMITTED, store.commit(first.candidate().get()).status());
    assertEquals(attribution, store.find(attribution.participantImpactRecordId()).get());
    assertEquals(FillStagedComponentStatusV1.COMMITTED, store.prepare(attribution).status());
  }

  @Test
  void attributionConflictingPayloadAndDiscardAreStableRejections() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record = commitRecord(scenario);
    FillParticipantImpactRecordV1 original = record.attributionRecord();
    InMemoryFillStagedAttribution store =
        new InMemoryFillStagedAttribution(scenario.mutationBarrier);
    FillStagedComponentResultV1 first = store.prepare(original);
    store.commit(first.candidate().get());
    FillParticipantImpactRecordV1 conflict =
        new FillParticipantImpactRecordV1(
            original.participantImpactRecordId(),
            "different-fill",
            original.generationId(),
            original.instrumentId(),
            original.tick(),
            original.dayId(),
            original.participantLiquidityInputHash(),
            original.marketBaseSnapshotHash(),
            original.fillQuantity(),
            original.fillPrice(),
            original.tickConsumedBefore(),
            original.tickConsumedAfter(),
            original.dayConsumedBefore(),
            original.dayConsumedAfter(),
            original.permanentImpactBefore(),
            original.permanentImpactAfter(),
            original.inventoryPressureBefore(),
            original.inventoryPressureAfter(),
            original.snapshotBeforeHash(),
            original.snapshotAfterHash(),
            original.dayStateBeforeHash(),
            original.dayStateAfterHash(),
            original.impactStateBeforeHash(),
            original.impactStateAfterHash(),
            original.ledgerTransactionId());

    FillStagedComponentResultV1 rejected = store.prepare(conflict);
    assertEquals(FillStagedComponentStatusV1.REJECTED, rejected.status());
    assertEquals(FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT, rejected.reasonCode().get());

    FillParticipantImpactRecordV1 discardedRecord =
        new FillParticipantImpactRecordV1(
            "discard-record",
            "discard-fill",
            original.generationId(),
            original.instrumentId(),
            original.tick(),
            original.dayId(),
            original.participantLiquidityInputHash(),
            original.marketBaseSnapshotHash(),
            original.fillQuantity(),
            original.fillPrice(),
            original.tickConsumedBefore(),
            original.tickConsumedAfter(),
            original.dayConsumedBefore(),
            original.dayConsumedAfter(),
            original.permanentImpactBefore(),
            original.permanentImpactAfter(),
            original.inventoryPressureBefore(),
            original.inventoryPressureAfter(),
            original.snapshotBeforeHash(),
            original.snapshotAfterHash(),
            original.dayStateBeforeHash(),
            original.dayStateAfterHash(),
            original.impactStateBeforeHash(),
            original.impactStateAfterHash(),
            original.ledgerTransactionId());
    FillStagedComponentResultV1 discarded = store.prepare(discardedRecord);
    store.discard(discarded.candidate().get());
    assertEquals(
        FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT,
        store.commit(discarded.candidate().get()).reasonCode().get());
  }

  @Test
  void journalPrepareIsPrivateAndRepeatedPayloadReusesTheCandidate() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record = commitRecord(scenario);
    InMemoryFillStagedJournal store = new InMemoryFillStagedJournal(scenario.mutationBarrier);

    FillStagedComponentResultV1 first = store.prepare(record.journalEntry(), record);
    FillStagedComponentResultV1 second = store.prepare(record.journalEntry(), record);

    assertEquals(FillStagedComponentStatusV1.PREPARED, first.status());
    assertSame(first, second);
    assertFalse(store.findByKey(record.journalEntry().journalIdempotencyKey()).isPresent());
    assertEquals(
        FillStagedComponentStatusV1.COMMITTED, store.commit(first.candidate().get()).status());
    assertEquals(
        record.journalEntry(),
        store.findByKey(record.journalEntry().journalIdempotencyKey()).get());
    assertEquals(record, store.findRecord(record.journalEntry().journalIdempotencyKey()).get());
    assertEquals(
        FillStagedComponentStatusV1.COMMITTED,
        store.prepare(record.journalEntry(), record).status());
  }

  @Test
  void journalConflictingPayloadAndDiscardAreStableRejections() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record = commitRecord(scenario);
    InMemoryFillStagedJournal store = new InMemoryFillStagedJournal(scenario.mutationBarrier);
    FillStagedComponentResultV1 first = store.prepare(record.journalEntry(), record);
    store.commit(first.candidate().get());
    FillJournalEntryV1 original = record.journalEntry();
    FillJournalEntryV1 conflict =
        new FillJournalEntryV1(
            original.journalIdempotencyKey(),
            "different-fill",
            original.generationId(),
            original.participantLiquidityInputHash(),
            original.marketBaseSnapshotHash(),
            original.ledgerTransactionId(),
            original.participantImpactRecordId(),
            original.proposalId(),
            original.remainderInstructionId().orElse(null),
            original.fillQuantity(),
            original.fillPrice(),
            original.snapshotBeforeHash(),
            original.snapshotAfterHash(),
            original.dayStateBeforeHash(),
            original.dayStateAfterHash(),
            original.impactStateBeforeHash(),
            original.impactStateAfterHash(),
            original.impactTransitionPolicyHash());

    FillStagedComponentResultV1 rejected = store.prepare(conflict, record);
    assertEquals(FillStagedComponentStatusV1.REJECTED, rejected.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, rejected.reasonCode().get());

    InMemoryFillStagedJournal discardedStore =
        new InMemoryFillStagedJournal(scenario.mutationBarrier);
    FillStagedComponentResultV1 discarded = discardedStore.prepare(record.journalEntry(), record);
    discardedStore.discard(discarded.candidate().get());
    assertEquals(
        FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT,
        discardedStore.commit(discarded.candidate().get()).reasonCode().get());
  }

  @Test
  void forgedCandidateWithSameVisibleIdIsRejectedByEveryAdapter() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitRecordV1 record = commitRecord(scenario);
    InMemoryFillStagedAttribution attribution =
        new InMemoryFillStagedAttribution(scenario.mutationBarrier);
    InMemoryFillStagedJournal journal = new InMemoryFillStagedJournal(scenario.mutationBarrier);

    FillStagedComponentResultV1 marketPrepared =
        scenario.market.prepare(
            new FillStagedMarketStateMutationV1(scenario.beforeMarket, record.afterMarketState()));
    FillStagedComponentResultV1 attributionPrepared =
        attribution.prepare(record.attributionRecord());
    FillStagedComponentResultV1 journalPrepared = journal.prepare(record.journalEntry(), record);

    assertForgedCandidateRejected(
        scenario.market, marketPrepared, FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    assertForgedCandidateRejected(
        attribution, attributionPrepared, FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
    assertForgedCandidateRejected(
        journal, journalPrepared, FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
  }

  private static FillStagedCommitRecordV1 commitRecord(Scenario scenario) {
    FillStagedCommitCoordinator coordinator = scenario.coordinator();
    return coordinator.commit(scenario.context).record().get();
  }

  private static void assertForgedCandidateRejected(
      Object adapter,
      FillStagedComponentResultV1 prepared,
      FillStagedCommitReasonCodeV1 expectedReason) {
    FillStagedComponentCandidateV1 original = prepared.candidate().get();
    FillStagedComponentCandidateV1 forged =
        new FillStagedComponentCandidateV1(original.kind(), original.candidateId());
    FillStagedComponentResultV1 rejection;
    if (adapter instanceof InMemoryFillStagedMarketState) {
      rejection = ((InMemoryFillStagedMarketState) adapter).commit(forged);
    } else if (adapter instanceof InMemoryFillStagedAttribution) {
      rejection = ((InMemoryFillStagedAttribution) adapter).commit(forged);
    } else {
      rejection = ((InMemoryFillStagedJournal) adapter).commit(forged);
    }
    assertEquals(FillStagedComponentStatusV1.REJECTED, rejection.status());
    assertEquals(expectedReason, rejection.reasonCode().get());
  }

  private static void assertConstructorsRequireBarrier(Class<?> type) {
    for (java.lang.reflect.Constructor<?> constructor : type.getDeclaredConstructors()) {
      boolean hasBarrier = false;
      for (Class<?> parameterType : constructor.getParameterTypes()) {
        hasBarrier |= parameterType == MutationBarrierV1.class;
      }
      assertTrue(hasBarrier, type.getSimpleName());
    }
  }
}
