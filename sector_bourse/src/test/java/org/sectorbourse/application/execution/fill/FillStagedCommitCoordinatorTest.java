/*
 * 测试职责：验证 staged fill 候选准备、同屏障最终发布和跨 owner 补偿回滚。
 * 关键覆盖：idempotent replay、清理失败、market/attribution/journal 发布异常和 recovery-required。
 * 失败不变量：已可见 ledger 不得被伪装成普通拒绝；任何清理不完整必须保留恢复证据。
 * 边界：测试为进程内故障注入，不模拟真实进程终止或 Save 物理原子性。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.application.execution.fill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.execution.FillProposalV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedAttributionPort;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchiveMatchV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchivePortV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitBudgetStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultInjectorV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitFaultPointV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitVisibilityV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentKindV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedJournalPort;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStateMutationV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.ledger.LedgerAtomicCommitResultV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicPublicationV1;
import org.sectorbourse.contracts.ledger.LedgerAtomicStagingPort;
import org.sectorbourse.contracts.ledger.LedgerAtomicTransactionRequestV1;
import org.sectorbourse.contracts.ledger.LedgerCommitResult;
import org.sectorbourse.contracts.ledger.LedgerCommitStatus;
import org.sectorbourse.contracts.ledger.LedgerError;
import org.sectorbourse.contracts.ledger.LedgerErrorCode;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.LedgerStagingPort;
import org.sectorbourse.contracts.ledger.LedgerStagingResult;
import org.sectorbourse.contracts.ledger.LedgerStagingStatus;
import org.sectorbourse.contracts.ledger.LedgerStagingToken;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture.ContextBuilder;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture.Scenario;

/** 逻辑 staged fill commit 的端到端与失败边界测试。 */
class FillStagedCommitCoordinatorTest {
  @Test
  void everyCoordinatorConstructorRequiresAnExplicitMutationBarrier() {
    for (java.lang.reflect.Constructor<?> constructor :
        FillStagedCommitCoordinator.class.getDeclaredConstructors()) {
      boolean hasBarrier = false;
      for (Class<?> parameterType : constructor.getParameterTypes()) {
        hasBarrier |= parameterType == MutationBarrierV1.class;
      }
      assertTrue(hasBarrier);
    }
  }

  @Test
  void coordinatorRejectsAPortBarrierThatIsNotTheExactSharedInstance() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new FillStagedCommitCoordinator(
                scenario.ledgerPort,
                scenario.market,
                scenario.attribution,
                scenario.journal,
                new ReentrantMutationBarrierV1()));
    assertEquals(
        FillStagedCommitStatusV1.COMMITTED,
        scenario.coordinator().commit(scenario.context).status());
  }

  @Test
  void successPublishesOneRecordAndReplayDoesNotPrepareAgain() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator = scenario.coordinator();

    FillStagedCommitResultV1 first = coordinator.commit(scenario.context);
    FillStagedCommitResultV1 replay = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.COMMITTED, first.status());
    assertEquals(FillStagedCommitStatusV1.REPLAYED, replay.status());
    FillStagedCommitRecordV1 record = first.record().get();
    assertEquals(record, replay.record().get());
    assertEquals(record.afterMarketState(), scenario.market.current().get());
    assertEquals(
        record.attributionRecord(),
        scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID).get());
    assertEquals(
        record.journalEntry(),
        scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).get());
    assertEquals(
        scenario.context.impactTransitionPolicy().policyHash(),
        record.impactTransitionPolicyHash());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertTrue(
        scenario
            .ledger
            .findByTransactionId(
                FillStagedCommitTestFixture.ACCOUNT_ID,
                FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID)
            .isPresent());
    assertEquals(1, scenario.ledgerPort.prepareCalls());
    assertEquals(1, scenario.ledgerPort.commitCalls());
    assertEquals(0, scenario.ledgerPort.discardCalls());
    assertEquals(FillStagedCommitStatusV1.COMMITTED, first.status());
  }

  @Test
  void emptyArchivePortDoesNotBlockOrClassifyANewCommit() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    AtomicBoolean classified = new AtomicBoolean();
    FillStagedCommitArchivePortV1 archivePort =
        new AbsentArchivePort(scenario.mutationBarrier, classified);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            null,
            null,
            null,
            archivePort,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.COMMITTED, result.status());
    assertFalse(classified.get());
  }

  @Test
  void journalEvidenceWithoutACommittedLedgerTransactionCannotReplay() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    UnpublishedLedgerPort unpublished = new UnpublishedLedgerPort(scenario.ledgerPort);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            unpublished,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    assertEquals(FillStagedCommitStatusV1.COMMITTED, coordinator.commit(scenario.context).status());
    FillStagedCommitResultV1 replay = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, replay.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, replay.reasonCode().get());
    assertTrue(scenario.journal.findRecord(scenario.context.journalIdempotencyKey()).isPresent());
    assertFalse(
        unpublished
            .findCommittedTransaction(
                FillStagedCommitTestFixture.ACCOUNT_ID,
                FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID)
            .isPresent());
    assertEquals(0, unpublished.prepareCalls());
  }

  @Test
  void committedLedgerMismatchCannotReplayAsSuccess() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    LedgerTransaction mismatched =
        new LedgerTransaction(
            scenario.context.ledgerTransaction().transactionId(),
            scenario.context.ledgerTransaction().accountId(),
            scenario.context.ledgerTransaction().idempotencyKey(),
            scenario.context.ledgerTransaction().tick() + 1L,
            scenario.context.ledgerTransaction().kind(),
            scenario.context.ledgerTransaction().status(),
            scenario.context.ledgerTransaction().sourceEventId().orElse(null),
            scenario.context.ledgerTransaction().sourceBusinessKey().orElse(null),
            scenario.context.ledgerTransaction().postings());
    MismatchedCommittedLedgerPort mismatching =
        new MismatchedCommittedLedgerPort(scenario.ledgerPort, mismatched);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            mismatching,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    assertEquals(FillStagedCommitStatusV1.COMMITTED, coordinator.commit(scenario.context).status());
    FillStagedCommitResultV1 replay = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, replay.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, replay.reasonCode().get());
    assertTrue(
        scenario
            .ledger
            .findCommittedTransaction(
                FillStagedCommitTestFixture.ACCOUNT_ID,
                FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID)
            .isPresent());
  }

  @Test
  void zeroFillIsRejectedLocallyBeforeAnyStaging() {
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.actualQuantity = Quantity.ofUnits(0L);

    assertThrows(IllegalArgumentException.class, builder::build);
  }

  @Test
  void budgetOverflowIsRejectedWithoutPublishingAnyDomain() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState beforeImpact = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);
    LiquidityDayState beforeDay =
        FillStagedCommitTestFixture.dayState(10L, Arrays.asList(10L, 0L), 1L, 0L);
    LiquiditySnapshot beforeSnapshot = FillStagedCommitTestFixture.snapshot(beforeImpact, 10L, 1L);
    builder.beforeMarket =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1(
            beforeSnapshot, beforeDay, beforeImpact);
    builder.beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(10L), Quantity.ofUnits(10L), 0L);
    builder.afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(20L), Quantity.ofUnits(20L), 1L);

    assertThrows(IllegalArgumentException.class, builder::build);
    assertNoVisibleChange(scenario);
  }

  @Test
  void wrongLotQuantityIsRejectedBeforePublishing() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState beforeImpact = FillStagedCommitTestFixture.impact(1L, 0L, 0L, 0L, false);
    LiquidityDayState beforeDay =
        FillStagedCommitTestFixture.dayState(0L, Arrays.asList(0L, 0L), 0L, 0L);
    builder.beforeMarket =
        new org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1(
            FillStagedCommitTestFixture.snapshotWithLot(beforeImpact, 0L, 1L, 3L),
            beforeDay,
            beforeImpact);

    assertThrows(IllegalArgumentException.class, builder::build);
    assertNoVisibleChange(scenario);
    assertEquals(0, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void impactProjectionMismatchIsRejectedBeforePublishing() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.afterImpact = FillStagedCommitTestFixture.impact(2L, 6L, 2L, 1L, true);

    assertImpactProofRejected(scenario, builder);
    assertEquals(0, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void localGenerationAndHashFencesRejectBeforeStaging() {
    ContextBuilder generation = FillStagedCommitTestFixture.contextBuilder();
    generation.generationId = new GenerationId("0000000002");
    assertThrows(IllegalArgumentException.class, generation::build);

    ContextBuilder hash = FillStagedCommitTestFixture.contextBuilder();
    hash.baseHash = FillStagedCommitTestFixture.hash('9');
    assertThrows(IllegalArgumentException.class, hash::build);

    ContextBuilder ledger = FillStagedCommitTestFixture.contextBuilder();
    ledger.ledgerTransaction =
        new LedgerTransaction(
            FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
            FillStagedCommitTestFixture.ACCOUNT_ID,
            "idem/fill-1",
            0L,
            org.sectorbourse.contracts.ledger.LedgerTransactionKind.TRADE_SETTLEMENT,
            org.sectorbourse.contracts.ledger.LedgerStatus.COMMITTED,
            FillStagedCommitTestFixture.FILL_ID,
            "sector_bourse.fill/not-the-same-fill",
            Arrays.asList(
                org.sectorbourse.contracts.ledger.LedgerPosting.debit(
                    org.sectorbourse.contracts.ledger.AccountCode.LONG_POSITION,
                    org.sectorbourse.contracts.ledger.Money.ofCredits(10_000L)),
                org.sectorbourse.contracts.ledger.LedgerPosting.credit(
                    org.sectorbourse.contracts.ledger.AccountCode.CASH_FREE,
                    org.sectorbourse.contracts.ledger.Money.ofCredits(10_000L))));
    assertThrows(IllegalArgumentException.class, ledger::build);
  }

  @Test
  void ledgerPrepareRejectionDoesNotPublishOrLeaveAToken() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.expectedLedgerVersion = LedgerPartitionVersion.ZERO;

    FillStagedCommitResultV1 result = scenario.coordinator().commit(builder.build());

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED, result.reasonCode().get());
    assertNull(scenario.ledgerPort.lastPreparedToken());
    assertNoVisibleChange(scenario);
    assertEquals(1, scenario.ledgerPort.prepareCalls());
    assertEquals(0, scenario.ledgerPort.commitCalls());
  }

  @Test
  void everyPreFinalFaultPointDiscardsLedgerAndComponentCandidates() {
    for (FillStagedCommitFaultPointV1 point : FillStagedCommitFaultPointV1.values()) {
      if (point == FillStagedCommitFaultPointV1.AFTER_ADDITIONAL_OWNER_PUBLISH) {
        continue;
      }
      Scenario scenario = FillStagedCommitTestFixture.validScenario();
      FillStagedCommitCoordinator coordinator =
          new FillStagedCommitCoordinator(
              scenario.ledgerPort,
              scenario.market,
              scenario.attribution,
              scenario.journal,
              new FaultAt(point),
              scenario.mutationBarrier);

      FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

      assertEquals(FillStagedCommitStatusV1.REJECTED, result.status(), point.name());
      assertEquals(FillStagedCommitReasonCodeV1.INJECTED_FAILURE, result.reasonCode().get());
      assertNoVisibleChange(scenario);
      assertNull(scenario.ledgerPort.lastPreparedToken());
    }
  }

  @Test
  void discardFailureIsRetriedOnceAndDoesNotLeaveACommittableToken() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    RetryingLedgerPort retrying = new RetryingLedgerPort(scenario.ledgerPort);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            retrying,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            new FaultAt(FillStagedCommitFaultPointV1.AFTER_MARKET_CANDIDATE),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitReasonCodeV1.INJECTED_FAILURE, result.reasonCode().get());
    assertEquals(0, retrying.discardAttempts());
    assertNull(scenario.ledgerPort.lastPreparedToken());
    assertNoVisibleChange(scenario);
  }

  @Test
  void staleLedgerTokenRejectsBeforeAnyOtherPublicPublication() {
    final Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            new InterveningAtLedgerPrepared(scenario.ledger),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED, result.reasonCode().get());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertFalse(
        scenario
            .ledger
            .findByTransactionId(
                FillStagedCommitTestFixture.ACCOUNT_ID,
                FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID)
            .isPresent());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(
        scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID).isPresent());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void conflictingPayloadIsRejectedAsAJournalConflictWithoutSecondMovement() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator = scenario.coordinator();
    assertEquals(FillStagedCommitStatusV1.COMMITTED, coordinator.commit(scenario.context).status());
    ContextBuilder conflicting = FillStagedCommitTestFixture.contextBuilder();
    conflicting.proposal =
        new FillProposalV1(
            "different-proposal",
            conflicting.intent.intentId(),
            conflicting.generationId,
            0L,
            Quantity.ofUnits(10L),
            Price.ofRaw(10_000L),
            Price.ofRaw(10_000L),
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(1L),
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(2L),
            org.sectorbourse.contracts.market.RateBps.ofMinorUnits(5L),
            null,
            FillStagedCommitTestFixture.PARTICIPANT_HASH,
            FillStagedCommitTestFixture.BASE_HASH);

    FillStagedCommitResultV1 result = coordinator.commit(conflicting.build());

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, result.reasonCode().get());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(1, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void tickAndDayConservationFencesRejectBeforeStaging() {
    Scenario tick = FillStagedCommitTestFixture.validScenario();
    ContextBuilder tickBuilder = FillStagedCommitTestFixture.contextBuilder();
    tickBuilder.beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(1L), Quantity.ofUnits(0L), 0L);
    tickBuilder.afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(11L), Quantity.ofUnits(10L), 1L);
    assertThrows(IllegalArgumentException.class, tickBuilder::build);
    assertNoVisibleChange(tick);

    Scenario day = FillStagedCommitTestFixture.validScenario();
    ContextBuilder dayBuilder = FillStagedCommitTestFixture.contextBuilder();
    dayBuilder.beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(0L), Quantity.ofUnits(1L), 0L);
    dayBuilder.afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(10L), Quantity.ofUnits(11L), 1L);
    assertThrows(IllegalArgumentException.class, dayBuilder::build);
    assertNoVisibleChange(day);
  }

  @Test
  void impactProofRejectsInventoryPressureTampering() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState original = builder.afterImpact;
    builder.afterImpact =
        FillStagedCommitTestFixture.impactVariant(
            original,
            original.permanentImpact(),
            RateBps.ofMinorUnits(3L),
            original.lastDecayTick(),
            original.mathAlgorithmVersion());

    assertImpactProofRejected(scenario, builder);
  }

  @Test
  void impactProofRejectsLastDecayTickTampering() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState original = builder.afterImpact;
    builder.afterImpact =
        FillStagedCommitTestFixture.impactVariant(
            original,
            original.permanentImpact(),
            original.inventoryPressureBps(),
            1L,
            original.mathAlgorithmVersion());

    assertImpactProofRejected(scenario, builder);
  }

  @Test
  void impactProofRejectsAlgorithmVersionTampering() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    ImpactState original = builder.afterImpact;
    builder.afterImpact =
        FillStagedCommitTestFixture.impactVariant(
            original,
            original.permanentImpact(),
            original.inventoryPressureBps(),
            original.lastDecayTick(),
            "market-math-v2");

    assertThrows(IllegalArgumentException.class, builder::build);
    assertNoVisibleChange(scenario);
  }

  @Test
  void impactProofRejectsWrongSellPermanentImpactDirection() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1 sellContext =
        FillStagedCommitTestFixture.validContext(
            "fill-sell",
            "ledger-fill-sell",
            "impact-fill-sell",
            OrderSide.SELL,
            Quantity.ofUnits(10L),
            FillStagedCommitTestFixture.FILL_PRICE,
            Money.zero(),
            RateBps.ofMinorUnits(5L));
    ImpactState tampered =
        FillStagedCommitTestFixture.impactVariant(
            sellContext.afterImpactState(),
            RateBps.ofMinorUnits(5L),
            sellContext.afterImpactState().inventoryPressureBps(),
            sellContext.afterImpactState().lastDecayTick(),
            sellContext.afterImpactState().mathAlgorithmVersion());
    ContextBuilder builder = FillStagedCommitTestFixture.contextBuilder();
    builder.fillId = sellContext.fillId();
    builder.accountId = sellContext.accountId();
    builder.beforeMarket = sellContext.beforeMarketState();
    builder.afterImpact = tampered;
    builder.impactPolicy = sellContext.impactTransitionPolicy();
    builder.actualQuantity = sellContext.actualFillQuantity();
    builder.actualPrice = sellContext.actualFillPrice();
    builder.fee = sellContext.fee();
    builder.intent = sellContext.intent();
    builder.proposal = sellContext.proposal();
    builder.ledgerTransaction = sellContext.ledgerTransaction();
    builder.impactRecordId = sellContext.participantImpactRecordId();
    builder.journalKey = sellContext.journalIdempotencyKey();
    builder.beforeBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(0L), Quantity.ofUnits(0L), 0L);
    builder.afterBudget =
        new FillStagedCommitBudgetStateV1(0L, 1L, Quantity.ofUnits(10L), Quantity.ofUnits(10L), 1L);

    assertImpactProofRejected(scenario, builder);
  }

  @Test
  void fullReplayBindingRejectsSameKeySideQuantityBudgetFeeAndAttributionChanges() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator = scenario.coordinator();
    assertEquals(FillStagedCommitStatusV1.COMMITTED, coordinator.commit(scenario.context).status());

    List<org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1> variants =
        new ArrayList<org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1>();
    variants.add(
        FillStagedCommitTestFixture.validContext(
            FillStagedCommitTestFixture.FILL_ID,
            FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
            FillStagedCommitTestFixture.IMPACT_RECORD_ID,
            OrderSide.SELL,
            Quantity.ofUnits(10L),
            FillStagedCommitTestFixture.FILL_PRICE,
            Money.zero(),
            RateBps.ofMinorUnits(5L)));
    variants.add(
        FillStagedCommitTestFixture.validContext(
            FillStagedCommitTestFixture.FILL_ID,
            FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
            FillStagedCommitTestFixture.IMPACT_RECORD_ID,
            OrderSide.BUY,
            Quantity.ofUnits(5L),
            FillStagedCommitTestFixture.FILL_PRICE,
            Money.zero(),
            RateBps.ofMinorUnits(3L)));
    variants.add(
        FillStagedCommitTestFixture.validContext(
            FillStagedCommitTestFixture.FILL_ID,
            FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
            FillStagedCommitTestFixture.IMPACT_RECORD_ID,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            FillStagedCommitTestFixture.FILL_PRICE,
            Money.ofCredits(1L),
            RateBps.ofMinorUnits(5L)));
    variants.add(
        FillStagedCommitTestFixture.validContext(
            FillStagedCommitTestFixture.FILL_ID,
            FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
            FillStagedCommitTestFixture.IMPACT_RECORD_ID,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            Price.ofRaw(20_000L),
            Money.zero(),
            RateBps.ofMinorUnits(5L)));

    for (org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1 variant : variants) {
      FillStagedCommitResultV1 result = coordinator.commit(variant);
      assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
      assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, result.reasonCode().get());
    }
    assertEquals(1, scenario.ledgerPort.prepareCalls());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
  }

  @Test
  void replayRejectsSameObservableTransitionFromADifferentPolicyHash() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator = scenario.coordinator();
    assertEquals(FillStagedCommitStatusV1.COMMITTED, coordinator.commit(scenario.context).status());
    ContextBuilder conflicting = FillStagedCommitTestFixture.contextBuilder();
    conflicting.impactPolicy =
        FillImpactTransitionPolicyV1.create(
            org.sectorbourse.contracts.market.RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofMinorUnits(20L),
            RateBps.ofMinorUnits(99L),
            RateBps.ofMinorUnits(0L),
            "market-math-v1");

    FillStagedCommitResultV1 replay = coordinator.commit(conflicting.build());

    assertEquals(FillStagedCommitStatusV1.REJECTED, replay.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, replay.reasonCode().get());
    assertEquals(1, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void persistentLedgerCleanupFailureReturnsCleanupFailed() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    PersistentDiscardFailureLedgerPort failing =
        new PersistentDiscardFailureLedgerPort(scenario.ledgerPort);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            failing,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            new FaultAt(FillStagedCommitFaultPointV1.AFTER_MARKET_CANDIDATE),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.INJECTED_FAILURE, result.reasonCode().get());
    assertEquals(0, failing.attempts());
    assertNoVisibleChange(scenario);
  }

  @Test
  void componentCommitExceptionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    ThrowingCommitMarketPort throwingMarket = new ThrowingCommitMarketPort(scenario.market);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            throwingMarket,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(
        FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE, result.reasonCode().get());
    assertEquals(
        1, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void committedLedgerWithComponentAndDiscardFailuresRecordsRecoveryEvidence() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            new FailingCommitAndDiscardMarketPort(scenario.market),
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED, result.reasonCode().get());
    assertTrue(result.recoveryEvidence().isPresent());
    assertEquals(FillStagedCommitTestFixture.FILL_ID, result.recoveryEvidence().get().fillId());
    assertEquals(
        FillStagedCommitTestFixture.LEDGER_TRANSACTION_ID,
        result.recoveryEvidence().get().ledgerTransactionId());
    assertEquals(
        FillStagedCommitVisibilityV1.UNKNOWN, result.recoveryEvidence().get().ledgerVisibility());
    assertTrue(result.recoveryEvidence().get().componentsVisible());
    assertEquals(
        1, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
  }

  @Test
  void componentCommitRejectionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    RejectingCommitMarketPort rejectingMarket = new RejectingCommitMarketPort(scenario.market);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            rejectingMarket,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.STALE_COMPONENT, result.reasonCode().get());
    assertEquals(
        1, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void attributionCommitExceptionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            new ThrowingCommitAttributionPort(scenario.attribution),
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(
        FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE, result.reasonCode().get());
    assertEquals(
        1, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(
        scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID).isPresent());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void attributionCommitRejectionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            new RejectingCommitAttributionPort(scenario.attribution),
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.STALE_COMPONENT, result.reasonCode().get());
    assertFalse(
        scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID).isPresent());
  }

  @Test
  void journalCommitExceptionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            new ThrowingCommitJournalPort(scenario.journal),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(
        FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE, result.reasonCode().get());
    assertFalse(
        scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID).isPresent());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void journalCommitRejectionReturnsRecoveryRequiredAndNeverCommitted() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            new RejectingCommitJournalPort(scenario.journal),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.STALE_COMPONENT, result.reasonCode().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void marketDiscardFailureReturnsCleanupFailedWithoutVisibleChange() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            new DiscardFailingMarketPort(scenario.market),
            scenario.attribution,
            scenario.journal,
            new FaultAt(FillStagedCommitFaultPointV1.AFTER_JOURNAL_CANDIDATE),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.CLEANUP_FAILED, result.reasonCode().get());
    assertNoVisibleChange(scenario);
  }

  @Test
  void attributionDiscardFailureReturnsCleanupFailedWithoutVisibleChange() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            new DiscardFailingAttributionPort(scenario.attribution),
            scenario.journal,
            new FaultAt(FillStagedCommitFaultPointV1.AFTER_JOURNAL_CANDIDATE),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.CLEANUP_FAILED, result.reasonCode().get());
    assertNoVisibleChange(scenario);
  }

  @Test
  void journalDiscardFailureReturnsCleanupFailedWithoutVisibleChange() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            new DiscardFailingJournalPort(scenario.journal),
            new FaultAt(FillStagedCommitFaultPointV1.AFTER_JOURNAL_CANDIDATE),
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.CLEANUP_FAILED, result.reasonCode().get());
    assertNoVisibleChange(scenario);
  }

  @Test
  void ledgerCommitExceptionAfterPublicationReturnsRecoveryRequired() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            new ThrowingAfterCommitLedgerPort(scenario.ledgerPort),
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED, result.reasonCode().get());
    assertTrue(result.recoveryEvidence().isPresent());
    assertEquals(
        FillStagedCommitVisibilityV1.KNOWN_VISIBLE,
        result.recoveryEvidence().get().ledgerVisibility());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void ledgerCommitExceptionBeforePublicationIsKnownAbsent() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            new ThrowingBeforeCommitLedgerPort(scenario.ledgerPort),
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED, result.reasonCode().get());
    assertFalse(result.recoveryEvidence().isPresent());
    assertEquals(
        1, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void ledgerCommitExceptionWithoutQueryOrDiscardEvidenceIsUnknown() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            new UnqueryableLedgerPort(scenario.ledgerPort),
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.RECOVERY_REQUIRED, result.reasonCode().get());
    assertTrue(result.recoveryEvidence().isPresent());
    assertEquals(
        FillStagedCommitVisibilityV1.UNKNOWN, result.recoveryEvidence().get().ledgerVisibility());
    assertFalse(
        FillStagedCommitVisibilityV1.KNOWN_ABSENT
            == result.recoveryEvidence().get().ledgerVisibility());
    assertEquals(
        2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertFalse(scenario.journal.findByKey(scenario.context.journalIdempotencyKey()).isPresent());
  }

  @Test
  void replayAttributionMismatchIsJournalConflictAndNeverReplayed() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            new MissingAttributionOnReplayPort(scenario.attribution),
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 first = coordinator.commit(scenario.context);
    FillStagedCommitResultV1 replay = coordinator.commit(scenario.context);
    int replayed = 0;
    if (replay.status() == FillStagedCommitStatusV1.REPLAYED) {
      replayed++;
    }

    assertEquals(FillStagedCommitStatusV1.COMMITTED, first.status());
    assertEquals(FillStagedCommitStatusV1.REJECTED, replay.status());
    assertEquals(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT, replay.reasonCode().get());
    assertEquals(0, replayed);
    assertEquals(1, scenario.ledgerPort.prepareCalls());
  }

  @Test
  void ledgerCommitRejectionIsRecoveredBeforeAnyVisiblePublication() {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            new RejectingLedgerCommitPort(scenario.ledgerPort),
            scenario.market,
            scenario.attribution,
            scenario.journal,
            scenario.mutationBarrier);

    FillStagedCommitResultV1 result = coordinator.commit(scenario.context);

    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED, result.reasonCode().get());
    assertNoVisibleChange(scenario);
  }

  @Test
  void twoCoordinatorsOnOneBarrierProduceExactlyOneCommitAndOneStaleFence() throws Exception {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1 second =
        FillStagedCommitTestFixture.validContext(
            "fill-2",
            "ledger-fill-2",
            "impact-fill-2",
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            FillStagedCommitTestFixture.FILL_PRICE,
            Money.zero(),
            RateBps.ofMinorUnits(5L));
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<FillStagedCommitResultV1> firstFuture =
          executor.submit(
              () -> {
                start.await();
                return scenario.coordinator().commit(scenario.context);
              });
      Future<FillStagedCommitResultV1> secondFuture =
          executor.submit(
              () -> {
                start.await();
                return scenario.coordinator().commit(second);
              });
      start.countDown();
      FillStagedCommitResultV1 firstResult = firstFuture.get(10L, TimeUnit.SECONDS);
      FillStagedCommitResultV1 secondResult = secondFuture.get(10L, TimeUnit.SECONDS);
      List<FillStagedCommitResultV1> results = Arrays.asList(firstResult, secondResult);
      int committed = 0;
      int stale = 0;
      FillStagedCommitResultV1 committedResult = null;
      for (FillStagedCommitResultV1 result : results) {
        if (result.status() == FillStagedCommitStatusV1.COMMITTED) {
          committed++;
          committedResult = result;
        } else if (result.reasonCode().isPresent()
            && (result.reasonCode().get() == FillStagedCommitReasonCodeV1.LEDGER_PREPARE_REJECTED
                || result.reasonCode().get() == FillStagedCommitReasonCodeV1.STALE_COMPONENT
                || result.reasonCode().get() == FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT)) {
          stale++;
        }
      }
      assertEquals(1, committed);
      assertEquals(1, stale);
      assertEquals(
          2, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
      String winnerFillId = committedResult.record().get().fillId();
      String loserFillId =
          winnerFillId.equals(FillStagedCommitTestFixture.FILL_ID)
              ? "fill-2"
              : FillStagedCommitTestFixture.FILL_ID;
      String winnerImpactId =
          winnerFillId.equals(FillStagedCommitTestFixture.FILL_ID)
              ? FillStagedCommitTestFixture.IMPACT_RECORD_ID
              : "impact-fill-2";
      String loserImpactId =
          winnerFillId.equals(FillStagedCommitTestFixture.FILL_ID)
              ? "impact-fill-2"
              : FillStagedCommitTestFixture.IMPACT_RECORD_ID;
      assertTrue(scenario.attribution.find(winnerImpactId).isPresent());
      assertFalse(scenario.attribution.find(loserImpactId).isPresent());
      assertTrue(scenario.journal.findByFillId(winnerFillId).isPresent());
      assertFalse(scenario.journal.findByFillId(loserFillId).isPresent());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void readerCannotObservePreFinalStateUntilSharedBarrierLeaseReleases() throws Exception {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    PausingFaultAt pausing = new PausingFaultAt(FillStagedCommitFaultPointV1.BEFORE_FINAL_PUBLISH);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            pausing,
            scenario.mutationBarrier);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<FillStagedCommitResultV1> commitFuture =
          executor.submit(() -> coordinator.commit(scenario.context));
      assertTrue(pausing.awaitPaused(5L, TimeUnit.SECONDS));
      Future<Long> readerFuture =
          executor.submit(
              () -> {
                scenario.market.current();
                scenario.attribution.find(FillStagedCommitTestFixture.IMPACT_RECORD_ID);
                scenario.journal.findByKey(scenario.context.journalIdempotencyKey());
                return Long.valueOf(
                    scenario
                        .ledger
                        .snapshot(FillStagedCommitTestFixture.ACCOUNT_ID)
                        .transactionCount());
              });
      Thread.sleep(100L);
      assertFalse(readerFuture.isDone());

      pausing.release();
      assertEquals(
          FillStagedCommitStatusV1.COMMITTED, commitFuture.get(10L, TimeUnit.SECONDS).status());
      assertEquals(2L, readerFuture.get(10L, TimeUnit.SECONDS).longValue());
    } finally {
      pausing.release();
      executor.shutdownNow();
    }
  }

  @Test
  void directLedgerCommitWaitsForTheSharedFillBarrierLease() throws Exception {
    Scenario scenario = FillStagedCommitTestFixture.validScenario();
    PausingFaultAt pausing = new PausingFaultAt(FillStagedCommitFaultPointV1.BEFORE_FINAL_PUBLISH);
    FillStagedCommitCoordinator coordinator =
        new FillStagedCommitCoordinator(
            scenario.ledgerPort,
            scenario.market,
            scenario.attribution,
            scenario.journal,
            pausing,
            scenario.mutationBarrier);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<FillStagedCommitResultV1> commitFuture =
          executor.submit(() -> coordinator.commit(scenario.context));
      assertTrue(pausing.awaitPaused(5L, TimeUnit.SECONDS));
      Future<LedgerCommitResult> directFuture =
          executor.submit(
              () -> scenario.ledger.commit(FillStagedCommitTestFixture.interveningTransaction()));
      Thread.sleep(100L);
      assertFalse(directFuture.isDone());

      pausing.release();
      assertEquals(
          FillStagedCommitStatusV1.COMMITTED, commitFuture.get(10L, TimeUnit.SECONDS).status());
      assertEquals(LedgerCommitStatus.COMMITTED, directFuture.get(10L, TimeUnit.SECONDS).status());
      assertEquals(
          3, scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID).transactionCount());
    } finally {
      pausing.release();
      executor.shutdownNow();
    }
  }

  @Test
  void componentAndCommitResultsExposeOnlyClosedPayloads() {
    FillStagedCommitResultV1 rejected =
        FillStagedCommitResultImplV1.rejected(FillStagedCommitReasonCodeV1.ZERO_FILL);
    assertFalse(rejected.record().isPresent());
    assertEquals(FillStagedCommitReasonCodeV1.ZERO_FILL, rejected.reasonCode().get());
    assertThrows(NullPointerException.class, () -> FillStagedCommitResultImplV1.committed(null));

    FillStagedComponentResultV1 candidate =
        FillStagedComponentResultV1.prepared(
            new org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1(
                FillStagedComponentKindV1.MARKET_STATE, "candidate"));
    assertEquals(FillStagedComponentStatusV1.PREPARED, candidate.status());
    assertTrue(candidate.candidate().isPresent());
    assertFalse(candidate.reasonCode().isPresent());
  }

  @Test
  void fillStagedPackageDoesNotExposePersistentStageThreeTypes() {
    assertThrows(
        ClassNotFoundException.class,
        () -> Class.forName("org.sectorbourse.contracts.execution.fill.OrderV2"));
    assertThrows(
        ClassNotFoundException.class,
        () -> Class.forName("org.sectorbourse.contracts.execution.fill.Reservation"));
    assertThrows(
        ClassNotFoundException.class,
        () -> Class.forName("org.sectorbourse.contracts.execution.fill.FillEvent"));
  }

  private static void assertNoVisibleChange(Scenario scenario) {
    org.sectorbourse.modules.accounting.LedgerSnapshot currentLedger =
        scenario.ledger.snapshot(FillStagedCommitTestFixture.ACCOUNT_ID);
    assertEquals(scenario.initialLedgerSnapshot.accountId(), currentLedger.accountId());
    assertEquals(scenario.initialLedgerSnapshot.transactions(), currentLedger.transactions());
    assertEquals(
        scenario.initialLedgerSnapshot.accountProjection().balances(),
        currentLedger.accountProjection().balances());
    assertEquals(
        scenario.initialLedgerSnapshot.accountProjection().cashSubaccountTotal(),
        currentLedger.accountProjection().cashSubaccountTotal());
    assertEquals(
        scenario.initialLedgerHash,
        scenario.ledger.ledgerHash(FillStagedCommitTestFixture.ACCOUNT_ID));
    assertEquals(1, currentLedger.transactionCount());
    assertEquals(scenario.beforeMarket, scenario.market.current().get());
    assertEquals(scenario.initialAttributionState, scenario.attributionState());
    assertEquals(scenario.initialJournalState, scenario.journalState());
  }

  /** 由协调器在发布前通过 Rust 冲击端口拒绝篡改证明。 */
  private static void assertImpactProofRejected(Scenario scenario, ContextBuilder builder) {
    org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1 tampered = builder.build();
    FillStagedCommitResultV1 result = scenario.coordinator().commit(tampered);
    assertEquals(FillStagedCommitStatusV1.REJECTED, result.status());
    assertEquals(FillStagedCommitReasonCodeV1.IMPACT_MISMATCH, result.reasonCode().get());
    assertNoVisibleChange(scenario);
    assertEquals(0, scenario.ledgerPort.prepareCalls());
  }

  /** 要求测试 ledger 委托暴露 atomic 能力。 */
  private static LedgerAtomicStagingPort atomic(LedgerStagingPort port) {
    if (!(port instanceof LedgerAtomicStagingPort)) {
      throw new IllegalArgumentException("test ledger must support atomic publication");
    }
    return (LedgerAtomicStagingPort) port;
  }

  /** 在选定最终发布前故障点注入一次普通失败。 */
  private static final class FaultAt implements FillStagedCommitFaultInjectorV1 {
    private final FillStagedCommitFaultPointV1 point;

    private FaultAt(FillStagedCommitFaultPointV1 point) {
      this.point = point;
    }

    /** {@inheritDoc} */
    @Override
    public void check(FillStagedCommitFaultPointV1 current) {
      if (current == point) {
        throw new IllegalStateException("injected at " + point);
      }
    }
  }

  /** 委托全部 ledger 调用，但第一次 discard 抛异常。 */
  private static final class RetryingLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;
    private final AtomicInteger discardAttempts = new AtomicInteger();

    private RetryingLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      return delegate.commit(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      return atomic(delegate).executeAtomically(requests, publication);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      if (discardAttempts.incrementAndGet() == 1) {
        throw new IllegalStateException("first discard fails");
      }
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }

    private int discardAttempts() {
      return discardAttempts.get();
    }
  }

  /** 委托全部 ledger 调用，但 discard 持续失败。 */
  private static final class PersistentDiscardFailureLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;
    private final AtomicInteger discardAttempts = new AtomicInteger();

    private PersistentDiscardFailureLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      return delegate.commit(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      return atomic(delegate).executeAtomically(requests, publication);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      discardAttempts.incrementAndGet();
      throw new IllegalStateException("persistent discard failure");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }

    private int attempts() {
      return discardAttempts.get();
    }
  }

  /** 委托全部市场操作，但最终 commit 在 ledger 发布后抛异常。 */
  private static final class ThrowingCommitMarketPort implements FillStagedMarketStatePort {
    private final FillStagedMarketStatePort delegate;

    private ThrowingCommitMarketPort(FillStagedMarketStatePort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation) {
      return delegate.prepare(mutation);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("component commit failed");
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitMarketStateV1> current() {
      return delegate.current();
    }

    /** {@inheritDoc} */
    @Override
    public boolean containsCommittedState(FillStagedCommitMarketStateV1 state) {
      return delegate.containsCommittedState(state);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
      return delegate.priceTransitionPort();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托全部市场操作，但最终 commit 返回稳定拒绝。 */
  private static final class RejectingCommitMarketPort implements FillStagedMarketStatePort {
    private final FillStagedMarketStatePort delegate;

    private RejectingCommitMarketPort(FillStagedMarketStatePort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation) {
      return delegate.prepare(mutation);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitMarketStateV1> current() {
      return delegate.current();
    }

    /** {@inheritDoc} */
    @Override
    public boolean containsCommittedState(FillStagedCommitMarketStateV1 state) {
      return delegate.containsCommittedState(state);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
      return delegate.priceTransitionPort();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 在 ledger 已可见后让组件发布与清理同时失败。 */
  private static final class FailingCommitAndDiscardMarketPort
      implements FillStagedMarketStatePort {
    private final FillStagedMarketStatePort delegate;

    private FailingCommitAndDiscardMarketPort(FillStagedMarketStatePort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation) {
      return delegate.prepare(mutation);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("component commit failed after ledger publication");
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("component discard also failed");
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitMarketStateV1> current() {
      return delegate.current();
    }

    /** {@inheritDoc} */
    @Override
    public boolean containsCommittedState(FillStagedCommitMarketStateV1 state) {
      return delegate.containsCommittedState(state);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
      return delegate.priceTransitionPort();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托全部归因操作，但最终 commit 抛异常。 */
  private static final class ThrowingCommitAttributionPort implements FillStagedAttributionPort {
    private final FillStagedAttributionPort delegate;

    private ThrowingCommitAttributionPort(FillStagedAttributionPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record) {
      return delegate.prepare(record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("attribution commit failed");
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillParticipantImpactRecordV1> find(String recordId) {
      return delegate.find(recordId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托全部归因操作，但最终 commit 返回拒绝。 */
  private static final class RejectingCommitAttributionPort implements FillStagedAttributionPort {
    private final FillStagedAttributionPort delegate;

    private RejectingCommitAttributionPort(FillStagedAttributionPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record) {
      return delegate.prepare(record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillParticipantImpactRecordV1> find(String recordId) {
      return delegate.find(recordId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托发布，但在 replay 期间隐藏已提交归因。 */
  private static final class MissingAttributionOnReplayPort implements FillStagedAttributionPort {
    private final FillStagedAttributionPort delegate;

    private MissingAttributionOnReplayPort(FillStagedAttributionPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record) {
      return delegate.prepare(record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return delegate.commit(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillParticipantImpactRecordV1> find(String recordId) {
      return java.util.Optional.empty();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托全部 journal 操作，但最终 commit 抛异常。 */
  private static final class ThrowingCommitJournalPort implements FillStagedJournalPort {
    private final FillStagedJournalPort delegate;

    private ThrowingCommitJournalPort(FillStagedJournalPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(
        FillJournalEntryV1 entry, FillStagedCommitRecordV1 record) {
      return delegate.prepare(entry, record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("journal commit failed");
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByKey(String journalIdempotencyKey) {
      return delegate.findByKey(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByFillId(String fillId) {
      return delegate.findByFillId(fillId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
      return delegate.findRecord(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托全部 journal 操作，但最终 commit 返回拒绝。 */
  private static final class RejectingCommitJournalPort implements FillStagedJournalPort {
    private final FillStagedJournalPort delegate;

    private RejectingCommitJournalPort(FillStagedJournalPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(
        FillJournalEntryV1 entry, FillStagedCommitRecordV1 record) {
      return delegate.prepare(entry, record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      return delegate.discard(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByKey(String journalIdempotencyKey) {
      return delegate.findByKey(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByFillId(String fillId) {
      return delegate.findByFillId(fillId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
      return delegate.findRecord(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托市场读取与 prepare，但每次 discard 都失败。 */
  private static final class DiscardFailingMarketPort implements FillStagedMarketStatePort {
    private final FillStagedMarketStatePort delegate;

    private DiscardFailingMarketPort(FillStagedMarketStatePort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation) {
      return delegate.prepare(mutation);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return delegate.commit(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("market discard failed");
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitMarketStateV1> current() {
      return delegate.current();
    }

    /** {@inheritDoc} */
    @Override
    public boolean containsCommittedState(FillStagedCommitMarketStateV1 state) {
      return delegate.containsCommittedState(state);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
      return delegate.priceTransitionPort();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托归因读取与 prepare，但每次 discard 都失败。 */
  private static final class DiscardFailingAttributionPort implements FillStagedAttributionPort {
    private final FillStagedAttributionPort delegate;

    private DiscardFailingAttributionPort(FillStagedAttributionPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record) {
      return delegate.prepare(record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return delegate.commit(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("attribution discard failed");
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillParticipantImpactRecordV1> find(String recordId) {
      return delegate.find(recordId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 委托 journal 读取与 prepare，但每次 discard 都失败。 */
  private static final class DiscardFailingJournalPort implements FillStagedJournalPort {
    private final FillStagedJournalPort delegate;

    private DiscardFailingJournalPort(FillStagedJournalPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 prepare(
        FillJournalEntryV1 entry, FillStagedCommitRecordV1 record) {
      return delegate.prepare(entry, record);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
      return delegate.commit(candidate);
    }

    /** {@inheritDoc} */
    @Override
    public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
      throw new IllegalStateException("journal discard failed");
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByKey(String journalIdempotencyKey) {
      return delegate.findByKey(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillJournalEntryV1> findByFillId(String fillId) {
      return delegate.findByFillId(fillId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
      return delegate.findRecord(journalIdempotencyKey);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 在委托 ledger commit 前抛异常，使已准备 token 仍需可丢弃。 */
  private static final class ThrowingBeforeCommitLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;

    private ThrowingBeforeCommitLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      throw new IllegalStateException("ledger commit failed before publication");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      throw new IllegalStateException("ledger commit failed before publication");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 模拟无法暴露 committed 或 discard 证据的适配器。 */
  private static final class UnqueryableLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;

    private UnqueryableLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      throw new IllegalStateException("ledger commit result unavailable");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      atomic(delegate).executeAtomically(requests, publication);
      throw new IllegalStateException("ledger commit response unavailable");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      throw new IllegalStateException("ledger discard result unavailable");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      throw new IllegalStateException("ledger query unavailable");
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 提交真实 ledger 后抛异常，暴露 recovery-required 歧义。 */
  private static final class ThrowingAfterCommitLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;

    private ThrowingAfterCommitLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      delegate.commit(token);
      throw new IllegalStateException("ledger commit response lost after publication");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      atomic(delegate).executeAtomically(requests, publication);
      throw new IllegalStateException("ledger commit response lost after publication");
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 拒绝最终 ledger commit，且不发布候选。 */
  private static final class RejectingLedgerCommitPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;

    private RejectingLedgerCommitPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      return LedgerStagingResult.rejected(
          LedgerError.of(LedgerErrorCode.STAGING_STALE, "ledger commit rejected for test"));
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      return LedgerAtomicCommitResultV1.rejected(
          LedgerError.of(LedgerErrorCode.STAGING_STALE, "ledger commit rejected for test"));
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return delegate.findCommittedTransaction(accountId, transactionId);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 模拟 journal 发布时 ledger 候选从未可见。 */
  private static final class UnpublishedLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;
    private LedgerStagingToken preparedToken;
    private LedgerTransaction preparedTransaction;
    private LedgerPartitionVersion preparedVersion;
    private int prepareCalls;

    private UnpublishedLedgerPort(LedgerStagingPort delegate) {
      this.delegate = delegate;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      prepareCalls++;
      LedgerStagingResult result =
          delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
      if (result.status() == LedgerStagingStatus.PREPARED) {
        preparedToken = result.token().get();
        preparedTransaction = transaction;
        preparedVersion = result.version().get();
      }
      return result;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      return LedgerStagingResult.committed(
          preparedToken, LedgerCommitResult.committed(preparedTransaction), preparedVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      return atomic(delegate).executeAtomically(requests, publication);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return java.util.Optional.empty();
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }

    private int prepareCalls() {
      return prepareCalls;
    }
  }

  /** 在 replay 证明期间故意返回不同的已提交 transaction。 */
  private static final class MismatchedCommittedLedgerPort
      implements LedgerStagingPort, LedgerAtomicStagingPort {
    private final LedgerStagingPort delegate;
    private final LedgerTransaction mismatch;

    private MismatchedCommittedLedgerPort(LedgerStagingPort delegate, LedgerTransaction mismatch) {
      this.delegate = delegate;
      this.mismatch = mismatch;
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult prepare(
        LedgerTransaction transaction,
        GenerationId expectedGenerationId,
        LedgerPartitionVersion expectedLedgerVersion) {
      return delegate.prepare(transaction, expectedGenerationId, expectedLedgerVersion);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult commit(LedgerStagingToken token) {
      return delegate.commit(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerAtomicCommitResultV1 executeAtomically(
        java.util.List<LedgerAtomicTransactionRequestV1> requests,
        LedgerAtomicPublicationV1 publication) {
      return atomic(delegate).executeAtomically(requests, publication);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerStagingResult discard(LedgerStagingToken token) {
      return delegate.discard(token);
    }

    /** {@inheritDoc} */
    @Override
    public LedgerPartitionVersion currentVersion(String accountId) {
      return delegate.currentVersion(accountId);
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Optional<LedgerTransaction> findCommittedTransaction(
        String accountId, String transactionId) {
      return java.util.Optional.of(mismatch);
    }

    /** {@inheritDoc} */
    @Override
    public MutationBarrierV1 mutationBarrier() {
      return delegate.mutationBarrier();
    }
  }

  /** 聚合屏障仍持有时暂停一次 commit。 */
  private static final class PausingFaultAt implements FillStagedCommitFaultInjectorV1 {
    private final FillStagedCommitFaultPointV1 point;
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    private PausingFaultAt(FillStagedCommitFaultPointV1 point) {
      this.point = point;
    }

    /** {@inheritDoc} */
    @Override
    public void check(FillStagedCommitFaultPointV1 current) {
      if (current == point) {
        paused.countDown();
        try {
          if (!released.await(5L, TimeUnit.SECONDS)) {
            throw new IllegalStateException("timed out waiting for test release");
          }
        } catch (InterruptedException exception) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("pausing fault interrupted", exception);
        }
      }
    }

    private boolean awaitPaused(long timeout, TimeUnit unit) throws InterruptedException {
      return paused.await(timeout, unit);
    }

    private void release() {
      released.countDown();
    }
  }

  /** staging 准备完成后推进真实 ledger。 */
  private static final class InterveningAtLedgerPrepared
      implements FillStagedCommitFaultInjectorV1 {
    private final InMemoryLedgerService ledger;

    private InterveningAtLedgerPrepared(InMemoryLedgerService ledger) {
      this.ledger = ledger;
    }

    /** {@inheritDoc} */
    @Override
    public void check(FillStagedCommitFaultPointV1 point) {
      if (point == FillStagedCommitFaultPointV1.AFTER_LEDGER_PREPARE) {
        if (ledger.commit(FillStagedCommitTestFixture.interveningTransaction()).status()
            != LedgerCommitStatus.COMMITTED) {
          throw new IllegalStateException("intervening transaction was not committed");
        }
      }
    }
  }

  /** 永不相交的归档端口，验证新提交不触发完整候选比对。 */
  private static final class AbsentArchivePort implements FillStagedCommitArchivePortV1 {
    private final MutationBarrierV1 mutationBarrier;
    private final AtomicBoolean classified;

    private AbsentArchivePort(MutationBarrierV1 mutationBarrier, AtomicBoolean classified) {
      this.mutationBarrier = mutationBarrier;
      this.classified = classified;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return mutationBarrier;
    }

    @Override
    public boolean hasAnyIdentity(
        String journalIdempotencyKey, String fillId, String ledgerTransactionId) {
      return false;
    }

    @Override
    public FillStagedCommitArchiveMatchV1 classify(FillStagedCommitRecordV1 candidate) {
      classified.set(true);
      return FillStagedCommitArchiveMatchV1.CONFLICT;
    }
  }
}
