/*
 * 测试职责：提供 StateStore 确定性域文本和可注入存储故障。
 * 边界：故障钩子仅测试使用；不得成为生产存储或通过异常泄漏半提交状态。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.persistence.CompatibilitySeal;
import org.sectorbourse.contracts.persistence.DiagnosticsSummary;
import org.sectorbourse.contracts.persistence.EconomySampleSeal;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RecoveryRef;
import org.sectorbourse.contracts.persistence.RiskPolicy;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.persistence.TerminalState;
import org.sectorbourse.contracts.save.SaveAttemptBasisV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveAttemptV1;
import org.sectorbourse.contracts.save.SaveCallbackEvidenceV1;

/** Stage 1B 测试共用的确定性夹具与存储故障拦截。 */
public final class StateStoreTestFixtures {
  /** 稳定测试 lineage。 */
  static final String LINEAGE = "lineage-test";

  /** 稳定测试 branch。 */
  static final String BRANCH = "branch-test";

  /** 创建无状态夹具辅助实例。 */
  private StateStoreTestFixtures() {}

  static SaveRequest request(
      String attemptId, Map<GenerationDomain, String> parts, String recoveryText) {
    return new SaveRequest(attemptId, parts, recoveryText, metadata(42L));
  }

  /** 返回一个空的 canonical opening journal，供跨包 runtime 持久化测试使用。 */
  public static String emptyJournalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "opening-basis-stage1b", Collections.emptyList())));
  }

  static SaveRequest requestWithMarket(String attemptId, String marketText) {
    EnumMap<GenerationDomain, String> parts = standardParts("attempt");
    parts.put(GenerationDomain.MARKET, marketText);
    return request(attemptId, parts, null);
  }

  static SaveRequest requestWithInitialSaveAttempt(
      String sessionNonce,
      long ordinal,
      EnumMap<GenerationDomain, String> parts,
      String recoveryText,
      RootMetadata metadata) {
    String attemptId = attemptId(sessionNonce, ordinal);
    GenerationId generationId = GenerationId.of(1L);
    EnumMap<GenerationDomain, PartDescriptor> descriptors =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : parts.entrySet()) {
      descriptors.put(
          entry.getKey(),
          CanonicalPersistenceCodec.describe(generationId, entry.getKey(), entry.getValue()));
    }
    GenerationManifest manifest =
        CanonicalPersistenceCodec.buildManifest(generationId, attemptId, descriptors);
    RecoveryRef recoveryRef = null;
    if (recoveryText != null) {
      recoveryRef =
          RecoveryRef.create(
              CanonicalPersistenceCodec.recoverySchemaVersion(recoveryText),
              CanonicalPersistenceCodec.hashText(recoveryText));
    }
    RootEnvelope draft =
        new RootEnvelope(
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            1L,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            metadata,
            manifest,
            null,
            recoveryRef,
            null);
    RootEnvelope candidateRoot = CanonicalPersistenceCodec.bindRootCommit(draft);
    SaveAttemptV1 attempt =
        new SaveAttemptV1(
            sessionNonce,
            ordinal,
            new SaveAttemptBasisV1(
                metadata.lineageId(),
                metadata.openingBasisId().get(),
                null,
                candidateRoot.rootCommitId()),
            SaveAttemptPhaseV1.FROZEN,
            SaveCallbackEvidenceV1.notReported(),
            null,
            null,
            null);
    SaveAttemptRecoveryRecordV1 record =
        SaveAttemptRecoveryRecordV1.from(
            attempt, generationId, manifest.manifestSha256(), SaveWriteModeV1.ORDINARY);
    return new SaveRequest(
        attemptId,
        parts,
        recoveryText,
        metadata,
        SaveWriteModeV1.ORDINARY,
        SaveAttemptRecoveryRecordCodec.encode(record));
  }

  static SaveRequest requestWithNextSaveAttempt(
      SaveAttemptRecoveryRecordV1 previous,
      RootEnvelope oldRoot,
      String sessionNonce,
      long ordinal,
      GenerationId nextGeneration,
      EnumMap<GenerationDomain, String> parts,
      String recoveryText,
      RootMetadata metadata,
      SaveWriteModeV1 writeMode) {
    String attemptId = attemptId(sessionNonce, ordinal);
    EnumMap<GenerationDomain, PartDescriptor> descriptors =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : parts.entrySet()) {
      descriptors.put(
          entry.getKey(),
          CanonicalPersistenceCodec.describe(nextGeneration, entry.getKey(), entry.getValue()));
    }
    GenerationManifest manifest =
        CanonicalPersistenceCodec.buildManifest(nextGeneration, attemptId, descriptors);
    RecoveryRef recoveryRef = null;
    if (recoveryText != null) {
      recoveryRef =
          RecoveryRef.create(
              CanonicalPersistenceCodec.recoverySchemaVersion(recoveryText),
              CanonicalPersistenceCodec.hashText(recoveryText));
    }
    long sequence =
        writeMode == SaveWriteModeV1.SAVE_AS
            ? oldRoot.rootCommitSequence()
            : oldRoot.rootCommitSequence() + 1L;
    RootEnvelope draft =
        new RootEnvelope(
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            sequence,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            metadata,
            manifest,
            oldRoot.activeGeneration().orElse(null),
            recoveryRef,
            null);
    RootEnvelope candidateRoot = CanonicalPersistenceCodec.bindRootCommit(draft);
    SaveAttemptV1 attempt =
        new SaveAttemptV1(
            sessionNonce,
            ordinal,
            new SaveAttemptBasisV1(
                metadata.lineageId(),
                metadata.openingBasisId().get(),
                oldRoot.rootCommitId(),
                candidateRoot.rootCommitId()),
            SaveAttemptPhaseV1.FROZEN,
            SaveCallbackEvidenceV1.notReported(),
            null,
            null,
            null);
    SaveAttemptRecoveryRecordV1 record =
        previous.beginNextAttempt(attempt, nextGeneration, manifest.manifestSha256(), writeMode);
    return new SaveRequest(
        attemptId,
        parts,
        recoveryText,
        metadata,
        writeMode,
        SaveAttemptRecoveryRecordCodec.encode(record));
  }

  static String attemptId(String sessionNonce, long ordinal) {
    StringBuilder padded = new StringBuilder(20);
    String decimal = Long.toString(ordinal);
    for (int index = decimal.length(); index < 20; index++) {
      padded.append('0');
    }
    padded.append(decimal);
    return "sxb-save-" + sessionNonce + "-" + padded;
  }

  static EnumMap<GenerationDomain, String> standardParts(String marker) {
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    parts.put(GenerationDomain.MARKET, "{\"market\":\"" + marker + "\"}");
    parts.put(GenerationDomain.ACCOUNTS, "{\"accounts\":\"" + marker + "\"}");
    parts.put(GenerationDomain.COMPANIES, "{\"companies\":\"" + marker + "\"}");
    parts.put(GenerationDomain.CORPORATE, "{\"corporate\":\"" + marker + "\"}");
    parts.put(GenerationDomain.HISTORY, "{\"history\":\"" + marker + "\"}");
    parts.put(
        GenerationDomain.JOURNAL,
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList()))));
    return parts;
  }

  static EnumMap<GenerationDomain, String> sizedParts(int charactersPerRequiredDomain) {
    EnumMap<GenerationDomain, String> parts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    String payload = repeat('a', charactersPerRequiredDomain);
    parts.put(GenerationDomain.MARKET, payload);
    parts.put(GenerationDomain.ACCOUNTS, payload);
    parts.put(GenerationDomain.COMPANIES, payload);
    parts.put(GenerationDomain.CORPORATE, payload);
    parts.put(GenerationDomain.HISTORY, payload);
    parts.put(
        GenerationDomain.JOURNAL,
        SectorBourseJournalCodec.encode(
            new SectorBourseJournalSnapshotV1(
                new OpeningBalanceIntentJournalSnapshotV1(
                    "opening-basis-stage1b", Collections.emptyList()))));
    return parts;
  }

  static RootMetadata metadata(long gameDay) {
    return metadata(gameDay, "opening-basis-stage1b");
  }

  static RootMetadata legacyMetadata(long gameDay) {
    Map<String, Integer> extensions = extensions();
    return new RootMetadata(
        "0.0.0-stage1b",
        LINEAGE,
        BRANCH,
        extensions,
        compatibility(),
        new RiskPolicy("risk-v1", 10, false),
        new EconomySampleSeal("eco-1", gameDay, CanonicalPersistenceCodec.hashText("economy")),
        new DiagnosticsSummary(
            1, "diag-1", CanonicalPersistenceCodec.hashText("diagnostics"), gameDay),
        gameDay);
  }

  static RootMetadata metadata(long gameDay, String openingBasisId) {
    return metadata(gameDay, openingBasisId, BRANCH);
  }

  static RootMetadata metadata(long gameDay, String openingBasisId, String branchId) {
    Map<String, Integer> extensions = extensions();
    return new RootMetadata(
        "0.0.0-stage1b",
        LINEAGE,
        branchId,
        openingBasisId,
        extensions,
        compatibility(),
        new RiskPolicy("risk-v1", 10, false),
        new EconomySampleSeal("eco-1", gameDay, CanonicalPersistenceCodec.hashText("economy")),
        new DiagnosticsSummary(
            1, "diag-1", CanonicalPersistenceCodec.hashText("diagnostics"), gameDay),
        gameDay);
  }

  private static Map<String, Integer> extensions() {
    Map<String, Integer> extensions = new TreeMap<String, Integer>();
    extensions.put("compatibility", Integer.valueOf(1));
    extensions.put("diagnostics", Integer.valueOf(1));
    extensions.put("economy_sample", Integer.valueOf(1));
    return extensions;
  }

  private static CompatibilitySeal compatibility() {
    return new CompatibilitySeal(
        1,
        "C1",
        "0.98a-RC8",
        CanonicalPersistenceCodec.hashText("environment"),
        CanonicalPersistenceCodec.hashText("mod-order"),
        CanonicalPersistenceCodec.hashText("settings"));
  }

  static RootEnvelope terminalRoot(RootEnvelope activeRoot) {
    return terminalRoot(activeRoot, null);
  }

  static RootEnvelope terminalRoot(RootEnvelope activeRoot, RecoveryRef recoveryRef) {
    TerminalState terminal =
        new TerminalState(
            TerminalState.State.DECOMMISSIONED, "uninstall-1", activeRoot.rootCommitId());
    RootEnvelope draft =
        new RootEnvelope(
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            activeRoot.rootCommitSequence() + 1L,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            activeRoot.metadata(),
            null,
            null,
            recoveryRef,
            terminal);
    return CanonicalPersistenceCodec.bindRootCommit(draft);
  }

  static String repeat(char character, int count) {
    char[] characters = new char[count];
    java.util.Arrays.fill(characters, character);
    return new String(characters);
  }

  static void removeGenerationKeys(Map<String, String> storage) {
    List<String> keys = new ArrayList<String>(storage.keySet());
    for (String key : keys) {
      if (key.startsWith("sector_bourse.gen.")) {
        storage.remove(key);
      }
    }
  }

  /** 仅测试使用的 map 包装器，可在不引入生产故障钩子时注入确定性 put/read 失败。 */
  static final class FaultMap extends AbstractMap<String, String> {
    /** 底层存储 map。 */
    private final Map<String, String> delegate;

    /** 按顺序记录尝试写入的 key。 */
    private final List<String> putKeys = new ArrayList<String>();

    /** recovery 写入是否在修改前抛异常。 */
    private boolean throwOnRecoveryPut;

    /** save-attempt sidecar 写入是否在修改前抛异常。 */
    private boolean throwOnSaveAttemptPut;

    /** root 写入后读取 save-attempt sidecar 是否抛异常。 */
    private boolean throwOnSaveAttemptGetAfterRootPut;

    /** sidecar 写入后第一次读取 sidecar 是否应抛异常。 */
    private boolean throwOnSaveAttemptGetAfterPut;

    /** 每次读取 save-attempt sidecar 是否都应抛异常。 */
    private boolean throwOnSaveAttemptGet;

    /** 下一次 root 前 recovery 写入是否先修改再抛异常。 */
    private boolean throwAfterRecoveryPut;

    /** root 写入是否被忽略。 */
    private boolean ignoreRootPut;

    /** root 写入是否先修改再抛异常。 */
    private boolean throwAfterRootPut;

    /** 两次验证读是否在 candidate 与旧 root 间交替。 */
    private boolean alternateRootReadback;

    /** root 尝试后的 recovery 恢复是否失败。 */
    private boolean throwOnRecoveryRollback;

    /** candidate recovery 写入后 root 读取是否抛异常。 */
    private boolean throwOnRootGetAfterRecoveryWrite;

    /** 本次 attempt 是否已写入 candidate recovery 值。 */
    private boolean candidateRecoveryWritten;

    /** 是否已通过本 map 写入 save-attempt sidecar 值。 */
    private boolean saveAttemptWriteObserved;

    /** root 写入开始时捕获的旧 root。 */
    private String oldRootBeforeWrite;

    /** 交替协议已提供的 root 读取次数。 */
    private int alternateReadsRemaining;

    /** root 写入尝试次数。 */
    private int rootPutAttempts;

    FaultMap(Map<String, String> delegate) {
      this.delegate = delegate;
    }

    void throwOnRecoveryPut(boolean enabled) {
      throwOnRecoveryPut = enabled;
    }

    void throwOnSaveAttemptPut(boolean enabled) {
      throwOnSaveAttemptPut = enabled;
    }

    void throwOnSaveAttemptGetAfterRootPut(boolean enabled) {
      throwOnSaveAttemptGetAfterRootPut = enabled;
    }

    void throwOnSaveAttemptGetAfterPut(boolean enabled) {
      throwOnSaveAttemptGetAfterPut = enabled;
    }

    void throwOnSaveAttemptGet(boolean enabled) {
      throwOnSaveAttemptGet = enabled;
    }

    void throwAfterRecoveryPut(boolean enabled) {
      throwAfterRecoveryPut = enabled;
    }

    void ignoreRootPut(boolean enabled) {
      ignoreRootPut = enabled;
    }

    void throwAfterRootPut(boolean enabled) {
      throwAfterRootPut = enabled;
    }

    void alternateRootReadback(boolean enabled) {
      alternateRootReadback = enabled;
    }

    void throwOnRecoveryRollback(boolean enabled) {
      throwOnRecoveryRollback = enabled;
    }

    void throwOnRootGetAfterRecoveryWrite(boolean enabled) {
      throwOnRootGetAfterRecoveryWrite = enabled;
    }

    List<String> putKeys() {
      return Collections.unmodifiableList(new ArrayList<String>(putKeys));
    }

    int rootPutAttempts() {
      return rootPutAttempts;
    }

    void clearPutLog() {
      putKeys.clear();
    }

    @Override
    public String put(String key, String value) {
      putKeys.add(key);
      if (StateStore.ROOT_KEY.equals(key)) {
        rootPutAttempts++;
        oldRootBeforeWrite = delegate.get(StateStore.ROOT_KEY);
        if (alternateRootReadback) {
          alternateReadsRemaining = 2;
        }
        if (ignoreRootPut) {
          return oldRootBeforeWrite;
        }
        String previous = delegate.put(key, value);
        if (throwAfterRootPut) {
          throwAfterRootPut = false;
          throw new IllegalStateException("injected failure after root write");
        }
        return previous;
      }
      if (StateStore.RECOVERY_KEY.equals(key) && throwOnRecoveryPut) {
        throw new IllegalStateException("injected failure before root write");
      }
      if (StateStore.SAVE_ATTEMPT_KEY.equals(key) && throwOnSaveAttemptPut) {
        throwOnSaveAttemptPut = false;
        throw new IllegalStateException("injected sidecar failure before root write");
      }
      if (StateStore.RECOVERY_KEY.equals(key) && throwOnRecoveryRollback && rootPutAttempts > 0) {
        throw new IllegalStateException("injected recovery rollback failure");
      }
      String previous = delegate.put(key, value);
      if (StateStore.SAVE_ATTEMPT_KEY.equals(key)) {
        saveAttemptWriteObserved = true;
      }
      if (StateStore.RECOVERY_KEY.equals(key)) {
        candidateRecoveryWritten = true;
        if (throwAfterRecoveryPut && rootPutAttempts == 0) {
          throwAfterRecoveryPut = false;
          throw new IllegalStateException("injected failure after recovery write");
        }
      }
      return previous;
    }

    @Override
    public String get(Object key) {
      if (StateStore.SAVE_ATTEMPT_KEY.equals(key) && throwOnSaveAttemptGet) {
        throw new IllegalStateException("injected persistent sidecar read failure");
      }
      if (StateStore.SAVE_ATTEMPT_KEY.equals(key)
          && throwOnSaveAttemptGetAfterPut
          && saveAttemptWriteObserved) {
        throwOnSaveAttemptGetAfterPut = false;
        throw new IllegalStateException("injected sidecar settlement readback failure");
      }
      if (StateStore.SAVE_ATTEMPT_KEY.equals(key)
          && throwOnSaveAttemptGetAfterRootPut
          && rootPutAttempts > 0) {
        throw new IllegalStateException("injected sidecar readback failure");
      }
      if (StateStore.ROOT_KEY.equals(key)
          && throwOnRootGetAfterRecoveryWrite
          && candidateRecoveryWritten) {
        throw new IllegalStateException("injected failure during root readback");
      }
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
    public Set<Entry<String, String>> entrySet() {
      return delegate.entrySet();
    }
  }
}
