/*
 * 测试职责：覆盖显式 MARKET v5 迁移发布、旧根回滚、sealed 恢复、checkpoint 保持和重复拒绝。
 * 边界：全部为丢弃式内存 StateStore 夹具，不使用正式存档或游戏进程。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeCompositionIdentityV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeSaveBridge;
import org.sectorbourse.bootstrap.runtime.MarketSealedMigrationTransactionV1;
import org.sectorbourse.bootstrap.runtime.MarketSealedMigrationTransactionV1.ResultV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeComponentV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.SaveAttemptControlStateV1;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceV1;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 完整 MARKET 到 sealed v5 的显式 StateStore 迁移事务回归。 */
class MarketSealedMigrationTransactionV1Test {
  private static final int FILL_COUNT = 20;
  private static final int RETAINED_STATES = 4;
  private static final String RUNTIME_ID = "market-sealed-migration";

  @Test
  void publishesSealedGenerationThenProductionSaveAndCheckpointPreserveV5() {
    Fixture fixture = fixture();
    InMemoryStateStore store = seededStore(fixture);
    Map<GenerationDomain, String> sourceParts = seededParts(fixture);

    ResultV1 result =
        MarketSealedMigrationTransactionV1.apply(
            store,
            RETAINED_STATES,
            "sealed-market-migration",
            StateStoreTestFixtures.metadata(42L));

    assertTrue(
        result.saveResult().confirmed(),
        result.saveResult().diagnosticCode().orElse("migration save failed"));
    assertTrue(result.preview().strictlySmallerThanSource());
    assertEquals(FILL_COUNT, result.preview().sourceRecordCount());
    assertEquals(
        FILL_COUNT,
        result.preview().retainedRecordCount() + result.preview().archivedRecordCount());
    assertTrue(result.preview().archivedRecordCount() > 0);

    LoadOutcome migrated = store.load();
    assertTrue(migrated.writeAllowed(), migrated.diagnosticCode().orElse("migration not writable"));
    assertEquals(LoadStatus.ACTIVE, migrated.status());
    Map<GenerationDomain, String> targetParts = migrated.selectedPartTexts();
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (domain == GenerationDomain.MARKET) {
        assertFalse(sourceParts.get(domain).equals(targetParts.get(domain)));
        assertTrue(targetParts.get(domain).contains("\"canonical_encoding_version\":5"));
      } else {
        assertEquals(sourceParts.get(domain), targetParts.get(domain), domain.keySuffix());
      }
    }
    CoreSessionRuntimeSealedSnapshotV1 sealed =
        CoreSessionRuntimeStateStoreMapper.decodeSealed(targetParts);
    assertEquals(result.preview().targetStateHash(), sealed.fillPortfolio().stateHash());
    assertThrows(
        IllegalArgumentException.class,
        () -> CoreSessionRuntimeStateStoreMapper.decode(targetParts));

    CoreSessionRuntimeSealedSnapshotV1 restoredSnapshot;
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreSealedWithPriceTransition(store)) {
      restoredSnapshot = coordinator.runtime().captureSealedStateSnapshot();
      assertEquals(sealed, restoredSnapshot);
      assertEquals(0, coordinator.journalSnapshot().companyNewsArchive().entryCount());
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "sealed-migration-session");
      SaveAttemptResult ordinary =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(43L), SaveWriteModeV1.ORDINARY, null);
      assertTrue(ordinary.confirmed(), ordinary.diagnosticCode().orElse("ordinary save failed"));
      assertTrue(bridge.afterGameSave().writesAllowed());
      assertEquals(
          targetParts.get(GenerationDomain.MARKET),
          store.load().selectedPartTexts().get(GenerationDomain.MARKET));
      SaveAttemptResult checkpoint =
          bridge.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              StateStoreTestFixtures.metadata(43L),
              WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
    }

    LoadOutcome afterCheckpoint = store.load();
    assertEquals(
        targetParts.get(GenerationDomain.MARKET),
        afterCheckpoint.selectedPartTexts().get(GenerationDomain.MARKET));
    assertEquals(
        restoredSnapshot,
        CoreSessionRuntimeStateStoreMapper.decodeSealed(afterCheckpoint.selectedPartTexts()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketSealedMigrationTransactionV1.apply(
                store,
                RETAINED_STATES,
                "already-sealed-migration",
                StateStoreTestFixtures.metadata(44L)));
  }

  @Test
  void fullGenerationCannotUseExplicitSealedRestore() {
    Fixture fixture = fixture();
    InMemoryStateStore store = seededStore(fixture);
    assertThrows(IllegalArgumentException.class, () -> restoreSealedWithPriceTransition(store));
  }

  @Test
  void rootWriteFaultRollsBackAndDoesNotPublishHalfGeneration() {
    Fixture fixture = fixture();
    Map<String, String> storage = new TreeMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    assertTrue(
        seed.save(
                new SaveRequest(
                    "full-seed", fixture.parts, null, StateStoreTestFixtures.metadata(41L)))
            .confirmed());
    String oldRoot = storage.get(StateStore.ROOT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    faults.throwAfterRootPut(true);
    ResultV1 failed =
        MarketSealedMigrationTransactionV1.apply(
            failing, RETAINED_STATES, "failing-migration", StateStoreTestFixtures.metadata(42L));

    assertFalse(failed.saveResult().confirmed());
    assertEquals(oldRoot, storage.get(StateStore.ROOT_KEY));
    LoadOutcome afterFailure = new InMemoryStateStore(storage).load();
    assertTrue(afterFailure.writeAllowed());
    assertEquals(LoadStatus.ACTIVE, afterFailure.status());
    assertEquals(
        fixture.parts.get(GenerationDomain.MARKET),
        afterFailure.selectedPartTexts().get(GenerationDomain.MARKET));
    assertFalse(
        afterFailure
            .selectedPartTexts()
            .get(GenerationDomain.MARKET)
            .contains("\"canonical_encoding_version\":5"));

    ResultV1 retried =
        MarketSealedMigrationTransactionV1.apply(
            new InMemoryStateStore(storage),
            RETAINED_STATES,
            "retry-migration",
            StateStoreTestFixtures.metadata(42L));
    assertTrue(
        retried.saveResult().confirmed(),
        retried.saveResult().diagnosticCode().orElse("retry failed"));
    assertTrue(
        new InMemoryStateStore(storage)
            .load()
            .selectedPartTexts()
            .get(GenerationDomain.MARKET)
            .contains("\"canonical_encoding_version\":5"));
  }

  @Test
  void productionCoordinatorWritesAndRestoresV5AndStillReadsLegacyV4() {
    Fixture fixture = fixture();
    InMemoryStateStore v5Store = new InMemoryStateStore(new TreeMap<String, String>());
    CoreSessionRuntime fresh =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(fixture.snapshot)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            v5Store,
            fresh,
            StateStoreTestFixtures.emptyJournalText(),
            "fresh-production-v5",
            StateStoreTestFixtures.metadata(41L))) {
      assertEquals(
          5,
          CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(
              v5Store.load().selectedPartTexts()));
      assertEquals(fixture.snapshot, coordinator.runtime().captureStateSnapshot());
    }
    CoreSessionRuntimeSealedSnapshotV1 persisted =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(
                v5Store.load().selectedPartTexts())
            .snapshot();
    assertTrue(persisted.fillPortfolio().primary().isCompacted());
    assertTrue(persisted.fillPortfolio().primary().archivedRecords().size() > 0);
    assertEquals(FILL_COUNT * 2L + 1L, persisted.fillPortfolio().primary().displayHistory().size());
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreWithPriceTransition(v5Store)) {
      assertEquals(persisted, coordinator.runtime().captureSealedStateSnapshot());
      assertThrows(IllegalStateException.class, coordinator.runtime()::captureStateSnapshot);
    }
    String firstMarketText = v5Store.load().selectedPartTexts().get(GenerationDomain.MARKET);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreWithPriceTransition(v5Store)) {
      SaveAttemptResult repeated =
          coordinator.save(
              "sealed-production-repeat-save",
              StateStoreTestFixtures.metadata(44L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(repeated.confirmed(), repeated.diagnosticCode().orElse("repeat save failed"));
    }
    Map<GenerationDomain, String> afterRepeat = v5Store.load().selectedPartTexts();
    assertEquals(firstMarketText, afterRepeat.get(GenerationDomain.MARKET));
    CoreSessionRuntimeSealedSnapshotV1 repeatedPersisted =
        CoreSessionRuntimeStateStoreMapper.decodeStoredWithHistory(afterRepeat).snapshot();
    assertEquals(persisted, repeatedPersisted);
    assertEquals(
        FILL_COUNT * 2L + 1L, repeatedPersisted.fillPortfolio().primary().displayHistory().size());
    assertEquals(
        CoreSessionRuntimePersistenceCoordinator.PRODUCTION_RETAINED_STATES_PER_LANE,
        repeatedPersisted.fillPortfolio().primary().retainedHistory().size());

    InMemoryStateStore legacyStore = seededStore(fixture);
    assertEquals(
        4,
        CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(
            legacyStore.load().selectedPartTexts()));
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreWithPriceTransition(legacyStore)) {
      assertEquals(fixture.snapshot, coordinator.runtime().captureStateSnapshot());
    }
  }

  @Test
  void upgradeIfNeededPublishesOnceThroughSaveAttemptAndIsIdempotent() {
    Fixture fixture = fixture();
    InMemoryStateStore store = seededStore(fixture);

    MarketSealedMigrationTransactionV1.UpgradeResultV1 migrated =
        MarketSealedMigrationTransactionV1.upgradeIfNeeded(
            store,
            store.load(),
            MarketSealedMigrationTransactionV1.NO_CLIPPING_RETAINED_STATES_PER_LANE,
            "production-load-upgrade");

    assertTrue(migrated.migrated());
    assertEquals(4, migrated.sourceMarketEncodingVersion());
    assertEquals(5, migrated.targetMarketEncodingVersion());
    assertTrue(migrated.migration().isPresent());
    assertTrue(migrated.migration().get().saveResult().confirmed());
    assertTrue(migrated.loadOutcome().writeAllowed());
    assertEquals(
        5,
        CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(
            migrated.loadOutcome().selectedPartTexts()));
    assertEquals(FILL_COUNT, migrated.migration().get().preview().sourceRecordCount());
    assertEquals(0, migrated.migration().get().preview().archivedRecordCount());
    String migratedRoot =
        migrated.loadOutcome().root().orElseThrow(AssertionError::new).rootCommitId().value();

    MarketSealedMigrationTransactionV1.UpgradeResultV1 repeated =
        MarketSealedMigrationTransactionV1.upgradeIfNeeded(
            store,
            store.load(),
            MarketSealedMigrationTransactionV1.NO_CLIPPING_RETAINED_STATES_PER_LANE,
            "production-load-repeat");
    assertFalse(repeated.migrated());
    assertEquals(5, repeated.sourceMarketEncodingVersion());
    assertEquals(5, repeated.targetMarketEncodingVersion());
    assertFalse(repeated.migration().isPresent());
    assertEquals(
        migratedRoot,
        repeated.loadOutcome().root().orElseThrow(AssertionError::new).rootCommitId().value());

    try (CoreSessionRuntimePersistenceCoordinator coordinator = restoreWithPriceTransition(store)) {
      assertEquals(fixture.snapshot, coordinator.runtime().captureStateSnapshot());
    }
  }

  @Test
  void upgradeIfNeededAdvancesExistingLegacySaveAttemptTombstone() {
    Fixture fixture = fixture();
    InMemoryStateStore store = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult legacyAttempt =
        store.saveWithAttempt(
            new SaveRequest(
                "legacy-seed", fixture.parts, null, StateStoreTestFixtures.metadata(41L)),
            "legacy-session",
            1L);
    assertTrue(legacyAttempt.confirmed());
    settleConfirmedAttempt(store, legacyAttempt);
    assertEquals(1L, store.loadControlState().record().ordinal());
    assertTrue(store.load().writeAllowed());

    MarketSealedMigrationTransactionV1.UpgradeResultV1 migrated =
        MarketSealedMigrationTransactionV1.upgradeIfNeeded(
            store,
            store.load(),
            MarketSealedMigrationTransactionV1.NO_CLIPPING_RETAINED_STATES_PER_LANE,
            "legacy-with-tombstone");

    assertTrue(migrated.migrated());
    assertTrue(migrated.migration().get().saveResult().confirmed());
    assertTrue(migrated.loadOutcome().writeAllowed());
    assertEquals(
        "sxb-save-sxb-market-migration-00000000000000000002",
        migrated.migration().get().saveResult().attemptId());
    assertEquals(2L, store.loadControlState().record().ordinal());
    assertEquals(
        5,
        CoreSessionRuntimeStateStoreMapper.marketEncodingVersion(store.load().selectedPartTexts()));
  }

  @Test
  void sealedRestoreJournalMergeKeepsArchivedHistory() {
    Fixture fixture = fixture();
    SectorBourseJournalSnapshotV1 base =
        SectorBourseJournalCodec.decode(fixture.parts.get(GenerationDomain.JOURNAL));
    CompanyNewsArchiveEntryV1 historical =
        CompanyNewsArchiveEntryV1.restore(
            "company-archived",
            Optional.of("market-a"),
            1L,
            0L,
            CompanyNewsArchiveEntryV1.KindV1.PUBLIC_SIGNAL,
            "archived-source",
            repeat('a'),
            Optional.of(PublicMarketSignalKindV1.COMMODITY_DEFICIT),
            OptionalLong.of(-100L),
            Optional.<CompanyLifecycleReasonCodeV1>empty());
    SectorBourseJournalSnapshotV1 withArchive =
        new SectorBourseJournalSnapshotV1(
            base.openingBalance(),
            base.walletJournal(),
            base.companyCatalogBindings(),
            new CompanyNewsArchiveSnapshotV1(Collections.singletonList(historical)),
            base.industryDisruptionLedger());
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.putAll(fixture.parts);
    parts.put(GenerationDomain.JOURNAL, SectorBourseJournalCodec.encode(withArchive));
    InMemoryStateStore store = seededStore(parts);

    ResultV1 result =
        MarketSealedMigrationTransactionV1.apply(
            store,
            RETAINED_STATES,
            "sealed-history-migration",
            StateStoreTestFixtures.metadata(42L));
    assertTrue(result.saveResult().confirmed());
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreSealedWithPriceTransition(store)) {
      assertTrue(coordinator.journalSnapshot().companyNewsArchive().entries().contains(historical));
    }
  }

  private static InMemoryStateStore seededStore(Fixture fixture) {
    return seededStore(fixture.parts);
  }

  private static CoreSessionRuntimePersistenceCoordinator restoreSealedWithPriceTransition(
      StateStore store) {
    return CoreSessionRuntimePersistenceCoordinator.restoreSealed(
        store,
        store.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        TestMarketPriceTransitionPortV1.INSTANCE,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static CoreSessionRuntimePersistenceCoordinator restoreWithPriceTransition(
      StateStore store) {
    return CoreSessionRuntimePersistenceCoordinator.restore(
        store,
        store.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        TestMarketPriceTransitionPortV1.INSTANCE,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  private static InMemoryStateStore seededStore(Map<GenerationDomain, String> parts) {
    InMemoryStateStore store = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult save =
        store.save(new SaveRequest("full-seed", parts, null, StateStoreTestFixtures.metadata(41L)));
    assertTrue(save.confirmed(), save.diagnosticCode().orElse("seed save failed"));
    return store;
  }

  private static Map<GenerationDomain, String> seededParts(Fixture fixture) {
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    copied.putAll(fixture.parts);
    return Collections.unmodifiableMap(copied);
  }

  private static void settleConfirmedAttempt(InMemoryStateStore store, SaveAttemptResult result) {
    SaveAttemptControlStateV1 control = store.loadControlState();
    RootEnvelope root = control.root();
    SaveAttemptRecoveryRecordV1 current = control.record();
    assertEquals(result.attemptId(), current.attemptId());
    SaveAttemptSettlementResultV1 evidenceResult =
        store.settleSaveAttempt(
            new SaveAttemptSettlementRequestV1(
                current.attemptId(),
                current.recordVersion(),
                current.recordHash(),
                root.rootCommitId(),
                current.withEvidence(
                    SaveDiskEvidenceV1.candidateComplete(
                        current.attemptId(),
                        current.candidateRootCommitId(),
                        current.openingBasisId()))));
    assertTrue(
        evidenceResult.status() == SaveAttemptSettlementStatusV1.APPLIED
            || evidenceResult.status() == SaveAttemptSettlementStatusV1.REPLAYED);
    SaveAttemptRecoveryRecordV1 evidence =
        evidenceResult.currentRecord().orElseThrow(AssertionError::new);
    SaveAttemptSettlementResultV1 decisionResult =
        store.settleSaveAttempt(
            new SaveAttemptSettlementRequestV1(
                evidence.attemptId(),
                evidence.recordVersion(),
                evidence.recordHash(),
                root.rootCommitId(),
                evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT)));
    assertTrue(
        decisionResult.status() == SaveAttemptSettlementStatusV1.APPLIED
            || decisionResult.status() == SaveAttemptSettlementStatusV1.REPLAYED);
    SaveAttemptRecoveryRecordV1 decision =
        decisionResult.currentRecord().orElseThrow(AssertionError::new);
    SaveAttemptSettlementResultV1 tombstone =
        store.settleSaveAttempt(
            new SaveAttemptSettlementRequestV1(
                decision.attemptId(),
                decision.recordVersion(),
                decision.recordHash(),
                root.rootCommitId(),
                decision.markTombstone()));
    assertTrue(
        tombstone.status() == SaveAttemptSettlementStatusV1.APPLIED
            || tombstone.status() == SaveAttemptSettlementStatusV1.REPLAYED);
    assertTrue(tombstone.writesAllowed());
  }

  private static Fixture fixture() {
    CashOrderTestFixture orders = new CashOrderTestFixture(reservationPolicy());
    orders.seedCash(10_000_000L);
    for (int index = 0; index < FILL_COUNT; index++) {
      OrderResultV1 submitted =
          orders.application.submit(
              orders.marketCommand(
                  OrderSide.BUY,
                  10L,
                  String.format(Locale.ROOT, "sealed-migration-order-%02d", index),
                  index));
      OrderV2 order = submitted.orderView().orElseThrow(AssertionError::new).order();
      OrderResultV1 filled =
          orders.application.processTick(
              orders.advanceAndTick(
                  order,
                  ExecutionDayTickFenceV1.WITHIN_DAY,
                  10L,
                  10L,
                  1L,
                  String.format(Locale.ROOT, "sealed-migration-fill-%02d", index)));
      assertEquals(
          OrderStatus.COMPLETED,
          filled.orderView().orElseThrow(AssertionError::new).order().status());
    }
    RuntimeFillSnapshotV1 fullLane = orders.fillRuntime.captureSnapshot();
    String instrumentId = fullLane.marketHistory().get(0).snapshot().instrumentId();
    RuntimeFillPortfolioSnapshotV1 fullPortfolio =
        new RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, fullLane));
    FillStagedCommitMarketStateV1 initial = fullLane.marketHistory().get(0);
    SessionRuntimeIdentityV1 identity =
        CoreSessionRuntimeCompositionIdentityV1.derive(
            TestRuntimeCompositionIdentityPortV1.INSTANCE,
            RUNTIME_ID,
            CashOrderTestFixture.GENERATION_ID,
            Collections.singletonMap(instrumentId, initial),
            fullLane.impactTransitionPolicy(),
            reservationPolicy(),
            new MarketRuntimeConfigurationV1(instrumentId, true, 1, true, false));
    List<String> components = new ArrayList<String>();
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      components.add(identity.componentId(component));
    }
    CoreSessionRuntimeSnapshotV1 snapshot =
        new CoreSessionRuntimeSnapshotV1(
            RUNTIME_ID,
            CashOrderTestFixture.GENERATION_ID,
            components,
            identity.compositionHash(),
            fullLane.impactTransitionPolicy(),
            reservationPolicy(),
            orders.ledger.captureSnapshot(),
            orders.lotStore.captureSnapshot(),
            orders.orders.captureSnapshot(),
            fullPortfolio);
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(
            snapshot, StateStoreTestFixtures.emptyJournalText());
    return new Fixture(snapshot, parts);
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "sealed-migration-policy",
        RateBps.ofBps(100L),
        RateBps.ofBps(100L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class Fixture {
    private final CoreSessionRuntimeSnapshotV1 snapshot;
    private final Map<GenerationDomain, String> parts;

    private Fixture(CoreSessionRuntimeSnapshotV1 snapshot, Map<GenerationDomain, String> parts) {
      this.snapshot = snapshot;
      this.parts = parts;
    }
  }

  private static String repeat(char value) {
    char[] result = new char[64];
    Arrays.fill(result, value);
    return new String(result);
  }
}
