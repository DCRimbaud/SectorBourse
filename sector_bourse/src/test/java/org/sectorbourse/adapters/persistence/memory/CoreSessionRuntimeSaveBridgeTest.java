/*
 * 测试职责：验证游戏保存回调与 save-attempt sidecar、runtime 六域快照之间的接线。
 * 关键覆盖：before/after/failed 回调、重复保存、pending sidecar、重载裁决和写门禁。
 * 失败不变量：成功回调只能在候选存储与引擎回调都确认后释放内存写入；失败回调仍必须等待重载裁决。
 * 边界：使用丢弃式 Object map 与故障注入，不访问真实游戏存档。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.PersistentDataStateStore;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimePersistenceCoordinator;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeSaveBridge;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptControlStateV1;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.RecordState;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.StorageProgress;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.modules.order.CashOrderTestFixture;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** physical-map façade 上的 runtime 保存回调与重载端到端测试。 */
class CoreSessionRuntimeSaveBridgeTest {
  @Test
  void successfulRuntimeSaveReleasesWriteGateThenRestoresCapturedGeneration() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CoreSessionRuntimeSnapshotV1 initial = cashOnlySnapshot(fixture, "runtime-save-bridge-success");
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    CoreSessionRuntimeSnapshotV1 mutated;

    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(initial)
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-session");
      mutated = coordinator.runtime().captureStateSnapshot();

      SaveAttemptResult storage =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);
      assertTrue(storage.confirmed(), storage.diagnosticCode().orElse("save failed"));
      assertEquals(
          StateStore.ROOT_KEY, physicalMap.putKeys().get(physicalMap.putKeys().size() - 1));
      int sidecarWrite = physicalMap.putKeys().indexOf(StateStore.SAVE_ATTEMPT_KEY);
      int firstDomainWrite =
          physicalMap.putKeys().indexOf(GenerationDomain.MARKET.key(GenerationId.of(2L)));
      assertTrue(sidecarWrite >= 0 && sidecarWrite < firstDomainWrite);
      LoadOutcome callbackPending = store.load();
      assertEquals(LoadStatus.ACTIVE, callbackPending.status());
      assertFalse(callbackPending.writeAllowed());
      assertFalse(coordinator.writesAllowed());
      assertEquals(
          RecordState.ACTIVE, callbackPending.saveAttemptRecoveryRecord().get().recordState());
      assertEquals(
          StorageProgress.ROOT_WRITE_INTENT,
          callbackPending.saveAttemptRecoveryRecord().get().storageProgress());
      assertEquals("0000000002", callbackPending.selectedGeneration().get().generationId().value());

      SaveAttemptSettlementResultV1 callback = bridge.afterGameSave();
      assertTrue(callback.currentRecord().isPresent());
      assertTrue(callback.writesAllowed());
      assertEquals(SaveAttemptPhaseV1.CALLBACK_SUCCEEDED, callback.currentRecord().get().phase());
      assertEquals(RecordState.TOMBSTONE, callback.currentRecord().get().recordState());
      assertTrue(store.load().writeAllowed());
      assertTrue(coordinator.writesAllowed());
      int callbackWrites = physicalMap.putKeys().size();
      SaveAttemptSettlementResultV1 repeatedCallback = bridge.afterGameSave();
      assertEquals(SaveAttemptSettlementStatusV1.REPLAYED, repeatedCallback.status());
      assertTrue(repeatedCallback.writesAllowed());
      assertEquals(callbackWrites, physicalMap.putKeys().size());

      SaveAttemptResult secondStorage =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(43L), SaveWriteModeV1.ORDINARY, null);
      assertTrue(secondStorage.confirmed(), secondStorage.diagnosticCode().orElse("save failed"));
      assertEquals("0000000003", store.load().selectedGeneration().get().generationId().value());
      SaveAttemptSettlementResultV1 secondCallback = bridge.afterGameSave();
      assertTrue(secondCallback.writesAllowed());
      assertTrue(coordinator.writesAllowed());
    }

    PersistentDataStateStore reloadedStore = new PersistentDataStateStore(physicalMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            reloadedStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(mutated, restored.runtime().captureStateSnapshot());
      assertTrue(reloadedStore.load().writeAllowed());
      assertEquals(
          RecordState.TOMBSTONE,
          reloadedStore.load().saveAttemptRecoveryRecord().get().recordState());
    }
  }

  @Test
  void repeatedBeforeCallbackReusesOneGenerationAndOneSidecar() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-repeat"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-repeat-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-repeat");
      SaveAttemptResult first =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);
      int rootWrites = physicalMap.rootPutAttempts();
      SaveAttemptResult repeated =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);

      assertTrue(first.confirmed());
      assertEquals(first, repeated);
      assertEquals(rootWrites, physicalMap.rootPutAttempts());
      assertEquals("0000000002", store.load().selectedGeneration().get().generationId().value());
    }
  }

  @Test
  void writeGateQueriesDoNotReloadTheCompleteStateStore() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    CountingStateStore store =
        new CountingStateStore(new PersistentDataStateStore(new PhysicalMap()::asObjectMap));
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-write-gate"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-write-gate-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-write-gate");
      int initialLoads = store.loadCount();

      for (int index = 0; index < 10_000; index++) {
        assertTrue(coordinator.writesAllowed());
      }
      assertEquals(initialLoads, store.loadCount());

      assertTrue(
          bridge
              .beforeGameSave(StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null)
              .confirmed());
      int pendingLoads = store.loadCount();
      for (int index = 0; index < 10_000; index++) {
        assertFalse(coordinator.writesAllowed());
      }
      assertEquals(pendingLoads, store.loadCount());

      assertTrue(bridge.afterGameSave().writesAllowed());
      int settledLoads = store.loadCount();
      for (int index = 0; index < 10_000; index++) {
        assertTrue(coordinator.writesAllowed());
      }
      assertEquals(settledLoads, store.loadCount());

      int beforeCheckpoint = store.loadCount();
      int beforeControlLoad = store.controlLoadCount();
      SaveAttemptResult checkpoint =
          bridge.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              StateStoreTestFixtures.metadata(43L),
              WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);
      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
      assertEquals(beforeCheckpoint, store.loadCount());
      assertEquals(beforeControlLoad + 1, store.controlLoadCount());
      assertTrue(coordinator.writesAllowed());
    }
  }

  @Test
  void preflightFailureDoesNotWriteRuntimeGenerationOrSidecar() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-preflight"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-preflight-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-preflight");
      physicalMap.put("sector_bourse.unsupported", new Object());
      int rootWrites = physicalMap.rootPutAttempts();

      SaveAttemptResult blocked =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);

      assertEquals(SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY, blocked.phase());
      assertEquals(PersistentDataStateStore.SCHEMA_DIAGNOSTIC, blocked.diagnosticCode().get());
      assertEquals(rootWrites, physicalMap.rootPutAttempts());
      assertFalse(physicalMap.containsKey(StateStore.SAVE_ATTEMPT_KEY));
    }
  }

  @Test
  void failedCallbackRemainsWriteClosedUntilReloadAdjudication() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    CoreSessionRuntimeSnapshotV1 captured;
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-failed"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-failed-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-failed");
      captured = coordinator.runtime().captureStateSnapshot();
      assertTrue(
          bridge
              .beforeGameSave(StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null)
              .confirmed());

      SaveAttemptSettlementResultV1 callback = bridge.onGameSaveFailed("ENGINE_FAILED");

      assertFalse(callback.writesAllowed());
      assertEquals(SaveAttemptPhaseV1.CALLBACK_FAILED, callback.currentRecord().get().phase());
      assertFalse(store.load().writeAllowed());
      assertFalse(coordinator.writesAllowed());
    }

    PersistentDataStateStore reloadedStore = new PersistentDataStateStore(physicalMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator restored =
        CoreSessionRuntimePersistenceCoordinator.restore(
            reloadedStore,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      assertEquals(captured, restored.runtime().captureStateSnapshot());
      assertTrue(reloadedStore.load().writeAllowed());
      assertEquals(
          RecordState.TOMBSTONE,
          reloadedStore.load().saveAttemptRecoveryRecord().get().recordState());
    }
  }

  @Test
  void internalCheckpointSettlesBeforeTheNextGameSaveAttempt() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    PhysicalMap physicalMap = new PhysicalMap();
    PersistentDataStateStore store = new PersistentDataStateStore(physicalMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            store,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-checkpoint"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-checkpoint-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, store, "bridge-checkpoint");
      SaveAttemptResult checkpoint =
          bridge.checkpointWalletJournal(
              coordinator.journalSnapshot().walletJournal(),
              StateStoreTestFixtures.metadata(42L),
              WalletPersistenceScopeV1.ACCOUNTS_AND_JOURNAL);

      assertTrue(checkpoint.confirmed(), checkpoint.diagnosticCode().orElse("checkpoint failed"));
      LoadOutcome settled = store.load();
      assertTrue(settled.writeAllowed());
      assertTrue(coordinator.writesAllowed());
      assertEquals(RecordState.TOMBSTONE, settled.saveAttemptRecoveryRecord().get().recordState());
      assertEquals("0000000002", settled.selectedGeneration().get().generationId().value());

      SaveAttemptResult gameSave =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(43L), SaveWriteModeV1.ORDINARY, null);
      assertTrue(gameSave.confirmed());
      assertEquals("0000000003", store.load().selectedGeneration().get().generationId().value());
      assertFalse(store.load().writeAllowed());
    }
  }

  @Test
  void rootFailureRollsBackAndUnstableReadbackLocksFurtherSaves() {
    CashOrderTestFixture fixture = new CashOrderTestFixture();
    fixture.seedCash(10_000L);
    PhysicalMap rollbackMap = new PhysicalMap();
    PersistentDataStateStore rollbackStore = new PersistentDataStateStore(rollbackMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            rollbackStore,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-rollback"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-rollback-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, rollbackStore, "bridge-rollback");
      String oldRoot = rollbackMap.get(StateStore.ROOT_KEY).toString();
      rollbackMap.throwAfterRootPut(true);

      SaveAttemptResult failed =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);

      assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, failed.phase());
      assertEquals(oldRoot, rollbackMap.get(StateStore.ROOT_KEY));
      assertTrue(rollbackStore.load().writeAllowed());
    }

    PhysicalMap lockMap = new PhysicalMap();
    PersistentDataStateStore lockStore = new PersistentDataStateStore(lockMap::asObjectMap);
    try (CoreSessionRuntimePersistenceCoordinator coordinator =
        CoreSessionRuntimePersistenceCoordinator.createFresh(
            lockStore,
            CoreSessionRuntime.builder()
                .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
                .withStateSnapshot(cashOnlySnapshot(fixture, "runtime-save-bridge-lock"))
                .withRuntimeCompositionIdentityPort(TestRuntimeCompositionIdentityPortV1.INSTANCE)
                .build(),
            emptyJournalText(),
            "bridge-lock-fresh",
            StateStoreTestFixtures.metadata(41L))) {
      CoreSessionRuntimeSaveBridge bridge =
          CoreSessionRuntimeSaveBridge.attach(coordinator, lockStore, "bridge-lock");
      lockMap.alternateRootReadback(true);
      SaveAttemptResult locked =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(42L), SaveWriteModeV1.ORDINARY, null);
      int rootWrites = lockMap.rootPutAttempts();
      SaveAttemptResult repeated =
          bridge.beforeGameSave(
              StateStoreTestFixtures.metadata(43L), SaveWriteModeV1.ORDINARY, null);

      assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, locked.phase());
      assertTrue(locked.writeBarrierHeld());
      assertEquals(locked, repeated);
      assertEquals(rootWrites, lockMap.rootPutAttempts());
      assertEquals(LoadStatus.READ_ONLY_BLOCKED, lockStore.load().status());
      assertEquals(
          StorageProgress.ROOT_WRITE_INTENT,
          lockStore.load().saveAttemptRecoveryRecord().get().storageProgress());
    }
  }

  private static CoreSessionRuntimeSnapshotV1 cashOnlySnapshot(
      CashOrderTestFixture fixture, String runtimeId) {
    FillStagedCommitMarketStateV1 market = standardMarket(fixture);
    Map<String, RuntimeFillSnapshotV1> fills =
        Collections.singletonMap(
            CashOrderTestFixture.INSTRUMENT_ID,
            new RuntimeFillSnapshotV1(
                Collections.singletonList(market),
                Collections.<FillStagedCommitRecordV1>emptyList(),
                fixture.fillRuntime.impactTransitionPolicy().get()));
    CoreSessionRuntime.Builder builder =
        CoreSessionRuntime.builder()
            .withLedgerDigestPort(TestLedgerSnapshotDigestPortV1.INSTANCE)
            .withRuntimeId(runtimeId)
            .withGenerationId(CashOrderTestFixture.GENERATION_ID)
            .withInitialMarketState(market)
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
        new RuntimeFillPortfolioSnapshotV1(CashOrderTestFixture.INSTRUMENT_ID, fills));
  }

  private static FillStagedCommitMarketStateV1 standardMarket(CashOrderTestFixture fixture) {
    FillStagedCommitMarketStateV1 source = fixture.fillRuntime.currentMarketState().get();
    CoreSessionBootstrapSpecV1 spec =
        new CoreSessionBootstrapSpecV1(
            "bridge-market",
            CashOrderTestFixture.GENERATION_ID,
            CashOrderTestFixture.INSTRUMENT_ID,
            1L,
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

  private static String emptyJournalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "opening-basis-stage1b", Collections.emptyList())));
  }

  /** 统计完整 load 次数的保存存储装饰器。 */
  private static final class CountingStateStore implements SaveAttemptStateStore {
    private final PersistentDataStateStore delegate;
    private int loadCount;
    private int controlLoadCount;

    private CountingStateStore(PersistentDataStateStore delegate) {
      this.delegate = delegate;
    }

    @Override
    public LoadOutcome load() {
      loadCount++;
      return delegate.load();
    }

    @Override
    public SaveAttemptResult save(SaveRequest request) {
      return delegate.save(request);
    }

    @Override
    public SaveAttemptResult saveWithAttempt(
        SaveRequest request, String sessionNonce, long ordinal) {
      return delegate.saveWithAttempt(request, sessionNonce, ordinal);
    }

    @Override
    public SaveAttemptControlStateV1 loadControlState() {
      controlLoadCount++;
      return delegate.loadControlState();
    }

    @Override
    public SaveAttemptSettlementResultV1 settleSaveAttempt(SaveAttemptSettlementRequestV1 request) {
      return delegate.settleSaveAttempt(request);
    }

    private int loadCount() {
      return loadCount;
    }

    private int controlLoadCount() {
      return controlLoadCount;
    }
  }

  /** 可注入确定性物理保存故障的可变 Object 值 map。 */
  private static final class PhysicalMap extends AbstractMap<String, Object> {
    private final Map<String, Object> delegate = new LinkedHashMap<String, Object>();
    private final List<String> putKeys = new ArrayList<String>();
    private boolean throwAfterRootPut;
    private boolean alternateRootReadback;
    private Object oldRootBeforeWrite;
    private int rootPutAttempts;
    private int alternateReadsRemaining;

    void throwAfterRootPut(boolean enabled) {
      throwAfterRootPut = enabled;
    }

    void alternateRootReadback(boolean enabled) {
      alternateRootReadback = enabled;
    }

    List<String> putKeys() {
      return Collections.unmodifiableList(new ArrayList<String>(putKeys));
    }

    int rootPutAttempts() {
      return rootPutAttempts;
    }

    Map<String, Object> asObjectMap() {
      return this;
    }

    @Override
    public Object put(String key, Object value) {
      putKeys.add(key);
      if (StateStore.ROOT_KEY.equals(key)) {
        rootPutAttempts++;
        oldRootBeforeWrite = delegate.get(StateStore.ROOT_KEY);
        if (alternateRootReadback) {
          alternateReadsRemaining = 2;
        }
      }
      Object previous = delegate.put(key, value);
      if (StateStore.ROOT_KEY.equals(key) && throwAfterRootPut) {
        throwAfterRootPut = false;
        throw new IllegalStateException("injected physical-map failure after root write");
      }
      return previous;
    }

    @Override
    public Object get(Object key) {
      if (StateStore.ROOT_KEY.equals(key) && alternateReadsRemaining > 0) {
        int read = 3 - alternateReadsRemaining;
        alternateReadsRemaining--;
        if (read == 2) {
          return oldRootBeforeWrite;
        }
      }
      return delegate.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return delegate.containsKey(key);
    }

    @Override
    public Object remove(Object key) {
      return delegate.remove(key);
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
      return delegate.entrySet();
    }
  }
}
