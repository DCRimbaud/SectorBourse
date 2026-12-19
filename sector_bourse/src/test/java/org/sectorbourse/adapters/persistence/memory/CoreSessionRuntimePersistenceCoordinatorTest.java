/*
 * 测试职责：验证活动核心 runtime 经 StateStore 保存、恢复和再次保存的完整闭包。
 * 关键覆盖：现金买入/卖出往返、多市场日开盘、商品报价 HISTORY v3、同代六域恢复和
 * committed ledger 哈希稳定。
 * 失败不变量：不得重放 fill、混用 generation、接受部分 lane 或恢复半状态。
 * 边界：使用丢弃式内存夹具，不访问真实存档或游戏 API。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.bootstrap.runtime.TestNpcEquityBootstrapValuationPortV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogBindingJournalSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleHashV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderCapacityPolicyV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.wallet.SagaState;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaCommand;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.contracts.wallet.WalletSagaPortException;
import org.sectorbourse.contracts.wallet.WalletSagaResult;
import org.sectorbourse.modules.accounting.wallet.DurableWalletSagaJournal;
import org.sectorbourse.modules.accounting.wallet.InMemoryWalletPort;
import org.sectorbourse.modules.accounting.wallet.WalletSagaService;
import org.sectorbourse.modules.order.CashOrderTestFixture;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 活动 runtime 协调器的 StateStore 保存/恢复端到端测试。 */
class CoreSessionRuntimePersistenceCoordinatorTest {
  @Test
  void freshSavePersistsPortableCompanyBindingsAndRestorePreservesThem() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 cash = cashOnlySnapshot(fixture, "coordinator-catalog-binding");
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.test.catalog_binding");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "market-test",
            "market-instance-test",
            repeat('a'),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "heavy_industry",
            true,
            RatePpm.ofUnitInterval(1_000_000L),
            1_000L,
            5_000L,
            true,
            true,
            1L,
            false);
    CompanyLifecycleStateV1 state =
        new CompanyLifecycleStateV1(
            identity,
            MarketExistence.PRESENT,
            ObservationQuality.VALID,
            HistoryMaturity.MATURE,
            OwnershipReview.NONE,
            InstrumentLifecycle.ACTIVE,
            true,
            1L,
            1,
            1,
            0,
            0,
            1,
            0,
            1L,
            Optional.of(repeat('d')),
            CompanyLifecycleHashV1.fingerprintSetHash(Collections.singletonList(observation)),
            CompanyLifecycleHashV1.ownershipEvidenceHash(Collections.singletonList(observation)),
            RatePpm.ofUnitInterval(1_000_000L),
            1_000L,
            5_000L,
            Collections.singletonList("market-test"),
            Collections.singletonList(observation),
            Collections.<String>emptySet(),
            Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
            repeat('e'));
    CompanyLifecycleSnapshotV1 lifecycle =
        new CompanyLifecycleSnapshotV1(
            Collections.singletonList(state), Collections.emptyList(), Collections.emptyList(), 0L);
    CoreSessionRuntimeSnapshotV1 snapshot =
        new CoreSessionRuntimeSnapshotV1(
            cash.runtimeId(),
            cash.generationId(),
            cash.componentIds(),
            cash.compositionHash(),
            cash.impactTransitionPolicy(),
            cash.reservationPolicy(),
            cash.ledger(),
            cash.positions(),
            cash.orders(),
            cash.fillPortfolio(),
            lifecycle);
    String profile = "company.hegemony.industry_group";
    String portable = CompanyPortableIdV1.derive("vanilla", "hegemony", "industry", profile);
    CompanyCatalogV1 catalog =
        CompanyCatalogV1.of(
            Collections.singletonList(
                new CompanyCatalogEntryV1(
                    portable,
                    profile,
                    "vanilla",
                    "hegemony",
                    "industry",
                    "测试工业集团",
                    "Test Industry Group",
                    "HEG",
                    "MANUAL",
                    "PUBLIC")));
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(snapshot)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    CompanyNewsArchiveSnapshotV1 archive =
        new CompanyNewsArchiveSnapshotV1(
            Collections.singletonList(
                CompanyNewsArchiveEntryV1.restore(
                    identity.companyId(),
                    Optional.<String>empty(),
                    1L,
                    0L,
                    CompanyNewsArchiveEntryV1.KindV1.LIFECYCLE_EVENT,
                    "event-catalog-binding",
                    repeat('f'),
                    Optional
                        .<org.sectorbourse.contracts.participant.PublicMarketSignalKindV1>empty(),
                    java.util.OptionalLong.empty(),
                    Optional.of(CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED))));
    SectorBourseJournalSnapshotV1 emptyLegacy = SectorBourseJournalCodec.decode(emptyJournalText());
    String initialJournal =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                emptyLegacy.openingBalance(),
                emptyLegacy.walletJournal(),
                new CompanyCatalogBindingJournalSnapshotV1(),
                archive));

    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            stateStore,
            runtime,
            initialJournal,
            "coordinator-catalog-binding-fresh",
            StateStoreTestFixtures.metadata(42L),
            catalog)) {
      assertEquals(
          portable,
          coordinator
              .journalSnapshot()
              .companyCatalogBindings()
              .portableCompanyId(identity.companyId())
              .orElseThrow(AssertionError::new));
      assertEquals(archive, coordinator.journalSnapshot().companyNewsArchive());
    }

    try (CoreSessionRuntimePersistenceCoordinator restored =
        restoreWithPriceTransition(stateStore)) {
      assertEquals(
          portable,
          restored
              .journalSnapshot()
              .companyCatalogBindings()
              .portableCompanyId(identity.companyId())
              .orElseThrow(AssertionError::new));
      assertEquals(archive, restored.journalSnapshot().companyNewsArchive());
      SaveAttemptResult checkpoint =
          restored.checkpointWalletJournal(
              restored.journalSnapshot().walletJournal(),
              "coordinator-catalog-binding-checkpoint",
              StateStoreTestFixtures.metadata(43L),
              WalletPersistenceScopeV1.JOURNAL_ONLY);
      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
    }

    try (CoreSessionRuntimePersistenceCoordinator restoredAfterCheckpoint =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(
          portable,
          restoredAfterCheckpoint
              .journalSnapshot()
              .companyCatalogBindings()
              .portableCompanyId(identity.companyId())
              .orElseThrow(AssertionError::new));
      assertEquals(archive, restoredAfterCheckpoint.journalSnapshot().companyNewsArchive());
    }
  }

  @Test
  void runtimeGenerationUsesSnapshotIdentityNotPersistenceStoreGeneration() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-runtime-generation");
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());

    SaveAttemptResult first =
        stateStore.save(
            StateStoreTestFixtures.request(
                "runtime-generation-first",
                CoreSessionRuntimeStateStoreMapper.encode(initial, emptyJournalText()),
                null));
    assertTrue(first.confirmed(), first.diagnosticCode().orElse("first save failed"));
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      SaveAttemptResult second =
          coordinator.save(
              "runtime-generation-second",
              StateStoreTestFixtures.metadata(43L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(second.confirmed(), second.diagnosticCode().orElse("second save failed"));
    }

    org.sectorbourse.contracts.persistence.LoadOutcome loaded = stateStore.load();
    assertEquals("0000000002", loaded.selectedGeneration().get().generationId().value());
    assertEquals(
        initial.generationId(),
        CoreSessionRuntimePersistenceCoordinator.runtimeGeneration(stateStore, loaded));
  }

  @Test
  void freshSavePersistsIndustryDisruptionLedgerAndRestoreKeepsBaseline() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(cashOnlySnapshot(fixture, "coordinator-disruption-ledger"))
            .withIndustryDisruptionValuationPort(
                org.sectorbourse.bootstrap.runtime.TestIndustryDisruptionValuationPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    IndustryDisruptionFacilityEvidenceV1 first =
        IndustryDisruptionFacilityEvidenceV1.of(
            "market-a:industry-a",
            OptionalLong.of(30_000L),
            OptionalLong.of(60_000L),
            OptionalLong.of(0L),
            OptionalLong.of(0L),
            false,
            true);
    runtime.observeIndustryDisruptionEvidence(Collections.singletonList(first), 1L);
    IndustryDisruptionLedgerSnapshotV1 ledger =
        runtime.industryDisruptionLedger().orElseThrow(AssertionError::new);
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());

    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            stateStore,
            runtime,
            emptyJournalText(),
            "coordinator-disruption-fresh",
            StateStoreTestFixtures.metadata(42L))) {
      assertEquals(ledger, coordinator.journalSnapshot().industryDisruptionLedger());
      SaveAttemptResult checkpoint =
          coordinator.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              "coordinator-disruption-checkpoint",
              StateStoreTestFixtures.metadata(43L),
              WalletPersistenceScopeV1.JOURNAL_ONLY);
      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
      assertEquals(ledger, coordinator.journalSnapshot().industryDisruptionLedger());
    }

    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            org.sectorbourse.bootstrap.runtime.TestIndustryDisruptionValuationPortV1.INSTANCE,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(ledger, restored.journalSnapshot().industryDisruptionLedger());
      IndustryDisruptionFacilityEvidenceV1 nextDay =
          IndustryDisruptionFacilityEvidenceV1.of(
              "market-a:industry-a",
              OptionalLong.of(30_000L),
              OptionalLong.of(59_000L),
              OptionalLong.of(0L),
              OptionalLong.of(0L),
              false,
              true);
      IndustryDisruptionRevaluationV1 delta =
          restored
              .runtime()
              .observeIndustryDisruptionEvidence(Collections.singletonList(nextDay), 2L);
      assertEquals(OptionalLong.of(0L), delta.knownTotalDeltaMinorUnits());
      assertEquals(2L, restored.journalSnapshot().industryDisruptionLedger().lastGameDay());
    }
  }

  @Test
  void walletCheckpointReusesNonAccountDomainsWithoutReencodingFillHistory() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-wallet-domain-reuse");
    String journalText = emptyJournalText();
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "coordinator-wallet-domain-reuse-initial",
                CoreSessionRuntimeStateStoreMapper.encode(initial, journalText),
                null));
    assertTrue(initialSave.confirmed(), initialSave.diagnosticCode().orElse("initial save failed"));
    Map<GenerationDomain, String> before = stateStore.load().selectedPartTexts();

    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      SaveAttemptResult checkpoint =
          coordinator.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              "coordinator-wallet-domain-reuse-checkpoint",
              StateStoreTestFixtures.metadata(42L),
              WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
    }

    Map<GenerationDomain, String> after = stateStore.load().selectedPartTexts();
    assertEquals(before.get(GenerationDomain.MARKET), after.get(GenerationDomain.MARKET));
    assertEquals(before.get(GenerationDomain.COMPANIES), after.get(GenerationDomain.COMPANIES));
    assertEquals(before.get(GenerationDomain.CORPORATE), after.get(GenerationDomain.CORPORATE));
    assertEquals(before.get(GenerationDomain.HISTORY), after.get(GenerationDomain.HISTORY));
    CoreSessionRuntimeStateStoreMapper.decode(after);
  }

  @Test
  void journalOnlyWalletCheckpointKeepsAccountsExactText() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-wallet-journal-only");
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "coordinator-wallet-journal-only-initial",
                CoreSessionRuntimeStateStoreMapper.encode(initial, emptyJournalText()),
                null));
    assertTrue(initialSave.confirmed());
    Map<GenerationDomain, String> before = stateStore.load().selectedPartTexts();

    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      SaveAttemptResult checkpoint =
          coordinator.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              "coordinator-wallet-journal-only-checkpoint",
              StateStoreTestFixtures.metadata(42L),
              WalletPersistenceScopeV1.JOURNAL_ONLY);
      assertTrue(checkpoint.confirmed());
    }

    Map<GenerationDomain, String> after = stateStore.load().selectedPartTexts();
    assertEquals(before.get(GenerationDomain.ACCOUNTS), after.get(GenerationDomain.ACCOUNTS));
    assertEquals(before.get(GenerationDomain.MARKET), after.get(GenerationDomain.MARKET));
    CoreSessionRuntimeStateStoreMapper.decode(after);
  }

  @Test
  void carriesRustLiveSnapshotAcrossStateStoreRestoreAndResave() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial = cashOnlySnapshot(fixture, "coordinator-rust-history");
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList())));
    String firstRust = "{\"schema_version\":1,\"state_hash\":\"first-rust\"}";
    String firstCatalog = "{\"schemaVersion\":1,\"stateHash\":\"first-catalog\"}";
    String firstQuotes = "{\"schemaVersion\":1,\"stateHash\":\"first-quotes\"}";
    String firstFund = "{\"schemaVersion\":1,\"stateHash\":\"first-fund\"}";
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "coordinator-rust-history-initial",
                CoreSessionRuntimeStateStoreMapper.encode(
                    initial, journalText, firstRust, firstCatalog, firstQuotes, firstFund),
                null));
    assertTrue(initialSave.confirmed(), initialSave.diagnosticCode().orElse("initial save failed"));

    String secondRust = "{\"schema_version\":1,\"state_hash\":\"second-rust\"}";
    String secondCatalog = "{\"schemaVersion\":1,\"stateHash\":\"second-catalog\"}";
    String secondQuotes = "{\"schemaVersion\":1,\"stateHash\":\"second-quotes\"}";
    String secondFund = "{\"schemaVersion\":1,\"stateHash\":\"second-fund\"}";
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(firstRust, coordinator.rustLiveSnapshotText());
      assertEquals(firstCatalog, coordinator.rustProductCatalogText());
      assertEquals(firstQuotes, coordinator.rustProductQuoteText());
      assertEquals(firstFund, coordinator.rustFundBookText());
      coordinator.bindRustLiveState(secondRust, secondCatalog, secondQuotes, secondFund);
      SaveAttemptResult resave =
          coordinator.save(
              "coordinator-rust-history-resave",
              StateStoreTestFixtures.metadata(44L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(resave.confirmed(), resave.diagnosticCode().orElse("resave failed"));
    }

    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(secondRust, restored.rustLiveSnapshotText());
      assertEquals(secondCatalog, restored.rustProductCatalogText());
      assertEquals(secondQuotes, restored.rustProductQuoteText());
      assertEquals(secondFund, restored.rustFundBookText());
    }
  }

  @Test
  void carriesFundRuntimeThroughHistoryV5WithoutTreatingItAsLegacyBook() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial = cashOnlySnapshot(fixture, "coordinator-fund-runtime");
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList())));
    String rust = "{\"schema_version\":1,\"state_hash\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"quotes\"}";
    String firstRuntime =
        "{\"schemaVersion\":1,\"runtimeId\":\"fund-runtime-a\",\"serviceTick\":12,\"serviceDay\":6}";
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "coordinator-fund-runtime-initial",
                CoreSessionRuntimeStateStoreMapper.encode(
                    initial, journalText, rust, catalog, quotes, null, firstRuntime),
                null));
    assertTrue(initialSave.confirmed(), initialSave.diagnosticCode().orElse("initial save failed"));

    String secondRuntime =
        "{\"schemaVersion\":1,\"runtimeId\":\"fund-runtime-b\",\"serviceTick\":13,\"serviceDay\":7}";
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(firstRuntime, coordinator.rustFundRuntimeText());
      assertNull(coordinator.rustFundBookText());
      coordinator.bindRustLiveState(rust, catalog, quotes, null, secondRuntime);
      SaveAttemptResult resave =
          coordinator.save(
              "coordinator-fund-runtime-resave",
              StateStoreTestFixtures.metadata(45L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(resave.confirmed(), resave.diagnosticCode().orElse("resave failed"));
    }

    String history = stateStore.load().selectedPartTexts().get(GenerationDomain.HISTORY);
    assertTrue(history.startsWith(RustLiveHistoryPartCodec.PREFIX_V5 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(history);
    assertEquals(secondRuntime, decoded.fundRuntimeText());
    assertNull(decoded.fundBookText());
    assertEquals(
        history,
        RustLiveHistoryPartCodec.encode(
            decoded.snapshotText(),
            decoded.productCatalogText(),
            decoded.productQuoteText(),
            decoded.fundBookText(),
            decoded.fundRuntimeText()));
    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(secondRuntime, restored.rustFundRuntimeText());
      assertNull(restored.rustFundBookText());
    }
  }

  @Test
  void carriesNpcDividendRuntimeThroughHistoryV6() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-dividend-runtime");
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList())));
    String rust = "{\"schema_version\":1,\"state_hash\":\"rust-live\"}";
    String catalog = "{\"schemaVersion\":1,\"stateHash\":\"catalog\"}";
    String quotes = "{\"schemaVersion\":1,\"stateHash\":\"quotes\"}";
    String firstDividend = "{\"schemaVersion\":1,\"runtimeId\":\"dividend-a\",\"serviceDay\":6}";
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.encode(
                initial,
                journalText,
                rust,
                catalog,
                quotes,
                "legacy-fund-book",
                null,
                firstDividend));
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "coordinator-dividend-runtime-initial",
                CoreSessionRuntimeStateStoreMapper.encode(
                    initial, journalText, rust, catalog, quotes, null, null, firstDividend),
                null));
    assertTrue(initialSave.confirmed(), initialSave.diagnosticCode().orElse("initial save failed"));

    String secondDividend = "{\"schemaVersion\":1,\"runtimeId\":\"dividend-b\",\"serviceDay\":7}";
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(firstDividend, coordinator.rustDividendRuntimeText());
      assertNull(coordinator.rustFundRuntimeText());
      coordinator.bindRustLiveState(rust, catalog, quotes, null, null, secondDividend);
      SaveAttemptResult resave =
          coordinator.save(
              "coordinator-dividend-runtime-resave",
              StateStoreTestFixtures.metadata(46L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(resave.confirmed(), resave.diagnosticCode().orElse("resave failed"));
    }

    String history = stateStore.load().selectedPartTexts().get(GenerationDomain.HISTORY);
    assertTrue(history.startsWith(RustLiveHistoryPartCodec.PREFIX_V6 + "\n"));
    RustLiveHistoryPartCodec.Decoded decoded = RustLiveHistoryPartCodec.decode(history);
    assertEquals(secondDividend, decoded.dividendRuntimeText());
    assertNull(decoded.fundRuntimeText());
    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(secondDividend, restored.rustDividendRuntimeText());
    }
  }

  /**
   * 保护完整现金往返中的 Stage 3 保存边界。
   *
   * <p>测试通过生产 runtime 命令路径买入，保存 StateStore generation 后恢复，再卖出同一多头单位、 再次保存，并证明最终恢复不会重放 fill，也不会改变已提交
   * ledger 哈希。
   */
  @Test
  void persistsCashBuyAndSellAcrossTwoStateStoreReloads() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial = cashOnlySnapshot(fixture, "coordinator-stage3-loop");
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList())));
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult initialSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "stage3-loop-initial",
                CoreSessionRuntimeStateStoreMapper.encode(initial, journalText),
                null));
    assertTrue(initialSave.confirmed(), initialSave.diagnosticCode().orElse("initial save failed"));

    CoreSessionRuntimeSnapshotV1 afterBuy;
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreWithPriceTransition(stateStore)) {
      OrderSubmissionCommandV1 buy = marketCommand(OrderSide.BUY, 1L, "stage3-loop-buy");
      OrderResultV1 submitted = coordinator.runtime().submit(buy);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
      OrderResultV1 filled =
          coordinator
              .runtime()
              .executeCurrentTick(
                  CashOrderTestFixture.ACCOUNT_ID,
                  submitted.orderView().get().order().orderId(),
                  "stage3-loop-buy-fill");
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          filled.status(),
          filled.reasonCode().map(Enum::name).orElse("no buy-fill reason"));
      assertEquals(
          1,
          coordinator.runtime().accountReads().positions(CashOrderTestFixture.ACCOUNT_ID).size());
      assertEquals(
          1L,
          coordinator
              .runtime()
              .accountReads()
              .positions(CashOrderTestFixture.ACCOUNT_ID)
              .get(0)
              .signedQuantity());
      assertEquals(1, coordinator.runtime().captureStateSnapshot().fills().records().size());
      afterBuy = coordinator.runtime().captureStateSnapshot();
      SaveAttemptResult buySave =
          coordinator.save(
              "stage3-loop-after-buy",
              StateStoreTestFixtures.metadata(42L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(buySave.confirmed(), buySave.diagnosticCode().orElse("buy save failed"));
    }

    CoreSessionRuntimeSnapshotV1 afterSell;
    try (CoreSessionRuntimePersistenceCoordinator restoredAfterBuy =
        restoreWithPriceTransition(stateStore)) {
      assertEquals(afterBuy, restoredAfterBuy.runtime().captureStateSnapshot());
      assertEquals(
          1L,
          restoredAfterBuy
              .runtime()
              .accountReads()
              .positions(CashOrderTestFixture.ACCOUNT_ID)
              .get(0)
              .signedQuantity());
      assertEquals(1, restoredAfterBuy.runtime().captureStateSnapshot().fills().records().size());

      OrderSubmissionCommandV1 sell = marketCommand(OrderSide.SELL, 1L, "stage3-loop-sell");
      OrderResultV1 submitted = restoredAfterBuy.runtime().submit(sell);
      assertEquals(OrderCommandStatusV1.ACCEPTED, submitted.status());
      OrderResultV1 filled =
          restoredAfterBuy
              .runtime()
              .executeCurrentTick(
                  CashOrderTestFixture.ACCOUNT_ID,
                  submitted.orderView().get().order().orderId(),
                  "stage3-loop-sell-fill");
      assertEquals(
          OrderCommandStatusV1.UPDATED,
          filled.status(),
          filled.reasonCode().map(Enum::name).orElse("no sell-fill reason"));
      assertTrue(
          restoredAfterBuy
              .runtime()
              .accountReads()
              .positions(CashOrderTestFixture.ACCOUNT_ID)
              .isEmpty());
      assertEquals(2, restoredAfterBuy.runtime().captureStateSnapshot().fills().records().size());
      afterSell = restoredAfterBuy.runtime().captureStateSnapshot();
      SaveAttemptResult sellSave =
          restoredAfterBuy.save(
              "stage3-loop-after-sell",
              StateStoreTestFixtures.metadata(43L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(sellSave.confirmed(), sellSave.diagnosticCode().orElse("sell save failed"));
    }

    try (CoreSessionRuntimePersistenceCoordinator restoredAfterSell =
        restoreWithPriceTransition(stateStore)) {
      assertEquals(afterSell, restoredAfterSell.runtime().captureStateSnapshot());
      assertTrue(
          restoredAfterSell
              .runtime()
              .accountReads()
              .positions(CashOrderTestFixture.ACCOUNT_ID)
              .isEmpty());
      assertEquals(2, restoredAfterSell.runtime().captureStateSnapshot().fills().records().size());
      assertEquals(
          afterSell.ledger().stateHash(),
          restoredAfterSell.runtime().captureStateSnapshot().ledger().stateHash());
    }
  }

  private static CoreSessionRuntimePersistenceCoordinator restoreWithPriceTransition(
      InMemoryStateStore stateStore) {
    return CoreSessionRuntimePersistenceCoordinator.restore(
        stateStore,
        stateStore.load(),
        StockRiskPolicyV1.currentRetailDefault(),
        org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
        null,
        OrderCapacityPolicyV1.defaults(),
        CompanyCatalogV1.empty(),
        null,
        TestMarketPriceTransitionPortV1.INSTANCE,
        TestLedgerSnapshotDigestPortV1.INSTANCE,
        TestRuntimeCompositionIdentityPortV1.INSTANCE);
  }

  /**
   * 保护跨 StateStore 边界的活动日开盘接线。
   *
   * <p>两条 lane 先推进到已提交闭市，保存后用已验证次日来源恢复、一起开盘、再次保存并恢复； 全程不得接受部分 lane 集合。
   */
  @Test
  void restoresClosedMultiLaneDayWithLiveOpenSourceAndPersistsTheNextDay() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-cross-day", "equity:a", "equity:b");
    CoreSessionRuntimeSnapshotV1 closed;
    try (CoreSessionRuntime runtime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(initial)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build()) {
      int ticksPerDay = runtime.currentMarketState("equity:a").get().dayState().ticksPerDay();
      for (int index = 1; index < ticksPerDay; index++) {
        assertTrue(runtime.advanceToNextExecutionTick());
      }
      assertTrue(runtime.closeTradingDay());
      assertEquals(
          ticksPerDay, runtime.currentMarketState("equity:a").get().dayState().tickCursor());
      assertEquals(
          ticksPerDay, runtime.currentMarketState("equity:b").get().dayState().tickCursor());
      closed = runtime.captureStateSnapshot();
    }

    String journalText = emptyJournalText();
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult closedSave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "cross-day-closed",
                CoreSessionRuntimeStateStoreMapper.encode(closed, journalText),
                null));
    assertTrue(
        closedSave.confirmed(), closedSave.diagnosticCode().orElse("closed-day save failed"));

    MarketDayOpenBundleV1 nextDay = nextDayBundle(fixture, 2L, "equity:a", "equity:b");
    MarketDayOpenSourceV1 source =
        (currentDayId, currentInstrumentIds) -> {
          assertEquals(1L, currentDayId);
          assertEquals(Arrays.asList("equity:a", "equity:b"), currentInstrumentIds);
          return nextDay;
        };
    CoreSessionRuntimeSnapshotV1 opened;
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            stateStore.load(),
            StockRiskPolicyV1.currentRetailDefault(),
            SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
            source,
            OrderCapacityPolicyV1.defaults(),
            CompanyCatalogV1.empty(),
            null,
            TestMarketPriceTransitionPortV1.INSTANCE,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(closed, coordinator.runtime().captureStateSnapshot());
      assertTrue(coordinator.runtime().openNextTradingDay().isPresent());
      assertEquals(
          2L, coordinator.runtime().currentMarketState("equity:a").get().snapshot().dayId());
      assertEquals(
          2L, coordinator.runtime().currentMarketState("equity:b").get().snapshot().dayId());
      assertEquals(
          0L, coordinator.runtime().currentMarketState("equity:a").get().snapshot().tick());
      assertEquals(
          0L, coordinator.runtime().currentMarketState("equity:b").get().snapshot().tick());
      opened = coordinator.runtime().captureStateSnapshot();
      SaveAttemptResult openedSave =
          coordinator.save(
              "cross-day-opened",
              StateStoreTestFixtures.metadata(42L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(
          openedSave.confirmed(), openedSave.diagnosticCode().orElse("opened-day save failed"));
    }

    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            stateStore.load(),
            StockRiskPolicyV1.currentRetailDefault(),
            SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
            source,
            OrderCapacityPolicyV1.defaults(),
            CompanyCatalogV1.empty(),
            null,
            TestMarketPriceTransitionPortV1.INSTANCE,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(opened, restored.runtime().captureStateSnapshot());
      assertEquals(2L, restored.runtime().currentMarketState("equity:a").get().snapshot().dayId());
      assertEquals(2L, restored.runtime().currentMarketState("equity:b").get().snapshot().dayId());
    }
  }

  @Test
  void legacyJournalRestorePersistsResolvedFrozenProfileOnNextSuccessfulSave() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial =
        cashOnlySnapshot(fixture, "coordinator-legacy-campaign-profile");
    String legacyJournal = emptyJournalText();
    assertTrue(legacyJournal.startsWith("{\"schema\":\"sector_bourse.journal.v1\""));
    InMemoryStateStore stateStore = new InMemoryStateStore(new TreeMap<String, String>());
    SaveAttemptResult legacySave =
        stateStore.save(
            StateStoreTestFixtures.request(
                "legacy-profile-save",
                CoreSessionRuntimeStateStoreMapper.encode(initial, legacyJournal),
                null));
    assertTrue(legacySave.confirmed(), legacySave.diagnosticCode().orElse("legacy save failed"));

    CampaignStartConfigurationV1 legacyProfile = campaignStartConfiguration();
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.restore(
            stateStore,
            stateStore.load(),
            StockRiskPolicyV1.currentRetailDefault(),
            null,
            OrderCapacityPolicyV1.defaults(),
            CompanyCatalogV1.empty(),
            legacyProfile,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(legacyProfile, coordinator.journalSnapshot().campaignStartConfiguration().get());
      assertEquals(legacyProfile, coordinator.campaignStartConfiguration().get());
      coordinator.bindJournalTextProvider(() -> legacyJournal);
      SaveAttemptResult upgradedSave =
          coordinator.save(
              "legacy-profile-upgrade",
              StateStoreTestFixtures.metadata(42L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(
          upgradedSave.confirmed(), upgradedSave.diagnosticCode().orElse("upgrade save failed"));
    }

    SectorBourseJournalSnapshotV1 persisted =
        SectorBourseJournalCodec.decode(
            stateStore.load().selectedPartTexts().get(GenerationDomain.JOURNAL));
    assertEquals(legacyProfile, persisted.campaignStartConfiguration().get());
  }

  @Test
  void restoresRuntimeSavesFurtherMutationAndRestoresAgain() throws Exception {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    OrderV2 seededOrder =
        fixture
            .application
            .submit(fixture.marketCommand(OrderSide.BUY, 10L, "coordinator-seed", 0L))
            .orderView()
            .get()
            .order();
    OrderResultV1 fill =
        fixture.application.processTick(
            fixture.tick(
                seededOrder,
                2L,
                ExecutionDayTickFenceV1.WITHIN_DAY,
                10L,
                10L,
                1L,
                "coordinator-fill"));
    assertEquals(OrderCommandStatusV1.UPDATED, fill.status());

    FillStagedCommitRecordV1 record =
        fixture.fillRuntime.findRecordByFillId("fill-coordinator-fill").get();
    RuntimeFillSnapshotV1 fills =
        new RuntimeFillSnapshotV1(
            Arrays.asList(record.beforeMarketState(), record.afterMarketState()),
            Collections.singletonList(record),
            fixture.fillRuntime.impactTransitionPolicy().get());
    CoreSessionRuntimeSnapshotV1 identitySeed;
    CoreSessionRuntime template =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId("coordinator-runtime")
            .withGenerationId(CashOrderTestFixture.GENERATION_ID)
            .withInitialMarketState(record.beforeMarketState())
            .withImpactTransitionPolicy(record.impactTransitionPolicy())
            .withReservationPolicy(CashOrderTestFixture.defaultPolicy())
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try {
      identitySeed = template.captureStateSnapshot();
    } finally {
      template.close();
    }
    CoreSessionRuntimeSnapshotV1 initial =
        new CoreSessionRuntimeSnapshotV1(
            "coordinator-runtime",
            CashOrderTestFixture.GENERATION_ID,
            identitySeed.componentIds(),
            identitySeed.compositionHash(),
            record.impactTransitionPolicy(),
            CashOrderTestFixture.defaultPolicy(),
            fixture.ledger.captureSnapshot(),
            fixture.lotStore.captureSnapshot(),
            fixture.orders.captureSnapshot(),
            fills);
    String journalText =
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList())));
    Map<String, String> storage = new TreeMap<String, String>();
    InMemoryStateStore stateStore = new InMemoryStateStore(storage);
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(initial, journalText);
    SaveAttemptResult firstSave =
        stateStore.save(StateStoreTestFixtures.request("coordinator-save-1", parts, null));
    assertTrue(firstSave.confirmed(), firstSave.diagnosticCode().orElse("first save failed"));

    CoreSessionRuntimeSnapshotV1 mutated;
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        restoreWithPriceTransition(stateStore)) {
      assertEquals(initial, coordinator.runtime().captureStateSnapshot());
      OpeningBalanceIntentJournalSnapshotV1 openingSnapshot =
          coordinator.journalSnapshot().openingBalance();
      int[] checkpointCount = {0};
      DurableWalletSagaJournal durableJournal =
          new DurableWalletSagaJournal(
              coordinator.journalSnapshot().walletJournal(),
              (snapshot, scope) -> {
                int sequence = ++checkpointCount[0];
                SaveAttemptResult result =
                    coordinator.checkpointWalletJournal(
                        snapshot,
                        "coordinator-wallet-checkpoint-" + sequence,
                        StateStoreTestFixtures.metadata(41L),
                        scope);
                if (!result.confirmed()) {
                  throw new WalletSagaPortException(
                      "wallet checkpoint failed: "
                          + result.phase().name()
                          + " "
                          + result.diagnosticCode().orElse("no diagnostic"));
                }
              });
      InMemoryWalletPort externalWallet =
          new InMemoryWalletPort(
              Collections.singletonMap(CashOrderTestFixture.ACCOUNT_ID, Money.ofCredits(100L)));
      WalletSagaService walletSaga =
          new WalletSagaService(
              externalWallet,
              durableJournal,
              coordinator.runtime().walletLedgerPort(CashOrderTestFixture.ACCOUNT_ID),
              ignored -> Money.zero(),
              CashOrderTestFixture.ACCOUNT_ID);
      WalletSagaResult walletResult =
          walletSaga.execute(
              WalletSagaCommand.deposit(
                  "coordinator-wallet-intent",
                  CashOrderTestFixture.ACCOUNT_ID,
                  Money.ofCredits(15L),
                  2L));
      assertEquals(WalletSagaOutcome.COMPLETED, walletResult.outcome());
      assertEquals(
          Money.ofCredits(85L), externalWallet.observe(CashOrderTestFixture.ACCOUNT_ID).balance());
      assertEquals(1, checkpointCount[0]);
      assertEquals(
          1,
          SectorBourseJournalCodec.decode(
                  stateStore.load().selectedPartTexts().get(GenerationDomain.JOURNAL))
              .walletJournal()
              .intents()
              .size());
      assertEquals(
          SagaState.PREPARED,
          SectorBourseJournalCodec.decode(
                  stateStore.load().selectedPartTexts().get(GenerationDomain.JOURNAL))
              .walletJournal()
              .intents()
              .get(0)
              .state());
      CoreSessionRuntimeSnapshotV1 walletCheckpointSnapshot =
          CoreSessionRuntimeStateStoreMapper.decode(stateStore.load().selectedPartTexts());
      assertFalse(
          walletCheckpointSnapshot
              .ledger()
              .transactionsByAccount()
              .get(CashOrderTestFixture.ACCOUNT_ID)
              .stream()
              .anyMatch(transaction -> transaction.kind() == LedgerTransactionKind.DEPOSIT));
      assertEquals(
          "opening-basis-stage1b", coordinator.journalSnapshot().openingBalance().openingBasisId());
      coordinator.bindJournalTextProvider(
          () ->
              SectorBourseJournalCodec.encode(
                  new SectorBourseJournalSnapshotV1(openingSnapshot, durableJournal.snapshot())));
      OrderSubmissionCommandV1 command =
          new OrderSubmissionCommandV1(
              CashOrderTestFixture.ACCOUNT_ID,
              CashOrderTestFixture.INSTRUMENT_ID,
              OrderType.MARKET,
              OrderSide.BUY,
              Quantity.ofUnits(1L),
              null,
              null,
              null,
              TimeInForce.GTC,
              CashOrderTestFixture.GENERATION_ID,
              "coordinator-next-order",
              2L,
              0L);
      assertEquals(OrderCommandStatusV1.ACCEPTED, coordinator.runtime().submit(command).status());
      mutated = coordinator.runtime().captureStateSnapshot();
      SaveAttemptResult secondSave =
          coordinator.save(
              "coordinator-save-2",
              StateStoreTestFixtures.metadata(42L),
              SaveWriteModeV1.ORDINARY,
              null,
              null);
      assertTrue(secondSave.confirmed(), secondSave.diagnosticCode().orElse("second save failed"));
      assertEquals(
          1,
          SectorBourseJournalCodec.decode(
                  stateStore.load().selectedPartTexts().get(GenerationDomain.JOURNAL))
              .walletJournal()
              .intents()
              .size());
    }

    try (CoreSessionRuntimePersistenceCoordinator restored =
        restoreWithPriceTransition(stateStore)) {
      assertEquals(mutated, restored.runtime().captureStateSnapshot());
    }

    Map<String, String> freshStorage = new TreeMap<String, String>();
    InMemoryStateStore freshStore = new InMemoryStateStore(freshStorage);
    CoreSessionRuntime freshRuntime =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(mutated)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    try (CoreSessionRuntimePersistenceCoordinator fresh =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            freshStore,
            freshRuntime,
            journalText,
            "coordinator-fresh-save",
            StateStoreTestFixtures.metadata(42L))) {
      assertEquals(mutated, fresh.runtime().captureStateSnapshot());
      assertTrue(freshStore.load().writeAllowed());
    }

    CoreSessionRuntime duplicateFresh =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withStateSnapshot(mutated)
            .withPriceTransitionPort(TestMarketPriceTransitionPortV1.INSTANCE)
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
            .build();
    assertThrows(
        IllegalStateException.class,
        () ->
            CoreSessionRuntimePersistenceCoordinator.createFresh(
                freshStore,
                duplicateFresh,
                journalText,
                "coordinator-duplicate-fresh",
                StateStoreTestFixtures.metadata(42L)));
    assertTrue(duplicateFresh.isClosed());
  }

  private static CoreSessionRuntimeSnapshotV1 cashOnlySnapshot(
      CashOrderTestFixture fixture, String runtimeId, String... instrumentIds) {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    for (String instrumentId : instrumentIds) {
      markets.put(instrumentId, standardMarket(fixture, instrumentId, 1L));
    }
    Map<String, RuntimeFillSnapshotV1> fills = new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      fills.put(
          entry.getKey(),
          new RuntimeFillSnapshotV1(
              Collections.singletonList(entry.getValue()),
              Collections.<FillStagedCommitRecordV1>emptyList(),
              fixture.fillRuntime.impactTransitionPolicy().get()));
    }
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId(runtimeId)
            .withGenerationId(CashOrderTestFixture.GENERATION_ID)
            .withInitialMarkets(markets, marketConfiguration(instrumentIds))
            .withImpactTransitionPolicy(fixture.fillRuntime.impactTransitionPolicy().get())
            .withReservationPolicy(CashOrderTestFixture.defaultPolicy())
            .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE);
    CoreSessionRuntime identityTemplate = builder.build();
    CoreSessionRuntimeSnapshotV1 identitySeed;
    try {
      identitySeed = identityTemplate.captureStateSnapshot();
    } finally {
      identityTemplate.close();
    }
    return new CoreSessionRuntimeSnapshotV1(
        runtimeId,
        CashOrderTestFixture.GENERATION_ID,
        identitySeed.componentIds(),
        identitySeed.compositionHash(),
        fixture.fillRuntime.impactTransitionPolicy().get(),
        CashOrderTestFixture.defaultPolicy(),
        fixture.ledger.captureSnapshot(),
        fixture.lotStore.captureSnapshot(),
        fixture.orders.captureSnapshot(),
        new RuntimeFillPortfolioSnapshotV1(instrumentIds[0], fills));
  }

  private static CoreSessionRuntimeSnapshotV1 cashOnlySnapshot(
      CashOrderTestFixture fixture, String runtimeId) {
    return cashOnlySnapshot(fixture, runtimeId, CashOrderTestFixture.INSTRUMENT_ID);
  }

  private static MarketRuntimeConfigurationV1 marketConfiguration(String... instrumentIds) {
    return new MarketRuntimeConfigurationV1(
        instrumentIds[0], instrumentIds.length > 1, 100, true, false);
  }

  private static FillStagedCommitMarketStateV1 standardMarket(
      CashOrderTestFixture fixture, String instrumentId, long dayId) {
    FillStagedCommitMarketStateV1 source = fixture.fillRuntime.currentMarketState().get();
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "standard-" + instrumentId.replace(':', '-') + "-" + dayId,
            CashOrderTestFixture.GENERATION_ID,
            instrumentId,
            dayId,
            8,
            source.snapshot().cleanMark(),
            source.snapshot().bid(),
            source.snapshot().ask(),
            800L,
            100L,
            800L,
            fixture.fillRuntime.impactTransitionPolicy().get(),
            CashOrderTestFixture.defaultPolicy(),
            Collections.<LedgerTransaction>emptyList());
    return CoreSessionRuntimeBootstrapFactory.createMarketState(spec);
  }

  private static MarketDayOpenBundleV1 nextDayBundle(
      CashOrderTestFixture fixture, long dayId, String... instrumentIds) {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    for (String instrumentId : instrumentIds) {
      markets.put(instrumentId, standardMarket(fixture, instrumentId, dayId));
    }
    return new MarketDayOpenBundleV1(dayId, markets);
  }

  private static String emptyJournalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "opening-basis-stage1b", Collections.emptyList())));
  }

  private static CampaignStartConfigurationV1 campaignStartConfiguration() {
    TestNpcEquityBootstrapValuationPortV1 valuation = new TestNpcEquityBootstrapValuationPortV1();
    return new CampaignStartConfigurationV1(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(1_000_000L),
        true,
        100,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        valuation.policy().policyVersion(),
        valuation.policy().minimumMarketCapCredits(),
        valuation.policy().maximumMarketCapCredits(),
        valuation.policy().policyHash());
  }

  private static String repeat(char value) {
    char[] result = new char[64];
    Arrays.fill(result, value);
    return new String(result);
  }

  private static OrderSubmissionCommandV1 marketCommand(
      OrderSide side, long quantity, String idempotencyKey) {
    return new OrderSubmissionCommandV1(
        CashOrderTestFixture.ACCOUNT_ID,
        CashOrderTestFixture.INSTRUMENT_ID,
        OrderType.MARKET,
        side,
        Quantity.ofUnits(quantity),
        null,
        null,
        null,
        TimeInForce.GTC,
        CashOrderTestFixture.GENERATION_ID,
        idempotencyKey,
        0L,
        0L);
  }
}
