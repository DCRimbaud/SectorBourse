/*
 * 测试职责：覆盖多市场 lane、次级工具买入和同步日开盘/闭市。
 * 关键不变量：lane 必须同代同 tick，all-or-none 失败不得留下部分发布。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CoreSessionRuntimeStateStoreMapper;
import org.sectorbourse.adapters.persistence.memory.StateStoreTestFixtures;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortFactoryV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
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
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.SessionRuntimeRestoreJournalV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryPort;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryStatusV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1;
import org.sectorbourse.contracts.settlement.CommittedClosingPriceSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityExecutorV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityIntentV1;
import org.sectorbourse.contracts.settlement.TerminationAuthorityReceiptV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.modules.company.InMemoryCompanyLifecycleService;
import org.sectorbourse.modules.equity.NpcEquityInstrumentFactory;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;
import org.sectorbourse.modules.participant.TestPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护首个端到端多市场 runtime 与次级工具现金买入路径。 */
class CoreSessionRuntimeMultiMarketTest {
  private static final GenerationId GENERATION = GenerationId.of(1L);
  private static final String ACCOUNT_ID = "player";

  @Test
  void persistsCompanyLifecycleThroughDirectSnapshot() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      CompanyLifecyclePolicyV1 policy = companyLifecyclePolicy();
      CompanyObservationBatchV1 batch =
          new CompanyObservationBatchV1(
              "company-scan",
              "company-batch",
              1L,
              1L,
              CompanyScanStatus.COMPLETE,
              true,
              false,
              1L,
              repeat('a'),
              Collections.singletonList(
                  new CompanyMarketObservationV1(
                      "market-a",
                      "instance-a",
                      repeat('b'),
                      java.util.Optional.of("faction-a"),
                      CompanyMarketOwnership.NPC,
                      CompanyMarketVisibility.VISIBLE,
                      "sector-a",
                      true,
                      RatePpm.ofUnitInterval(1_000_000L),
                      100L,
                      200L,
                      true,
                      true,
                      1L,
                      false)),
              Collections.<String>emptySet());
      runtime.observeCompanyLifecycle(batch, policy);
      CompanyLifecycleStateV1 company = runtime.companyLifecycle().all().get(0);
      String companyInstrumentId = "eq." + company.identity().companyId().substring(0, 61);
      assertEquals(
          company.stateHash(), runtime.companyForInstrument(companyInstrumentId).get().stateHash());

      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      assertEquals(1, snapshot.companyLifecycle().states().size());
      assertThrows(IllegalStateException.class, runtime::captureRestoreJournal);

      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(snapshot)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        assertEquals(
            company.stateHash(),
            restored.companyLifecycle().find(company.identity().companyId()).get().stateHash());
        assertEquals(snapshot, restored.captureStateSnapshot());
      } finally {
        restored.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void runtimeWithCatalogCreatesPortableCompanyAndRestoresCatalogContext() {
    String profile = "company.faction-a.frontier_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "faction-a", "frontier", profile),
            profile,
            "vanilla",
            "faction-a",
            "frontier",
            "测试前沿",
            "Test Frontier",
            "FRT",
            "MANUAL",
            "PUBLIC");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    CoreSessionRuntime runtime =
        multiLaneBuilder(dualLaneMarkets())
            .withCompanyCatalog(catalog)
            .withCompanyLifecycleFactory(testCompanyFactory())
            .build();
    try {
      runtime.observeCompanyLifecycle(
          companyBatch(
              "catalog-initial", 1L, false, Collections.singletonList(companyObservation())),
          companyLifecyclePolicy());
      CompanyLifecycleStateV1 company = runtime.companyLifecycle().all().get(0);
      assertEquals(
          CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY, company.identity().aggregationKind());
      assertEquals(entry.companyId(), company.identity().companyId());
      String instrumentId =
          new NpcEquityInstrumentFactory()
              .create(company.identity(), 1L)
              .instrumentSpec()
              .instrumentId();
      assertEquals(
          company.stateHash(), runtime.companyForInstrument(instrumentId).get().stateHash());

      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(snapshot)
              .withCompanyCatalog(catalog)
              .withCompanyLifecycleFactory(testCompanyFactory())
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        restored.observeCompanyLifecycle(
            companyBatch(
                "catalog-next",
                2L,
                true,
                Collections.singletonList(
                    companyObservation("market-b", "instance-b", "sector-a"))),
            companyLifecyclePolicy());
        assertEquals(1, restored.companyLifecycle().all().size());
        assertEquals(
            entry.companyId(), restored.companyLifecycle().all().get(0).identity().companyId());
      } finally {
        restored.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void industryDisruptionLedgerPreservesDifferentialsAcrossRuntimeRestore() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      IndustryDisruptionFacilityEvidenceV1 first = disruptionEvidence(30_000L, 60_000L, 0L, 0L);
      IndustryDisruptionRevaluationV1 added =
          runtime.observeIndustryDisruptionEvidence(Collections.singletonList(first), 1L);
      assertEquals(OptionalLong.of(60_000L), added.knownTotalDeltaMinorUnits());
      IndustryDisruptionLedgerSnapshotV1 ledger =
          runtime.industryDisruptionLedger().orElseThrow(AssertionError::new);
      CoreSessionRuntime snapshotRuntime =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(runtime.captureStateSnapshot())
              .withIndustryDisruptionLedger(ledger)
              .withIndustryDisruptionValuationPort(TestIndustryDisruptionValuationPortV1.INSTANCE)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        IndustryDisruptionRevaluationV1 duplicate =
            snapshotRuntime.observeIndustryDisruptionEvidence(Collections.singletonList(first), 1L);
        assertTrue(duplicate.duplicateStable());
        assertEquals(OptionalLong.of(0L), duplicate.knownTotalDeltaMinorUnits());

        IndustryDisruptionRevaluationV1 passage =
            snapshotRuntime.observeIndustryDisruptionEvidence(
                Collections.singletonList(disruptionEvidence(30_000L, 59_000L, 0L, 0L)), 2L);
        assertEquals(OptionalLong.of(0L), passage.knownTotalDeltaMinorUnits());

        IndustryDisruptionRevaluationV1 extension =
            snapshotRuntime.observeIndustryDisruptionEvidence(
                Collections.singletonList(disruptionEvidence(30_000L, 70_000L, 0L, 0L)), 3L);
        assertEquals(OptionalLong.of(12_000L), extension.knownTotalDeltaMinorUnits());
        assertThrows(
            IllegalArgumentException.class,
            () ->
                snapshotRuntime.observeIndustryDisruptionEvidence(
                    Collections.singletonList(first), 2L));
      } finally {
        snapshotRuntime.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void companyNewsArchiveDerivesCommittedLifecycleEventsFromRuntime() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      runtime.observeCompanyLifecycle(
          companyBatch("news-archive", 1L, true, Collections.singletonList(companyObservation())),
          companyLifecyclePolicy());
      CompanyLifecycleStateV1 company = runtime.companyLifecycle().all().get(0);

      CompanyNewsArchiveSnapshotV1 archive =
          runtime.companyNewsArchive().orElseThrow(AssertionError::new);
      List<CompanyNewsArchiveEntryV1> entries =
          archive.entriesForCompany(company.identity().companyId());

      assertFalse(entries.isEmpty());
      boolean registered = false;
      for (CompanyNewsArchiveEntryV1 entry : entries) {
        if (entry.kind() == CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT
            && entry.lifecycleReason().isPresent()
            && entry.lifecycleReason().get() == CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED) {
          registered = true;
        }
      }
      assertTrue(registered);
    } finally {
      runtime.close();
    }
  }

  @Test
  void companyNewsArchiveDerivesCommittedSignalsLinkedThroughCoveredMarket() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            "news-signal",
            100L,
            "market-a",
            "faction-a",
            java.util.Optional.<String>empty(),
            RatePpm.ofPpm(10_000L),
            RateBps.ofMinorUnits(-100_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(20_000L),
            RatePpm.ofUnitInterval(500_000L),
            2);
    ParticipantMarketBootstrapServiceV1.ResultV1 participant =
        new ParticipantMarketBootstrapServiceV1(
                TestPublicMarketSignalInterpreterPortV1.INSTANCE,
                TestParticipantFlowCalculatorV1.INSTANCE,
                TestConflictAdaptationEngineV1.INSTANCE,
                TestParticipantMarketDayPlanPortV1.INSTANCE)
            .create(
                "0000000001",
                "equity:a",
                100L,
                42L,
                1_000L,
                800L,
                repeat('a'),
                repeat('b'),
                java.util.Optional.<String>empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(signal)),
                java.util.Optional.<ParticipantMarketContextV1>empty());
    CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            new CoreSessionBootstrapSpecV1(
                "runtime-news-signal",
                GENERATION,
                "equity:a",
                100L,
                8,
                Price.ofRaw(100_000L),
                Price.ofRaw(99_990L),
                Price.ofRaw(100_010L),
                800L,
                100L,
                800L,
                impactPolicy(),
                reservationPolicy(),
                Collections.<LedgerTransaction>emptyList(),
                1L,
                java.util.Optional.of(participant.openInput()),
                java.util.Optional.of(participant.liquidityInput()),
                java.util.Optional.of(participant.context())),
            SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
            testCompanyFactory(),
            TestMarketPriceTransitionPortV1.INSTANCE,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE);
    try {
      runtime.observeCompanyLifecycle(
          companyBatch("news-signal", 1L, true, Collections.singletonList(companyObservation())),
          companyLifecyclePolicy());
      String companyId = runtime.companyLifecycle().all().get(0).identity().companyId();
      CompanyNewsArchiveSnapshotV1 archive =
          runtime.companyNewsArchive().orElseThrow(AssertionError::new);

      int matches = 0;
      for (CompanyNewsArchiveEntryV1 entry : archive.entriesForCompany(companyId)) {
        if (entry.kind() == CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL
            && entry.sourceId().equals("news-signal")) {
          matches++;
          assertEquals(100L, entry.gameDay());
          assertEquals("market-a", entry.marketId().get());
          assertEquals(
              signal.effectivePressureDeltaBps().minorUnits(),
              entry.effectivePressureDeltaBps().getAsLong());
        }
      }
      assertEquals(1, matches);
    } finally {
      runtime.close();
    }
  }

  @Test
  void terminationWorkflowReturnsDeferredBeforeEnoughCertifiedClosingHistory() {
    CompanyIdentityV1 company =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            java.util.Optional.<String>empty(),
            0L,
            "company.consortium.faction-a.sector-a");
    String instrumentId =
        new NpcEquityInstrumentFactory().create(company, 1L).instrumentSpec().instrumentId();
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId("runtime-termination")
            .withGenerationId(GENERATION)
            .withInitialMarketState(initialMarket(instrumentId, 100_000L))
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withOpeningTransactions(Collections.singletonList(openingTransaction()))
            .withCompanyLifecycleFactory(testCompanyFactory())
            .build();
    try {
      CompanyLifecyclePolicyV1 policy = companyLifecyclePolicy();
      CompanyLifecycleStateV1 state = null;
      for (long day = 1L; day <= 20L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "present-" + day, day, day > 1L, Collections.singletonList(companyObservation())),
            policy);
        state = runtime.companyLifecycle().all().get(0);
        if (state.listed()) {
          break;
        }
      }
      assertTrue(state.listed());
      for (long day = 21L; day <= 30L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "missing-" + day, day, true, Collections.<CompanyMarketObservationV1>emptyList()),
            policy);
      }
      assertEquals(
          org.sectorbourse.contracts.company.InstrumentLifecycle.DELIST_PENDING,
          runtime.companyForInstrument(instrumentId).get().instrumentLifecycle());

      TerminationSettlementResultV1 result =
          runtime.settleNpcTermination(ACCOUNT_ID, instrumentId, "termination-ui-1");

      assertEquals(
          TerminationSettlementStatusV1.DEFERRED,
          result.status(),
          result.reasonCode().map(Object::toString).orElse("no reason"));
      assertEquals(TerminationSettlementReasonCodeV1.NO_LIQUIDITY, result.reasonCode().get());
    } finally {
      runtime.close();
    }
  }

  @Test
  void authorityTerminationPublishesAuditInsideOneLeaseAndSurvivesSnapshot() {
    CompanyIdentityV1 company =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            java.util.Optional.<String>empty(),
            0L,
            "company.authority.sector-a");
    String instrumentId =
        new NpcEquityInstrumentFactory().create(company, 1L).instrumentSpec().instrumentId();
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId("runtime-authority-termination")
            .withGenerationId(GENERATION)
            .withInitialMarketState(initialMarket(instrumentId, 100_000L))
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .withMarketDayOpenSource(new SequenceDayOpenSource())
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withOpeningTransactions(Collections.singletonList(openingTransaction()))
            .withCompanyLifecycleFactory(testCompanyFactory())
            .build();
    bindTestTerminationHistory(runtime, instrumentId);
    try {
      for (int index = 1; index < 8; index++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      assertTrue(runtime.closeTradingDay());
      for (int day = 101; day <= 109; day++) {
        assertTrue(runtime.openNextTradingDay().isPresent());
        for (int index = 1; index < 8; index++) {
          assertTrue(runtime.advanceToNextExecutionTick());
        }
        assertTrue(runtime.closeTradingDay());
      }

      CompanyLifecyclePolicyV1 policy = companyLifecyclePolicy();
      CompanyLifecycleStateV1 state = null;
      for (long day = 1L; day <= 20L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "authority-present-" + day,
                day,
                day > 1L,
                Collections.singletonList(companyObservation())),
            policy);
        state = runtime.companyLifecycle().all().get(0);
        if (state.listed()) {
          break;
        }
      }
      assertTrue(state.listed());
      for (long day = 21L; day <= 30L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "authority-missing-" + day,
                day,
                true,
                Collections.<CompanyMarketObservationV1>emptyList()),
            policy);
      }
      assertEquals(
          org.sectorbourse.contracts.company.InstrumentLifecycle.DELIST_PENDING,
          runtime.companyForInstrument(instrumentId).get().instrumentLifecycle());

      FakeAuthorityTerminationExecutor executor =
          new FakeAuthorityTerminationExecutor(runtime, ACCOUNT_ID);
      TerminationSettlementResultV1 result =
          runtime.settleNpcTerminationWithAuthority(
              ACCOUNT_ID, instrumentId, "authority-ui-1", executor);

      assertEquals(
          TerminationSettlementStatusV1.APPLIED,
          result.status(),
          result.recoveryEvidence().orElse(""));
      assertEquals(
          org.sectorbourse.contracts.company.InstrumentLifecycle.SETTLED,
          runtime.companyForInstrument(instrumentId).get().instrumentLifecycle());
      assertTrue(
          runtime
              .terminationService()
              .executionQueue(executor.intent().get().command().planId(), ACCOUNT_ID)
              .isPresent());
      TerminationSettlementResultV1 replay =
          runtime.settleNpcTerminationWithAuthority(
              ACCOUNT_ID, instrumentId, "authority-ui-1", executor);
      assertEquals(
          TerminationSettlementStatusV1.REPLAYED,
          replay.status(),
          replay.recoveryEvidence().orElse(""));

      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      Map<org.sectorbourse.contracts.persistence.GenerationDomain, String> persistedParts =
          CoreSessionRuntimeStateStoreMapper.encode(
              snapshot, StateStoreTestFixtures.emptyJournalText());
      assertEquals(snapshot, CoreSessionRuntimeStateStoreMapper.decode(persistedParts));
      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(snapshot)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        TerminationExecutionQueueV1 queue =
            restored
                .terminationService()
                .executionQueue(executor.intent().get().command().planId(), ACCOUNT_ID)
                .get();
        assertEquals(
            org.sectorbourse.contracts.settlement.TerminationQueueStatusV1.SETTLED, queue.status());
        assertEquals(
            executor.receipt().get().ledgerTransaction(),
            restored
                .terminationService()
                .cashflows(executor.intent().get().command().planId(), ACCOUNT_ID)
                .get(0)
                .ledgerTransaction());
      } finally {
        restored.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void failedAuthorityAuditPublicationBlocksSaveAndCanRecoverInProcess() {
    CompanyIdentityV1 company =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "faction-a",
            "sector-a",
            java.util.Optional.<String>empty(),
            0L,
            "company.authority-recovery.sector-a");
    String instrumentId =
        new NpcEquityInstrumentFactory().create(company, 1L).instrumentSpec().instrumentId();
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId("runtime-authority-recovery")
            .withGenerationId(GENERATION)
            .withInitialMarketState(initialMarket(instrumentId, 100_000L))
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .withMarketDayOpenSource(new SequenceDayOpenSource())
            .withImpactTransitionPolicy(impactPolicy())
            .withReservationPolicy(reservationPolicy())
            .withOpeningTransactions(Collections.singletonList(openingTransaction()))
            .withCompanyLifecycleFactory(testCompanyFactory())
            .build();
    bindTestTerminationHistory(runtime, instrumentId);
    try {
      for (int index = 1; index < 8; index++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      assertTrue(runtime.closeTradingDay());
      for (int day = 101; day <= 109; day++) {
        assertTrue(runtime.openNextTradingDay().isPresent());
        for (int index = 1; index < 8; index++) {
          assertTrue(runtime.advanceToNextExecutionTick());
        }
        assertTrue(runtime.closeTradingDay());
      }
      CompanyLifecyclePolicyV1 policy = companyLifecyclePolicy();
      CompanyLifecycleStateV1 state = null;
      for (long day = 1L; day <= 20L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "recovery-present-" + day,
                day,
                day > 1L,
                Collections.singletonList(companyObservation())),
            policy);
        state = runtime.companyLifecycle().all().get(0);
        if (state.listed()) {
          break;
        }
      }
      assertTrue(state.listed());
      for (long day = 21L; day <= 30L; day++) {
        runtime.observeCompanyLifecycle(
            companyBatch(
                "recovery-missing-" + day,
                day,
                true,
                Collections.<CompanyMarketObservationV1>emptyList()),
            policy);
      }

      FakeAuthorityTerminationExecutor executor =
          new FakeAuthorityTerminationExecutor(runtime, ACCOUNT_ID, true);
      TerminationSettlementResultV1 first =
          runtime.settleNpcTerminationWithAuthority(
              ACCOUNT_ID, instrumentId, "authority-recovery-ui", executor);
      assertEquals(
          TerminationSettlementStatusV1.RECOVERY_REQUIRED,
          first.status(),
          first
              .recoveryEvidence()
              .orElseGet(() -> first.reasonCode().map(Object::toString).orElse("no reason")));
      assertThrows(IllegalStateException.class, runtime::captureStateSnapshot);

      TerminationSettlementResultV1 recovered =
          runtime.settleNpcTerminationWithAuthority(
              ACCOUNT_ID, instrumentId, "authority-recovery-ui", executor);
      assertEquals(
          TerminationSettlementStatusV1.APPLIED,
          recovered.status(),
          recovered.recoveryEvidence().orElse(""));
      assertTrue(
          runtime
              .terminationService()
              .settlementByIdempotencyKey("authority-recovery-ui")
              .isPresent());
      assertDoesNotThrow(runtime::captureStateSnapshot);
    } finally {
      runtime.close();
    }
  }

  @Test
  void persistsTerminationEventThroughDirectSnapshot() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      CompanyLifecyclePolicyV1 policy = companyLifecyclePolicy();
      CompanyObservationBatchV1 batch =
          new CompanyObservationBatchV1(
              "event-company-scan",
              "event-company-batch",
              1L,
              1L,
              CompanyScanStatus.COMPLETE,
              true,
              false,
              1L,
              repeat('e'),
              Collections.singletonList(
                  new CompanyMarketObservationV1(
                      "market-a",
                      "instance-a",
                      repeat('f'),
                      java.util.Optional.of("faction-a"),
                      CompanyMarketOwnership.NPC,
                      CompanyMarketVisibility.VISIBLE,
                      "sector-a",
                      true,
                      RatePpm.ofUnitInterval(1_000_000L),
                      100L,
                      200L,
                      true,
                      true,
                      1L,
                      false)),
              Collections.<String>emptySet());
      runtime.observeCompanyLifecycle(batch, policy);
      CompanyLifecycleStateV1 company = runtime.companyLifecycle().all().get(0);
      CompanyTerminationEventV1 unsigned =
          new CompanyTerminationEventV1(
              "termination-a",
              "termination-a-key",
              company.identity().companyId(),
              "equity:a",
              TerminationKindV1.STOCK_DELIST,
              1L,
              company.stateHash(),
              repeat('c'),
              repeat('d'),
              Money.zero(),
              repeat('0'));
      CompanyTerminationEventV1 event =
          new CompanyTerminationEventV1(
              unsigned.eventId(),
              unsigned.idempotencyKey(),
              unsigned.companyId(),
              unsigned.instrumentId(),
              unsigned.kind(),
              unsigned.gameDay(),
              unsigned.companyStateHash(),
              unsigned.sourceEvidenceHash(),
              unsigned.feePolicyHash(),
              unsigned.terminationFee(),
              SettlementHashV1.recomputeEventHash(unsigned));
      runtime.commitTerminationEvent(event);

      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      assertEquals(1, snapshot.terminationEvents().events().size());
      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(snapshot)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        assertTrue(restored.terminationEvidence().terminationEvent(event.eventId()).isPresent());
        assertEquals(event, restored.terminationEvidence().terminationEvent(event.eventId()).get());
      } finally {
        restored.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void restoresDualLaneRuntimeAndFillsOnSecondaryInstrument() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      assertEquals(Arrays.asList("equity:a", "equity:b"), runtime.marketInstrumentIds());
      assertTrue(runtime.quoteReads().quote("equity:b", 0L) != null);

      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              "equity:b",
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "multi-market-buy",
              0L);
      OrderResultV1 submitted = runtime.submit(command);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
      OrderResultV1 filled =
          runtime.executeCurrentTick(
              ACCOUNT_ID, submitted.orderView().get().order().orderId(), "multi-market-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, filled.status());
      assertEquals(OrderStatus.COMPLETED, filled.orderView().get().order().status());
      assertEquals("equity:b", runtime.accountReads().positions(ACCOUNT_ID).get(0).instrumentId());
      String companyHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
      assertTrue(
          runtime
              .terminationGlobalPositions()
              .hasOutstandingLongPosition("company-a", "equity:b", companyHash, "other-account"));
      assertFalse(
          runtime
              .terminationGlobalPositions()
              .hasOutstandingLongPosition("company-a", "equity:b", companyHash, ACCOUNT_ID));
      CoreSessionRuntimeReadSnapshotV1 readSnapshot = runtime.readSnapshot(ACCOUNT_ID);
      assertTrue(readSnapshot.previousCleanMark("equity:b").isPresent());
      java.util.List<Price> recentMarks = readSnapshot.recentCleanMarks("equity:b");
      assertTrue(recentMarks.size() >= 2);
      assertEquals(
          readSnapshot.previousCleanMark("equity:b").get(),
          recentMarks.get(recentMarks.size() - 2));
      assertEquals(
          runtime.currentMarketState("equity:b").get().snapshot().cleanMark(),
          recentMarks.get(recentMarks.size() - 1));
      java.util.List<org.sectorbourse.contracts.runtime.CommittedPriceSampleV1> samples =
          runtime.readPriceHistory(
              "equity:b", CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES);
      assertEquals(recentMarks.size(), samples.size());
      assertEquals(
          runtime.currentMarketState("equity:b").get().snapshot().dayId(),
          samples.get(samples.size() - 1).dayId());
      assertEquals(
          runtime.currentMarketState("equity:b").get().snapshot().tick(),
          samples.get(samples.size() - 1).tick());
      assertTrue(samples.get(samples.size() - 1).marketActivityVolumeUnits() > 0L);
      CommittedMarketViewSnapshotV1 marketView =
          runtime.readCommittedMarketView(CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS);
      assertEquals(2, marketView.markets().size());
      assertTrue(marketView.previousCleanMarks().containsKey("equity:b"));
      assertEquals(recentMarks, marketView.recentCleanMarks().get("equity:b"));
      StockRiskResultV1 risk = readSnapshot.riskResult().get();
      assertTrue(risk.snapshot().isPresent());
      assertEquals(1, risk.snapshot().get().positions().size());

      CoreSessionRuntimeSnapshotV1 committed = runtime.captureStateSnapshot();
      assertEquals(2, committed.fillPortfolio().markets().size());
      assertEquals(1, committed.fillPortfolio().markets().get("equity:b").records().size());
      assertEquals(0, committed.fillPortfolio().markets().get("equity:a").records().size());

      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withStateSnapshot(committed)
              .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .build();
      try {
        assertEquals(committed, restored.captureStateSnapshot());
      } finally {
        restored.close();
      }

      SessionRuntimeRestoreJournalV1 journal = runtime.captureRestoreJournal();
      CoreSessionRuntime semanticRestore =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withRuntimeId("runtime-multi")
              .withGenerationId(GENERATION)
              .withInitialMarkets(dualLaneMarkets(), dualLaneConfiguration())
              .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .withImpactTransitionPolicy(impactPolicy())
              .withReservationPolicy(reservationPolicy())
              .withOpeningTransactions(Collections.singletonList(openingTransaction()))
              .withRestoreJournal(journal)
              .build();
      try {
        assertEquals(committed, semanticRestore.captureStateSnapshot());
      } finally {
        semanticRestore.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void restoresDualLaneSealedSnapshotWithSecondaryLaneArchive() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    CoreSessionRuntimeSealedSnapshotV1 sealed;
    try {
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              ACCOUNT_ID,
              "equity:b",
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              GENERATION,
              "multi-sealed-secondary-buy",
              0L);
      OrderResultV1 submitted = runtime.submit(command);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
      OrderResultV1 filled =
          runtime.executeCurrentTick(
              ACCOUNT_ID,
              submitted.orderView().orElseThrow(AssertionError::new).order().orderId(),
              "multi-sealed-secondary-fill");
      assertEquals(OrderCommandStatusV1.UPDATED, filled.status());
      CoreSessionRuntimeSnapshotV1 full = runtime.captureStateSnapshot();
      sealed = CoreSessionRuntimeSealedSnapshotV1.fromFull(full, 1);
      assertEquals(0, sealed.fillPortfolio().markets().get("equity:a").archivedRecords().size());
      assertEquals(1, sealed.fillPortfolio().markets().get("equity:b").archivedRecords().size());
      assertTrue(sealed.fillPortfolio().markets().get("equity:b").isCompacted());
    } finally {
      runtime.close();
    }

    CoreSessionRuntime restored =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withSealedStateSnapshot(sealed)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      assertEquals(sealed, restored.captureSealedStateSnapshot());
      assertEquals(
          sealed.fillPortfolio().markets().get("equity:a").currentMarketState(),
          restored.currentMarketState("equity:a").orElseThrow(AssertionError::new));
      assertEquals(
          sealed.fillPortfolio().markets().get("equity:b").currentMarketState(),
          restored.currentMarketState("equity:b").orElseThrow(AssertionError::new));
      assertThrows(IllegalStateException.class, restored::captureStateSnapshot);
    } finally {
      restored.close();
    }
  }

  @Test
  void rejectsSecondaryLaneThatDoesNotMatchCompositionIdentity() {
    CoreSessionRuntime original = freshDualLaneRuntime();
    try {
      CoreSessionRuntimeSnapshotV1 committed = original.captureStateSnapshot();
      Map<String, RuntimeFillSnapshotV1> changedMarkets =
          new TreeMap<String, RuntimeFillSnapshotV1>(committed.fillPortfolio().markets());
      changedMarkets.put("equity:b", runtimeSnapshot("equity:b", false, 110_000L).fills());
      CoreSessionRuntimeSnapshotV1 changed =
          new CoreSessionRuntimeSnapshotV1(
              committed.runtimeId(),
              committed.generationId(),
              committed.componentIds(),
              committed.compositionHash(),
              committed.impactTransitionPolicy(),
              committed.reservationPolicy(),
              committed.ledger(),
              committed.positions(),
              committed.orders(),
              new RuntimeFillPortfolioSnapshotV1("equity:a", changedMarkets));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              CoreSessionRuntime.builder()
                  .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                  .withStateSnapshot(changed)
                  .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                  .build());
    } finally {
      original.close();
    }
  }

  @Test
  void advancesAndSemanticallyRestoresTheWholeMarketClock() {
    Map<String, FillStagedCommitMarketStateV1> initialMarkets = dualLaneMarkets(2L);
    CoreSessionRuntime runtime = freshDualLaneRuntime(initialMarkets);
    try {
      assertTrue(runtime.advanceToNextExecutionTick());
      assertEquals(1L, runtime.currentMarketState("equity:a").get().snapshot().tick());
      assertEquals(1L, runtime.currentMarketState("equity:b").get().snapshot().tick());
      CoreSessionRuntimeSnapshotV1 committed = runtime.captureStateSnapshot();
      SessionRuntimeRestoreJournalV1 journal = runtime.captureRestoreJournal();

      CoreSessionRuntime restored =
          CoreSessionRuntime.builder()
              .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
              .withRuntimeId("runtime-multi")
              .withGenerationId(GENERATION)
              .withInitialMarkets(initialMarkets, dualLaneConfiguration())
              .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
              .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
              .withImpactTransitionPolicy(impactPolicy())
              .withReservationPolicy(reservationPolicy())
              .withOpeningTransactions(Collections.singletonList(openingTransaction()))
              .withRestoreJournal(journal)
              .build();
      try {
        assertEquals(committed, restored.captureStateSnapshot());
      } finally {
        restored.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void opensAndSemanticallyRestoresAValidatedNextMarketDay() {
    Map<String, FillStagedCommitMarketStateV1> initialMarkets = dayEndDualLaneMarkets();
    MarketDayOpenBundleV1 bundle = nextDayBundle(101L);
    MarketDayOpenSourceV1 source = new FixedDayOpenSource(bundle);
    CoreSessionRuntime runtime =
        multiLaneBuilder(initialMarkets).withMarketDayOpenSource(source).build();
    try {
      assertTrue(runtime.openNextTradingDay().isPresent());
      assertEquals(101L, runtime.currentMarketState("equity:a").get().snapshot().dayId());
      assertEquals(0L, runtime.currentMarketState("equity:b").get().snapshot().tick());
      SessionRuntimeRestoreJournalV1 journal = runtime.captureRestoreJournal();
      assertEquals(1, journal.entries().size());
      assertEquals(101L, journal.entries().get(0).marketDayId().getAsLong());

      CoreSessionRuntime semanticRestore =
          multiLaneBuilder(initialMarkets)
              .withMarketDayOpenSource(source)
              .withRestoreJournal(journal)
              .build();
      try {
        assertEquals(runtime.captureStateSnapshot(), semanticRestore.captureStateSnapshot());
      } finally {
        semanticRestore.close();
      }
    } finally {
      runtime.close();
    }
  }

  @Test
  void closesTheLastTickThenOpensTheNextMarketDay() {
    MarketDayOpenBundleV1 bundle = nextDayBundle(101L);
    CoreSessionRuntime runtime =
        multiLaneBuilder(dualLaneMarkets(0L))
            .withMarketDayOpenSource(new FixedDayOpenSource(bundle))
            .build();
    try {
      for (int index = 1; index < 8; index++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      assertEquals(7L, runtime.currentMarketState("equity:a").get().snapshot().tick());
      assertTrue(runtime.closeTradingDay());
      assertEquals(8L, runtime.currentMarketState("equity:b").get().dayState().tickCursor());
      assertTrue(runtime.openNextTradingDay().isPresent());
      assertEquals(101L, runtime.currentMarketState("equity:a").get().snapshot().dayId());
      assertEquals(0L, runtime.currentMarketState("equity:b").get().snapshot().tick());
    } finally {
      runtime.close();
    }
  }

  @Test
  void unboundClosingPriceHistoryNeverFallsBackToCleanMark() {
    CoreSessionRuntime runtime = freshDualLaneRuntime(dualLaneMarkets(0L));
    try {
      for (int index = 1; index < 8; index++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      assertEquals(0, runtime.closingPriceHistory().history("equity:a", 100L, 1).samples().size());
      assertTrue(runtime.closeTradingDay());

      org.sectorbourse.contracts.settlement.CommittedClosingPriceHistoryV1 history =
          runtime.closingPriceHistory().history("equity:a", 100L, 1);
      assertEquals(CommittedClosingPriceHistoryStatusV1.PARTIAL, history.status());
      assertTrue(history.samples().isEmpty());
    } finally {
      runtime.close();
    }
  }

  @Test
  void committedMarkPortReturnsOnlyCurrentCommittedMarketEvidence() {
    CoreSessionRuntime runtime = freshDualLaneRuntime();
    try {
      org.sectorbourse.contracts.account.MarkPriceQuoteV1 mark =
          runtime.committedMarks().mark("equity:a").get();
      FillStagedCommitMarketStateV1 state = runtime.currentMarketState("equity:a").get();
      assertEquals(state.snapshot().cleanMark(), mark.cleanMark());
      assertEquals(state.snapshot().tick(), mark.tick());
      assertEquals(state.snapshot().dayId(), mark.dayId());
      assertEquals(state.snapshot().snapshotHash(), mark.snapshotHash());
      assertEquals(state.dayState().liquidityDayStateHash(), mark.dayStateHash());
      assertEquals(state.impactState().impactStateHash(), mark.impactStateHash());
      assertFalse(runtime.committedMarks().mark("missing").isPresent());
    } finally {
      runtime.close();
    }
  }

  private static CoreSessionRuntime freshDualLaneRuntime() {
    return freshDualLaneRuntime(dualLaneMarkets());
  }

  private static void bindTestTerminationHistory(CoreSessionRuntime runtime, String instrumentId) {
    runtime.bindClosingPriceHistorySource(
        new CommittedClosingPriceHistoryPort() {
          @Override
          public CommittedClosingPriceHistoryV1 history(
              String requestedInstrument, long requestedThroughDay, int targetWindowDays) {
            assertEquals(instrumentId, requestedInstrument);
            List<CommittedClosingPriceSnapshotV1> samples =
                new ArrayList<CommittedClosingPriceSnapshotV1>();
            long firstDay = Math.max(0L, requestedThroughDay - 9L);
            for (long day = firstDay; day <= requestedThroughDay; day++) {
              samples.add(
                  new CommittedClosingPriceSnapshotV1(
                      "test-official-close-" + day,
                      instrumentId,
                      day,
                      Price.ofRaw(100_000L),
                      8L,
                      day,
                      repeat('f'),
                      true));
            }
            return new CommittedClosingPriceHistoryV1(
                instrumentId,
                requestedThroughDay,
                CommittedClosingPriceHistoryStatusV1.COMPLETE,
                samples);
          }

          @Override
          public org.sectorbourse.contracts.runtime.MutationBarrierV1 mutationBarrier() {
            return runtime.mutationBarrier();
          }
        });
  }

  private static CompanyObservationBatchV1 companyBatch(
      String identity,
      long gameDay,
      boolean baselineReady,
      java.util.List<CompanyMarketObservationV1> observations) {
    return new CompanyObservationBatchV1(
        "scan-" + identity,
        "batch-" + identity,
        0L,
        gameDay,
        CompanyScanStatus.COMPLETE,
        true,
        baselineReady,
        1L,
        repeat('c'),
        observations,
        observations.isEmpty()
            ? Collections.singleton("market-a")
            : Collections.<String>emptySet());
  }

  private static CompanyMarketObservationV1 companyObservation() {
    return companyObservation("market-a", "instance-a", "sector-a");
  }

  private static IndustryDisruptionFacilityEvidenceV1 disruptionEvidence(
      long monthlyIncomeMinorUnits,
      long remainingDisruptedDaysMilli,
      long permanentDamageMinorUnits,
      long restartCostMinorUnits) {
    return IndustryDisruptionFacilityEvidenceV1.of(
        "market-a:industry-a",
        OptionalLong.of(monthlyIncomeMinorUnits),
        OptionalLong.of(remainingDisruptedDaysMilli),
        OptionalLong.of(permanentDamageMinorUnits),
        OptionalLong.of(restartCostMinorUnits),
        false,
        true);
  }

  private static CompanyMarketObservationV1 companyObservation(
      String marketId, String instanceId, String sector) {
    return new CompanyMarketObservationV1(
        marketId,
        instanceId,
        repeat('b'),
        java.util.Optional.of("faction-a"),
        CompanyMarketOwnership.NPC,
        CompanyMarketVisibility.VISIBLE,
        sector,
        true,
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        200L,
        true,
        true,
        1L,
        false);
  }

  private static CoreSessionRuntime freshDualLaneRuntime(
      Map<String, FillStagedCommitMarketStateV1> initialMarkets) {
    return multiLaneBuilder(initialMarkets).build();
  }

  private static CoreSessionRuntime.Builder multiLaneBuilder(
      Map<String, FillStagedCommitMarketStateV1> initialMarkets) {
    return CoreSessionRuntime.builder()
        .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
        .withRuntimeId("runtime-multi")
        .withGenerationId(GENERATION)
        .withInitialMarkets(initialMarkets, dualLaneConfiguration())
        .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
        .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
        .withIndustryDisruptionValuationPort(TestIndustryDisruptionValuationPortV1.INSTANCE)
        .withStockRiskEvaluationPort(TestStockRiskEvaluationPorts.closedOracle())
        .withImpactTransitionPolicy(impactPolicy())
        .withReservationPolicy(reservationPolicy())
        .withCompanyLifecycleFactory(testCompanyFactory())
        .withOpeningTransactions(Collections.singletonList(openingTransaction()));
  }

  private static CompanyLifecycleRuntimePortFactoryV1 testCompanyFactory() {
    return (barrier, catalog, snapshot) ->
        snapshot.states().isEmpty()
            ? new InMemoryCompanyLifecycleService(barrier, catalog)
            : InMemoryCompanyLifecycleService.restoreSnapshot(barrier, snapshot, catalog);
  }

  private static Map<String, FillStagedCommitMarketStateV1> dualLaneMarkets() {
    return dualLaneMarkets(0L);
  }

  private static Map<String, FillStagedCommitMarketStateV1> dualLaneMarkets(long tickCursor) {
    Map<String, FillStagedCommitMarketStateV1> initialMarkets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    initialMarkets.put("equity:b", withCursor(initialMarket("equity:b", 100_000L), tickCursor));
    initialMarkets.put("equity:a", withCursor(initialMarket("equity:a", 100_000L), tickCursor));
    return initialMarkets;
  }

  private static Map<String, FillStagedCommitMarketStateV1> dayEndDualLaneMarkets() {
    Map<String, FillStagedCommitMarketStateV1> initialMarkets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    initialMarkets.put("equity:b", atDayEnd(initialMarket("equity:b", 100_000L)));
    initialMarkets.put("equity:a", atDayEnd(initialMarket("equity:a", 100_000L)));
    return initialMarkets;
  }

  private static FillStagedCommitMarketStateV1 atDayEnd(FillStagedCommitMarketStateV1 initial) {
    int ticksPerDay = initial.dayState().ticksPerDay();
    LiquiditySnapshot before = initial.snapshot();
    long lastTick = ticksPerDay - 1L;
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            before.schemaVersion(),
            before.canonicalEncodingVersion(),
            before.instrumentId(),
            lastTick,
            before.dayId(),
            before.generationId(),
            before.cleanMark(),
            before.bid(),
            before.ask(),
            before.spreadBps(),
            before.effectiveSpreadBps(),
            before.lotSizeUnits(),
            before.baseVolumeAtOpen(),
            initial.dayState().tickBudget().get(ticksPerDay - 1),
            before.dailyPlayerBudget(),
            before.dailyPlayerConsumed(),
            before.permanentImpact(),
            before.temporaryImpactCapBps(),
            before.permanentImpactCapBps(),
            before.inventoryPressureBps(),
            before.inventoryPressureCapBps(),
            before.impactStateVersion(),
            before.impactStateHash(),
            before.liquidityPolicyVersion(),
            before.liquidityPolicyHash(),
            before.marketBaseSnapshotHash(),
            before.participantOpenInputId(),
            before.participantOpenInputHash(),
            before.participantLiquidityInputId(),
            before.participantLiquidityInputHash(),
            before.stateVersion() + 1L);
    org.sectorbourse.contracts.market.LiquidityDayState day =
        initial
            .dayState()
            .withProgress(
                initial.dayState().dailyPlayerConsumed(),
                ticksPerDay,
                initial.dayState().lastCommittedFillSeq(),
                initial.dayState().stateVersion() + 1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        initial.impactState(),
        initial.instrumentStatus(),
        initial.availability(),
        initial.executablePrice());
  }

  private static MarketRuntimeConfigurationV1 dualLaneConfiguration() {
    return new MarketRuntimeConfigurationV1("equity:a", true, 100, true, false);
  }

  private static FillStagedCommitMarketStateV1 initialMarket(
      String instrumentId, long referenceRaw) {
    CoreSessionRuntimeSnapshotV1 snapshot = runtimeSnapshot(instrumentId, false, referenceRaw);
    return snapshot.fillPortfolio().markets().get(instrumentId).marketHistory().get(0);
  }

  private static MarketDayOpenBundleV1 nextDayBundle(long dayId) {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:b", nextDayMarket("equity:b", dayId));
    markets.put("equity:a", nextDayMarket("equity:a", dayId));
    return new MarketDayOpenBundleV1(dayId, markets);
  }

  /** 按当前日生成下一交易日的确定性开盘 bundle。 */
  private static final class SequenceDayOpenSource implements MarketDayOpenSourceV1 {
    @Override
    public MarketDayOpenBundleV1 openNextDay(
        long currentDayId, java.util.List<String> currentInstrumentIds) {
      Map<String, FillStagedCommitMarketStateV1> markets =
          new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
      long nextDay = currentDayId + 1L;
      for (String instrumentId : currentInstrumentIds) {
        markets.put(instrumentId, nextDayMarket(instrumentId, nextDay));
      }
      return new MarketDayOpenBundleV1(nextDay, markets);
    }
  }

  /** 在测试工作流内构造一个与 Java audit 身份一致的 Rust 风格回执。 */
  private static final class FakeAuthorityTerminationExecutor
      implements TerminationAuthorityExecutorV1 {
    private final CoreSessionRuntime runtime;
    private final String accountId;
    private final boolean invalidFirst;
    private int settleCalls;
    private TerminationAuthorityIntentV1 intent;
    private TerminationAuthorityReceiptV1 receipt;

    private FakeAuthorityTerminationExecutor(CoreSessionRuntime runtime, String accountId) {
      this(runtime, accountId, false);
    }

    private FakeAuthorityTerminationExecutor(
        CoreSessionRuntime runtime, String accountId, boolean invalidFirst) {
      this.runtime = runtime;
      this.accountId = accountId;
      this.invalidFirst = invalidFirst;
    }

    @Override
    public TerminationAuthorityReceiptV1 settle(TerminationAuthorityIntentV1 nextIntent) {
      if (!runtime.mutationBarrier().isHeldByCurrentThread()) {
        throw new IllegalStateException("authority execution escaped the runtime lease");
      }
      if (!runtime
          .terminationBatchIdentityHash(nextIntent.command())
          .equals(nextIntent.auditBatchIdentityHash())) {
        throw new IllegalStateException("authority identity changed before Rust execution");
      }
      settleCalls++;
      intent = nextIntent;
      TerminationSettlementCommandV1 command = nextIntent.command();
      String identity = nextIntent.auditBatchIdentityHash();
      Price price = nextIntent.referencePrice();
      Money notional = Money.ofMinorUnits(price.raw());
      java.util.List<LedgerPosting> postings =
          Arrays.asList(
              new LedgerPosting(
                  AccountCode.LONG_POSITION,
                  Money.zero(),
                  notional,
                  command.instrumentId(),
                  1L,
                  identity,
                  1,
                  "authority-position"),
              new LedgerPosting(
                  AccountCode.CASH_FREE,
                  notional,
                  Money.zero(),
                  command.instrumentId(),
                  0L,
                  identity,
                  1,
                  "authority-cash"));
      LedgerTransaction transaction =
          new LedgerTransaction(
              "term-tx-" + identity,
              invalidFirst && settleCalls == 1 ? "other-account" : command.accountId(),
              command.idempotencyKey(),
              command.stateGeneration(),
              LedgerTransactionKind.TERMINATION_SETTLEMENT,
              LedgerStatus.COMMITTED,
              "term-receipt-" + identity,
              "sector_bourse.termination-batch/" + identity + "/v1",
              identity,
              1,
              postings);
      receipt =
          new TerminationAuthorityReceiptV1(
              false,
              transaction.transactionId(),
              identity,
              transaction,
              1L,
              price,
              notional,
              Money.zero(),
              notional,
              notional,
              Money.zero(),
              notional,
              notional,
              Money.zero(),
              Money.zero(),
              Money.zero(),
              1L,
              repeat('a'),
              2L,
              repeat('b'));
      return receipt;
    }

    @Override
    public java.util.Optional<TerminationAuthorityReceiptV1> findReceipt(
        String requestedAccountId, String idempotencyKey) {
      if (receipt == null
          || (invalidFirst && settleCalls < 2)
          || !accountId.equals(requestedAccountId)
          || !intent.command().idempotencyKey().equals(idempotencyKey)) {
        return java.util.Optional.empty();
      }
      return java.util.Optional.of(receipt);
    }

    private java.util.Optional<TerminationAuthorityIntentV1> intent() {
      return java.util.Optional.ofNullable(intent);
    }

    private java.util.Optional<TerminationAuthorityReceiptV1> receipt() {
      return java.util.Optional.ofNullable(receipt);
    }
  }

  /** 返回固定 bundle，同时断言精确当前日与 lane 请求。 */
  private static final class FixedDayOpenSource implements MarketDayOpenSourceV1 {
    /** fresh 与语义恢复路径共用的已预校验 bundle。 */
    private final MarketDayOpenBundleV1 bundle;

    /** 创建确定性来源。 */
    private FixedDayOpenSource(MarketDayOpenBundleV1 bundle) {
      this.bundle = bundle;
    }

    /** {@inheritDoc} */
    @Override
    public MarketDayOpenBundleV1 openNextDay(
        long currentDayId, java.util.List<String> currentInstrumentIds) {
      assertEquals(100L, currentDayId);
      assertEquals(Arrays.asList("equity:a", "equity:b"), currentInstrumentIds);
      return bundle;
    }
  }

  private static FillStagedCommitMarketStateV1 nextDayMarket(String instrumentId, long dayId) {
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "runtime-next-day-" + instrumentId.replace(':', '-'),
            GENERATION,
            instrumentId,
            dayId,
            8,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_990L),
            Price.ofRaw(100_010L),
            800L,
            100L,
            800L,
            impactPolicy(),
            reservationPolicy(),
            Collections.<LedgerTransaction>emptyList());
    return CoreSessionRuntimeBootstrapFactory.createMarketState(spec);
  }

  private static FillStagedCommitMarketStateV1 withCursor(
      FillStagedCommitMarketStateV1 initial, long tickCursor) {
    return new FillStagedCommitMarketStateV1(
        initial.snapshot(),
        initial
            .dayState()
            .withProgress(
                initial.dayState().dailyPlayerConsumed(),
                tickCursor,
                initial.dayState().lastCommittedFillSeq(),
                initial.dayState().stateVersion()),
        initial.impactState(),
        initial.instrumentStatus(),
        initial.availability(),
        initial.executablePrice());
  }

  private static CoreSessionRuntimeSnapshotV1 runtimeSnapshot(
      String instrumentId, boolean includeOpeningCash, long referenceRaw) {
    long halfSpread = Math.max(1L, referenceRaw / 1_000L);
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "runtime-" + instrumentId.replace(':', '-'),
            GENERATION,
            instrumentId,
            100L,
            8,
            Price.ofRaw(referenceRaw),
            Price.ofRaw(referenceRaw - halfSpread),
            Price.ofRaw(referenceRaw + halfSpread),
            800L,
            100L,
            800L,
            impactPolicy(),
            reservationPolicy(),
            includeOpeningCash
                ? Collections.singletonList(openingTransaction())
                : Collections.<LedgerTransaction>emptyList());
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.captureStateSnapshot();
    }
  }

  private static LedgerTransaction openingTransaction() {
    Money amount = Money.ofCredits(10_000L);
    return new LedgerTransaction(
        "multi-opening",
        ACCOUNT_ID,
        "multi-opening-idem",
        0L,
        LedgerTransactionKind.OPENING_BALANCE,
        LedgerStatus.COMMITTED,
        null,
        "multi/opening",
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
        "multi-runtime-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static CompanyLifecyclePolicyV1 companyLifecyclePolicy() {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "runtime-company-test",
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
}
