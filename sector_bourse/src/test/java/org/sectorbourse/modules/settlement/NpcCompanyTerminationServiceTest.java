/*
 * 职责：NPC普通退市现金结算定向测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.settlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CommittedMarkPricePort;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityReceiptV1;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort;
import org.sectorbourse.contracts.settlement.TerminationCompanyLifecyclePort.TerminationCompanySettlementCandidate;
import org.sectorbourse.contracts.settlement.TerminationEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRequestV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanResultV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationGlobalPositionEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuotePort;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationOrderGuardPort;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordOutcomeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordResultV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRequestV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryCashAccountReadModel;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;

/** NPC普通退市现金结算定向测试。 */
class NpcCompanyTerminationServiceTest {
  private static final String ACCOUNT = "account-a";
  private static final String INSTRUMENT = "equity:a";
  private static final String EVENT = "termination-a";
  private static final long DEFAULT_OPENING_CASH_CREDITS = 1000L;
  private static final long SETTLEMENT_STATE_GENERATION = 7L;
  private static final Comparator<CommittedClosingPriceSnapshotV1> SAMPLE_DAY_ORDER =
      new Comparator<CommittedClosingPriceSnapshotV1>() {
        @Override
        public int compare(
            CommittedClosingPriceSnapshotV1 left, CommittedClosingPriceSnapshotV1 right) {
          return Long.compare(left.gameDay(), right.gameDay());
        }
      };

  @Test
  void tenDayMedianAndTwoFifoBatchesConserveQuantityAndCash() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    assertEquals(Price.ofRaw(1045000L), record.certifiedMedian().get());
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());

    TerminationSettlementResultV1 first =
        fixture.service.settle(
            fixture.command("batch-1", planResult.plan().get().planId(), 600L, 2000L));

    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        first.status(),
        "actual=" + first.status() + ", reason=" + first.reasonCode());
    assertEquals(5L, first.batch().get().batchQuantity().units());
    assertEquals(
        Money.ofCredits(522L).plus(Money.ofMinorUnits(5000L)),
        first.cashflow().get().grossCashflow());
    assertEquals(Money.ofCredits(420L), first.cashflow().get().carryingAmount());
    assertEquals(Money.ofCredits(10L), first.cashflow().get().terminationFee());
    assertEquals(
        Money.ofCredits(512L).plus(Money.ofMinorUnits(5000L)),
        first.cashflow().get().cashIncrease());
    assertEquals(TerminationQueueStatusV1.PARTIALLY_SETTLED, first.queue().get().status());
    assertEquals(5L, first.queue().get().remainingQuantity().units());
    assertEquals(quantities(fixture.positions.lots(ACCOUNT)), java.util.Arrays.asList(2L, 3L));
    assertEquals(InstrumentLifecycle.DELIST_PENDING, fixture.companies.state.instrumentLifecycle());
    assertEquals(2, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());

    TerminationSettlementResultV1 second =
        fixture.service.settle(
            fixture.command("batch-2", planResult.plan().get().planId(), 600L, 2000L));

    assertEquals(
        TerminationSettlementStatusV1.APPLIED, second.status(), second.reasonCode().toString());
    assertEquals(5L, second.batch().get().batchQuantity().units());
    assertEquals(TerminationQueueStatusV1.SETTLED, second.queue().get().status());
    assertEquals(0L, second.queue().get().remainingQuantity().units());
    assertEquals(InstrumentLifecycle.SETTLED, fixture.companies.state.instrumentLifecycle());
    assertTrue(fixture.positions.lots(ACCOUNT).isEmpty());
    assertEquals(3, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(
        Money.ofCredits(2025L),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.ofCredits(20L),
        fixture
            .ledgerOwner
            .accountProjection(ACCOUNT)
            .balanceOf(AccountCode.FEE_EXPENSE)
            .netDebit());
  }

  @Test
  void feeAboveGrossConsumesAvailableCashBeforeCreatingDebt() {
    TerminationFeePolicyV1 expensiveFee =
        new TerminationFeePolicyV1(
            "expensive",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(2000L),
            RateBps.ofMinorUnits(0L));
    Fixture fixture = new Fixture(expensiveFee, 500L, null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, expensiveFee);

    TerminationSettlementResultV1 result =
        fixture.service.settle(fixture.command("debt", planResult.plan().get().planId(), 0L, 0L));

    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        result.status(),
        result.recoveryEvidence().orElse(""));
    SettlementCashflowV1 cashflow = result.cashflow().get();
    assertEquals(Money.zero(), cashflow.cashIncrease());
    assertEquals(Money.ofCredits(500L), cashflow.cashDecrease());
    assertEquals(Money.ofCredits(455L), cashflow.debtIncrease());
    assertEquals(Money.ofCredits(-955L), cashflow.netCashflow());
    assertEquals(
        Money.zero(),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.ofCredits(-455L),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.DEBT).netDebit());
    assertTrue(hasAccount(cashflow.ledgerTransaction(), AccountCode.CASH_FREE));
    assertTrue(hasAccount(cashflow.ledgerTransaction(), AccountCode.DEBT));
  }

  @Test
  void feeAboveGrossUsesExactlyAvailableCashAndCreatesNoDebt() {
    TerminationFeePolicyV1 expensiveFee =
        new TerminationFeePolicyV1(
            "expensive-exact",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(2000L),
            RateBps.ofMinorUnits(0L));
    Fixture fixture = new Fixture(expensiveFee, 955L, null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, expensiveFee);

    TerminationSettlementResultV1 result =
        fixture.service.settle(
            fixture.command("exact-cash", planResult.plan().get().planId(), 0L, 0L));

    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        result.status(),
        result.recoveryEvidence().orElse(""));
    SettlementCashflowV1 cashflow = result.cashflow().get();
    assertEquals(Money.ofCredits(955L), cashflow.cashDecrease());
    assertEquals(Money.zero(), cashflow.debtIncrease());
    assertEquals(
        Money.zero(),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.zero(),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.DEBT).netDebit());
    assertTrue(hasAccount(cashflow.ledgerTransaction(), AccountCode.CASH_FREE));
    assertFalse(hasAccount(cashflow.ledgerTransaction(), AccountCode.DEBT));
  }

  @Test
  void feeAboveGrossWithInsufficientCashConsumesAllCashThenCreatesDebt() {
    TerminationFeePolicyV1 expensiveFee =
        new TerminationFeePolicyV1(
            "expensive-short",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(2000L),
            RateBps.ofMinorUnits(0L));
    Fixture fixture = new Fixture(expensiveFee, 100L, null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, expensiveFee);

    TerminationSettlementResultV1 result =
        fixture.service.settle(
            fixture.command("short-cash", planResult.plan().get().planId(), 0L, 0L));

    assertEquals(TerminationSettlementStatusV1.APPLIED, result.status());
    SettlementCashflowV1 cashflow = result.cashflow().get();
    assertEquals(Money.ofCredits(100L), cashflow.cashDecrease());
    assertEquals(Money.ofCredits(855L), cashflow.debtIncrease());
    assertEquals(
        Money.zero(),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.CASH_FREE).netDebit());
    assertEquals(
        Money.ofCredits(-855L),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.DEBT).netDebit());
    assertTrue(hasAccount(cashflow.ledgerTransaction(), AccountCode.CASH_FREE));
    assertTrue(hasAccount(cashflow.ledgerTransaction(), AccountCode.DEBT));
  }

  @Test
  void zeroBudgetDefersWithoutMutationAndNegativeBudgetIsRejectedByContract() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    String beforeHash = fixture.ledgerOwner.snapshot(ACCOUNT).ledgerHash();

    TerminationSettlementResultV1 deferred =
        fixture.service.settle(fixture.command("zero", planResult.plan().get().planId(), 0L, 0L));

    assertEquals(TerminationSettlementStatusV1.DEFERRED, deferred.status());
    assertEquals(TerminationSettlementReasonCodeV1.NO_LIQUIDITY, deferred.reasonCode().get());
    assertEquals(beforeHash, fixture.ledgerOwner.snapshot(ACCOUNT).ledgerHash());
    assertTrue(
        !fixture.service.executionQueue(planResult.plan().get().planId(), ACCOUNT).isPresent());
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.command("negative", planResult.plan().get().planId(), -1L, 0L));
  }

  @Test
  void deferredPriceIsAppendOnlyAndSupplementalWindowCreatesNextVersion() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    fixture.priceHistory.replace(INSTRUMENT, closes(1L, 9L));

    TerminationPriceRecordResultV1 deferred = fixture.evaluate();

    assertEquals(TerminationPriceRecordOutcomeV1.DEFERRED, deferred.outcome());
    assertEquals(1, deferred.record().get().recordVersion());
    assertEquals(TerminationPriceStatusV1.DEFERRED, deferred.record().get().status());
    assertEquals(
        TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT, deferred.record().get().reasonCode());

    fixture.priceHistory.replace(INSTRUMENT, closes(1L, 10L));
    TerminationPriceRecordResultV1 certified = fixture.evaluate();

    assertEquals(TerminationPriceRecordOutcomeV1.CREATED, certified.outcome());
    assertEquals(2, certified.record().get().recordVersion());
    assertEquals(
        deferred.record().get().recordId(), certified.record().get().supersedesRecordId().get());
    assertEquals(
        2, fixture.service.priceRecordVersions(certified.record().get().recordSeriesId()).size());
  }

  @Test
  void currentMarkAndLastTickCannotSubstituteForClosingHistory() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    fixture.priceHistory.replace(
        INSTRUMENT, Collections.<CommittedClosingPriceSnapshotV1>emptyList());
    fixture.marks.setMark(999L, 7L);

    TerminationPriceRecordResultV1 result = fixture.evaluate();

    assertEquals(TerminationPriceRecordOutcomeV1.DEFERRED, result.outcome());
    assertTrue(!result.record().get().certifiedMedian().isPresent());
  }

  @Test
  void exactReplayAfterRestartReturnsOriginalResultWithoutAnotherPublish() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    TerminationSettlementCommandV1 command =
        fixture.command("restart", planResult.plan().get().planId(), 1100L, 1100L);

    TerminationSettlementResultV1 first = fixture.service.settle(command);
    int transactionCount = fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount();
    String lotHash = fixture.positions.committedPayloadHash(ACCOUNT);

    TerminationSettlementResultV1 replay = fixture.service.restartForTest().settle(command);

    assertEquals(TerminationSettlementStatusV1.APPLIED, first.status());
    assertEquals(TerminationSettlementStatusV1.REPLAYED, replay.status());
    assertEquals(first.batch().get(), replay.batch().get());
    assertEquals(transactionCount, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(lotHash, fixture.positions.committedPayloadHash(ACCOUNT));
  }

  @Test
  void authorityBatchIdentityRecomputesFromCommittedPlanRecordAndQuote() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanV1 plan = fixture.issuePlan(record, defaultFee()).plan().get();
    TerminationSettlementCommandV1 command =
        fixture.command("authority-identity", plan.planId(), 1100L, 1100L);
    TerminationLiquidityQuoteV1 quote = fixture.liquidityQuotes.quote(command.quoteId()).get();

    String expected =
        SettlementHashV1.terminationBatchIdentityHash(
            plan.reference(),
            record,
            command.accountId(),
            1,
            quote.marketEvidenceHash(),
            command.stateGeneration());
    assertEquals(expected, fixture.service.terminationBatchIdentityHash(command));
  }

  @Test
  void authorityBatchIdentityUsesCurrentQueueNextSequence() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanV1 plan = fixture.issuePlan(record, defaultFee()).plan().get();
    TerminationSettlementCommandV1 first =
        fixture.command("authority-identity-first", plan.planId(), 600L, 2000L);
    assertEquals(TerminationSettlementStatusV1.APPLIED, fixture.service.settle(first).status());

    TerminationSettlementCommandV1 second =
        fixture.command("authority-identity-second", plan.planId(), 600L, 2000L);
    TerminationLiquidityQuoteV1 quote = fixture.liquidityQuotes.quote(second.quoteId()).get();
    String expected =
        SettlementHashV1.terminationBatchIdentityHash(
            plan.reference(),
            record,
            second.accountId(),
            fixture.service.executionQueue(plan.planId(), ACCOUNT).get().nextBatchSequence(),
            quote.marketEvidenceHash(),
            second.stateGeneration());
    assertEquals(expected, fixture.service.terminationBatchIdentityHash(second));
  }

  @Test
  void authorityReceiptPublishesAuditWithoutTouchingJavaLedgerOrPositions() {
    Fixture source = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 sourceRecord = source.certify();
    TerminationExecutionPlanV1 sourcePlan =
        source.issuePlan(sourceRecord, defaultFee()).plan().get();
    TerminationSettlementCommandV1 sourceCommand =
        source.command("authority-receipt", sourcePlan.planId(), 600L, 2000L);
    TerminationSettlementResultV1 legacy = source.service.settle(sourceCommand);
    assertEquals(TerminationSettlementStatusV1.APPLIED, legacy.status());
    TerminationAuthorityReceiptV1 receipt =
        authorityReceipt(legacy.cashflow().get(), sourceCommand, false);

    Fixture target = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 targetRecord = target.certify();
    TerminationExecutionPlanV1 targetPlan =
        target.issuePlan(targetRecord, defaultFee()).plan().get();
    TerminationSettlementCommandV1 targetCommand =
        target.command("authority-receipt", targetPlan.planId(), 600L, 2000L);
    int transactionCount = target.ledgerOwner.snapshot(ACCOUNT).transactionCount();
    String ledgerHash = target.ledgerOwner.snapshot(ACCOUNT).ledgerHash();
    long lotVersion = target.positions.committedVersion(ACCOUNT);
    String lotHash = target.positions.committedPayloadHash(ACCOUNT);

    TerminationSettlementResultV1 result =
        target.service.settleFromAuthorityReceipt(targetCommand, receipt);

    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        result.status(),
        result.recoveryEvidence().orElse(""));
    assertEquals(transactionCount, target.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(ledgerHash, target.ledgerOwner.snapshot(ACCOUNT).ledgerHash());
    assertEquals(lotVersion, target.positions.committedVersion(ACCOUNT));
    assertEquals(lotHash, target.positions.committedPayloadHash(ACCOUNT));
    assertEquals(TerminationQueueStatusV1.SETTLED, result.queue().get().status());
    assertEquals(InstrumentLifecycle.SETTLED, target.companies.state.instrumentLifecycle());
    assertEquals(receipt.ledgerTransaction(), result.cashflow().get().ledgerTransaction());
    assertEquals(
        receipt.auditBatchIdentityHash(), result.cashflow().get().terminationBatchIdentityHash());

    TerminationSettlementResultV1 replay =
        target.service.settleFromAuthorityReceipt(targetCommand, receipt);
    assertEquals(TerminationSettlementStatusV1.REPLAYED, replay.status());
    assertEquals(transactionCount, target.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(lotHash, target.positions.committedPayloadHash(ACCOUNT));
  }

  @Test
  void replayedRustReceiptStillPublishesMissingJavaAuditOnce() {
    Fixture source = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 sourceRecord = source.certify();
    TerminationExecutionPlanV1 sourcePlan =
        source.issuePlan(sourceRecord, defaultFee()).plan().get();
    TerminationSettlementCommandV1 sourceCommand =
        source.command("authority-replayed", sourcePlan.planId(), 600L, 2000L);
    TerminationAuthorityReceiptV1 receipt =
        authorityReceipt(
            source.service.settle(sourceCommand).cashflow().get(), sourceCommand, true);

    Fixture target = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 targetRecord = target.certify();
    TerminationExecutionPlanV1 targetPlan =
        target.issuePlan(targetRecord, defaultFee()).plan().get();
    TerminationSettlementCommandV1 targetCommand =
        target.command("authority-replayed", targetPlan.planId(), 600L, 2000L);

    TerminationSettlementResultV1 result =
        target.service.settleFromAuthorityReceipt(targetCommand, receipt);
    assertEquals(
        TerminationSettlementStatusV1.REPLAYED,
        result.status(),
        result.recoveryEvidence().orElse(""));
    assertEquals(
        TerminationSettlementStatusV1.APPLIED,
        target.service.settlementByIdempotencyKey(targetCommand.idempotencyKey()).get().status());
  }

  @Test
  void storeSnapshotRestoresPlansQueuesBatchesCashflowsAndIdempotency() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    TerminationSettlementCommandV1 command =
        fixture.command("snapshot-batch", planResult.plan().get().planId(), 1100L, 1100L);
    TerminationSettlementResultV1 first = fixture.service.settle(command);
    TerminationLiquidityQuoteV1 quote = fixture.liquidityQuotes.quote(command.quoteId()).get();
    TerminationStoreSnapshotV1 snapshot =
        fixture.service.captureSnapshot(Collections.singletonList(quote));

    NpcCompanyTerminationService restored = fixture.restore(snapshot);
    TerminationSettlementResultV1 replay = restored.settle(command);

    assertEquals(TerminationSettlementStatusV1.APPLIED, first.status());
    assertEquals(TerminationSettlementStatusV1.REPLAYED, replay.status());
    assertEquals(snapshot, restored.captureSnapshot(Collections.singletonList(quote)));
  }

  @Test
  void sameKeyWithDifferentSettlementDayConflictsWithoutMutation() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    TerminationSettlementCommandV1 firstCommand =
        fixture.command("same", planResult.plan().get().planId(), 600L, 1000L);
    TerminationSettlementResultV1 first = fixture.service.settle(firstCommand);
    String ledgerHash = fixture.ledgerOwner.snapshot(ACCOUNT).ledgerHash();
    String lotHash = fixture.positions.committedPayloadHash(ACCOUNT);

    TerminationSettlementResultV1 conflict =
        fixture.service.settle(
            fixture.command(
                "same",
                ACCOUNT,
                planResult.plan().get().planId(),
                Money.ofCredits(600L),
                Money.ofCredits(2000L),
                11L));

    assertEquals(TerminationSettlementStatusV1.APPLIED, first.status());
    assertEquals(TerminationSettlementStatusV1.CONFLICT, conflict.status());
    assertEquals(ledgerHash, fixture.ledgerOwner.snapshot(ACCOUNT).ledgerHash());
    assertEquals(lotHash, fixture.positions.committedPayloadHash(ACCOUNT));
  }

  @Test
  void concurrentIdenticalCommandsApplyOnceAndReplayOnce() throws Exception {
    final Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    final TerminationSettlementCommandV1 command =
        fixture.command("concurrent", planResult.plan().get().planId(), 1100L, 1100L);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Future<TerminationSettlementResultV1> left =
          executor.submit(
              () -> {
                start.await();
                return fixture.service.settle(command);
              });
      Future<TerminationSettlementResultV1> right =
          executor.submit(
              () -> {
                start.await();
                return fixture.service.settle(command);
              });
      start.countDown();
      TerminationSettlementResultV1 first = left.get();
      TerminationSettlementResultV1 second = right.get();
      int applied = 0;
      int replayed = 0;
      if (first.status() == TerminationSettlementStatusV1.APPLIED) {
        applied++;
      }
      if (second.status() == TerminationSettlementStatusV1.APPLIED) {
        applied++;
      }
      if (first.status() == TerminationSettlementStatusV1.REPLAYED) {
        replayed++;
      }
      if (second.status() == TerminationSettlementStatusV1.REPLAYED) {
        replayed++;
      }
      assertEquals(1, applied);
      assertEquals(1, replayed);
      assertEquals(2, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void failuresAfterEachPublishedOwnerRestoreEveryCommittedView() {
    SettlementFaultPointV1[] points =
        new SettlementFaultPointV1[] {
          SettlementFaultPointV1.AFTER_LEDGER,
          SettlementFaultPointV1.AFTER_LOTS,
          SettlementFaultPointV1.AFTER_STORE,
          SettlementFaultPointV1.AFTER_COMPANY,
          SettlementFaultPointV1.BEFORE_FINALIZE
        };
    for (SettlementFaultPointV1 point : points) {
      Fixture fixture = new Fixture(defaultFee(), new FaultAtPointInjector(point), false);
      TerminationPriceRecordV1 record = fixture.certify();
      TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
      String planId = planResult.plan().get().planId();
      String idempotencyKey = "fault-" + point.name();
      Snapshot before = fixture.snapshot(planId, idempotencyKey);

      TerminationSettlementResultV1 result =
          fixture.service.settle(fixture.command(idempotencyKey, planId, 1100L, 1100L));

      assertEquals(TerminationSettlementStatusV1.REJECTED, result.status(), point.name());
      assertEquals(
          TerminationSettlementReasonCodeV1.LEDGER_REJECTED,
          result.reasonCode().get(),
          point.name());
      assertEquals(before, fixture.snapshot(planId, idempotencyKey), point.name());
    }
  }

  @Test
  void rollbackFailureReturnsRecoveryEvidenceAndNeverSuccess() {
    Fixture fixture =
        new Fixture(
            defaultFee(), new FaultAtPointInjector(SettlementFaultPointV1.AFTER_COMPANY), true);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());

    TerminationSettlementResultV1 result =
        fixture.service.settle(
            fixture.command("recovery", planResult.plan().get().planId(), 1100L, 1100L));

    assertEquals(
        TerminationSettlementStatusV1.RECOVERY_REQUIRED,
        result.status(),
        result.reasonCode().toString());
    assertTrue(result.recoveryEvidence().isPresent());
    assertNotEquals(TerminationSettlementStatusV1.APPLIED, result.status());
    assertNotEquals(TerminationSettlementStatusV1.REPLAYED, result.status());
  }

  @Test
  void oneHundredIndependentInstrumentsDoNotUseHardcodedFactionOrMarketSets() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    for (int index = 0; index < 100; index++) {
      String instrument = "equity:fixture-" + index;
      String eventId = "event-" + index;
      fixture.evidence.put(
          terminationEvent(eventId, "company-" + index, instrument, shaHex(index + 100L)));
      fixture.priceHistory.replace(instrument, closesFor(instrument, 1L, 10L));
      TerminationPriceRecordResultV1 result =
          fixture.service.evaluatePrice(
              new TerminationPriceRequestV1(eventId, instrument, 10L, 10L, 1L, 10L),
              fixture.policy);
      assertEquals(TerminationPriceRecordOutcomeV1.CREATED, result.outcome(), instrument);
      assertFalse(result.record().get().recordHash().isEmpty());
    }
  }

  @Test
  void activeOrdersFenceSettlementWithoutMutation() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    String planId = planResult.plan().get().planId();
    Snapshot before = fixture.snapshot(planId, "active-order");
    fixture.orders.setActive(true);

    TerminationSettlementResultV1 result =
        fixture.service.settle(fixture.command("active-order", planId, 1100L, 1100L));

    assertEquals(TerminationSettlementStatusV1.REJECTED, result.status());
    assertEquals(TerminationSettlementReasonCodeV1.ACTIVE_ORDERS, result.reasonCode().get());
    assertEquals(before, fixture.snapshot(planId, "active-order"));
  }

  @Test
  void companySettlesOnlyAfterEveryAccountHasNoRemainingLongPosition() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    String secondAccount = "account-b";
    List<PositionLotV1> secondLots = new ArrayList<PositionLotV1>();
    secondLots.add(
        new PositionLotV1(
            "lot-account-b", INSTRUMENT, 1L, 4L, Money.ofCredits(100L), "fill-account-b"));
    fixture.addAccount(secondAccount, secondLots, 1000L);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    String planId = planResult.plan().get().planId();

    TerminationSettlementResultV1 first =
        fixture.service.settle(fixture.command("settle-a", ACCOUNT, planId, 2000L, 2000L));

    assertEquals(TerminationSettlementStatusV1.APPLIED, first.status());
    assertEquals(InstrumentLifecycle.DELIST_PENDING, fixture.companies.state.instrumentLifecycle());
    assertEquals(TerminationQueueStatusV1.SETTLED, first.queue().get().status());

    TerminationSettlementResultV1 second =
        fixture.service.settle(fixture.command("settle-b", secondAccount, planId, 2000L, 2000L));

    assertEquals(TerminationSettlementStatusV1.APPLIED, second.status());
    assertEquals(InstrumentLifecycle.SETTLED, fixture.companies.state.instrumentLifecycle());
  }

  @Test
  void planIssuanceRejectsEventFeePolicyThatDoesNotClose() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationFeePolicyV1 unboundFee =
        new TerminationFeePolicyV1(
            "fee-unbound",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(10L),
            RateBps.ofMinorUnits(0L));

    TerminationExecutionPlanResultV1 result =
        fixture.service.issuePlan(fixture.planRequest(record, unboundFee, 1));

    assertEquals(TerminationExecutionPlanOutcomeV1.REJECTED, result.outcome());
    assertFalse(result.plan().isPresent());
  }

  @Test
  void invalidEventHashIsRejectedBeforePriceHistoryIsRead() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    CompanyTerminationEventV1 tampered =
        new CompanyTerminationEventV1(
            fixture.event.eventId(),
            fixture.event.idempotencyKey(),
            fixture.event.companyId(),
            fixture.event.instrumentId(),
            fixture.event.kind(),
            fixture.event.gameDay(),
            fixture.event.companyStateHash(),
            fixture.event.sourceEvidenceHash(),
            fixture.event.feePolicyHash(),
            fixture.event.terminationFee(),
            sha('0'));
    fixture.evidence.put(tampered);

    TerminationPriceRecordResultV1 rejected = fixture.evaluate();

    assertEquals(TerminationPriceRecordOutcomeV1.REJECTED, rejected.outcome());
    assertEquals(TerminationPriceReasonCodeV1.HASH_MISMATCH, rejected.reasonCode().get());
    assertEquals(0, fixture.priceHistory.historyReads);

    fixture.evidence.put(fixture.event);
    TerminationPriceRecordV1 record = fixture.certify();
    assertEquals(1, record.recordVersion());
  }

  @Test
  void settlementDayMustMatchClockAndQuote() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());

    TerminationSettlementResultV1 result =
        fixture.service.settle(
            fixture.command(
                "wrong-day",
                ACCOUNT,
                planResult.plan().get().planId(),
                Money.ofCredits(2000L),
                Money.ofCredits(2000L),
                11L));

    assertEquals(TerminationSettlementStatusV1.REJECTED, result.status());
    assertEquals(
        TerminationSettlementReasonCodeV1.SETTLEMENT_DAY_MISMATCH, result.reasonCode().get());
    assertFalse(
        fixture.service.executionQueue(planResult.plan().get().planId(), ACCOUNT).isPresent());
  }

  @Test
  void samePlanIdentityWithDifferentBudgetPolicyConflicts() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 first =
        fixture.service.issuePlan(fixture.planRequest(record, defaultFee(), 1));
    TerminationExecutionPlanResultV1 conflict =
        fixture.service.issuePlan(fixture.planRequest(record, defaultFee(), 2));

    assertEquals(TerminationExecutionPlanOutcomeV1.CREATED, first.outcome());
    assertEquals(TerminationExecutionPlanOutcomeV1.CONFLICT, conflict.outcome());
    assertEquals(
        first.plan().get().planHash(),
        fixture.service.executionPlan(first.plan().get().planId()).get().planHash());
  }

  @Test
  void fixedFeeTooLargeForOneShareBatchDefersInsteadOfCreatingDebt() {
    TerminationFeePolicyV1 largeFixedFee =
        new TerminationFeePolicyV1(
            "fee-large-fixed",
            1,
            RatePpm.ofUnitInterval(0L),
            Money.ofCredits(200L),
            RateBps.ofMinorUnits(0L));
    Fixture fixture = new Fixture(largeFixedFee, null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, largeFixedFee);
    Money oneShareBudget = Money.ofMinorUnits(record.certifiedMedian().get().raw());

    TerminationSettlementResultV1 result =
        fixture.service.settle(
            fixture.command(
                "one-share-insufficient",
                ACCOUNT,
                planResult.plan().get().planId(),
                oneShareBudget,
                oneShareBudget,
                10L));

    assertEquals(TerminationSettlementStatusV1.DEFERRED, result.status());
    assertEquals(TerminationSettlementReasonCodeV1.NO_LIQUIDITY, result.reasonCode().get());
    assertFalse(result.batch().isPresent());
    assertFalse(result.cashflow().isPresent());
    assertFalse(
        fixture.service.executionQueue(planResult.plan().get().planId(), ACCOUNT).isPresent());
    assertEquals(1, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(
        Money.zero(),
        fixture.ledgerOwner.accountProjection(ACCOUNT).balanceOf(AccountCode.DEBT).netDebit());
  }

  @Test
  void sameQuoteCannotBeReusedToExceedDailyNotional() {
    Fixture fixture = new Fixture(defaultFee(), null, false);
    TerminationPriceRecordV1 record = fixture.certify();
    TerminationExecutionPlanResultV1 planResult = fixture.issuePlan(record, defaultFee());
    String planId = planResult.plan().get().planId();
    Money fiveShareBudget =
        Money.ofMinorUnits(Math.multiplyExact(5L, record.certifiedMedian().get().raw()));
    TerminationSettlementCommandV1 firstCommand =
        fixture.command(
            "daily-quote-first", ACCOUNT, planId, fiveShareBudget, fiveShareBudget, 10L);

    TerminationSettlementResultV1 first = fixture.service.settle(firstCommand);

    assertEquals(TerminationSettlementStatusV1.APPLIED, first.status());
    assertEquals(5L, first.batch().get().batchQuantity().units());
    int transactionsAfterFirst = fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount();
    String lotsAfterFirst = fixture.positions.committedPayloadHash(ACCOUNT);

    TerminationSettlementResultV1 second =
        fixture.service.settle(fixture.commandReusingQuote("daily-quote-second", firstCommand));

    assertEquals(TerminationSettlementStatusV1.DEFERRED, second.status());
    assertEquals(TerminationSettlementReasonCodeV1.NO_LIQUIDITY, second.reasonCode().get());
    assertEquals(transactionsAfterFirst, fixture.ledgerOwner.snapshot(ACCOUNT).transactionCount());
    assertEquals(lotsAfterFirst, fixture.positions.committedPayloadHash(ACCOUNT));
    assertEquals(
        5L, fixture.service.executionQueue(planId, ACCOUNT).get().remainingQuantity().units());
  }

  private static List<PositionLotV1> initialLots() {
    List<PositionLotV1> lots = new ArrayList<PositionLotV1>();
    lots.add(new PositionLotV1("lot-a", INSTRUMENT, 4L, 1L, Money.ofCredits(80L), "fill-a"));
    lots.add(new PositionLotV1("lot-b", INSTRUMENT, 3L, 2L, Money.ofCredits(100L), "fill-b"));
    lots.add(new PositionLotV1("lot-c", INSTRUMENT, 3L, 3L, Money.ofCredits(120L), "fill-c"));
    return lots;
  }

  private static TerminationFeePolicyV1 defaultFee() {
    return new TerminationFeePolicyV1(
        "fee-default",
        1,
        RatePpm.ofUnitInterval(0L),
        Money.ofCredits(10L),
        RateBps.ofMinorUnits(0L));
  }

  private static List<Long> quantities(List<PositionLotV1> lots) {
    List<Long> result = new ArrayList<Long>();
    for (PositionLotV1 lot : lots) {
      result.add(Long.valueOf(lot.signedQuantity()));
    }
    return result;
  }

  private static boolean hasAccount(LedgerTransaction transaction, AccountCode expected) {
    for (LedgerPosting posting : transaction.postings()) {
      if (posting.accountCode() == expected) {
        return true;
      }
    }
    return false;
  }

  private static List<CommittedClosingPriceSnapshotV1> closes(long firstDay, long lastDay) {
    List<CommittedClosingPriceSnapshotV1> result = new ArrayList<CommittedClosingPriceSnapshotV1>();
    for (long day = firstDay; day <= lastDay; day++) {
      long credits = 99L + day;
      result.add(
          new CommittedClosingPriceSnapshotV1(
              "close-" + day,
              INSTRUMENT,
              day,
              priceCredits(credits),
              day * 10L,
              day,
              shaHex(day),
              true));
    }
    return result;
  }

  private static List<CommittedClosingPriceSnapshotV1> closesFor(
      String instrument, long firstDay, long lastDay) {
    List<CommittedClosingPriceSnapshotV1> base = closes(firstDay, lastDay);
    List<CommittedClosingPriceSnapshotV1> result = new ArrayList<CommittedClosingPriceSnapshotV1>();
    for (CommittedClosingPriceSnapshotV1 sample : base) {
      result.add(
          new CommittedClosingPriceSnapshotV1(
              instrument + "-" + sample.snapshotId(),
              instrument,
              sample.gameDay(),
              sample.officialClose(),
              sample.committedTick(),
              sample.stateVersion(),
              sample.sourceHash(),
              true));
    }
    return result;
  }

  private static Price priceCredits(long credits) {
    return Price.ofRaw(Math.multiplyExact(credits, Price.SCALE));
  }

  private static CompanyLifecycleStateV1 companyState(InstrumentLifecycle lifecycle) {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-dynamic",
            "sector-dynamic",
            Optional.<String>empty(),
            0L,
            "company.dynamic");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-dynamic",
            "market-instance-dynamic",
            sha('a'),
            Optional.of("faction-dynamic"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "sector-dynamic",
            true,
            RatePpm.ofUnitInterval(1000000L),
            100L,
            100L,
            true,
            true,
            0L,
            false);
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.MATURE,
        OwnershipReview.NONE,
        lifecycle,
        false,
        2L,
        2,
        2,
        0,
        0,
        0,
        0,
        10L,
        Optional.of(sha('b')),
        sha('c'),
        sha('d'),
        RatePpm.ofUnitInterval(1000000L),
        100L,
        100L,
        Collections.singletonList("market-dynamic"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        lifecycle == InstrumentLifecycle.SETTLED
            ? Collections.singleton(CompanyLifecycleBlockerV1.SETTLED)
            : Collections.<CompanyLifecycleBlockerV1>emptySet(),
        sha('e'));
  }

  private static CompanyLifecycleStateV1 settledState(CompanyLifecycleStateV1 before) {
    java.util.Set<CompanyLifecycleBlockerV1> blockers =
        new java.util.TreeSet<CompanyLifecycleBlockerV1>(before.blockers());
    blockers.add(CompanyLifecycleBlockerV1.SETTLED);
    return new CompanyLifecycleStateV1(
        before.identity(),
        before.marketExistence(),
        before.observationQuality(),
        before.historyMaturity(),
        before.ownershipReview(),
        InstrumentLifecycle.SETTLED,
        false,
        before.lifecycleVersion() + 1L,
        before.validObservationWindows(),
        before.consecutiveCompletePresentScans(),
        before.consecutiveCompleteMissingScans(),
        before.consecutiveRebirthScans(),
        before.consecutiveOwnershipStableScans(),
        before.consecutiveBelowDelistScans(),
        before.lastValidObservationGameDay(),
        before.lastSourceObservationHash(),
        before.marketFingerprintSetHash(),
        before.ownershipEvidenceHash(),
        before.coverage(),
        before.economicFlowProxy(),
        before.assetProxy(),
        before.coveredMarketIds(),
        before.marketObservations(),
        before.missingMarketIds(),
        blockers,
        before.policyHash());
  }

  private static CompanyTerminationEventV1 terminationEvent(
      String eventId, String companyId, String instrumentId, String companyStateHash) {
    return terminationEvent(eventId, companyId, instrumentId, companyStateHash, defaultFee());
  }

  private static CompanyTerminationEventV1 terminationEvent(
      String eventId,
      String companyId,
      String instrumentId,
      String companyStateHash,
      TerminationFeePolicyV1 feePolicy) {
    CompanyTerminationEventV1 unsigned =
        new CompanyTerminationEventV1(
            eventId,
            eventId + "-key",
            companyId,
            instrumentId,
            TerminationKindV1.STOCK_DELIST,
            10L,
            companyStateHash,
            sha('1'),
            feePolicy.feePolicyHash(),
            feePolicy.fixedFee(),
            sha('0'));
    return new CompanyTerminationEventV1(
        eventId,
        eventId + "-key",
        companyId,
        instrumentId,
        TerminationKindV1.STOCK_DELIST,
        10L,
        companyStateHash,
        sha('1'),
        feePolicy.feePolicyHash(),
        feePolicy.fixedFee(),
        SettlementHashV1.recomputeEventHash(unsigned));
  }

  private static String sha(char value) {
    StringBuilder builder = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      builder.append(value);
    }
    return builder.toString();
  }

  private static String shaHex(long value) {
    String hex = Long.toHexString(value);
    StringBuilder builder = new StringBuilder(64);
    for (int index = hex.length(); index < 64; index++) {
      builder.append('0');
    }
    builder.append(hex);
    return builder.toString();
  }

  private static TerminationAuthorityReceiptV1 authorityReceipt(
      SettlementCashflowV1 cashflow, TerminationSettlementCommandV1 command, boolean replayed) {
    String identity = cashflow.terminationBatchIdentityHash();
    LedgerTransaction source = cashflow.ledgerTransaction();
    LedgerTransaction authorityTransaction =
        new LedgerTransaction(
            "term-tx-" + identity,
            source.accountId(),
            command.idempotencyKey(),
            command.stateGeneration(),
            source.kind(),
            source.status(),
            "term-receipt-" + identity,
            "sector_bourse.termination-batch/" + identity + "/v1",
            identity,
            1,
            source.postings());
    return new TerminationAuthorityReceiptV1(
        replayed,
        authorityTransaction.transactionId(),
        cashflow.terminationBatchIdentityHash(),
        authorityTransaction,
        cashflow.settledQuantity().units(),
        cashflow.referencePrice(),
        cashflow.grossNotional(),
        cashflow.explicitHaircut(),
        cashflow.grossCashflow(),
        cashflow.carryingAmount(),
        cashflow.terminationFee(),
        cashflow.netCashflow(),
        cashflow.cashIncrease(),
        cashflow.cashDecrease(),
        cashflow.debtIncrease(),
        cashflow.realizedPnl(),
        cashflow.beforePositionVersion(),
        cashflow.beforePositionHash(),
        cashflow.afterPositionVersion(),
        cashflow.afterPositionHash());
  }

  private static final class Fixture {
    private final ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    private final InMemoryLedgerService ledgerOwner =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    private final InMemoryLedgerStaging ledger =
        new InMemoryLedgerStaging(ledgerOwner, GenerationId.of(1L), barrier);
    private final InMemoryPositionLotStore positions = new InMemoryPositionLotStore(barrier);
    private final FakeCompanyLifecycle companies;
    private final String companyId;
    private final FakeEvidence evidence = new FakeEvidence(barrier);
    private final FakePriceHistory priceHistory = new FakePriceHistory(barrier);
    private final FakeMarks marks = new FakeMarks(barrier);
    private final FakeOrders orders = new FakeOrders(barrier);
    private final InMemoryCashAccountReadModel cashAccounts;
    private final FakeGlobalPositions globalPositions;
    private final FakeLiquidityQuotes liquidityQuotes = new FakeLiquidityQuotes(barrier);
    private final CompanyTerminationEventV1 event;
    private final TerminationReferencePricePolicyV1 policy =
        TerminationReferencePricePolicyV1.stockDefaultV1("stock-default", 1, Price.ofRaw(1L));
    private final NpcCompanyTerminationService service;

    private Fixture(
        TerminationFeePolicyV1 feePolicy,
        SettlementFaultInjectorV1 faultInjector,
        boolean failCompanyRollback) {
      this(feePolicy, DEFAULT_OPENING_CASH_CREDITS, faultInjector, failCompanyRollback);
    }

    private Fixture(
        TerminationFeePolicyV1 feePolicy,
        long openingCashCredits,
        SettlementFaultInjectorV1 faultInjector,
        boolean failCompanyRollback) {
      companies =
          new FakeCompanyLifecycle(
              barrier, companyState(InstrumentLifecycle.DELIST_PENDING), failCompanyRollback);
      companyId = companies.state.identity().companyId();
      positions.commitLots(ACCOUNT, 1L, initialLots());
      openCash(ACCOUNT, openingCashCredits);
      event =
          terminationEvent(EVENT, companyId, INSTRUMENT, companies.state.stateHash(), feePolicy);
      evidence.put(event);
      priceHistory.replace(INSTRUMENT, closes(1L, 10L));
      marks.setMark(999L, SETTLEMENT_STATE_GENERATION);
      cashAccounts = new InMemoryCashAccountReadModel(ledgerOwner, positions);
      globalPositions = new FakeGlobalPositions(barrier, positions);
      globalPositions.register(ACCOUNT);
      service =
          new NpcCompanyTerminationService(
              barrier,
              GenerationId.of(1L),
              companies,
              evidence,
              priceHistory,
              marks,
              positions,
              cashAccounts,
              globalPositions,
              orders,
              ledger,
              liquidityQuotes,
              faultInjector);
    }

    private TerminationPriceRecordResultV1 evaluate() {
      return service.evaluatePrice(
          new TerminationPriceRequestV1(EVENT, INSTRUMENT, 10L, 10L, 2L, 10L), policy);
    }

    private TerminationPriceRecordV1 certify() {
      TerminationPriceRecordResultV1 result = evaluate();
      assertEquals(TerminationPriceRecordOutcomeV1.CREATED, result.outcome());
      return result.record().get();
    }

    private TerminationSettlementCommandV1 command(
        String key, String planId, long budgetCredits, long dailyCredits) {
      return command(
          key, ACCOUNT, planId, Money.ofCredits(budgetCredits), Money.ofCredits(dailyCredits), 10L);
    }

    private TerminationSettlementCommandV1 command(
        String key, String accountId, String planId, long budgetCredits, long dailyCredits) {
      return command(
          key,
          accountId,
          planId,
          Money.ofCredits(budgetCredits),
          Money.ofCredits(dailyCredits),
          10L);
    }

    private TerminationSettlementCommandV1 command(
        String key,
        String accountId,
        String planId,
        Money budget,
        Money daily,
        long settlementGameDay) {
      TerminationExecutionPlanV1 plan = service.executionPlan(planId).get();
      TerminationPriceRecordV1 record = service.priceRecord(plan.terminationPriceRecordId()).get();
      TerminationLiquidityQuoteV1 quote =
          liquidityQuotes.publish(
              key,
              accountId,
              plan,
              record,
              event,
              marks.clock().get().marketEvidenceHash(),
              budget,
              daily,
              settlementGameDay,
              marks.clock().get().tick());
      return new TerminationSettlementCommandV1(
          key,
          accountId,
          companyId,
          plan.instrumentId(),
          planId,
          quote.quoteId(),
          quote.quoteHash(),
          companies.state.stateHash(),
          marks.clock().get().marketEvidenceHash(),
          GenerationId.of(1L),
          settlementGameDay,
          SETTLEMENT_STATE_GENERATION);
    }

    private TerminationSettlementCommandV1 commandReusingQuote(
        String key, TerminationSettlementCommandV1 source) {
      return new TerminationSettlementCommandV1(
          key,
          source.accountId(),
          source.companyId(),
          source.instrumentId(),
          source.planId(),
          source.quoteId(),
          source.quoteHash(),
          source.expectedCompanyStateHash(),
          source.expectedMarketEvidenceHash(),
          source.expectedGenerationId(),
          source.settlementGameDay(),
          source.stateGeneration());
    }

    private void addAccount(String accountId, List<PositionLotV1> lots, long openingCashCredits) {
      positions.commitLots(accountId, 1L, lots);
      openCash(accountId, openingCashCredits);
      globalPositions.register(accountId);
    }

    private void openCash(String accountId, long credits) {
      if (credits <= 0L) {
        throw new IllegalArgumentException("fixture cash must be positive");
      }
      Money cash = Money.ofCredits(credits);
      ledgerOwner.commit(
          new LedgerTransaction(
              "opening-" + accountId,
              accountId,
              "opening-" + accountId,
              0L,
              LedgerTransactionKind.OPENING_BALANCE,
              LedgerStatus.COMMITTED,
              null,
              null,
              java.util.Arrays.asList(
                  LedgerPosting.debit(AccountCode.CASH_FREE, cash),
                  LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, cash))));
    }

    private TerminationExecutionPlanRequestV1 planRequest(
        TerminationPriceRecordV1 record, TerminationFeePolicyV1 feePolicy, int budgetVersion) {
      return new TerminationExecutionPlanRequestV1(
          EVENT,
          record.recordId(),
          1,
          feePolicy,
          "termination-budget",
          budgetVersion,
          sha('9'),
          10L,
          SETTLEMENT_STATE_GENERATION);
    }

    private TerminationExecutionPlanResultV1 issuePlan(
        TerminationPriceRecordV1 record, TerminationFeePolicyV1 feePolicy) {
      TerminationExecutionPlanResultV1 result =
          service.issuePlan(planRequest(record, feePolicy, 1));
      assertEquals(TerminationExecutionPlanOutcomeV1.CREATED, result.outcome());
      return result;
    }

    private NpcCompanyTerminationService restore(TerminationStoreSnapshotV1 snapshot) {
      return NpcCompanyTerminationService.restore(
          barrier,
          GenerationId.of(1L),
          companies,
          evidence,
          priceHistory,
          marks,
          positions,
          cashAccounts,
          globalPositions,
          orders,
          ledger,
          liquidityQuotes,
          snapshot);
    }

    private Snapshot snapshot(String planId, String idempotencyKey) {
      return new Snapshot(
          ledgerOwner.snapshot(ACCOUNT).ledgerHash(),
          ledgerOwner.snapshot(ACCOUNT).transactionCount(),
          positions.committedVersion(ACCOUNT),
          positions.committedPayloadHash(ACCOUNT),
          positions.lots(ACCOUNT),
          service.executionQueue(planId, ACCOUNT),
          service.executionBatches(planId, ACCOUNT),
          service.cashflows(planId, ACCOUNT),
          service.settlementByIdempotencyKey(idempotencyKey),
          companies.state.stateHash());
    }
  }

  private static final class Snapshot {
    private final String ledgerHash;
    private final int transactionCount;
    private final long lotVersion;
    private final String lotHash;
    private final List<PositionLotV1> lots;
    private final Optional<TerminationExecutionQueueV1> queue;
    private final List<org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1> batches;
    private final List<SettlementCashflowV1> cashflows;
    private final Optional<TerminationSettlementResultV1> settlement;
    private final String companyHash;

    private Snapshot(
        String ledgerHash,
        int transactionCount,
        long lotVersion,
        String lotHash,
        List<PositionLotV1> lots,
        Optional<TerminationExecutionQueueV1> queue,
        List<org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1> batches,
        List<SettlementCashflowV1> cashflows,
        Optional<TerminationSettlementResultV1> settlement,
        String companyHash) {
      this.ledgerHash = ledgerHash;
      this.transactionCount = transactionCount;
      this.lotVersion = lotVersion;
      this.lotHash = lotHash;
      this.lots = lots;
      this.queue = queue;
      this.batches = batches;
      this.cashflows = cashflows;
      this.settlement = settlement;
      this.companyHash = companyHash;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof Snapshot)) {
        return false;
      }
      Snapshot that = (Snapshot) other;
      return transactionCount == that.transactionCount
          && lotVersion == that.lotVersion
          && ledgerHash.equals(that.ledgerHash)
          && lotHash.equals(that.lotHash)
          && lots.equals(that.lots)
          && queue.equals(that.queue)
          && batches.equals(that.batches)
          && cashflows.equals(that.cashflows)
          && settlement.equals(that.settlement)
          && companyHash.equals(that.companyHash);
    }

    @Override
    public int hashCode() {
      return java.util.Objects.hash(
          ledgerHash,
          transactionCount,
          lotVersion,
          lotHash,
          lots,
          queue,
          batches,
          cashflows,
          settlement,
          companyHash);
    }
  }

  private static final class FakeCompanyLifecycle implements TerminationCompanyLifecyclePort {
    private final MutationBarrierV1 barrier;
    private final boolean failRollback;
    private CompanyLifecycleStateV1 state;

    private FakeCompanyLifecycle(
        MutationBarrierV1 barrier, CompanyLifecycleStateV1 state, boolean failRollback) {
      this.barrier = barrier;
      this.state = state;
      this.failRollback = failRollback;
    }

    @Override
    public Optional<CompanyLifecycleStateV1> find(String companyId) {
      return state.identity().companyId().equals(companyId)
          ? Optional.of(state)
          : Optional.<CompanyLifecycleStateV1>empty();
    }

    @Override
    public TerminationCompanySettlementCandidate prepareSettled(
        String companyId,
        String expectedStateHash,
        String settlementId,
        String settlementEvidenceHash,
        long gameDay) {
      if (!state.identity().companyId().equals(companyId)
          || !state.stateHash().equals(expectedStateHash)
          || state.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING) {
        throw new IllegalArgumentException("company settlement fence mismatch");
      }
      if (settlementEvidenceHash.length() != 64) {
        throw new IllegalArgumentException("company settlement evidence hash mismatch");
      }
      return new CompanyCandidate(state, settledState(state));
    }

    @Override
    public void publishPrepared(TerminationCompanySettlementCandidate candidate) {
      CompanyCandidate checked = requireCandidate(candidate);
      if (state != checked.before) {
        throw new IllegalStateException("company candidate became stale");
      }
      state = checked.after;
      checked.published = true;
    }

    @Override
    public void rollbackPrepared(TerminationCompanySettlementCandidate candidate) {
      CompanyCandidate checked = requireCandidate(candidate);
      if (failRollback) {
        throw new IllegalStateException("injected company rollback failure");
      }
      if (checked.published) {
        state = checked.before;
        checked.published = false;
      }
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }

    private static CompanyCandidate requireCandidate(
        TerminationCompanySettlementCandidate candidate) {
      if (!(candidate instanceof CompanyCandidate)) {
        throw new IllegalArgumentException("unknown company candidate capability");
      }
      return (CompanyCandidate) candidate;
    }
  }

  private static final class CompanyCandidate implements TerminationCompanySettlementCandidate {
    private final CompanyLifecycleStateV1 before;
    private final CompanyLifecycleStateV1 after;
    private boolean published;

    private CompanyCandidate(CompanyLifecycleStateV1 before, CompanyLifecycleStateV1 after) {
      this.before = before;
      this.after = after;
    }
  }

  private static final class FakeEvidence implements TerminationEvidencePort {
    private final MutationBarrierV1 barrier;
    private final Map<String, CompanyTerminationEventV1> events =
        new TreeMap<String, CompanyTerminationEventV1>();

    private FakeEvidence(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    private void put(CompanyTerminationEventV1 event) {
      events.put(event.eventId(), event);
    }

    @Override
    public Optional<CompanyTerminationEventV1> terminationEvent(String eventId) {
      return Optional.ofNullable(events.get(eventId));
    }

    @Override
    public Optional<TerminationPriceRecordV1> priceRecord(String recordId) {
      return Optional.empty();
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakePriceHistory implements CommittedClosingPriceHistoryPort {
    private final MutationBarrierV1 barrier;
    private final Map<String, List<CommittedClosingPriceSnapshotV1>> samplesByInstrument =
        new TreeMap<String, List<CommittedClosingPriceSnapshotV1>>();
    private int historyReads;

    private FakePriceHistory(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    private void replace(String instrumentId, List<CommittedClosingPriceSnapshotV1> samples) {
      samplesByInstrument.put(
          instrumentId, new ArrayList<CommittedClosingPriceSnapshotV1>(samples));
    }

    @Override
    public CommittedClosingPriceHistoryV1 history(
        String instrumentId, long throughGameDay, int targetWindowDays) {
      historyReads++;
      List<CommittedClosingPriceSnapshotV1> source = samplesByInstrument.get(instrumentId);
      List<CommittedClosingPriceSnapshotV1> selected =
          new ArrayList<CommittedClosingPriceSnapshotV1>();
      if (source != null) {
        for (CommittedClosingPriceSnapshotV1 sample : source) {
          if (sample.gameDay() <= throughGameDay) {
            selected.add(sample);
          }
        }
      }
      Collections.sort(selected, SAMPLE_DAY_ORDER);
      int start = Math.max(0, selected.size() - targetWindowDays);
      List<CommittedClosingPriceSnapshotV1> window =
          new ArrayList<CommittedClosingPriceSnapshotV1>(selected.subList(start, selected.size()));
      return new CommittedClosingPriceHistoryV1(
          instrumentId,
          throughGameDay,
          window.size() < targetWindowDays
              ? CommittedClosingPriceHistoryStatusV1.PARTIAL
              : CommittedClosingPriceHistoryStatusV1.COMPLETE,
          window);
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeMarks implements CommittedMarkPricePort {
    private final MutationBarrierV1 barrier;
    private MarkPriceQuoteV1 quote;
    private CommittedMarketClockV1 clock;

    private FakeMarks(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    private void setMark(long cleanMarkCredits, long stateGeneration) {
      quote =
          new MarkPriceQuoteV1(
              1,
              1,
              INSTRUMENT,
              priceCredits(cleanMarkCredits),
              10L,
              10L,
              stateGeneration,
              sha('f'),
              sha('f'),
              sha('f'));
      clock = new CommittedMarketClockV1(Collections.singletonList(quote));
    }

    @Override
    public boolean supportsInstrument(String instrumentId) {
      return INSTRUMENT.equals(instrumentId);
    }

    @Override
    public Optional<MarkPriceQuoteV1> mark(String instrumentId) {
      return INSTRUMENT.equals(instrumentId)
          ? Optional.of(quote)
          : Optional.<MarkPriceQuoteV1>empty();
    }

    @Override
    public Optional<CommittedMarketClockV1> clock() {
      return Optional.ofNullable(clock);
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeOrders implements TerminationOrderGuardPort {
    private final MutationBarrierV1 barrier;
    private boolean active;

    private FakeOrders(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    private void setActive(boolean active) {
      this.active = active;
    }

    @Override
    public boolean hasActiveOrder(String accountId, String instrumentId) {
      return active;
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeLiquidityQuotes implements TerminationLiquidityQuotePort {
    private final MutationBarrierV1 barrier;
    private final Map<String, TerminationLiquidityQuoteV1> quotes =
        new TreeMap<String, TerminationLiquidityQuoteV1>();
    private final Map<String, TerminationLiquidityQuoteV1> quotesByIdentity =
        new TreeMap<String, TerminationLiquidityQuoteV1>();

    private FakeLiquidityQuotes(MutationBarrierV1 barrier) {
      this.barrier = barrier;
    }

    private TerminationLiquidityQuoteV1 publish(
        String key,
        String accountId,
        TerminationExecutionPlanV1 plan,
        TerminationPriceRecordV1 record,
        CompanyTerminationEventV1 event,
        String marketEvidenceHash,
        Money notionalBudget,
        Money remainingDailyNotional,
        long settlementGameDay,
        long currentTick) {
      String identity =
          plan.planId()
              + "|"
              + plan.planHash()
              + "|"
              + accountId
              + "|"
              + settlementGameDay
              + "|"
              + SETTLEMENT_STATE_GENERATION;
      TerminationLiquidityQuoteV1 existing = quotesByIdentity.get(identity);
      String quoteId =
          existing == null
              ? "termination-quote-" + key + "-" + (quotesByIdentity.size() + 1L)
              : existing.quoteId();
      String idempotencyKey =
          existing == null ? quoteId + "-idempotency" : existing.idempotencyKey();
      TerminationLiquidityQuoteV1 quote =
          new TerminationLiquidityQuoteV1(
              quoteId,
              idempotencyKey,
              plan.planId(),
              plan.planHash(),
              accountId,
              plan.instrumentId(),
              event.eventId(),
              event.eventHash(),
              record.recordId(),
              record.recordSeriesId(),
              record.recordVersion(),
              record.recordHash(),
              record.gameDay(),
              record.collectionEndGameDay(),
              record.sampleWindowHash(),
              record.stateGeneration(),
              settlementGameDay,
              SETTLEMENT_STATE_GENERATION,
              marketEvidenceHash,
              notionalBudget,
              remainingDailyNotional,
              plan.feePolicyHash(),
              plan.feePolicyVersion(),
              plan.settlementFeeRate(),
              plan.fixedFee(),
              plan.explicitTerminationHaircut(),
              plan.settlementMode(),
              plan.settlementQueuePolicyVersion(),
              plan.settlementBudgetPolicyHash(),
              1,
              sha('7'),
              Math.addExact(currentTick, 100L),
              TerminationLiquidityQuoteStatusV1.CERTIFIED,
              "NONE");
      if (existing != null) {
        if (!existing.quoteHash().equals(quote.quoteHash())) {
          throw new IllegalStateException("fixture termination quote conflict");
        }
        return existing;
      }
      quotesByIdentity.put(identity, quote);
      quotes.put(quote.quoteId(), quote);
      return quote;
    }

    @Override
    public Optional<TerminationLiquidityQuoteV1> quote(String quoteId) {
      MutationBarrierV1.Lease lease = barrier.acquire();
      try {
        return Optional.ofNullable(quotes.get(quoteId));
      } finally {
        lease.close();
      }
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FakeGlobalPositions implements TerminationGlobalPositionEvidencePort {
    private final MutationBarrierV1 barrier;
    private final InMemoryPositionLotStore positions;
    private final Set<String> registeredAccounts = new TreeSet<String>();

    private FakeGlobalPositions(MutationBarrierV1 barrier, InMemoryPositionLotStore positions) {
      this.barrier = barrier;
      this.positions = positions;
    }

    private void register(String accountId) {
      registeredAccounts.add(accountId);
    }

    @Override
    public boolean hasOutstandingLongPosition(
        String companyId,
        String instrumentId,
        String expectedCompanyStateHash,
        String excludedAccountId) {
      MutationBarrierV1.Lease lease = barrier.acquire();
      try {
        for (String accountId : registeredAccounts) {
          if (accountId.equals(excludedAccountId)) {
            continue;
          }
          for (PositionLotV1 lot : positions.lots(accountId)) {
            if (lot.instrumentId().equals(instrumentId) && lot.signedQuantity() > 0L) {
              return true;
            }
          }
        }
        return false;
      } finally {
        lease.close();
      }
    }

    @Override
    public MutationBarrierV1 mutationBarrier() {
      return barrier;
    }
  }

  private static final class FaultAtPointInjector implements SettlementFaultInjectorV1 {
    private final SettlementFaultPointV1 faultPoint;

    private FaultAtPointInjector(SettlementFaultPointV1 faultPoint) {
      this.faultPoint = faultPoint;
    }

    @Override
    public void check(SettlementFaultPointV1 point) {
      if (point == faultPoint) {
        throw new IllegalStateException("fault-" + point.name());
      }
    }
  }
}
