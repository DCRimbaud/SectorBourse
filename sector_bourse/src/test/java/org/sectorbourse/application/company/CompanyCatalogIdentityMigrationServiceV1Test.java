/*
 * 测试职责：验证公司目录身份与股票主键联合迁移覆盖真实订单、持仓、账本和成交闭包。
 * 边界：只构造丢弃式 runtime 与内存快照，不接触游戏、正式存档或持久化文件。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.application.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanRefV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationMedianRuleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementModeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;
import org.sectorbourse.modules.company.InMemoryCompanyLifecycleService;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;
import org.sectorbourse.modules.participant.TestPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.testfixtures.TestCompanyCatalogLifecycleMigrationPortV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

class CompanyCatalogIdentityMigrationServiceV1Test {
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String ACCOUNT_ID = "player";

  @Test
  void migratesCommittedRuntimeAndRoundTripsEveryDomainCodec() {
    CompanyIdentityV1 identityShape =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            java.util.Optional.<String>empty(),
            0L,
            "company.hegemony.heavy_industry");
    String legacyInstrumentId = EquityInstrumentIdentityV1.forCompany(identityShape);
    CoreSessionRuntime runtime = runtime(legacyInstrumentId);
    CoreSessionRuntimeSnapshotV1 source;
    String legacyCompanyId;
    try {
      runtime.observeCompanyLifecycle(companyBatch(), companyLifecyclePolicy());
      runtime.observeCompanyLifecycle(companyBatch(), companyLifecyclePolicy());
      legacyCompanyId = runtime.companyLifecycle().all().get(0).identity().companyId();
      assertEquals(legacyInstrumentId, EquityInstrumentIdentityV1.forCompanyId(legacyCompanyId));
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              legacyInstrumentId,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(10L),
              null,
              null,
              null,
              TimeInForce.DAY,
              GENERATION,
              "migration-buy",
              0L,
              0L);
      OrderResultV1 accepted = runtime.submit(command);
      assertTrue(accepted.orderView().isPresent());
      OrderResultV1 filled =
          runtime.executeCurrentTick(
              ACCOUNT_ID, accepted.orderView().get().order().orderId(), "migration-fill");
      assertEquals(OrderStatus.COMPLETED, filled.orderView().get().order().status());
      source = runtime.captureStateSnapshot();
    } finally {
      runtime.close();
    }

    String portableCompanyId =
        CompanyPortableIdV1.derive(
            "testmod", "hegemony", "industry", "company.hegemony.test_profile");
    CompanyCatalogV1 catalog =
        CompanyCatalogV1.of(
            Collections.singletonList(
                new CompanyCatalogEntryV1(
                    portableCompanyId,
                    "company.hegemony.test_profile",
                    "testmod",
                    "hegemony",
                    "industry",
                    "霸业主实集团",
                    "Hegemony Test Group",
                    "HGT",
                    "TEST",
                    "PUBLIC")));
    CompanyCatalogMigrationPlanV1 plan =
        CompanyCatalogMigrationPlanV1.preview(
            source.companyLifecycle().states().stream()
                .map(state -> state.identity())
                .collect(java.util.stream.Collectors.toList()),
            catalog);
    String targetInstrumentId = plan.items().get(0).targetInstrumentId();

    assertThrows(
        IllegalStateException.class,
        () ->
            CompanyCatalogIdentityMigrationServiceV1.migrate(
                source,
                plan,
                (lifecycleSource, migrationPlan) -> {
                  throw new IllegalStateException("rust lifecycle port unavailable");
                },
                TestRuntimeCompositionIdentityPortV1.INSTANCE));
    assertThrows(
        IllegalStateException.class,
        () ->
            CompanyCatalogIdentityMigrationServiceV1.migrate(
                source,
                plan,
                TestCompanyCatalogLifecycleMigrationPortV1.INSTANCE,
                CompanyCatalogIdentityMigrationServiceV1.PortV1.unbound()));
    CompanyCatalogIdentityMigrationServiceV1.MigrationResultV1 result =
        CompanyCatalogIdentityMigrationServiceV1.migrate(
            source,
            plan,
            TestCompanyCatalogLifecycleMigrationPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE);
    CoreSessionRuntimeSnapshotV1 migrated = result.candidate();

    assertNotEquals(source, migrated);
    assertNotEquals(source.stateHash(), migrated.stateHash());
    assertEquals(1, result.remappedCompanies());
    assertEquals(1, result.remappedCompanyStates());
    assertEquals(1, result.remappedInstruments());
    assertTrue(result.impact().requiresMigration());
    assertTargetOnly(
        source,
        migrated,
        legacyCompanyId,
        portableCompanyId,
        legacyInstrumentId,
        targetInstrumentId);
    assertEquals(
        portableCompanyId, migrated.companyLifecycle().states().get(0).identity().companyId());
    assertTrue(migrated.companyLifecycle().states().get(0).identity().catalogOrigin().isPresent());
    assertEquals(portableCompanyId, migrated.companyLifecycle().events().get(0).companyId());
    assertEquals(
        portableCompanyId,
        migrated.companyLifecycle().events().get(0).afterState().identity().companyId());
    assertTrue(
        CompanyNewsArchiveDerivationV1.derive(migrated)
            .entriesForCompany(portableCompanyId)
            .stream()
            .anyMatch(
                entry ->
                    entry.kind()
                        == org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1.KindV1
                            .LIFECYCLE_EVENT));
    CompanyCatalogMigrationPlanV1 repeatedPlan =
        plan(
            migrated,
            CompanyPortableIdV1.derive(
                "testmod", "hegemony", "industry", "company.hegemony.test_profile"));
    CompanyCatalogIdentityMigrationServiceV1.MigrationResultV1 repeated =
        CompanyCatalogIdentityMigrationServiceV1.migrate(
            migrated,
            repeatedPlan,
            TestCompanyCatalogLifecycleMigrationPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE);
    assertEquals(migrated, repeated.candidate());
    assertEquals(0, repeated.remappedCompanies());
    assertEquals(0, repeated.remappedInstruments());

    CoreSessionRuntime restored =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(migrated)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(
          portableCompanyId,
          restored
              .companyForInstrument(targetInstrumentId)
              .orElseThrow(AssertionError::new)
              .identity()
              .companyId());
      assertFalse(restored.companyForInstrument(legacyInstrumentId).isPresent());
      assertTrue(restored.currentMarketState().isPresent());
      assertEquals(
          targetInstrumentId, restored.currentMarketState().get().snapshot().instrumentId());
    } finally {
      restored.close();
    }
  }

  @Test
  void missingCatalogEntryFailsClosedWithoutMutatingSourceSnapshot() {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            java.util.Optional.<String>empty(),
            0L,
            "company.hegemony.heavy_industry");
    CompanyCatalogMigrationPlanV1 missingPlan =
        CompanyCatalogMigrationPlanV1.preview(
            Collections.singletonList(identity), CompanyCatalogV1.empty());
    CoreSessionRuntime runtime = runtime(EquityInstrumentIdentityV1.forCompany(identity));
    CoreSessionRuntimeSnapshotV1 before;
    try {
      before = runtime.captureStateSnapshot();
      assertThrows(
          NullPointerException.class,
          () ->
              CompanyCatalogIdentityMigrationServiceV1.migrate(
                  before, missingPlan, null, TestRuntimeCompositionIdentityPortV1.INSTANCE));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CompanyCatalogIdentityMigrationServiceV1.migrate(
                  before,
                  missingPlan,
                  TestCompanyCatalogLifecycleMigrationPortV1.INSTANCE,
                  TestRuntimeCompositionIdentityPortV1.INSTANCE));
      assertEquals(before, runtime.captureStateSnapshot());
    } finally {
      runtime.close();
    }
  }

  @Test
  void migratesTerminationEventStoreAndReceiptGraphTogether() {
    CompanyIdentityV1 identityShape =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            java.util.Optional.<String>empty(),
            0L,
            "company.hegemony.heavy_industry");
    String legacyInstrumentId = EquityInstrumentIdentityV1.forCompany(identityShape);
    CoreSessionRuntime runtime = runtime(legacyInstrumentId);
    CoreSessionRuntimeSnapshotV1 runtimeSnapshot;
    CompanyIdentityV1 legacyIdentity;
    String legacyStateHash;
    try {
      runtime.observeCompanyLifecycle(companyBatch(), companyLifecyclePolicy());
      legacyIdentity = runtime.companyLifecycle().all().get(0).identity();
      legacyStateHash = runtime.companyLifecycle().all().get(0).stateHash();
      runtimeSnapshot = runtime.captureStateSnapshot();
    } finally {
      runtime.close();
    }
    TerminationFixture fixture =
        terminationFixture(legacyIdentity.companyId(), legacyStateHash, legacyInstrumentId);
    Map<String, List<LedgerTransaction>> ledgerByAccount =
        new TreeMap<String, List<LedgerTransaction>>();
    for (Map.Entry<String, List<LedgerTransaction>> entry :
        runtimeSnapshot.ledger().transactionsByAccount().entrySet()) {
      ledgerByAccount.put(entry.getKey(), new ArrayList<LedgerTransaction>(entry.getValue()));
    }
    List<LedgerTransaction> accountTransactions =
        ledgerByAccount.computeIfAbsent(ACCOUNT_ID, ignored -> new ArrayList<LedgerTransaction>());
    accountTransactions.add(fixture.store.cashflows().get(0).ledgerTransaction());
    RuntimeLedgerSnapshotV1 ledgerWithTermination = new RuntimeLedgerSnapshotV1(ledgerByAccount);
    CoreSessionRuntimeSnapshotV1 source =
        new CoreSessionRuntimeSnapshotV1(
            runtimeSnapshot.runtimeId(),
            runtimeSnapshot.generationId(),
            runtimeSnapshot.componentIds(),
            runtimeSnapshot.compositionHash(),
            runtimeSnapshot.impactTransitionPolicy(),
            runtimeSnapshot.reservationPolicy(),
            ledgerWithTermination,
            runtimeSnapshot.positions(),
            runtimeSnapshot.orders(),
            runtimeSnapshot.fillPortfolio(),
            runtimeSnapshot.companyLifecycle(),
            fixture.events,
            fixture.store);
    CompanyCatalogMigrationPlanV1 plan =
        plan(
            source,
            CompanyPortableIdV1.derive(
                "testmod", "hegemony", "industry", "company.hegemony.test_profile"));
    String portableCompanyId = plan.items().get(0).alias().get().portableCompanyId();
    String targetInstrumentId = plan.items().get(0).targetInstrumentId();

    CoreSessionRuntimeSnapshotV1 migrated =
        CompanyCatalogIdentityMigrationServiceV1.migrate(
                source,
                plan,
                TestCompanyCatalogLifecycleMigrationPortV1.INSTANCE,
                TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .candidate();

    CompanyTerminationEventV1 event = migrated.terminationEvents().events().get(0);
    assertEquals(portableCompanyId, event.companyId());
    assertEquals(targetInstrumentId, event.instrumentId());
    assertEquals(migrated.companyLifecycle().states().get(0).stateHash(), event.companyStateHash());
    TerminationPriceRecordV1 record = migrated.terminationStore().priceRecords().get(0);
    TerminationExecutionPlanV1 terminationPlan = migrated.terminationStore().plans().get(0);
    TerminationLiquidityQuoteV1 quote = migrated.terminationStore().quotes().get(0);
    SettlementCashflowV1 cashflow = migrated.terminationStore().cashflows().get(0);
    TerminationExecutionBatchV1 batch = migrated.terminationStore().batches().get(0);
    TerminationExecutionQueueV1 queue = migrated.terminationStore().queues().get(0);
    TerminationSettlementCommandV1 command =
        migrated.terminationStore().settlementEntries().get(0).command();
    TerminationSettlementResultV1 result =
        migrated.terminationStore().settlementEntries().get(0).result();

    assertEquals(targetInstrumentId, record.instrumentId());
    assertEquals(targetInstrumentId, terminationPlan.instrumentId());
    assertEquals(targetInstrumentId, quote.instrumentId());
    assertEquals(targetInstrumentId, cashflow.instrumentId());
    assertEquals(targetInstrumentId, batch.plan().instrumentId());
    assertEquals(targetInstrumentId, queue.plan().instrumentId());
    assertEquals(portableCompanyId, command.companyId());
    assertEquals(targetInstrumentId, command.instrumentId());
    assertEquals(
        migrated.companyLifecycle().states().get(0).stateHash(),
        command.expectedCompanyStateHash());
    assertEquals(quote.quoteHash(), command.quoteHash());
    assertEquals(TerminationSettlementStatusV1.APPLIED, result.status());
    assertEquals(batch, result.batch().get());
    assertEquals(cashflow, result.cashflow().get());
    assertEquals(queue, result.queue().get());
    assertNotEquals(event.eventHash(), fixture.events.events().get(0).eventHash());
    assertNotEquals(quote.quoteHash(), fixture.store.quotes().get(0).quoteHash());
    assertNotEquals(legacyInstrumentId, batch.plan().instrumentId());
    cashflow
        .ledgerTransaction()
        .postings()
        .forEach(
            posting -> {
              assertTrue(posting.instrumentId().isPresent());
              assertEquals(targetInstrumentId, posting.instrumentId().get());
            });
    assertTrue(
        migrated.ledger().transactionsByAccount().get(ACCOUNT_ID).stream()
            .anyMatch(
                transaction ->
                    transaction
                            .transactionId()
                            .equals("term-tx-" + cashflow.terminationBatchIdentityHash())
                        && transaction
                            .terminationBatchIdentityHash()
                            .orElse("")
                            .equals(cashflow.terminationBatchIdentityHash())
                        && transaction.postings().stream()
                            .allMatch(
                                posting ->
                                    posting.instrumentId().orElse("").equals(targetInstrumentId))));
  }

  private static void assertTargetOnly(
      CoreSessionRuntimeSnapshotV1 source,
      CoreSessionRuntimeSnapshotV1 migrated,
      String legacyCompanyId,
      String portableCompanyId,
      String legacyInstrumentId,
      String targetInstrumentId) {
    assertEquals(source.orders().orders().size(), migrated.orders().orders().size());
    assertEquals(source.orders().reservations().size(), migrated.orders().reservations().size());
    assertEquals(source.fills().records().size(), migrated.fills().records().size());
    assertEquals(source.positions().accounts().size(), migrated.positions().accounts().size());
    assertFalse(legacyCompanyId.equals(portableCompanyId));
    for (org.sectorbourse.contracts.order.OrderV2 order : migrated.orders().orders()) {
      assertEquals(targetInstrumentId, order.instrumentId());
    }
    for (org.sectorbourse.contracts.order.ReservationV1 reservation :
        migrated.orders().reservations()) {
      assertEquals(targetInstrumentId, reservation.instrumentId());
    }
    for (org.sectorbourse.contracts.runtime.RuntimeOrderSubmissionEvidenceV1 submission :
        migrated.orders().submissions()) {
      assertEquals(targetInstrumentId, submission.command().instrumentId());
    }
    migrated
        .positions()
        .accounts()
        .values()
        .forEach(
            account ->
                account
                    .lots()
                    .forEach(lot -> assertEquals(targetInstrumentId, lot.instrumentId())));
    migrated
        .ledger()
        .transactionsByAccount()
        .values()
        .forEach(
            transactions ->
                transactions.forEach(
                    transaction ->
                        transaction.postings().stream()
                            .filter(posting -> posting.instrumentId().isPresent())
                            .forEach(
                                posting ->
                                    assertNotEquals(
                                        legacyInstrumentId, posting.instrumentId().get()))));
    assertFalse(migrated.fillPortfolio().markets().containsKey(legacyInstrumentId));
    assertTrue(migrated.fillPortfolio().markets().containsKey(targetInstrumentId));
    for (FillStagedCommitRecordV1 record : migrated.fills().records()) {
      assertEquals(targetInstrumentId, record.intent().instrumentId());
      assertEquals(targetInstrumentId, record.attributionRecord().instrumentId());
      assertTrue(record.stage3Evidence().isPresent());
      assertEquals(targetInstrumentId, record.stage3Evidence().get().instrumentId());
      record.ledgerTransaction().postings().stream()
          .filter(posting -> posting.instrumentId().isPresent())
          .forEach(posting -> assertNotEquals(legacyInstrumentId, posting.instrumentId().get()));
    }
  }

  private static CompanyCatalogMigrationPlanV1 plan(
      CoreSessionRuntimeSnapshotV1 source, String portableCompanyId) {
    CompanyCatalogV1 catalog = migrationCatalog(portableCompanyId);
    return CompanyCatalogMigrationPlanV1.preview(
        source.companyLifecycle().states().stream()
            .map(state -> state.identity())
            .collect(java.util.stream.Collectors.toList()),
        catalog);
  }

  private static CompanyCatalogV1 migrationCatalog(String portableCompanyId) {
    return CompanyCatalogV1.of(
        Collections.singletonList(
            new CompanyCatalogEntryV1(
                portableCompanyId,
                "company.hegemony.test_profile",
                "testmod",
                "hegemony",
                "industry",
                "霸业主实集团",
                "Hegemony Test Group",
                "HGT",
                "TEST",
                "PUBLIC")));
  }

  private static TerminationFixture terminationFixture(
      String companyId, String companyStateHash, String instrumentId) {
    String eventId = "termination-event-a";
    TerminationFeePolicyV1 feePolicy =
        new TerminationFeePolicyV1(
            "fee-default", 1, RatePpm.ofUnitInterval(0L), Money.zero(), RateBps.ofMinorUnits(0L));
    CompanyTerminationEventV1 unsignedEvent =
        new CompanyTerminationEventV1(
            eventId,
            "termination-event-key",
            companyId,
            instrumentId,
            TerminationKindV1.STOCK_DELIST,
            10L,
            companyStateHash,
            repeat('1'),
            feePolicy.feePolicyHash(),
            Money.zero(),
            repeat('0'));
    CompanyTerminationEventV1 event =
        new CompanyTerminationEventV1(
            unsignedEvent.eventId(),
            unsignedEvent.idempotencyKey(),
            unsignedEvent.companyId(),
            unsignedEvent.instrumentId(),
            unsignedEvent.kind(),
            unsignedEvent.gameDay(),
            unsignedEvent.companyStateHash(),
            unsignedEvent.sourceEvidenceHash(),
            unsignedEvent.feePolicyHash(),
            unsignedEvent.terminationFee(),
            SettlementHashV1.recomputeEventHash(unsignedEvent));
    Price referencePrice = Price.ofRaw(100_000L);
    TerminationPriceSampleV1 sample =
        new TerminationPriceSampleV1(
            "close-sample-a",
            10L,
            referencePrice,
            referencePrice,
            RatePpm.ofUnitInterval(1_000_000L),
            repeat('2'),
            TerminationPriceSampleStatusV1.CERTIFIED);
    TerminationPriceRecordV1 record =
        new TerminationPriceRecordV1(
            "series-a",
            1,
            "record-a",
            "record-a-key",
            instrumentId,
            eventId,
            TerminationKindV1.STOCK_DELIST,
            TerminationValueKindV1.OFFICIAL_CLOSE,
            10L,
            10L,
            1,
            1,
            0,
            0,
            Price.ofRaw(1L),
            "price-policy",
            1,
            repeat('3'),
            "price-alg-v1",
            TerminationMedianRuleV1.LOWER_CENTER,
            Collections.singletonList(sample),
            repeat('4'),
            referencePrice,
            TerminationReferenceBasisV1.OBSERVED_WINDOW,
            2L,
            TerminationPriceStatusV1.CERTIFIED,
            TerminationPriceReasonCodeV1.CERTIFIED,
            null,
            10L,
            10L);
    TerminationExecutionPlanV1 plan =
        new TerminationExecutionPlanV1(
            "plan-a",
            "plan-a-key",
            1,
            record,
            feePolicy,
            "termination-budget",
            1,
            repeat('9'),
            10L,
            7L);
    TerminationExecutionPlanRefV1 planRef = plan.reference();
    String marketEvidenceHash = repeat('e');
    TerminationLiquidityQuoteV1 quote =
        new TerminationLiquidityQuoteV1(
            "quote-a",
            "quote-a-key",
            plan.planId(),
            plan.planHash(),
            ACCOUNT_ID,
            instrumentId,
            eventId,
            event.eventHash(),
            record.recordId(),
            record.recordSeriesId(),
            record.recordVersion(),
            record.recordHash(),
            record.gameDay(),
            record.collectionEndGameDay(),
            record.sampleWindowHash(),
            record.stateGeneration(),
            10L,
            7L,
            marketEvidenceHash,
            Money.ofMinorUnits(200_000L),
            Money.ofMinorUnits(200_000L),
            feePolicy.feePolicyHash(),
            feePolicy.feePolicyVersion(),
            feePolicy.settlementFeeRate(),
            feePolicy.fixedFee(),
            feePolicy.explicitTerminationHaircut(),
            TerminationSettlementModeV1.CASH_ONLY,
            1,
            repeat('9'),
            1,
            repeat('f'),
            1010L,
            TerminationLiquidityQuoteStatusV1.CERTIFIED,
            "NONE");
    String batchIdentity =
        SettlementHashV1.terminationBatchIdentityHash(
            planRef, record, ACCOUNT_ID, 1, marketEvidenceHash, 7L);
    Money carryingAmount = Money.ofMinorUnits(80_000L);
    Money grossNotional = Money.ofMinorUnits(100_000L);
    Money realizedPnl = Money.ofMinorUnits(20_000L);
    LedgerTransaction transaction =
        new LedgerTransaction(
            "term-tx-" + batchIdentity,
            ACCOUNT_ID,
            "cashflow-ledger-key",
            10L,
            LedgerTransactionKind.TERMINATION_SETTLEMENT,
            LedgerStatus.COMMITTED,
            "term-receipt-" + batchIdentity,
            "sector_bourse.termination-batch/" + batchIdentity + "/v1",
            batchIdentity,
            1,
            Arrays.asList(
                new LedgerPosting(
                    AccountCode.LONG_POSITION,
                    Money.zero(),
                    carryingAmount,
                    instrumentId,
                    1L,
                    batchIdentity,
                    1,
                    null),
                new LedgerPosting(
                    AccountCode.CASH_FREE,
                    grossNotional,
                    Money.zero(),
                    instrumentId,
                    0L,
                    batchIdentity,
                    1,
                    null),
                new LedgerPosting(
                    AccountCode.REALIZED_PNL,
                    Money.zero(),
                    realizedPnl,
                    instrumentId,
                    0L,
                    batchIdentity,
                    1,
                    null)));
    SettlementCashflowV1 cashflow =
        new SettlementCashflowV1(
            "cashflow-a",
            "cashflow-a-key",
            batchIdentity,
            planRef,
            record,
            quote,
            ACCOUNT_ID,
            1,
            1,
            10L,
            7L,
            Quantity.ofUnits(1L),
            referencePrice,
            grossNotional,
            Money.zero(),
            grossNotional,
            carryingAmount,
            Money.zero(),
            Money.zero(),
            Money.zero(),
            0L,
            repeat('b'),
            1L,
            repeat('c'),
            transaction);
    TerminationExecutionBatchV1 batch =
        new TerminationExecutionBatchV1(
            "batch-a",
            planRef,
            quote,
            ACCOUNT_ID,
            1,
            10L,
            7L,
            marketEvidenceHash,
            batchIdentity,
            Quantity.ofUnits(1L),
            grossNotional,
            referencePrice,
            1,
            cashflow.cashflowPayloadHash(),
            cashflow.cashflowId(),
            transaction.transactionId(),
            "batch-a-key",
            TerminationExecutionBatchStatusV1.COMMITTED);
    TerminationExecutionQueueV1 queue =
        new TerminationExecutionQueueV1(
            "queue-a",
            planRef,
            ACCOUNT_ID,
            record,
            7L,
            7L,
            Quantity.ofUnits(1L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(0L),
            2,
            1,
            quote.quoteId(),
            TerminationQueueStatusV1.SETTLED);
    TerminationSettlementCommandV1 command =
        new TerminationSettlementCommandV1(
            "settlement-key",
            ACCOUNT_ID,
            companyId,
            instrumentId,
            plan.planId(),
            quote.quoteId(),
            quote.quoteHash(),
            companyStateHash,
            marketEvidenceHash,
            GENERATION,
            10L,
            7L);
    TerminationSettlementResultV1 result =
        TerminationSettlementResultV1.applied(batch, cashflow, queue);
    TerminationStoreSnapshotV1 store =
        new TerminationStoreSnapshotV1(
            Collections.singletonList(record),
            Collections.singletonList(plan),
            Collections.singletonList(
                new TerminationStoreSnapshotV1.SettlementEntryV1(command, result)),
            Collections.singletonList(queue),
            Collections.singletonList(batch),
            Collections.singletonList(cashflow),
            Collections.singletonList(quote));
    return new TerminationFixture(
        new TerminationEventSnapshotV1(Collections.singletonList(event)), store);
  }

  private static CoreSessionRuntime runtime(String instrumentId) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            "migration-public-signal",
            5L,
            "market-a",
            "hegemony",
            java.util.Optional.<String>empty(),
            RatePpm.ofPpm(10_000L),
            RateBps.ofMinorUnits(-100_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(20_000L),
            RatePpm.ofUnitInterval(500_000L),
            24);
    ParticipantMarketBootstrapServiceV1.ResultV1 participant =
        new ParticipantMarketBootstrapServiceV1(
                TestPublicMarketSignalInterpreterPortV1.INSTANCE,
                TestParticipantFlowCalculatorV1.INSTANCE,
                TestConflictAdaptationEngineV1.INSTANCE,
                TestParticipantMarketDayPlanPortV1.INSTANCE)
            .create(
                GENERATION.value(),
                instrumentId,
                5L,
                42L,
                1_000L,
                800L,
                repeat('6'),
                repeat('7'),
                java.util.Optional.<String>empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                new PublicMarketSignalBatchV1(instrumentId, Collections.singletonList(signal)),
                java.util.Optional.<ParticipantMarketContextV1>empty());
    return CoreSessionRuntimeBootstrapFactory.create(
        new CoreSessionBootstrapSpecV1(
            "runtime-catalog-migration",
            GENERATION,
            instrumentId,
            5L,
            8,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            800L,
            100L,
            800L,
            impactPolicy(),
            reservationPolicy(),
            Collections.singletonList(openingTransaction()),
            1L,
            java.util.Optional.of(participant.openInput()),
            java.util.Optional.of(participant.liquidityInput()),
            java.util.Optional.of(participant.context())),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        (barrier, catalog, snapshot) -> new InMemoryCompanyLifecycleService(barrier, catalog),
        TestMarketPriceTransitionPortV1.INSTANCE,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static LedgerTransaction openingTransaction() {
    Money amount = Money.ofCredits(10_000L);
    return new LedgerTransaction(
        "migration-opening",
        ACCOUNT_ID,
        "migration-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "migration/opening",
        Arrays.asList(
            LedgerPosting.debit(AccountCode.CASH_FREE, amount),
            LedgerPosting.credit(AccountCode.EXTERNAL_FLEET, amount)));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(500_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "migration-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static CompanyObservationBatchV1 companyBatch() {
    return new CompanyObservationBatchV1(
        "migration-scan",
        "migration-company-batch",
        0L,
        1L,
        CompanyScanStatus.COMPLETE,
        true,
        true,
        1L,
        repeat('a'),
        Collections.singletonList(
            new CompanyMarketObservationV1(
                "market-a",
                "instance-a",
                repeat('b'),
                java.util.Optional.of("hegemony"),
                CompanyMarketOwnership.NPC,
                CompanyMarketVisibility.VISIBLE,
                "heavy_industry",
                true,
                RatePpm.ofUnitInterval(1_000_000L),
                500L,
                1_000L,
                true,
                true,
                1L,
                false)),
        Collections.emptySet());
  }

  private static CompanyLifecyclePolicyV1 companyLifecyclePolicy() {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "migration-company-policy",
        1,
        0L,
        0L,
        RatePpm.ofUnitInterval(1_000_000L),
        false,
        2,
        RatePpm.ofUnitInterval(1_000_000L),
        0L,
        0L,
        2,
        1,
        2,
        1,
        2,
        365,
        RatePpm.ofUnitInterval(500_000L),
        RatePpm.ofUnitInterval(200_000L),
        2);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static final class TerminationFixture {
    private final TerminationEventSnapshotV1 events;
    private final TerminationStoreSnapshotV1 store;

    private TerminationFixture(
        TerminationEventSnapshotV1 events, TerminationStoreSnapshotV1 store) {
      this.events = events;
      this.store = store;
    }
  }
}
