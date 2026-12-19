/*
 * 测试职责：覆盖内存 StateStore 的六域发布、稳定读回、回滚和写锁。
 * 关键不变量：root 最后发布；失败或弱一致回读不得留下可继续写入的伪成功状态。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RecoveryRef;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceV1;

/** 可丢弃内存 StateStore 适配器的 T33-T52 可执行夹具。 */
class InMemoryStateStoreTest {
  @Test
  void openingBasisCannotChangeAfterTheFirstRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveAttemptResult first =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-opening-one", StateStoreTestFixtures.standardParts("one"), null));
    assertEquals(SaveAttemptPhase.CONFIRMED, first.phase());
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    SaveAttemptResult changed =
        store.save(
            new SaveRequest(
                "attempt-opening-two",
                StateStoreTestFixtures.standardParts("two"),
                null,
                StateStoreTestFixtures.metadata(43L, "opening-basis-other")));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, changed.phase());
    assertEquals("SXB-SAVE-OPENING-BASIS", changed.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void rootAndJournalMustUseTheSameOpeningBasis() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveAttemptResult result =
        store.save(
            new SaveRequest(
                "attempt-journal-basis",
                StateStoreTestFixtures.standardParts("one"),
                null,
                StateStoreTestFixtures.metadata(42L, "opening-basis-other")));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals("SXB-SAVE-OPENING-BASIS", result.diagnosticCode().get());
    assertFalse(storage.containsKey(StateStore.ROOT_KEY));
  }

  @Test
  void rootCoveredJournalRejectsSaveAttemptIdentityPayload() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    EnumMap<GenerationDomain, String> parts = StateStoreTestFixtures.standardParts("one");
    String journal = parts.get(GenerationDomain.JOURNAL);
    parts.put(
        GenerationDomain.JOURNAL,
        journal.replace("\"snapshot_hash\"", "\"save_attempt\":null,\"snapshot_hash\""));

    SaveAttemptResult result =
        new InMemoryStateStore(storage)
            .save(StateStoreTestFixtures.request("attempt-cyclic-journal", parts, null));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals("SXB-SAVE-JOURNAL", result.diagnosticCode().get());
    assertTrue(storage.isEmpty());
  }

  @Test
  void saveAsMayChangeBranchWithoutChangingOpeningBasis() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveAttemptResult first =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-save-as-one", StateStoreTestFixtures.standardParts("one"), null));
    assertEquals(SaveAttemptPhase.CONFIRMED, first.phase());

    SaveAttemptResult copy =
        store.save(
            new SaveRequest(
                "attempt-save-as-two",
                StateStoreTestFixtures.standardParts("two"),
                null,
                StateStoreTestFixtures.metadata(43L, "opening-basis-stage1b", "branch-copy"),
                SaveWriteModeV1.SAVE_AS));

    assertEquals(SaveAttemptPhase.CONFIRMED, copy.phase());
    RootEnvelope copiedRoot = store.load().root().get();
    assertEquals(1L, copiedRoot.rootCommitSequence());
    assertEquals("branch-copy", copiedRoot.metadata().branchId());

    SaveAttemptResult nextOrdinary =
        store.save(
            new SaveRequest(
                "attempt-save-as-next",
                StateStoreTestFixtures.standardParts("three"),
                null,
                StateStoreTestFixtures.metadata(44L, "opening-basis-stage1b", "branch-copy")));

    assertEquals(SaveAttemptPhase.CONFIRMED, nextOrdinary.phase());
    assertEquals(2L, store.load().root().get().rootCommitSequence());
  }

  @Test
  void saveAsWithoutSourceRootIsRejectedBeforeRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);

    SaveAttemptResult result =
        store.save(
            new SaveRequest(
                "attempt-save-as-empty",
                StateStoreTestFixtures.standardParts("empty-copy"),
                null,
                StateStoreTestFixtures.metadata(42L, "opening-basis-stage1b", "branch-copy"),
                SaveWriteModeV1.SAVE_AS));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals("SXB-SAVE-SAVE-AS-WITHOUT-SOURCE", result.diagnosticCode().get());
    assertTrue(storage.isEmpty());
  }

  @Test
  void ordinarySaveCannotChangeBranch() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "attempt-ordinary-one", StateStoreTestFixtures.standardParts("one"), null))
            .phase());
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    SaveAttemptResult changed =
        store.save(
            new SaveRequest(
                "attempt-ordinary-branch",
                StateStoreTestFixtures.standardParts("two"),
                null,
                StateStoreTestFixtures.metadata(43L, "opening-basis-stage1b", "branch-copy")));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, changed.phase());
    assertEquals("SXB-SAVE-BRANCH", changed.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void newSaveRequiresOpeningBasisInsteadOfWritingLegacySchema() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);

    SaveAttemptResult result =
        store.save(
            new SaveRequest(
                "attempt-legacy-write",
                StateStoreTestFixtures.standardParts("legacy"),
                null,
                StateStoreTestFixtures.legacyMetadata(42L)));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals(InMemoryStateStore.SAVE_OPENING_BASIS_REQUIRED, result.diagnosticCode().get());
    assertTrue(storage.isEmpty());
  }

  @Test
  void schemaOneUpgradeDoesNotRetainAnArbitraryLegacyJournalAsPrevious() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    EnumMap<GenerationDomain, String> legacyParts = StateStoreTestFixtures.standardParts("legacy");
    legacyParts.put(GenerationDomain.JOURNAL, "{\"legacy_journal\":\"opaque\"}");
    GenerationId legacyId = GenerationId.of(1L);
    EnumMap<GenerationDomain, PartDescriptor> descriptors =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : legacyParts.entrySet()) {
      PartDescriptor descriptor =
          CanonicalPersistenceCodec.describe(legacyId, entry.getKey(), entry.getValue());
      descriptors.put(entry.getKey(), descriptor);
      storage.put(descriptor.key(), entry.getValue());
    }
    GenerationManifest legacyManifest =
        CanonicalPersistenceCodec.buildManifest(legacyId, "legacy-attempt", descriptors);
    RootEnvelope legacyDraft =
        new RootEnvelope(
            1,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1L,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            StateStoreTestFixtures.legacyMetadata(41L),
            legacyManifest,
            null,
            null,
            null);
    RootEnvelope legacyRoot = CanonicalPersistenceCodec.bindRootCommit(legacyDraft);
    storage.put(StateStore.ROOT_KEY, CanonicalPersistenceCodec.encodeRoot(legacyRoot));

    InMemoryStateStore store = new InMemoryStateStore(storage);
    assertEquals(LoadStatus.ACTIVE, store.load().status());

    SaveAttemptResult upgraded =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-upgrade", StateStoreTestFixtures.standardParts("current"), null));

    assertEquals(SaveAttemptPhase.CONFIRMED, upgraded.phase());
    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertEquals(RootEnvelope.ROOT_SCHEMA_VERSION, loaded.root().get().rootSchemaVersion());
    assertFalse(loaded.root().get().previousGeneration().isPresent());
  }

  @Test
  void t34AndT49ConfirmedSaveWithoutRecoveryMakesOldGenerationPrevious() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);

    assertEquals(LoadStatus.NEW, store.load().status());
    SaveAttemptResult first =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-1", StateStoreTestFixtures.standardParts("one"), null));
    SaveAttemptResult second =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-2", StateStoreTestFixtures.standardParts("two"), null));

    assertEquals(SaveAttemptPhase.CONFIRMED, first.phase());
    assertEquals(SaveAttemptPhase.CONFIRMED, second.phase());
    assertFalse(storage.containsKey(StateStore.RECOVERY_KEY));

    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertTrue(loaded.writeAllowed());
    RootEnvelope root = loaded.root().get();
    assertEquals("0000000002", root.activeGeneration().get().generationId().value());
    assertEquals("0000000001", root.previousGeneration().get().generationId().value());
    assertEquals(2L, root.rootCommitSequence());
    assertFalse(root.recoveryRef().isPresent());
  }

  @Test
  void t34RootIsLastWriteAndManifestMatchesExactParts() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    InMemoryStateStore store = new InMemoryStateStore(faults);

    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-order", StateStoreTestFixtures.standardParts("ordered"), null));

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    List<String> puts = faults.putKeys();
    assertEquals(StateStore.ROOT_KEY, puts.get(puts.size() - 1));
    assertTrue(puts.indexOf("sector_bourse.gen.0000000001.market") < puts.size() - 1);
    GenerationManifest active = store.load().root().get().activeGeneration().get();
    GenerationManifest samePartsDifferentAttempt =
        new GenerationManifest(
            active.generationId(), "attempt-alternate", active.manifestSha256(), active.parts());
    assertEquals(
        active.manifestSha256(), CanonicalPersistenceCodec.hashManifest(samePartsDifferentAttempt));
    for (Map.Entry<GenerationDomain, PartDescriptor> entry : active.parts().entrySet()) {
      assertEquals(
          CanonicalPersistenceCodec.hashText(storage.get(entry.getValue().key())),
          entry.getValue().sha256Utf8());
    }
  }

  @Test
  void t33AndT45BeforeRootFailureLeavesCandidateOrphanAndOldRootActive() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-one", StateStoreTestFixtures.standardParts("one"), null));
    String oldRootText = storage.get(StateStore.ROOT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnRecoveryPut(true);
    InMemoryStateStore failingStore = new InMemoryStateStore(faults);
    EnumMap<GenerationDomain, String> candidateParts = StateStoreTestFixtures.standardParts("two");
    SaveAttemptResult result =
        failingStore.save(
            StateStoreTestFixtures.request(
                "attempt-two",
                candidateParts,
                "{\"recovery_schema_version\":1,\"payload\":\"two\"}"));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertTrue(result.retryAllowed());
    assertEquals(oldRootText, storage.get(StateStore.ROOT_KEY));
    assertTrue(storage.containsKey("sector_bourse.gen.0000000002.market"));
    assertTrue(faults.putKeys().contains(StateStore.RECOVERY_KEY));

    LoadOutcome reloaded = new InMemoryStateStore(storage).load();
    assertEquals(LoadStatus.ACTIVE, reloaded.status());
    assertEquals("0000000001", reloaded.selectedGeneration().get().generationId().value());
  }

  @Test
  void t35CorruptActiveSelectsPreviousReadOnlyWithoutChangingRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    saveGeneration(store, "one");
    saveGeneration(store, "two");
    String rootBefore = storage.get(StateStore.ROOT_KEY);
    String activeMarket = "sector_bourse.gen.0000000002.market";
    storage.put(activeMarket, storage.get(activeMarket) + "corrupt");

    LoadOutcome loaded = store.load();

    assertEquals(LoadStatus.READ_ONLY_PREVIOUS, loaded.status());
    assertFalse(loaded.writeAllowed());
    assertEquals("0000000001", loaded.selectedGeneration().get().generationId().value());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void t36JournalManifestMismatchReportsCanonicalSaveCode() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    saveGeneration(store, "one");
    saveGeneration(store, "two");
    String journalKey = "sector_bourse.gen.0000000002.journal";
    storage.put(journalKey, storage.get(journalKey) + "stale");

    LoadOutcome loaded = store.load();

    assertEquals(LoadStatus.READ_ONLY_PREVIOUS, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_SCHEMA_MISMATCH, loaded.diagnosticCode().get());
  }

  @Test
  void t41ExactHashesAndCountsIncludeChineseNewlineAndSurrogatePair() {
    String market = "中文\n\uD83D\uDE00";
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);

    SaveAttemptResult result =
        store.save(StateStoreTestFixtures.requestWithMarket("attempt-unicode", market));
    LoadOutcome loaded = store.load();
    PartDescriptor descriptor =
        loaded.root().get().activeGeneration().get().part(GenerationDomain.MARKET);

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    assertEquals(market, loaded.selectedPartTexts().get(GenerationDomain.MARKET));
    assertEquals(market.length(), descriptor.javaChars());
    assertEquals(market.getBytes(StandardCharsets.UTF_8).length, descriptor.utf8Bytes());
    assertEquals(CanonicalPersistenceCodec.hashText(market), descriptor.sha256Utf8());
  }

  @Test
  void t42OverFourMillionCharactersIsBlockedBeforeAnyCandidateWrite() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    String recovery =
        "{\"recovery_schema_version\":1,\"payload\":\""
            + StateStoreTestFixtures.repeat('r', 1000)
            + "\"}";
    store.save(
        StateStoreTestFixtures.request(
            "attempt-large-one", StateStoreTestFixtures.sizedParts(401000), recovery));
    String rootBefore = storage.get(StateStore.ROOT_KEY);
    faults.clearPutLog();

    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-large-two", StateStoreTestFixtures.sizedParts(401000), recovery));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals("SXB-SAVE-CAPACITY", result.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    assertEquals(0, faults.putKeys().size());
  }

  @Test
  void capacityIncludesCandidateRootBeforeAnyWrite() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    InMemoryStateStore store = new InMemoryStateStore(faults);

    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-root-capacity", StateStoreTestFixtures.sizedParts(799900), null));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertEquals("SXB-SAVE-CAPACITY", result.diagnosticCode().get());
    assertTrue(storage.isEmpty());
    assertTrue(faults.putKeys().isEmpty());
  }

  @Test
  void absentSidecarSaveUsesCapturedSnapshotInsteadOfCapacityRead() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptGet(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);

    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-no-sidecar-read",
                StateStoreTestFixtures.standardParts("no-sidecar-read"),
                null));

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    assertFalse(storage.containsKey(StateStore.SAVE_ATTEMPT_KEY));
  }

  @Test
  void t46AndT51AfterRootFailureWithStableOldRootRollsBackWithoutActivation() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    saveGeneration(initial, "one");
    String oldRootText = storage.get(StateStore.ROOT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.ignoreRootPut(true);
    InMemoryStateStore failingStore = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failingStore.save(
            StateStoreTestFixtures.request(
                "attempt-old-root", StateStoreTestFixtures.standardParts("two"), null));

    assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, result.phase());
    assertTrue(result.retryAllowed());
    assertEquals(oldRootText, storage.get(StateStore.ROOT_KEY));
    assertEquals(
        "0000000001",
        new InMemoryStateStore(storage).load().selectedGeneration().get().generationId().value());
  }

  @Test
  void t47AfterRootExceptionRestoresStableOldRootInsteadOfConfirmingCandidate() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    saveGeneration(initial, "one");

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwAfterRootPut(true);
    InMemoryStateStore failingStore = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failingStore.save(
            StateStoreTestFixtures.request(
                "attempt-candidate", StateStoreTestFixtures.standardParts("two"), null));

    assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, result.phase());
    assertEquals(result.oldRootCommitId(), result.observedRootCommitId());
    assertEquals(
        "0000000001",
        new InMemoryStateStore(storage).load().selectedGeneration().get().generationId().value());
  }

  @Test
  void t48AndT52UnknownReadbackLocksStoreAndForbidsSecondSave() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    saveGeneration(initial, "one");

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.alternateRootReadback(true);
    InMemoryStateStore lockedStore = new InMemoryStateStore(faults);
    SaveAttemptResult unknown =
        lockedStore.save(
            StateStoreTestFixtures.request(
                "attempt-unknown", StateStoreTestFixtures.standardParts("two"), null));
    int rootAttemptsAfterUnknown = faults.rootPutAttempts();

    SaveAttemptResult second =
        lockedStore.save(
            StateStoreTestFixtures.request(
                "attempt-retry", StateStoreTestFixtures.standardParts("three"), null));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, unknown.phase());
    assertTrue(unknown.writeBarrierHeld());
    assertFalse(unknown.retryAllowed());
    assertEquals(unknown, second);
    assertEquals(rootAttemptsAfterUnknown, faults.rootPutAttempts());
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, lockedStore.load().status());
  }

  @Test
  void t50CanonicalSchemaRejectsGenerationAndFlatManifestAliases() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    saveGeneration(store, "one");
    String root = storage.get(StateStore.ROOT_KEY);
    storage.put(
        StateStore.ROOT_KEY,
        root.replace(
            "\"active_generation\":",
            "\"generation\":\"0000000001\",\"manifest\":{},\"active_generation\":"));

    LoadOutcome loaded = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_SCHEMA_MISMATCH, loaded.diagnosticCode().get());
  }

  @Test
  void terminalRootsDistinguishDecommissionedFromRevivalConflict() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    saveGeneration(store, "one");
    RootEnvelope activeRoot = store.load().root().get();
    String terminalJson =
        CanonicalPersistenceCodec.encodeRoot(StateStoreTestFixtures.terminalRoot(activeRoot));

    storage.put(StateStore.ROOT_KEY, terminalJson);
    assertEquals(LoadStatus.REVIVAL_BLOCKED, store.load().status());

    StateStoreTestFixtures.removeGenerationKeys(storage);
    assertEquals(LoadStatus.DECOMMISSIONED, store.load().status());
  }

  @Test
  void recoveryReferenceMustMatchSourceAndUnknownNamespaceWritesAreRejected() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    String recovery = "{\"recovery_schema_version\":1,\"payload\":\"exact\"}";
    SaveAttemptResult saved =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-recovery", StateStoreTestFixtures.standardParts("recovery"), recovery));

    assertEquals(SaveAttemptPhase.CONFIRMED, saved.phase());
    assertEquals(LoadStatus.ACTIVE, store.load().status());
    assertEquals(recovery, store.load().recoveryText().get());

    storage.put("sector_bourse.manual", "not-canonical");
    String rootBefore = storage.get(StateStore.ROOT_KEY);
    SaveAttemptResult rejected =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-unknown-key", StateStoreTestFixtures.standardParts("unknown"), recovery));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, rejected.phase());
    assertEquals("SXB-SAVE-SCHEMA", rejected.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void afterRootFailureRestoresPreviousRecoveryBeforeReleasingBarrier() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    String recoveryOne = "{\"recovery_schema_version\":1,\"payload\":\"one\"}";
    String recoveryTwo = "{\"recovery_schema_version\":1,\"payload\":\"two\"}";
    SaveAttemptResult first =
        initial.save(
            StateStoreTestFixtures.request(
                "attempt-recovery-one", StateStoreTestFixtures.standardParts("one"), recoveryOne));
    assertEquals(SaveAttemptPhase.CONFIRMED, first.phase());
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.ignoreRootPut(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-recovery-two", StateStoreTestFixtures.standardParts("two"), recoveryTwo));

    assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, result.phase());
    assertFalse(result.writeBarrierHeld());
    assertTrue(result.retryAllowed());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    assertEquals(recoveryOne, storage.get(StateStore.RECOVERY_KEY));
    assertEquals(LoadStatus.ACTIVE, new InMemoryStateStore(storage).load().status());
  }

  @Test
  void failedRecoveryRollbackLocksUntilReload() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    String recoveryOne = "{\"recovery_schema_version\":1,\"payload\":\"one\"}";
    String recoveryTwo = "{\"recovery_schema_version\":1,\"payload\":\"two\"}";
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-recovery-one", StateStoreTestFixtures.standardParts("one"), recoveryOne));

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.ignoreRootPut(true);
    faults.throwOnRecoveryRollback(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-recovery-two", StateStoreTestFixtures.standardParts("two"), recoveryTwo));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(result.retryAllowed());
    assertEquals(recoveryTwo, storage.get(StateStore.RECOVERY_KEY));
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, failing.load().status());
  }

  @Test
  void afterRootFailureRemovesCandidateRecoveryThatWasOriginallyAbsent() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-without-recovery", StateStoreTestFixtures.standardParts("one"), null));

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.ignoreRootPut(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-with-recovery",
                StateStoreTestFixtures.standardParts("two"),
                "{\"recovery_schema_version\":1,\"payload\":\"candidate\"}"));

    assertEquals(SaveAttemptPhase.FAILED_AFTER_ROOT, result.phase());
    assertFalse(result.writeBarrierHeld());
    assertTrue(result.retryAllowed());
    assertFalse(storage.containsKey(StateStore.RECOVERY_KEY));
    assertEquals(LoadStatus.ACTIVE, new InMemoryStateStore(storage).load().status());
  }

  @Test
  void recoveryPutThatWritesThenThrowsRestoresOldRecoveryBeforeRootAttempt() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    String recoveryOne = "{\"recovery_schema_version\":1,\"payload\":\"one\"}";
    String recoveryTwo = "{\"recovery_schema_version\":1,\"payload\":\"two\"}";
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-recovery-one", StateStoreTestFixtures.standardParts("one"), recoveryOne));

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwAfterRecoveryPut(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-recovery-two", StateStoreTestFixtures.standardParts("two"), recoveryTwo));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertFalse(result.writeBarrierHeld());
    assertTrue(result.retryAllowed());
    assertEquals(recoveryOne, storage.get(StateStore.RECOVERY_KEY));
    assertEquals(LoadStatus.ACTIVE, new InMemoryStateStore(storage).load().status());
  }

  @Test
  void recoveryPutWritesThenThrowsAndRemovesCandidateWhenRecoveryWasAbsent() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-without-recovery", StateStoreTestFixtures.standardParts("one"), null));

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwAfterRecoveryPut(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-with-candidate-recovery",
                StateStoreTestFixtures.standardParts("two"),
                "{\"recovery_schema_version\":1,\"payload\":\"candidate\"}"));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertFalse(storage.containsKey(StateStore.RECOVERY_KEY));
    assertEquals(LoadStatus.ACTIVE, new InMemoryStateStore(storage).load().status());
  }

  @Test
  void rootReadExceptionAfterCandidateRecoveryRestoresR1ButLocksForUnknownVerification() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore initial = new InMemoryStateStore(storage);
    String recoveryOne = "{\"recovery_schema_version\":1,\"payload\":\"one\"}";
    String recoveryTwo = "{\"recovery_schema_version\":1,\"payload\":\"two\"}";
    initial.save(
        StateStoreTestFixtures.request(
            "attempt-recovery-one", StateStoreTestFixtures.standardParts("one"), recoveryOne));

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.ignoreRootPut(true);
    faults.throwOnRootGetAfterRecoveryWrite(true);
    InMemoryStateStore failing = new InMemoryStateStore(faults);
    SaveAttemptResult result =
        failing.save(
            StateStoreTestFixtures.request(
                "attempt-recovery-two", StateStoreTestFixtures.standardParts("two"), recoveryTwo));

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(result.retryAllowed());
    assertEquals(recoveryOne, storage.get(StateStore.RECOVERY_KEY));

    faults.throwOnRootGetAfterRecoveryWrite(false);
    LoadOutcome recovered = new InMemoryStateStore(storage).load();
    assertEquals(LoadStatus.ACTIVE, recovered.status());
    assertEquals(recoveryOne, recovered.recoveryText().get());
  }

  @Test
  void unknownNamespaceBlocksValidAndTerminalRootsBeforeTheirNormalBranches() {
    Map<String, String> activeStorage = new LinkedHashMap<String, String>();
    InMemoryStateStore activeStore = new InMemoryStateStore(activeStorage);
    saveGeneration(activeStore, "active");
    activeStorage.put("sector_bourse.unknown", "not-canonical");
    LoadOutcome activeBlocked = activeStore.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, activeBlocked.status());
    assertEquals("SXB-SAVE-SCHEMA", activeBlocked.diagnosticCode().get());

    Map<String, String> terminalStorage = new LinkedHashMap<String, String>();
    InMemoryStateStore terminalSeed = new InMemoryStateStore(terminalStorage);
    saveGeneration(terminalSeed, "terminal");
    RootEnvelope activeRoot = terminalSeed.load().root().get();
    terminalStorage.put(
        StateStore.ROOT_KEY,
        CanonicalPersistenceCodec.encodeRoot(StateStoreTestFixtures.terminalRoot(activeRoot)));
    StateStoreTestFixtures.removeGenerationKeys(terminalStorage);
    terminalStorage.put("sector_bourse.unknown", "not-canonical");

    LoadOutcome terminalBlocked = new InMemoryStateStore(terminalStorage).load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, terminalBlocked.status());
    assertEquals("SXB-SAVE-SCHEMA", terminalBlocked.diagnosticCode().get());
  }

  @Test
  void terminalRecoveryMustExistMatchHashAndMatchVersion() {
    Map<String, String> seedStorage = new LinkedHashMap<String, String>();
    InMemoryStateStore seedStore = new InMemoryStateStore(seedStorage);
    saveGeneration(seedStore, "terminal-recovery");
    RootEnvelope activeRoot = seedStore.load().root().get();

    String expectedRecovery = "{\"recovery_schema_version\":1,\"payload\":\"expected\"}";
    RecoveryRef expectedRef =
        RecoveryRef.create(1, CanonicalPersistenceCodec.hashText(expectedRecovery));
    String terminalJson =
        CanonicalPersistenceCodec.encodeRoot(
            StateStoreTestFixtures.terminalRoot(activeRoot, expectedRef));

    Map<String, String> missing = new LinkedHashMap<String, String>();
    missing.put(StateStore.ROOT_KEY, terminalJson);
    LoadOutcome missingOutcome = new InMemoryStateStore(missing).load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, missingOutcome.status());
    assertEquals("SXB-SAVE-RECOVERY-MISSING", missingOutcome.diagnosticCode().get());

    Map<String, String> wrongHash = new LinkedHashMap<String, String>();
    wrongHash.put(StateStore.ROOT_KEY, terminalJson);
    wrongHash.put(StateStore.RECOVERY_KEY, "{\"recovery_schema_version\":1,\"payload\":\"wrong\"}");
    LoadOutcome wrongHashOutcome = new InMemoryStateStore(wrongHash).load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, wrongHashOutcome.status());
    assertEquals("SXB-SAVE-RECOVERY-HASH", wrongHashOutcome.diagnosticCode().get());

    String versionTwo = "{\"recovery_schema_version\":2,\"payload\":\"expected\"}";
    RecoveryRef versionOneRef =
        RecoveryRef.create(1, CanonicalPersistenceCodec.hashText(versionTwo));
    Map<String, String> wrongVersion = new LinkedHashMap<String, String>();
    wrongVersion.put(
        StateStore.ROOT_KEY,
        CanonicalPersistenceCodec.encodeRoot(
            StateStoreTestFixtures.terminalRoot(activeRoot, versionOneRef)));
    wrongVersion.put(StateStore.RECOVERY_KEY, versionTwo);
    LoadOutcome wrongVersionOutcome = new InMemoryStateStore(wrongVersion).load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, wrongVersionOutcome.status());
    assertEquals("SXB-SAVE-RECOVERY-VERSION", wrongVersionOutcome.diagnosticCode().get());
  }

  @Test
  void readOnlyPreviousSaveReturnsExplicitSkippedStatus() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    saveGeneration(store, "one");
    saveGeneration(store, "two");
    String activeMarket = "sector_bourse.gen.0000000002.market";
    storage.put(activeMarket, storage.get(activeMarket) + "corrupt");
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    assertEquals(LoadStatus.READ_ONLY_PREVIOUS, store.load().status());
    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-read-only", StateStoreTestFixtures.standardParts("three"), null));

    assertEquals(SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(result.retryAllowed());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    assertFalse(storage.containsKey("sector_bourse.gen.0000000003.market"));
  }

  @Test
  void rootlessGenerationAndRecoveryEvidenceNeverCreatesNewState() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    storage.put("sector_bourse.gen.0000000007.market", "{\"orphan\":true}");

    LoadOutcome orphan = new InMemoryStateStore(storage).load();

    assertEquals(LoadStatus.ORPHAN_READ_ONLY, orphan.status());
    assertFalse(orphan.writeAllowed());
    assertFalse(orphan.root().isPresent());
  }

  @Test
  void initialSaveAttemptSidecarIsWrittenFirstAndBlocksFurtherWrites() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "sidecar-session",
            1L,
            StateStoreTestFixtures.standardParts("sidecar"),
            null,
            StateStoreTestFixtures.metadata(42L));
    String sidecarText = request.saveAttemptRecoveryText().get();

    SaveAttemptResult saved = store.save(request);
    LoadOutcome loaded = store.load();

    assertEquals(SaveAttemptPhase.CONFIRMED, saved.phase());
    assertEquals(sidecarText, storage.get(StateStore.SAVE_ATTEMPT_KEY));
    List<String> puts = faults.putKeys();
    assertTrue(
        puts.indexOf(StateStore.SAVE_ATTEMPT_KEY)
            < puts.indexOf("sector_bourse.gen.0000000001.market"));
    assertEquals(StateStore.ROOT_KEY, puts.get(puts.size() - 1));
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertTrue(loaded.saveAttemptRecoveryRecord().isPresent());
    assertEquals(sidecarText, loaded.saveAttemptRecoveryText().get());
    assertFalse(loaded.writeAllowed());

    String rootBefore = storage.get(StateStore.ROOT_KEY);
    SaveAttemptResult blocked =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-blocked", StateStoreTestFixtures.standardParts("blocked"), null));
    assertEquals(SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY, blocked.phase());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void safeSaveAttemptTombstoneReleasesTheLoadWriteGate() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "sidecar-settle",
            1L,
            StateStoreTestFixtures.standardParts("settle"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(request).phase());

    SaveAttemptRecoveryRecordV1 active = store.load().saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 tombstone =
        active
            .withEvidence(
                SaveDiskEvidenceV1.candidateComplete(
                    active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()))
            .withDecision(SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    storage.put(StateStore.SAVE_ATTEMPT_KEY, SaveAttemptRecoveryRecordCodec.encode(tombstone));

    LoadOutcome loaded = store.load();
    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertEquals(tombstone, loaded.saveAttemptRecoveryRecord().get());
    assertTrue(loaded.writeAllowed());
  }

  @Test
  void malformedSaveAttemptSidecarBlocksBeforeAnyRepair() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    storage.put(StateStore.SAVE_ATTEMPT_KEY, "{\"not\":\"canonical\"}");
    String before = storage.get(StateStore.SAVE_ATTEMPT_KEY);

    LoadOutcome loaded = new InMemoryStateStore(storage).load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_ATTEMPT_SCHEMA, loaded.diagnosticCode().get());
    assertEquals(before, storage.get(StateStore.SAVE_ATTEMPT_KEY));
  }

  @Test
  void presentNullSaveAttemptSidecarFailsClosed() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    store.save(
        StateStoreTestFixtures.request(
            "present-null-root", StateStoreTestFixtures.standardParts("present-null"), null));
    storage.put(StateStore.SAVE_ATTEMPT_KEY, null);

    LoadOutcome loaded = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_ATTEMPT_SCHEMA, loaded.diagnosticCode().get());
    assertFalse(loaded.writeAllowed());
  }

  @Test
  void saveAttemptSidecarForAnotherCandidateCannotAttachToStoredRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    store.save(
        StateStoreTestFixtures.request(
            "root-without-sidecar", StateStoreTestFixtures.standardParts("actual"), null));
    SaveRequest foreignRequest =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "foreign-session",
            1L,
            StateStoreTestFixtures.standardParts("foreign"),
            null,
            StateStoreTestFixtures.metadata(42L));
    storage.put(StateStore.SAVE_ATTEMPT_KEY, foreignRequest.saveAttemptRecoveryText().get());

    LoadOutcome loaded = store.load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_ATTEMPT_ROOT_MISMATCH, loaded.diagnosticCode().get());
  }

  @Test
  void validSaveAttemptSidecarWithoutRootIsOrphanReadOnly() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "orphan-sidecar",
            1L,
            StateStoreTestFixtures.standardParts("orphan-sidecar"),
            null,
            StateStoreTestFixtures.metadata(42L));
    String sidecarText = request.saveAttemptRecoveryText().get();
    storage.put(StateStore.SAVE_ATTEMPT_KEY, sidecarText);

    LoadOutcome loaded = new InMemoryStateStore(storage).load();

    assertEquals(LoadStatus.ORPHAN_READ_ONLY, loaded.status());
    assertEquals("SXB-SAVE-ORPHAN", loaded.diagnosticCode().get());
    assertEquals(sidecarText, loaded.saveAttemptRecoveryText().get());
    assertTrue(loaded.saveAttemptRecoveryRecord().isPresent());
    assertFalse(loaded.writeAllowed());
  }

  @Test
  void saveAttemptSidecarPutFailureRestoresAbsenceBeforeRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptPut(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "sidecar-put-failure",
            1L,
            StateStoreTestFixtures.standardParts("put-failure"),
            null,
            StateStoreTestFixtures.metadata(42L));

    SaveAttemptResult result = store.save(request);

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    assertFalse(storage.containsKey(StateStore.SAVE_ATTEMPT_KEY));
    assertFalse(storage.containsKey(StateStore.ROOT_KEY));
  }

  @Test
  void saveAttemptSidecarReadbackFailureAfterCandidateRootNeverConfirms() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptGetAfterRootPut(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "sidecar-read-failure",
            1L,
            StateStoreTestFixtures.standardParts("read-failure"),
            null,
            StateStoreTestFixtures.metadata(42L));

    SaveAttemptResult result = store.save(request);

    assertEquals(SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD, result.phase());
    assertTrue(result.writeBarrierHeld());
    LoadOutcome lockedLoad = store.load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, lockedLoad.status());
    assertEquals("SXB-SAVE-LOCKED", lockedLoad.diagnosticCode().get());
    SaveAttemptRecoveryRecordV1 active =
        SaveAttemptRecoveryRecordCodec.decode(request.saveAttemptRecoveryText().get());
    SaveAttemptSettlementResultV1 settlement =
        store.settleSaveAttempt(
            new SaveAttemptSettlementRequestV1(
                active.attemptId(),
                active.recordVersion(),
                active.recordHash(),
                active.candidateRootCommitId(),
                active.withEvidence(
                    SaveDiskEvidenceV1.candidateComplete(
                        active.attemptId(),
                        active.candidateRootCommitId(),
                        active.openingBasisId()))));
    assertEquals(SaveAttemptSettlementStatusV1.WRITE_LOCKED, settlement.status());
    LoadOutcome reloaded = new InMemoryStateStore(storage).load();
    assertEquals(LoadStatus.ACTIVE, reloaded.status());
    assertTrue(reloaded.saveAttemptRecoveryRecord().isPresent());
    assertFalse(reloaded.writeAllowed());
  }

  @Test
  void failedNextAttemptRestoresPreviousSafeTombstone() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    SaveRequest initialRequest =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "rollback-seed",
            1L,
            StateStoreTestFixtures.standardParts("rollback-one"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, seed.save(initialRequest).phase());

    LoadOutcome seededLoad = seed.load();
    SaveAttemptRecoveryRecordV1 active = seededLoad.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 tombstone =
        active
            .withEvidence(
                SaveDiskEvidenceV1.candidateComplete(
                    active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()))
            .withDecision(SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    String tombstoneText = SaveAttemptRecoveryRecordCodec.encode(tombstone);
    storage.put(StateStore.SAVE_ATTEMPT_KEY, tombstoneText);
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    SaveRequest nextRequest =
        StateStoreTestFixtures.requestWithNextSaveAttempt(
            tombstone,
            seededLoad.root().get(),
            "rollback-next",
            2L,
            GenerationId.of(2L),
            StateStoreTestFixtures.standardParts("rollback-two"),
            null,
            StateStoreTestFixtures.metadata(43L),
            SaveWriteModeV1.ORDINARY);
    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptPut(true);

    SaveAttemptResult result = new InMemoryStateStore(faults).save(nextRequest);

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, result.phase());
    assertTrue(result.retryAllowed());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    assertEquals(tombstoneText, storage.get(StateStore.SAVE_ATTEMPT_KEY));
    assertTrue(new InMemoryStateStore(storage).load().writeAllowed());
  }

  @Test
  void safeTombstoneAllowsOneMonotonicNextRecordedSave() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest initialRequest =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "next-seed",
            1L,
            StateStoreTestFixtures.standardParts("next-one"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(initialRequest).phase());

    LoadOutcome seededLoad = store.load();
    SaveAttemptRecoveryRecordV1 active = seededLoad.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 tombstone =
        active
            .withEvidence(
                SaveDiskEvidenceV1.candidateComplete(
                    active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()))
            .withDecision(SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    storage.put(StateStore.SAVE_ATTEMPT_KEY, SaveAttemptRecoveryRecordCodec.encode(tombstone));

    SaveRequest nextRequest =
        StateStoreTestFixtures.requestWithNextSaveAttempt(
            tombstone,
            seededLoad.root().get(),
            "next-session",
            2L,
            GenerationId.of(2L),
            StateStoreTestFixtures.standardParts("next-two"),
            null,
            StateStoreTestFixtures.metadata(43L),
            SaveWriteModeV1.ORDINARY);
    SaveAttemptResult result = store.save(nextRequest);
    LoadOutcome loaded = store.load();

    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
    assertEquals("0000000002", loaded.root().get().activeGeneration().get().generationId().value());
    assertEquals(2L, loaded.saveAttemptRecoveryRecord().get().ordinal());
    assertEquals(
        tombstone.recordVersion() + 1, loaded.saveAttemptRecoveryRecord().get().recordVersion());
    assertFalse(loaded.writeAllowed());
  }

  @Test
  void casSettlementTransitionsPersistAndReleaseOnlyAtSafeTombstone() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-cas",
            1L,
            StateStoreTestFixtures.standardParts("settle-cas"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(request).phase());
    LoadOutcome loaded = store.load();
    RootEnvelope root = loaded.root().get();
    String rootBefore = storage.get(StateStore.ROOT_KEY);
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));

    SaveAttemptSettlementResultV1 evidenceResult =
        store.settleSaveAttempt(settlementRequest(root, active, evidence));
    SaveAttemptSettlementResultV1 decisionResult =
        store.settleSaveAttempt(
            settlementRequest(
                root, evidence, evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT)));
    SaveAttemptRecoveryRecordV1 settling = evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT);
    SaveAttemptSettlementResultV1 tombstoneResult =
        store.settleSaveAttempt(settlementRequest(root, settling, settling.markTombstone()));

    assertEquals(SaveAttemptSettlementStatusV1.APPLIED, evidenceResult.status());
    assertFalse(evidenceResult.writesAllowed());
    assertEquals(SaveAttemptSettlementStatusV1.APPLIED, decisionResult.status());
    assertFalse(decisionResult.writesAllowed());
    assertEquals(SaveAttemptSettlementStatusV1.APPLIED, tombstoneResult.status());
    assertTrue(tombstoneResult.writesAllowed());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
    LoadOutcome settledLoad = store.load();
    assertTrue(settledLoad.writeAllowed());
    assertEquals(settling.markTombstone(), settledLoad.saveAttemptRecoveryRecord().get());
  }

  @Test
  void casSettlementReplaysExactResultAndRejectsStalePayload() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-cas-repeat",
            1L,
            StateStoreTestFixtures.standardParts("settle-cas-repeat"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(request).phase());
    LoadOutcome loaded = store.load();
    RootEnvelope root = loaded.root().get();
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));
    SaveAttemptSettlementRequestV1 evidenceRequest = settlementRequest(root, active, evidence);

    SaveAttemptSettlementResultV1 applied = store.settleSaveAttempt(evidenceRequest);
    SaveAttemptSettlementResultV1 replayed = store.settleSaveAttempt(evidenceRequest);
    SaveAttemptRecoveryRecordV1 staleAlternative =
        active.withEvidence(
            SaveDiskEvidenceV1.oldRootComplete(
                active.attemptId(),
                RootCommitId.parse("sha256:" + StateStoreTestFixtures.repeat('1', 64)),
                active.openingBasisId()));
    SaveAttemptSettlementResultV1 conflict =
        store.settleSaveAttempt(settlementRequest(root, active, staleAlternative));

    assertEquals(SaveAttemptSettlementStatusV1.APPLIED, applied.status());
    assertEquals(SaveAttemptSettlementStatusV1.REPLAYED, replayed.status());
    assertEquals(SaveAttemptSettlementStatusV1.CAS_CONFLICT, conflict.status());
    assertEquals(evidence, store.load().saveAttemptRecoveryRecord().get());
  }

  @Test
  void casSettlementWriteFailureRestoresPreviousRecordAndKeepsWritesClosed() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-write-failure",
            1L,
            StateStoreTestFixtures.standardParts("settle-write-failure"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, seed.save(request).phase());
    String sidecarBefore = storage.get(StateStore.SAVE_ATTEMPT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptPut(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    LoadOutcome loaded = store.load();
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));

    SaveAttemptSettlementResultV1 result =
        store.settleSaveAttempt(settlementRequest(loaded.root().get(), active, evidence));

    assertEquals(SaveAttemptSettlementStatusV1.STORAGE_FAILED, result.status());
    assertFalse(result.writesAllowed());
    assertEquals(sidecarBefore, storage.get(StateStore.SAVE_ATTEMPT_KEY));
    assertFalse(store.load().writeAllowed());
  }

  @Test
  void casSettlementUnknownReadbackRestoresPreviousRecord() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-read-failure",
            1L,
            StateStoreTestFixtures.standardParts("settle-read-failure"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, seed.save(request).phase());
    String sidecarBefore = storage.get(StateStore.SAVE_ATTEMPT_KEY);

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptGetAfterPut(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);
    LoadOutcome loaded = store.load();
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));

    SaveAttemptSettlementResultV1 result =
        store.settleSaveAttempt(settlementRequest(loaded.root().get(), active, evidence));

    assertEquals(SaveAttemptSettlementStatusV1.STORAGE_FAILED, result.status());
    assertEquals(sidecarBefore, storage.get(StateStore.SAVE_ATTEMPT_KEY));
    assertFalse(new InMemoryStateStore(storage).load().writeAllowed());
  }

  @Test
  void casSettlementIsSerializedAcrossInstancesSharingOneMap() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-shared-map",
            1L,
            StateStoreTestFixtures.standardParts("settle-shared-map"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, seed.save(request).phase());
    LoadOutcome loaded = seed.load();
    RootEnvelope root = loaded.root().get();
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 candidateEvidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));
    SaveAttemptRecoveryRecordV1 oldRootEvidence =
        active.withEvidence(
            SaveDiskEvidenceV1.orphanCandidate(
                active.attemptId(),
                RootCommitId.parse("sha256:" + StateStoreTestFixtures.repeat('1', 64)),
                active.openingBasisId()));
    InMemoryStateStore first = new InMemoryStateStore(storage);
    InMemoryStateStore second = new InMemoryStateStore(storage);

    SaveAttemptSettlementResultV1 firstResult =
        first.settleSaveAttempt(settlementRequest(root, active, candidateEvidence));
    SaveAttemptSettlementResultV1 secondResult =
        second.settleSaveAttempt(settlementRequest(root, active, oldRootEvidence));

    assertEquals(SaveAttemptSettlementStatusV1.APPLIED, firstResult.status());
    assertEquals(SaveAttemptSettlementStatusV1.CAS_CONFLICT, secondResult.status());
    assertEquals(
        candidateEvidence,
        new InMemoryStateStore(storage).load().saveAttemptRecoveryRecord().get());
  }

  @Test
  void persistentSidecarReadFailureIsStructuredOnFreshAndLatchedInstances() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore seed = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-persistent-read-failure",
            1L,
            StateStoreTestFixtures.standardParts("settle-persistent-read-failure"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, seed.save(request).phase());
    LoadOutcome seededLoad = seed.load();
    RootEnvelope root = seededLoad.root().get();
    SaveAttemptRecoveryRecordV1 active = seededLoad.saveAttemptRecoveryRecord().get();

    StateStoreTestFixtures.FaultMap faults = new StateStoreTestFixtures.FaultMap(storage);
    faults.throwOnSaveAttemptGet(true);
    InMemoryStateStore store = new InMemoryStateStore(faults);

    LoadOutcome blocked = store.load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, blocked.status());
    assertEquals("SXB-SAVE-ATTEMPT-READ", blocked.diagnosticCode().get());

    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));
    SaveAttemptSettlementResultV1 settlement =
        store.settleSaveAttempt(settlementRequest(root, active, evidence));
    assertEquals(SaveAttemptSettlementStatusV1.WRITE_LOCKED, settlement.status());

    LoadOutcome locked = store.load();
    assertEquals(LoadStatus.READ_ONLY_BLOCKED, locked.status());
    assertEquals("SXB-SAVE-LOCKED", locked.diagnosticCode().get());
    assertFalse(locked.saveAttemptRecoveryRecord().isPresent());
    assertFalse(locked.saveAttemptRecoveryText().isPresent());
  }

  @Test
  void safeTombstoneCannotStartAnotherSaveWithoutANextSidecar() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest request =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "settle-next-required",
            1L,
            StateStoreTestFixtures.standardParts("settle-next-required"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(request).phase());

    LoadOutcome loaded = store.load();
    RootEnvelope root = loaded.root().get();
    SaveAttemptRecoveryRecordV1 active = loaded.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 evidence =
        active.withEvidence(
            SaveDiskEvidenceV1.candidateComplete(
                active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()));
    SaveAttemptRecoveryRecordV1 settling = evidence.withDecision(SaveAdjudicationDecisionV1.ADOPT);
    assertEquals(
        SaveAttemptSettlementStatusV1.APPLIED,
        store.settleSaveAttempt(settlementRequest(root, active, evidence)).status());
    assertEquals(
        SaveAttemptSettlementStatusV1.APPLIED,
        store.settleSaveAttempt(settlementRequest(root, evidence, settling)).status());
    assertEquals(
        SaveAttemptSettlementStatusV1.APPLIED,
        store
            .settleSaveAttempt(settlementRequest(root, settling, settling.markTombstone()))
            .status());
    String rootBefore = storage.get(StateStore.ROOT_KEY);

    SaveAttemptResult rejected =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-without-next-sidecar",
                StateStoreTestFixtures.standardParts("without-next"),
                null));

    assertEquals(SaveAttemptPhase.FAILED_BEFORE_ROOT, rejected.phase());
    assertEquals(InMemoryStateStore.SAVE_ATTEMPT_NEXT_REQUIRED, rejected.diagnosticCode().get());
    assertEquals(rootBefore, storage.get(StateStore.ROOT_KEY));
  }

  @Test
  void staleAdoptTombstoneCannotAttachToANewerRoot() {
    Map<String, String> storage = new LinkedHashMap<String, String>();
    InMemoryStateStore store = new InMemoryStateStore(storage);
    SaveRequest firstRequest =
        StateStoreTestFixtures.requestWithInitialSaveAttempt(
            "stale-adopt",
            1L,
            StateStoreTestFixtures.standardParts("stale-adopt-one"),
            null,
            StateStoreTestFixtures.metadata(42L));
    assertEquals(SaveAttemptPhase.CONFIRMED, store.save(firstRequest).phase());
    LoadOutcome firstLoad = store.load();
    SaveAttemptRecoveryRecordV1 active = firstLoad.saveAttemptRecoveryRecord().get();
    SaveAttemptRecoveryRecordV1 tombstone =
        active
            .withEvidence(
                SaveDiskEvidenceV1.candidateComplete(
                    active.attemptId(), active.candidateRootCommitId(), active.openingBasisId()))
            .withDecision(SaveAdjudicationDecisionV1.ADOPT)
            .markTombstone();
    storage.remove(StateStore.SAVE_ATTEMPT_KEY);
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "stale-adopt-next",
                    StateStoreTestFixtures.standardParts("stale-adopt-two"),
                    null))
            .phase());
    storage.put(StateStore.SAVE_ATTEMPT_KEY, SaveAttemptRecoveryRecordCodec.encode(tombstone));

    LoadOutcome loaded = new InMemoryStateStore(storage).load();

    assertEquals(LoadStatus.READ_ONLY_BLOCKED, loaded.status());
    assertEquals(InMemoryStateStore.SAVE_ATTEMPT_ROOT_MISMATCH, loaded.diagnosticCode().get());
    assertFalse(loaded.writeAllowed());
  }

  private static void saveGeneration(InMemoryStateStore store, String marker) {
    SaveAttemptResult result =
        store.save(
            StateStoreTestFixtures.request(
                "attempt-" + marker, StateStoreTestFixtures.standardParts(marker), null));
    assertEquals(SaveAttemptPhase.CONFIRMED, result.phase());
  }

  private static SaveAttemptSettlementRequestV1 settlementRequest(
      RootEnvelope root, SaveAttemptRecoveryRecordV1 current, SaveAttemptRecoveryRecordV1 next) {
    return new SaveAttemptSettlementRequestV1(
        current.attemptId(),
        current.recordVersion(),
        current.recordHash(),
        root.rootCommitId(),
        next);
  }
}
