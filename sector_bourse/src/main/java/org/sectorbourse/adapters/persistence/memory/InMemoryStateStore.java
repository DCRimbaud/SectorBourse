/*
 * 文件职责：在调用方可丢弃的 Map<String,String> 上实现确定性六域 StateStore。
 * 关键契约：域 key 先写、recovery 随后、root 最后；root 必须双读稳定并完成完整闭包校验。
 * 并发语义：全部读写以 map 实例为 monitor；失败回滚或不确定回读会锁存写门禁。
 * 失败边界：保存、sidecar 结算和恢复均不得发布半状态；进程崩溃原子性不在本适配器证明范围。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.GenerationManifest;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.PartDescriptor;
import org.sectorbourse.contracts.persistence.RecoveryRef;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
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
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptBasisV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.RecordState;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.StorageProgress;
import org.sectorbourse.contracts.save.SaveAttemptV1;
import org.sectorbourse.contracts.save.SaveCallbackEvidenceV1;

/**
 * 仅用于可丢弃离线夹具的确定性内存 StateStore 适配器。
 *
 * <p>注入 map 是唯一存储源。先写域 key，再写可选恢复证据，最后写 root。Root 确认要求两次相等 读取，并校验 canonical commit、manifest、精确源
 * String 和恢复证据。适配器不访问文件系统、 Starsector、UI、modules、bootstrap、反射或线程。
 *
 * <p>每个修改操作和加载都在注入 map 实例自身串行化；多个适配器绑定同一 map 对象时共享一个 compare-and-set monitor，包括 save-attempt 结算。
 */
public final class InMemoryStateStore implements SaveAttemptStateStore {
  /** active、candidate 与 recovery 合并后的最大 Java 字符预算。 */
  public static final long MAX_TOTAL_JAVA_CHARS =
      org.sectorbourse.contracts.persistence.PersistenceBudgetStatusV1.DEFAULT_MAX_TOTAL_JAVA_CHARS;

  /** journal/root manifest 缺失或不匹配时的稳定诊断码。 */
  public static final String SAVE_SCHEMA_MISMATCH = "SXB-SAVE-003";

  /** 尚无持久化 opening basis 时尝试写入的稳定诊断码。 */
  public static final String SAVE_OPENING_BASIS_REQUIRED = "SXB-SAVE-OPENING-BASIS-REQUIRED";

  /** save-attempt recovery sidecar 格式错误或不兼容时的稳定诊断码。 */
  public static final String SAVE_ATTEMPT_SCHEMA = "SXB-SAVE-ATTEMPT-SCHEMA";

  /** sidecar 合法但未描述已存 root 时的稳定诊断码。 */
  public static final String SAVE_ATTEMPT_ROOT_MISMATCH = "SXB-SAVE-ATTEMPT-ROOT";

  /** 新存档遗漏必需 next-attempt sidecar 时的稳定诊断码。 */
  public static final String SAVE_ATTEMPT_NEXT_REQUIRED = "SXB-SAVE-ATTEMPT-NEXT-REQUIRED";

  /** 注入的离线存储 map。 */
  private final Map<String, String> storage;

  /** root 回读不稳定后阻止再次写入的锁存栅栏。 */
  private boolean writeLocked;

  /** 栅栏保持激活时保留的 attempt id。 */
  private String lockedAttemptId;

  /** 栅栏保持激活时保留的 old-root 证据。 */
  private RootCommitId lockedOldRootCommitId;

  /** 栅栏保持激活时保留的 candidate-root 证据。 */
  private RootCommitId lockedCandidateRootCommitId;

  /** 栅栏保持激活时保留的 observed-root 证据。 */
  private RootCommitId lockedObservedRootCommitId;

  /** 栅栏保持激活时保留的诊断码。 */
  private String lockedDiagnosticCode;

  /**
   * 基于调用方提供的可丢弃存储创建适配器。
   *
   * <p>提供的 map 对象同时作为跨实例同步 monitor。
   *
   * @param storage 离线测试或模拟提供的可变 map
   * @throws NullPointerException storage 为 {@code null} 时抛出
   */
  public InMemoryStateStore(Map<String, String> storage) {
    this.storage = Objects.requireNonNull(storage, "storage");
  }

  /**
   * 选择并校验状态，但不修复或修改 map。
   *
   * @return 不可变加载结果
   */
  @Override
  public LoadOutcome load() {
    synchronized (storage) {
      return loadLocked();
    }
  }

  private LoadOutcome loadLocked() {
    if (writeLocked) {
      SaveAttemptSidecarRead saveAttempt = readSaveAttemptSidecar();
      String recoveryText = safeStorageGet(StateStore.RECOVERY_KEY);
      return new LoadOutcome(
          LoadStatus.READ_ONLY_BLOCKED,
          null,
          null,
          Collections.<GenerationDomain, String>emptyMap(),
          recoveryText,
          "SXB-SAVE-LOCKED",
          saveAttempt.record,
          saveAttempt.text);
    }
    return loadInternal();
  }

  /**
   * 执行一次 root-last 保存尝试。
   *
   * <p>不自动重试。回读未知或混合后，本实例保持写锁，直到新实例从同一 map 模拟重新加载。
   *
   * @param request 不可变保存请求
   * @return 不可变最终 attempt 结果
   * @throws NullPointerException request 为 {@code null} 时抛出
   */
  @Override
  public SaveAttemptResult save(SaveRequest request) {
    synchronized (storage) {
      return saveLocked(request, null);
    }
  }

  /** {@inheritDoc} */
  @Override
  public SaveAttemptResult saveWithAttempt(SaveRequest request, String sessionNonce, long ordinal) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(sessionNonce, "sessionNonce");
    if (request.saveAttemptRecoveryText().isPresent()) {
      throw new IllegalArgumentException(
          "saveWithAttempt requires a request without a save-attempt sidecar");
    }
    String attemptId = SaveAttemptV1.attemptId(sessionNonce, ordinal);
    SaveRequest generatedRequest =
        new SaveRequest(
            attemptId,
            request.partTexts(),
            request.recoveryText().orElse(null),
            request.metadata(),
            request.writeMode(),
            null);
    synchronized (storage) {
      return saveLocked(generatedRequest, new SaveAttemptIntent(sessionNonce, ordinal));
    }
  }

  /** {@inheritDoc} */
  @Override
  public SaveAttemptControlStateV1 loadControlState() {
    synchronized (storage) {
      if (hasUnknownSectorBourseKey()) {
        throw new IllegalStateException("save control state contains an unknown SXB key");
      }
      String rootText;
      String recoveryText;
      try {
        rootText = storage.get(StateStore.ROOT_KEY);
        recoveryText = storage.get(StateStore.RECOVERY_KEY);
      } catch (RuntimeException failure) {
        throw new IllegalStateException("save control state root read failed", failure);
      }
      if (rootText == null) {
        throw new IllegalStateException("save control state root is missing");
      }
      RootEnvelope root = CanonicalPersistenceCodec.decodeRoot(rootText);
      RecoveryValidation recovery = validateRecovery(root, recoveryText);
      if (!recovery.valid) {
        throw new IllegalStateException(
            "save control recovery evidence is invalid: " + recovery.diagnosticCode);
      }
      SaveAttemptSidecarRead sidecar = readSaveAttemptSidecar();
      if (sidecar.readFailed || sidecar.record == null) {
        throw new IllegalStateException("save control attempt record is unavailable");
      }
      String mismatch = validateSaveAttemptAgainstRoot(sidecar.record, root);
      if (mismatch != null) {
        throw new IllegalStateException("save control attempt differs from root: " + mismatch);
      }
      return new SaveAttemptControlStateV1(root, sidecar.record);
    }
  }

  private SaveAttemptResult saveLocked(SaveRequest request, SaveAttemptIntent attemptIntent) {
    Objects.requireNonNull(request, "request");
    if (writeLocked) {
      return lockedResultCopy();
    }

    if (hasUnknownSectorBourseKey()) {
      return failedBeforeRoot(request.saveAttemptId(), null, null, false, "SXB-SAVE-SCHEMA");
    }

    LoadOutcome current = loadInternal();
    if (!current.writeAllowed()) {
      return new SaveAttemptResult(
          request.saveAttemptId(),
          SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY,
          current.root().map(RootEnvelope::rootCommitId).orElse(null),
          null,
          null,
          true,
          false,
          current.diagnosticCode().orElse("SXB-SAVE-READ-ONLY"));
    }
    if (current.saveAttemptRecoveryRecord().isPresent()
        && !request.saveAttemptRecoveryText().isPresent()
        && attemptIntent == null) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          current.root().map(RootEnvelope::rootCommitId).orElse(null),
          null,
          false,
          SAVE_ATTEMPT_NEXT_REQUIRED);
    }
    if (!request.metadata().openingBasisId().isPresent()) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          current.root().map(RootEnvelope::rootCommitId).orElse(null),
          null,
          false,
          SAVE_OPENING_BASIS_REQUIRED);
    }

    RootEnvelope oldRoot = current.root().orElse(null);
    if (oldRoot == null && request.writeMode() == SaveWriteModeV1.SAVE_AS) {
      return failedBeforeRoot(
          request.saveAttemptId(), null, null, false, "SXB-SAVE-SAVE-AS-WITHOUT-SOURCE");
    }
    if (oldRoot != null && !sameLineage(oldRoot, request)) {
      return failedBeforeRoot(
          request.saveAttemptId(), oldRoot.rootCommitId(), null, false, "SXB-SAVE-LINEAGE");
    }
    if (oldRoot != null && !sameOpeningBasis(oldRoot, request)) {
      return failedBeforeRoot(
          request.saveAttemptId(), oldRoot.rootCommitId(), null, false, "SXB-SAVE-OPENING-BASIS");
    }
    if (oldRoot != null) {
      boolean branchChanged = !oldRoot.metadata().branchId().equals(request.metadata().branchId());
      if (request.writeMode() == SaveWriteModeV1.ORDINARY && branchChanged) {
        return failedBeforeRoot(
            request.saveAttemptId(), oldRoot.rootCommitId(), null, false, "SXB-SAVE-BRANCH");
      }
      if (request.writeMode() == SaveWriteModeV1.SAVE_AS && !branchChanged) {
        return failedBeforeRoot(
            request.saveAttemptId(),
            oldRoot.rootCommitId(),
            null,
            false,
            "SXB-SAVE-BRANCH-UNCHANGED");
      }
    }

    String requestedSaveAttemptText = request.saveAttemptRecoveryText().orElse(null);
    String rootIntentSaveAttemptText = null;
    SaveAttemptRecoveryRecordV1 requestedSaveAttempt = null;
    SaveAttemptRecoveryRecordV1 rootIntentSaveAttempt = null;
    if (requestedSaveAttemptText != null) {
      try {
        requestedSaveAttempt = SaveAttemptRecoveryRecordCodec.decode(requestedSaveAttemptText);
        validateRequestedSaveAttemptLifecycle(
            current.saveAttemptRecoveryRecord().orElse(null), requestedSaveAttempt);
      } catch (RuntimeException exception) {
        return failedBeforeRoot(
            request.saveAttemptId(),
            oldRoot == null ? null : oldRoot.rootCommitId(),
            null,
            false,
            SAVE_ATTEMPT_SCHEMA);
      }
    }

    StorageStateSnapshot oldState;
    try {
      oldState = captureStorageState();
      verifySnapshotMatchesLoadedState(current, oldRoot, oldState);
    } catch (RuntimeException exception) {
      return lock(
          request.saveAttemptId(),
          oldRoot == null ? null : oldRoot.rootCommitId(),
          null,
          oldRoot == null ? null : oldRoot.rootCommitId(),
          "SXB-SAVE-STATE-SNAPSHOT");
    }

    GenerationId candidateId;
    try {
      candidateId = nextGenerationId(oldRoot);
    } catch (IllegalArgumentException exception) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          oldRoot == null ? null : oldRoot.rootCommitId(),
          null,
          false,
          "SXB-SAVE-GENERATION");
    }

    EnumMap<GenerationDomain, PartDescriptor> descriptors =
        new EnumMap<GenerationDomain, PartDescriptor>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : request.partTexts().entrySet()) {
      descriptors.put(entry.getKey(), describeOrReuse(current, candidateId, entry));
    }
    GenerationManifest candidateManifest =
        CanonicalPersistenceCodec.buildManifest(candidateId, request.saveAttemptId(), descriptors);

    RecoveryRef recoveryRef = null;
    String recoveryText = request.recoveryText().orElse(null);
    if (recoveryText != null) {
      try {
        int schemaVersion = CanonicalPersistenceCodec.recoverySchemaVersion(recoveryText);
        recoveryRef =
            RecoveryRef.create(schemaVersion, CanonicalPersistenceCodec.hashText(recoveryText));
      } catch (RuntimeException exception) {
        return failedBeforeRoot(
            request.saveAttemptId(),
            oldRoot == null ? null : oldRoot.rootCommitId(),
            null,
            false,
            SAVE_SCHEMA_MISMATCH);
      }
    }

    long nextSequence;
    if (oldRoot == null) {
      nextSequence = 1L;
    } else if (request.writeMode() == SaveWriteModeV1.SAVE_AS) {
      nextSequence = oldRoot.rootCommitSequence();
    } else {
      if (oldRoot.rootCommitSequence() == Long.MAX_VALUE) {
        return failedBeforeRoot(
            request.saveAttemptId(), oldRoot.rootCommitId(), null, false, "SXB-SAVE-SEQUENCE");
      }
      nextSequence = oldRoot.rootCommitSequence() + 1L;
    }

    RootEnvelope draft =
        new RootEnvelope(
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            RootEnvelope.ROOT_SCHEMA_VERSION,
            RootEnvelope.STATE_SCHEMA_VERSION,
            nextSequence,
            RootCommitId.parse(CanonicalPersistenceCodec.ZERO_SHA256),
            request.metadata(),
            candidateManifest,
            oldRoot == null || oldRoot.rootSchemaVersion() < RootEnvelope.ROOT_SCHEMA_VERSION
                ? null
                : oldRoot.activeGeneration().orElse(null),
            recoveryRef,
            null);
    RootEnvelope candidateRoot = CanonicalPersistenceCodec.bindRootCommit(draft);

    if (attemptIntent != null) {
      try {
        SaveAttemptBasisV1 basis =
            new SaveAttemptBasisV1(
                request.metadata().lineageId(),
                request.metadata().openingBasisId().get(),
                oldRoot == null ? null : oldRoot.rootCommitId(),
                candidateRoot.rootCommitId());
        SaveAttemptV1 attemptSnapshot =
            new SaveAttemptV1(
                attemptIntent.sessionNonce,
                attemptIntent.ordinal,
                basis,
                SaveAttemptPhaseV1.FROZEN,
                SaveCallbackEvidenceV1.notReported(),
                null,
                null,
                null);
        if (!request.saveAttemptId().equals(attemptSnapshot.attemptId())) {
          throw new IllegalArgumentException("generated attempt identity mismatch");
        }
        SaveAttemptRecoveryRecordV1 previous = current.saveAttemptRecoveryRecord().orElse(null);
        requestedSaveAttempt =
            previous == null
                ? SaveAttemptRecoveryRecordV1.from(
                    attemptSnapshot,
                    candidateId,
                    candidateManifest.manifestSha256(),
                    request.writeMode())
                : previous.beginNextAttempt(
                    attemptSnapshot,
                    candidateId,
                    candidateManifest.manifestSha256(),
                    request.writeMode());
        requestedSaveAttemptText = SaveAttemptRecoveryRecordCodec.encode(requestedSaveAttempt);
        rootIntentSaveAttempt = saveAttemptWithRootWriteIntentProgress(requestedSaveAttempt);
        rootIntentSaveAttemptText = SaveAttemptRecoveryRecordCodec.encode(rootIntentSaveAttempt);
      } catch (RuntimeException exception) {
        return failedBeforeRoot(
            request.saveAttemptId(),
            oldRoot == null ? null : oldRoot.rootCommitId(),
            candidateRoot.rootCommitId(),
            false,
            SAVE_ATTEMPT_SCHEMA);
      }
    }

    if (requestedSaveAttempt != null) {
      try {
        validateRequestedCandidateSidecar(
            requestedSaveAttempt, oldRoot, candidateId, candidateManifest, candidateRoot, request);
      } catch (RuntimeException exception) {
        return failedBeforeRoot(
            request.saveAttemptId(),
            oldRoot == null ? null : oldRoot.rootCommitId(),
            candidateRoot.rootCommitId(),
            false,
            SAVE_ATTEMPT_SCHEMA);
      }
    }

    long candidateAndOldChars =
        candidateJavaChars(
            request,
            candidateRoot,
            current.selectedPartTexts(),
            oldState,
            rootIntentSaveAttemptText != null
                ? rootIntentSaveAttemptText
                : request.saveAttemptRecoveryText().orElse(null));
    if (candidateAndOldChars > MAX_TOTAL_JAVA_CHARS) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          oldRoot == null ? null : oldRoot.rootCommitId(),
          candidateRoot.rootCommitId(),
          true,
          "SXB-SAVE-CAPACITY");
    }
    String journalFailure = validateJournalSemantics(candidateRoot, request.partTexts());
    if (journalFailure != null) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          oldRoot == null ? null : oldRoot.rootCommitId(),
          candidateRoot.rootCommitId(),
          false,
          journalFailure);
    }
    if (!storageMatchesSnapshot(oldState)) {
      return failedBeforeRoot(
          request.saveAttemptId(),
          oldRoot == null ? null : oldRoot.rootCommitId(),
          candidateRoot.rootCommitId(),
          false,
          "SXB-SAVE-STATE-SNAPSHOT");
    }

    if (requestedSaveAttemptText != null) {
      try {
        storage.put(StateStore.SAVE_ATTEMPT_KEY, requestedSaveAttemptText);
      } catch (RuntimeException exception) {
        return recoverOldStateAfterException(
            request.saveAttemptId(),
            oldRoot,
            oldState,
            candidateRoot.rootCommitId(),
            false,
            "SXB-SAVE-STAGE-ATTEMPT");
      }
    }

    for (GenerationDomain domain : GenerationDomain.values()) {
      String text = request.partTexts().get(domain);
      if (text == null) {
        continue;
      }
      String key = domain.key(candidateId);
      try {
        storage.put(key, text);
      } catch (RuntimeException exception) {
        return recoverOldStateAfterException(
            request.saveAttemptId(),
            oldRoot,
            oldState,
            candidateRoot.rootCommitId(),
            false,
            "SXB-SAVE-STAGE-DOMAIN");
      }
    }

    if (recoveryText != null) {
      try {
        storage.put(StateStore.RECOVERY_KEY, recoveryText);
      } catch (RuntimeException exception) {
        return recoverOldStateAfterException(
            request.saveAttemptId(),
            oldRoot,
            oldState,
            candidateRoot.rootCommitId(),
            false,
            "SXB-SAVE-STAGE-RECOVERY");
      }
    }

    if (rootIntentSaveAttemptText != null
        && !replaceGeneratedSaveAttemptProgress(rootIntentSaveAttempt)) {
      return recoverOldStateAfterException(
          request.saveAttemptId(),
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          false,
          "SXB-SAVE-ATTEMPT-PROGRESS");
    }

    String candidateRootText;
    try {
      candidateRootText = CanonicalPersistenceCodec.encodeRoot(candidateRoot);
    } catch (RuntimeException exception) {
      return recoverOldStateAfterException(
          request.saveAttemptId(),
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          false,
          "SXB-SAVE-ROOT-ENCODE");
    }
    boolean rootWriteThrew = false;
    boolean rootWriteAttempted = true;
    try {
      storage.put(StateStore.ROOT_KEY, candidateRootText);
    } catch (RuntimeException exception) {
      rootWriteThrew = true;
    }
    if (rootWriteThrew) {
      return recoverOldStateAfterException(
          request.saveAttemptId(),
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          rootWriteAttempted,
          "SXB-SAVE-ROOT-WRITE");
    }
    return verifyRootAfterWrite(
        request.saveAttemptId(),
        oldRoot,
        oldState,
        candidateRoot,
        rootWriteAttempted,
        requestedSaveAttemptText,
        rootIntentSaveAttemptText);
  }

  @Override
  public SaveAttemptSettlementResultV1 settleSaveAttempt(SaveAttemptSettlementRequestV1 request) {
    synchronized (storage) {
      return settleSaveAttemptLocked(request);
    }
  }

  private SaveAttemptSettlementResultV1 settleSaveAttemptLocked(
      SaveAttemptSettlementRequestV1 request) {
    Objects.requireNonNull(request, "request");
    if (writeLocked) {
      SaveAttemptSidecarRead saveAttempt = readSaveAttemptSidecar();
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.WRITE_LOCKED, saveAttempt.record, "SXB-SAVE-LOCKED", false);
    }
    SaveAttemptSidecarRead sidecarRead = readSaveAttemptSidecar();
    if (sidecarRead.readFailed) {
      return latchSettlementReadFailure(request, "SXB-SAVE-ATTEMPT-READ");
    }
    if (!sidecarRead.present) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.NO_RECORD, null, "SXB-SAVE-ATTEMPT-MISSING", false);
    }
    if (sidecarRead.record == null) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED, null, SAVE_ATTEMPT_SCHEMA, false);
    }
    String currentText = sidecarRead.text;
    SaveAttemptRecoveryRecordV1 current = sidecarRead.record;
    if (!current.attemptId().equals(request.attemptId())) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.CAS_CONFLICT, current, "SXB-SAVE-ATTEMPT-IDENTITY", false);
    }

    LoadOutcome loaded = loadInternal();
    if (loaded.status() != LoadStatus.ACTIVE || !loaded.root().isPresent()) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED,
          current,
          loaded.diagnosticCode().orElse("SXB-SAVE-ATTEMPT-CONTEXT"),
          false);
    }
    if (!loaded.root().get().rootCommitId().equals(request.expectedRootCommitId())) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.CAS_CONFLICT, current, SAVE_ATTEMPT_ROOT_MISMATCH, false);
    }
    SaveAttemptRecoveryRecordV1 next = request.nextRecord();
    if (current.equals(next)) {
      return settlementResult(SaveAttemptSettlementStatusV1.REPLAYED, current);
    }
    if (current.recordVersion() != request.expectedRecordVersion()
        || !current.recordHash().equals(request.expectedRecordHash())) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.CAS_CONFLICT, current, "SXB-SAVE-ATTEMPT-CAS", false);
    }
    SaveAttemptRecoveryRecordV1 expected;
    try {
      expected = advanceSaveAttemptRecord(current, next);
    } catch (RuntimeException exception) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED,
          current,
          "SXB-SAVE-ATTEMPT-TRANSITION",
          false);
    }
    if (!expected.equals(next)) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED,
          current,
          "SXB-SAVE-ATTEMPT-TRANSITION",
          false);
    }
    String rootFailure = validateSaveAttemptAgainstRoot(next, loaded.root().get());
    if (rootFailure != null) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED, current, rootFailure, false);
    }
    String nextText;
    try {
      nextText = SaveAttemptRecoveryRecordCodec.encode(next);
      if (settlementJavaChars(loaded, nextText) > MAX_TOTAL_JAVA_CHARS) {
        return new SaveAttemptSettlementResultV1(
            SaveAttemptSettlementStatusV1.VALIDATION_REJECTED, current, "SXB-SAVE-CAPACITY", false);
      }
    } catch (RuntimeException exception) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.VALIDATION_REJECTED, current, SAVE_ATTEMPT_SCHEMA, false);
    }

    try {
      storage.put(StateStore.SAVE_ATTEMPT_KEY, nextText);
    } catch (RuntimeException exception) {
      return restoreSaveAttemptAfterSettlementFailure(currentText, current);
    }
    StableRead readback = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
    if (!readback.stable || readback.threw || !nextText.equals(readback.text)) {
      return restoreSaveAttemptAfterSettlementFailure(currentText, current);
    }
    return settlementResult(SaveAttemptSettlementStatusV1.APPLIED, next);
  }

  private LoadOutcome loadInternal() {
    if (hasUnknownSectorBourseKey()) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED,
          null,
          safeStorageGet(StateStore.RECOVERY_KEY),
          null,
          safeStorageGet(StateStore.SAVE_ATTEMPT_KEY),
          "SXB-SAVE-SCHEMA");
    }
    String rootText;
    String recoveryText;
    try {
      rootText = storage.get(StateStore.ROOT_KEY);
      recoveryText = storage.get(StateStore.RECOVERY_KEY);
    } catch (RuntimeException exception) {
      return loadFailure(LoadStatus.READ_ONLY_BLOCKED, null, null, null, null, "SXB-SAVE-READ");
    }
    SaveAttemptSidecarRead saveAttempt = readSaveAttemptSidecar();
    if (saveAttempt.readFailed) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED, null, recoveryText, null, null, "SXB-SAVE-ATTEMPT-READ");
    }
    String saveAttemptText = saveAttempt.text;
    SaveAttemptRecoveryRecordV1 saveAttemptRecord = saveAttempt.record;
    if (saveAttempt.present && saveAttemptText == null) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED, null, recoveryText, null, null, SAVE_ATTEMPT_SCHEMA);
    }
    if (saveAttemptText != null && saveAttemptRecord == null) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED,
          null,
          recoveryText,
          null,
          saveAttemptText,
          SAVE_ATTEMPT_SCHEMA);
    }
    if (rootText == null) {
      if (storage.containsKey(StateStore.LEGACY_STATE_KEY)) {
        return loadFailure(
            LoadStatus.MIGRATION_REQUIRED_READ_ONLY,
            null,
            recoveryText,
            saveAttemptRecord,
            saveAttemptText,
            "SXB-MIGRATION-REQUIRED");
      }
      if (hasSectorBourseEvidence()) {
        return loadFailure(
            LoadStatus.ORPHAN_READ_ONLY,
            null,
            recoveryText,
            saveAttemptRecord,
            saveAttemptText,
            "SXB-SAVE-ORPHAN");
      }
      return loadFailure(
          LoadStatus.NEW, null, recoveryText, saveAttemptRecord, saveAttemptText, null);
    }

    RootEnvelope root;
    try {
      root = CanonicalPersistenceCodec.decodeRoot(rootText);
    } catch (RuntimeException exception) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED,
          null,
          recoveryText,
          saveAttemptRecord,
          saveAttemptText,
          SAVE_SCHEMA_MISMATCH);
    }

    RecoveryValidation recovery = validateRecovery(root, recoveryText);
    if (!recovery.valid) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED,
          root,
          recoveryText,
          saveAttemptRecord,
          saveAttemptText,
          recovery.diagnosticCode);
    }
    String saveAttemptFailure = validateSaveAttemptAgainstRoot(saveAttemptRecord, root);
    if (saveAttemptFailure != null) {
      return loadFailure(
          LoadStatus.READ_ONLY_BLOCKED,
          root,
          recoveryText,
          saveAttemptRecord,
          saveAttemptText,
          saveAttemptFailure);
    }

    if (root.terminal().isPresent()) {
      if (storage.containsKey(StateStore.LEGACY_STATE_KEY) || hasRetainedGeneration()) {
        return loadFailure(
            LoadStatus.REVIVAL_BLOCKED,
            root,
            recoveryText,
            saveAttemptRecord,
            saveAttemptText,
            "SXB-SAVE-REVIVAL-BLOCKED");
      }
      return loadFailure(
          LoadStatus.DECOMMISSIONED, root, recoveryText, saveAttemptRecord, saveAttemptText, null);
    }

    GenerationValidation active = validateGeneration(root.activeGeneration().orElse(null), storage);
    if (active.valid) {
      String journalFailure = validateJournalSemantics(root, active.texts);
      if (journalFailure != null) {
        return loadFailure(
            LoadStatus.READ_ONLY_BLOCKED,
            root,
            recoveryText,
            saveAttemptRecord,
            saveAttemptText,
            journalFailure);
      }
      return selected(
          LoadStatus.ACTIVE,
          root,
          root.activeGeneration().orElse(null),
          active.texts,
          recoveryText,
          saveAttemptRecord,
          saveAttemptText,
          null);
    }

    String activeDiagnostic = active.diagnosticCode(SAVE_SCHEMA_MISMATCH);
    GenerationManifest previous = root.previousGeneration().orElse(null);
    GenerationValidation previousValidation = validateGeneration(previous, storage);
    if (previousValidation.valid) {
      String journalFailure = validateJournalSemantics(root, previousValidation.texts);
      if (journalFailure != null) {
        return loadFailure(
            LoadStatus.READ_ONLY_BLOCKED,
            root,
            recoveryText,
            saveAttemptRecord,
            saveAttemptText,
            journalFailure);
      }
      return selected(
          LoadStatus.READ_ONLY_PREVIOUS,
          root,
          previous,
          previousValidation.texts,
          recoveryText,
          saveAttemptRecord,
          saveAttemptText,
          activeDiagnostic);
    }
    return loadFailure(
        LoadStatus.READ_ONLY_BLOCKED,
        root,
        recoveryText,
        saveAttemptRecord,
        saveAttemptText,
        activeDiagnostic);
  }

  private SaveAttemptResult verifyRootAfterWrite(
      String attemptId,
      RootEnvelope oldRoot,
      StorageStateSnapshot oldState,
      RootEnvelope candidateRoot,
      boolean rootWriteAttempted,
      String requestedSaveAttemptText,
      String rootIntentSaveAttemptText) {
    StableRead stableRead = stableReadValue(StateStore.ROOT_KEY);
    if (stableRead.threw) {
      return recoverOldStateAfterException(
          attemptId,
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          rootWriteAttempted,
          "SXB-SAVE-ROOT-READ");
    }
    if (!stableRead.stable || !stableRead.present) {
      return lock(
          attemptId,
          oldRoot == null ? null : oldRoot.rootCommitId(),
          candidateRoot.rootCommitId(),
          null,
          "SXB-SAVE-UNKNOWN");
    }

    RootEnvelope observed;
    try {
      observed = CanonicalPersistenceCodec.decodeRoot(stableRead.text);
    } catch (RuntimeException exception) {
      return recoverOldStateAfterException(
          attemptId,
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          rootWriteAttempted,
          "SXB-SAVE-UNKNOWN");
    }

    if (oldRoot != null
        && oldState.rootPresent
        && oldState.rootText.equals(stableRead.text)
        && observed.rootCommitId().equals(oldRoot.rootCommitId())) {
      return restoreAndValidateOldState(
          attemptId,
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          rootWriteAttempted,
          "SXB-SAVE-OLD-ROOT");
    }

    try {
      if (observed.rootCommitId().equals(candidateRoot.rootCommitId())
          && observed.activeGeneration().isPresent()
          && observed
              .activeGeneration()
              .get()
              .generationId()
              .equals(candidateRoot.activeGeneration().get().generationId())
          && completeRootCandidate(observed)) {
        String expectedSaveAttemptText =
            rootIntentSaveAttemptText != null
                ? rootIntentSaveAttemptText
                : requestedSaveAttemptText != null
                    ? requestedSaveAttemptText
                    : oldState.saveAttemptText;
        boolean expectedSaveAttemptPresent =
            rootIntentSaveAttemptText != null
                || requestedSaveAttemptText != null
                || oldState.saveAttemptPresent;
        StableRead saveAttemptRead = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
        if (!saveAttemptRead.stable
            || saveAttemptRead.threw
            || saveAttemptRead.present != expectedSaveAttemptPresent
            || !Objects.equals(saveAttemptRead.text, expectedSaveAttemptText)) {
          return lock(
              attemptId,
              oldRoot == null ? null : oldRoot.rootCommitId(),
              candidateRoot.rootCommitId(),
              observed.rootCommitId(),
              "SXB-SAVE-ATTEMPT-READ");
        }
        return new SaveAttemptResult(
            attemptId,
            SaveAttemptPhase.CONFIRMED,
            oldRoot == null ? null : oldRoot.rootCommitId(),
            candidateRoot.rootCommitId(),
            observed.rootCommitId(),
            false,
            true,
            null);
      }
    } catch (RuntimeException exception) {
      return recoverOldStateAfterException(
          attemptId,
          oldRoot,
          oldState,
          candidateRoot.rootCommitId(),
          rootWriteAttempted,
          "SXB-SAVE-CANDIDATE-VERIFY");
    }

    return lock(
        attemptId,
        oldRoot == null ? null : oldRoot.rootCommitId(),
        candidateRoot.rootCommitId(),
        observed.rootCommitId(),
        "SXB-SAVE-UNKNOWN");
  }

  private boolean replaceGeneratedSaveAttemptProgress(SaveAttemptRecoveryRecordV1 next) {
    if (next == null) {
      return true;
    }
    try {
      String nextText = SaveAttemptRecoveryRecordCodec.encode(next);
      storage.put(StateStore.SAVE_ATTEMPT_KEY, nextText);
      StableRead readback = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
      return readback.stable
          && !readback.threw
          && readback.present
          && nextText.equals(readback.text);
    } catch (RuntimeException exception) {
      return false;
    }
  }

  private static SaveAttemptRecoveryRecordV1 saveAttemptWithRootWriteIntentProgress(
      SaveAttemptRecoveryRecordV1 record) {
    return record
        .withStorageProgress(StorageProgress.PARTS_STAGED)
        .withStorageProgress(StorageProgress.ROOT_WRITE_INTENT);
  }

  private SaveAttemptResult recoverOldStateAfterException(
      String attemptId,
      RootEnvelope oldRoot,
      StorageStateSnapshot oldState,
      RootCommitId candidateRoot,
      boolean rootWriteAttempted,
      String diagnosticCode) {
    return restoreAndValidateOldState(
        attemptId, oldRoot, oldState, candidateRoot, rootWriteAttempted, diagnosticCode);
  }

  private SaveAttemptResult restoreAndValidateOldState(
      String attemptId,
      RootEnvelope oldRoot,
      StorageStateSnapshot oldState,
      RootCommitId candidateRoot,
      boolean rootWriteAttempted,
      String diagnosticCode) {
    boolean rootRestored =
        restoreValue(StateStore.ROOT_KEY, oldState.rootPresent, oldState.rootText);
    boolean recoveryRestored =
        restoreValue(StateStore.RECOVERY_KEY, oldState.recoveryPresent, oldState.recoveryText);
    boolean saveAttemptRestored =
        restoreValue(
            StateStore.SAVE_ATTEMPT_KEY, oldState.saveAttemptPresent, oldState.saveAttemptText);
    if (!rootRestored || !recoveryRestored || !saveAttemptRestored) {
      return lock(
          attemptId,
          oldRoot == null ? null : oldRoot.rootCommitId(),
          candidateRoot,
          oldRoot == null ? null : oldRoot.rootCommitId(),
          "SXB-SAVE-ROLLBACK-WRITE");
    }
    if (oldRoot == null) {
      return lock(attemptId, null, candidateRoot, null, "SXB-SAVE-NO-OLD-ROOT");
    }

    StableRead rootRead = stableReadValue(StateStore.ROOT_KEY);
    StableRead recoveryRead = stableReadValue(StateStore.RECOVERY_KEY);
    StableRead saveAttemptRead = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
    if (!rootRead.stable
        || rootRead.threw
        || !rootRead.present
        || !oldState.rootText.equals(rootRead.text)
        || !recoveryRead.stable
        || recoveryRead.threw
        || recoveryRead.present != oldState.recoveryPresent
        || !Objects.equals(recoveryRead.text, oldState.recoveryText)
        || !saveAttemptRead.stable
        || saveAttemptRead.threw
        || saveAttemptRead.present != oldState.saveAttemptPresent
        || !Objects.equals(saveAttemptRead.text, oldState.saveAttemptText)) {
      return lock(attemptId, oldRoot.rootCommitId(), candidateRoot, null, "SXB-SAVE-ROLLBACK-READ");
    }

    RootEnvelope observed;
    try {
      observed = CanonicalPersistenceCodec.decodeRoot(rootRead.text);
    } catch (RuntimeException exception) {
      return lock(
          attemptId, oldRoot.rootCommitId(), candidateRoot, null, "SXB-SAVE-ROLLBACK-VERIFY");
    }
    boolean complete;
    try {
      complete = completeRootWithRecovery(observed, recoveryRead.text);
    } catch (RuntimeException exception) {
      complete = false;
    }
    if (!observed.rootCommitId().equals(oldRoot.rootCommitId()) || !complete) {
      return lock(
          attemptId,
          oldRoot.rootCommitId(),
          candidateRoot,
          observed.rootCommitId(),
          "SXB-SAVE-ROLLBACK-VERIFY");
    }

    return new SaveAttemptResult(
        attemptId,
        rootWriteAttempted
            ? SaveAttemptPhase.FAILED_AFTER_ROOT
            : SaveAttemptPhase.FAILED_BEFORE_ROOT,
        oldRoot.rootCommitId(),
        candidateRoot,
        observed.rootCommitId(),
        false,
        true,
        diagnosticCode);
  }

  private boolean completeRootCandidate(RootEnvelope root) {
    return completeRootWithRecovery(root, firstRecoveryText());
  }

  private boolean completeRootWithRecovery(RootEnvelope root, String recoveryText) {
    GenerationValidation active = validateGeneration(root.activeGeneration().orElse(null), storage);
    if (!active.valid) {
      return false;
    }
    if (validateJournalSemantics(root, active.texts) != null) {
      return false;
    }
    GenerationValidation previous =
        validateGeneration(root.previousGeneration().orElse(null), storage);
    boolean previousValid =
        !root.previousGeneration().isPresent()
            || (previous.valid && validateJournalSemantics(root, previous.texts) == null);
    return previousValid && validateRecovery(root, recoveryText).valid;
  }

  private static String validateJournalSemantics(
      RootEnvelope root, Map<GenerationDomain, String> texts) {
    if (root.rootSchemaVersion() < 2) {
      return null;
    }
    if (!root.metadata().openingBasisId().isPresent()) {
      return "SXB-SAVE-OPENING-BASIS";
    }
    String journalText = texts.get(GenerationDomain.JOURNAL);
    final org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1 snapshot;
    try {
      snapshot = SectorBourseJournalCodec.decode(journalText);
    } catch (RuntimeException exception) {
      return "SXB-SAVE-JOURNAL";
    }
    String openingBasisId = root.metadata().openingBasisId().get();
    if (!openingBasisId.equals(snapshot.openingBalance().openingBasisId())) {
      return "SXB-SAVE-OPENING-BASIS";
    }
    for (OpeningBalanceIntentV1 intent : snapshot.openingBalance().intents()) {
      if (!root.metadata().lineageId().equals(intent.request().lineageId())) {
        return "SXB-SAVE-JOURNAL-LINEAGE";
      }
    }
    return null;
  }

  private StorageStateSnapshot captureStorageState() {
    StableRead root = stableReadValue(StateStore.ROOT_KEY);
    StableRead recovery = stableReadValue(StateStore.RECOVERY_KEY);
    StableRead saveAttempt = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
    if (!root.stable
        || root.threw
        || !recovery.stable
        || recovery.threw
        || !saveAttempt.stable
        || saveAttempt.threw
        || (root.present && root.text == null)
        || (recovery.present && recovery.text == null)
        || (saveAttempt.present && saveAttempt.text == null)) {
      throw new IllegalStateException("storage snapshot is not stable");
    }
    return new StorageStateSnapshot(
        root.present,
        root.text,
        recovery.present,
        recovery.text,
        saveAttempt.present,
        saveAttempt.text);
  }

  private static void verifySnapshotMatchesLoadedState(
      LoadOutcome loaded, RootEnvelope oldRoot, StorageStateSnapshot oldState) {
    if (oldRoot == null) {
      if (oldState.rootPresent) {
        throw new IllegalStateException("loaded state expected no root snapshot");
      }
    } else {
      if (!oldState.rootPresent || oldState.rootText == null) {
        throw new IllegalStateException("loaded root disappeared before save staging");
      }
      RootEnvelope snapshotRoot = CanonicalPersistenceCodec.decodeRoot(oldState.rootText);
      if (!snapshotRoot.rootCommitId().equals(oldRoot.rootCommitId())) {
        throw new IllegalStateException("loaded root changed before save staging");
      }
    }
    if (oldState.recoveryPresent != loaded.recoveryText().isPresent()
        || !Objects.equals(oldState.recoveryText, loaded.recoveryText().orElse(null))) {
      throw new IllegalStateException("loaded recovery changed before save staging");
    }
    if (oldState.saveAttemptPresent != loaded.saveAttemptRecoveryText().isPresent()
        || !Objects.equals(
            oldState.saveAttemptText, loaded.saveAttemptRecoveryText().orElse(null))) {
      throw new IllegalStateException("loaded save-attempt sidecar changed before save staging");
    }
  }

  private boolean storageMatchesSnapshot(StorageStateSnapshot snapshot) {
    StableRead root = stableReadValue(StateStore.ROOT_KEY);
    StableRead recovery = stableReadValue(StateStore.RECOVERY_KEY);
    StableRead saveAttempt = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
    return root.stable
        && !root.threw
        && root.present == snapshot.rootPresent
        && Objects.equals(root.text, snapshot.rootText)
        && recovery.stable
        && !recovery.threw
        && recovery.present == snapshot.recoveryPresent
        && Objects.equals(recovery.text, snapshot.recoveryText)
        && saveAttempt.stable
        && !saveAttempt.threw
        && saveAttempt.present == snapshot.saveAttemptPresent
        && Objects.equals(saveAttempt.text, snapshot.saveAttemptText);
  }

  private boolean restoreValue(String key, boolean present, String value) {
    try {
      if (present) {
        storage.put(key, value);
      } else {
        storage.remove(key);
      }
      return true;
    } catch (RuntimeException exception) {
      return false;
    }
  }

  private StableRead stableReadValue(String key) {
    try {
      boolean firstPresent = storage.containsKey(key);
      boolean crossCheckAbsent = !StateStore.SAVE_ATTEMPT_KEY.equals(key);
      String first = firstPresent || crossCheckAbsent ? storage.get(key) : null;
      boolean secondPresent = storage.containsKey(key);
      String second = secondPresent || crossCheckAbsent ? storage.get(key) : null;
      boolean stable =
          firstPresent == secondPresent
              && Objects.equals(first, second)
              && (firstPresent || first == null);
      return new StableRead(stable, firstPresent, first, false);
    } catch (RuntimeException exception) {
      return new StableRead(false, false, null, true);
    }
  }

  private SaveAttemptResult lock(
      String attemptId,
      RootCommitId oldRoot,
      RootCommitId candidateRoot,
      RootCommitId observedRoot,
      String diagnosticCode) {
    SaveAttemptResult locked =
        new SaveAttemptResult(
            attemptId,
            SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD,
            oldRoot,
            candidateRoot,
            observedRoot,
            true,
            false,
            diagnosticCode);
    writeLocked = true;
    lockedAttemptId = locked.attemptId();
    lockedOldRootCommitId = locked.oldRootCommitId().orElse(null);
    lockedCandidateRootCommitId = locked.candidateRootCommitId().orElse(null);
    lockedObservedRootCommitId = locked.observedRootCommitId().orElse(null);
    lockedDiagnosticCode = locked.diagnosticCode().orElse(null);
    return locked;
  }

  private SaveAttemptResult lockedResultCopy() {
    return new SaveAttemptResult(
        lockedAttemptId,
        SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD,
        lockedOldRootCommitId,
        lockedCandidateRootCommitId,
        lockedObservedRootCommitId,
        true,
        false,
        lockedDiagnosticCode);
  }

  private static SaveAttemptResult failedBeforeRoot(
      String attemptId,
      RootCommitId oldRoot,
      RootCommitId candidateRoot,
      boolean retryAllowed,
      String diagnosticCode) {
    return new SaveAttemptResult(
        attemptId,
        SaveAttemptPhase.FAILED_BEFORE_ROOT,
        oldRoot,
        candidateRoot,
        null,
        false,
        retryAllowed,
        diagnosticCode);
  }

  private static LoadOutcome selected(
      LoadStatus status,
      RootEnvelope root,
      GenerationManifest manifest,
      Map<GenerationDomain, String> texts,
      String recoveryText,
      SaveAttemptRecoveryRecordV1 saveAttemptRecord,
      String saveAttemptText,
      String diagnosticCode) {
    return new LoadOutcome(
        status,
        root,
        manifest,
        texts,
        recoveryText,
        diagnosticCode,
        saveAttemptRecord,
        saveAttemptText);
  }

  private static LoadOutcome loadFailure(
      LoadStatus status,
      RootEnvelope root,
      String recoveryText,
      SaveAttemptRecoveryRecordV1 saveAttemptRecord,
      String saveAttemptText,
      String diagnosticCode) {
    return new LoadOutcome(
        status,
        root,
        null,
        Collections.<GenerationDomain, String>emptyMap(),
        recoveryText,
        diagnosticCode,
        saveAttemptRecord,
        saveAttemptText);
  }

  private static GenerationValidation validateGeneration(
      GenerationManifest manifest, Map<String, String> storage) {
    if (manifest == null) {
      return GenerationValidation.invalid("SXB-SAVE-MISSING-GENERATION");
    }
    EnumMap<GenerationDomain, String> texts =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (GenerationDomain domain : GenerationDomain.values()) {
      PartDescriptor descriptor = manifest.part(domain);
      if (descriptor == null) {
        if (domain.isRequired()) {
          return GenerationValidation.invalid(
              domain == GenerationDomain.JOURNAL ? SAVE_SCHEMA_MISMATCH : "SXB-SAVE-MISSING-PART");
        }
        continue;
      }
      String text = storage.get(descriptor.key());
      if (text == null) {
        return GenerationValidation.invalid(
            domain == GenerationDomain.JOURNAL ? SAVE_SCHEMA_MISMATCH : "SXB-SAVE-MISSING-PART");
      }
      PartDescriptor actual =
          CanonicalPersistenceCodec.describe(manifest.generationId(), domain, text);
      if (!actual.sha256Utf8().equals(descriptor.sha256Utf8())
          || actual.javaChars() != descriptor.javaChars()
          || actual.utf8Bytes() != descriptor.utf8Bytes()
          || actual.required() != descriptor.required()) {
        return GenerationValidation.invalid(
            domain == GenerationDomain.JOURNAL ? SAVE_SCHEMA_MISMATCH : "SXB-SAVE-PART-MISMATCH");
      }
      texts.put(domain, text);
    }
    return GenerationValidation.valid(texts);
  }

  private static RecoveryValidation validateRecovery(RootEnvelope root, String recoveryText) {
    RecoveryRef reference = root.recoveryRef().orElse(null);
    if (reference == null) {
      return RecoveryValidation.VALID;
    }
    if (recoveryText == null) {
      return new RecoveryValidation(false, "SXB-SAVE-RECOVERY-MISSING");
    }
    if (!reference.sha256Utf8().equals(CanonicalPersistenceCodec.hashText(recoveryText))) {
      return new RecoveryValidation(false, "SXB-SAVE-RECOVERY-HASH");
    }
    try {
      int actualVersion = CanonicalPersistenceCodec.recoverySchemaVersion(recoveryText);
      if (actualVersion != reference.recoverySchemaVersion()) {
        return new RecoveryValidation(false, "SXB-SAVE-RECOVERY-VERSION");
      }
    } catch (RuntimeException exception) {
      return new RecoveryValidation(false, SAVE_SCHEMA_MISMATCH);
    }
    return RecoveryValidation.VALID;
  }

  private static void validateRequestedSaveAttemptLifecycle(
      SaveAttemptRecoveryRecordV1 previous, SaveAttemptRecoveryRecordV1 requested) {
    if (previous == null) {
      if (requested.recordVersion() != 1) {
        throw new IllegalArgumentException("first save-attempt record must start at version one");
      }
    } else {
      if (!previous.writesAllowed()) {
        throw new IllegalArgumentException("pending save-attempt record blocks a new attempt");
      }
      SaveAttemptRecoveryRecordV1 expected =
          previous.beginNextAttempt(
              requested.attemptSnapshot(),
              requested.candidateGenerationId(),
              requested.candidateManifestSha256(),
              requested.writeMode());
      if (!expected.equals(requested)) {
        throw new IllegalArgumentException("requested save-attempt record is not the next attempt");
      }
    }
    if (requested.recordState() != RecordState.ACTIVE
        || requested.storageProgress() != StorageProgress.PREPARED
        || requested.phase() != SaveAttemptPhaseV1.FROZEN) {
      throw new IllegalArgumentException("new save attempt must be active, prepared, and frozen");
    }
  }

  private static void validateRequestedCandidateSidecar(
      SaveAttemptRecoveryRecordV1 requested,
      RootEnvelope oldRoot,
      GenerationId candidateId,
      GenerationManifest candidateManifest,
      RootEnvelope candidateRoot,
      SaveRequest request) {
    if (!requested.attemptId().equals(request.saveAttemptId())
        || requested.writeMode() != request.writeMode()
        || !requested.candidateGenerationId().equals(candidateId)) {
      throw new IllegalArgumentException("save-attempt identity differs from save request");
    }
    Optional<RootCommitId> expectedOldRoot =
        oldRoot == null ? Optional.<RootCommitId>empty() : Optional.of(oldRoot.rootCommitId());
    if (!requested.oldRootCommitId().equals(expectedOldRoot)) {
      throw new IllegalArgumentException("save-attempt old root differs from active root");
    }
    requested.validateAgainstCandidate(candidateManifest, candidateRoot);
  }

  private static String validateSaveAttemptAgainstRoot(
      SaveAttemptRecoveryRecordV1 saveAttempt, RootEnvelope root) {
    if (saveAttempt == null) {
      return null;
    }
    if (!saveAttempt.lineageId().equals(root.metadata().lineageId())
        || !root.metadata().openingBasisId().isPresent()
        || !saveAttempt.openingBasisId().equals(root.metadata().openingBasisId().get())) {
      return SAVE_ATTEMPT_ROOT_MISMATCH;
    }
    if (root.terminal().isPresent()) {
      return SAVE_ATTEMPT_ROOT_MISMATCH;
    }
    boolean candidateMatches = false;
    if (saveAttempt.candidateRootCommitId().equals(root.rootCommitId())) {
      if (!root.activeGeneration().isPresent()) {
        return SAVE_ATTEMPT_ROOT_MISMATCH;
      }
      try {
        saveAttempt.validateAgainstCandidate(root.activeGeneration().get(), root);
        candidateMatches = true;
      } catch (RuntimeException exception) {
        return SAVE_ATTEMPT_ROOT_MISMATCH;
      }
    }
    boolean oldRootMatches =
        saveAttempt.oldRootCommitId().isPresent()
            && saveAttempt.oldRootCommitId().get().equals(root.rootCommitId());
    SaveAdjudicationDecisionV1 decision = saveAttempt.decision().orElse(null);
    if (decision == SaveAdjudicationDecisionV1.ADOPT) {
      return candidateMatches ? null : SAVE_ATTEMPT_ROOT_MISMATCH;
    }
    if (decision == SaveAdjudicationDecisionV1.REPLAY
        || decision == SaveAdjudicationDecisionV1.DISCARD) {
      return oldRootMatches ? null : SAVE_ATTEMPT_ROOT_MISMATCH;
    }
    if (candidateMatches || oldRootMatches) {
      return null;
    }
    return SAVE_ATTEMPT_ROOT_MISMATCH;
  }

  private static SaveAttemptRecoveryRecordV1 advanceSaveAttemptRecord(
      SaveAttemptRecoveryRecordV1 current, SaveAttemptRecoveryRecordV1 next) {
    if (!current.attemptId().equals(next.attemptId())) {
      return current.beginNextAttempt(
          next.attemptSnapshot(),
          next.candidateGenerationId(),
          next.candidateManifestSha256(),
          next.writeMode());
    }
    if (current.recordState() != next.recordState()) {
      switch (current.recordState()) {
        case ACTIVE:
          return current.withEvidence(
              next.diskEvidence()
                  .orElseThrow(
                      () ->
                          new IllegalArgumentException(
                              "evidence transition requires disk evidence")));
        case EVIDENCE_PERSISTED:
          return current.withDecision(
              next.decision()
                  .orElseThrow(
                      () ->
                          new IllegalArgumentException("decision transition requires a decision")));
        case SETTLING:
          return current.markTombstone();
        case TOMBSTONE:
        default:
          throw new IllegalArgumentException("tombstone record cannot change record state");
      }
    }
    if (current.storageProgress() != next.storageProgress()) {
      return current.withStorageProgress(next.storageProgress());
    }
    if (!current.attemptSnapshot().equals(next.attemptSnapshot())) {
      if (current.recordState() != RecordState.ACTIVE) {
        throw new IllegalArgumentException(
            "attempt snapshot may change only before evidence persistence");
      }
      return current.withAttemptSnapshot(next.attemptSnapshot());
    }
    return current;
  }

  private SaveAttemptSettlementResultV1 restoreSaveAttemptAfterSettlementFailure(
      String previousText, SaveAttemptRecoveryRecordV1 current) {
    boolean restored = restoreValue(StateStore.SAVE_ATTEMPT_KEY, true, previousText);
    StableRead readback = stableReadValue(StateStore.SAVE_ATTEMPT_KEY);
    if (!restored
        || !readback.stable
        || readback.threw
        || !readback.present
        || !Objects.equals(previousText, readback.text)) {
      writeLocked = true;
      lockedAttemptId = current.attemptId();
      lockedOldRootCommitId = current.oldRootCommitId().orElse(null);
      lockedCandidateRootCommitId = current.candidateRootCommitId();
      lockedObservedRootCommitId = null;
      lockedDiagnosticCode = "SXB-SAVE-ATTEMPT-SETTLE-READ";
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.WRITE_LOCKED, current, lockedDiagnosticCode, false);
    }
    return new SaveAttemptSettlementResultV1(
        SaveAttemptSettlementStatusV1.STORAGE_FAILED,
        current,
        "SXB-SAVE-ATTEMPT-SETTLE-WRITE",
        false);
  }

  private SaveAttemptSettlementResultV1 latchSettlementReadFailure(
      SaveAttemptSettlementRequestV1 request, String diagnosticCode) {
    SaveAttemptRecoveryRecordV1 next = request.nextRecord();
    writeLocked = true;
    lockedAttemptId = request.attemptId();
    lockedOldRootCommitId = next.oldRootCommitId().orElse(null);
    lockedCandidateRootCommitId = next.candidateRootCommitId();
    lockedObservedRootCommitId = null;
    lockedDiagnosticCode = diagnosticCode;
    return new SaveAttemptSettlementResultV1(
        SaveAttemptSettlementStatusV1.WRITE_LOCKED, null, diagnosticCode, false);
  }

  private static SaveAttemptSettlementResultV1 settlementResult(
      SaveAttemptSettlementStatusV1 status, SaveAttemptRecoveryRecordV1 record) {
    return new SaveAttemptSettlementResultV1(status, record, null, record.writesAllowed());
  }

  private long settlementJavaChars(LoadOutcome loaded, String nextText) {
    try {
      RootEnvelope root = loaded.root().get();
      long total = retainedGenerationJavaChars(root);
      String rootText = safeStorageGet(StateStore.ROOT_KEY);
      if (rootText != null) {
        total = Math.addExact(total, rootText.length());
      }
      String recoveryText = loaded.recoveryText().orElse(null);
      if (recoveryText != null) {
        total = Math.addExact(total, recoveryText.length());
      }
      return Math.addExact(total, nextText.length());
    } catch (ArithmeticException exception) {
      return Long.MAX_VALUE;
    }
  }

  private long candidateJavaChars(
      SaveRequest request,
      RootEnvelope candidateRoot,
      Map<GenerationDomain, String> currentActiveTexts,
      StorageStateSnapshot oldState,
      String saveAttemptText) {
    try {
      long total = 0L;
      for (String text : request.partTexts().values()) {
        total = Math.addExact(total, text.length());
      }
      for (String text : currentActiveTexts.values()) {
        total = Math.addExact(total, text.length());
      }
      total = Math.addExact(total, CanonicalPersistenceCodec.encodeRoot(candidateRoot).length());
      String recoveryText =
          request.recoveryText().orElse(oldState.recoveryPresent ? oldState.recoveryText : null);
      if (recoveryText != null) {
        total = Math.addExact(total, recoveryText.length());
      }
      if (saveAttemptText != null) {
        total = Math.addExact(total, saveAttemptText.length());
      }
      return total;
    } catch (ArithmeticException exception) {
      return Long.MAX_VALUE;
    }
  }

  private long retainedGenerationJavaChars(RootEnvelope root) {
    long total = 0L;
    total = addManifestChars(total, root.activeGeneration().orElse(null));
    total = addManifestChars(total, root.previousGeneration().orElse(null));
    return total;
  }

  private long addManifestChars(long total, GenerationManifest manifest) {
    if (manifest == null) {
      return total;
    }
    long result = total;
    try {
      for (PartDescriptor descriptor : manifest.parts().values()) {
        String text = storage.get(descriptor.key());
        if (text != null) {
          result = Math.addExact(result, text.length());
        }
      }
      return result;
    } catch (ArithmeticException exception) {
      return Long.MAX_VALUE;
    }
  }

  private GenerationId nextGenerationId(RootEnvelope oldRoot) {
    long maximum = 0L;
    for (String key : storage.keySet()) {
      GenerationId id = generationIdOf(key);
      if (id != null) {
        maximum = Math.max(maximum, id.numericValue());
      }
    }
    if (oldRoot != null) {
      maximum = Math.max(maximum, oldRoot.activeGeneration().get().generationId().numericValue());
    }
    return GenerationId.of(maximum + 1L);
  }

  /**
   * 为候选代构建域描述符；精确文本未变化时复用旧摘要和度量，避免重复计算大体积域。
   *
   * <p>复用仅限同一域的旧文本与请求文本逐字符相等，且 descriptor 的物理 key 仍按候选代重建。新代、首次保存或文本变化均回到规范描述符计算，不能跨域或跨文本复用。
   */
  private static PartDescriptor describeOrReuse(
      LoadOutcome current, GenerationId candidateId, Map.Entry<GenerationDomain, String> entry) {
    GenerationManifest selected = current.selectedGeneration().orElse(null);
    if (selected != null) {
      PartDescriptor previous = selected.parts().get(entry.getKey());
      String previousText = current.selectedPartTexts().get(entry.getKey());
      if (previous != null && entry.getValue().equals(previousText)) {
        return new PartDescriptor(
            entry.getKey().key(candidateId),
            previous.sha256Utf8(),
            previous.javaChars(),
            previous.utf8Bytes(),
            entry.getKey().isRequired());
      }
    }
    return CanonicalPersistenceCodec.describe(candidateId, entry.getKey(), entry.getValue());
  }

  private boolean hasUnknownSectorBourseKey() {
    for (String key : storage.keySet()) {
      if (key != null
          && key.startsWith("sector_bourse.")
          && !StateStore.ROOT_KEY.equals(key)
          && !StateStore.RECOVERY_KEY.equals(key)
          && !StateStore.SAVE_ATTEMPT_KEY.equals(key)
          && generationIdOf(key) == null) {
        return true;
      }
    }
    return false;
  }

  private boolean hasSectorBourseEvidence() {
    for (String key : storage.keySet()) {
      if (key != null && key.startsWith("sector_bourse.")) {
        return true;
      }
    }
    return false;
  }

  private boolean hasRetainedGeneration() {
    for (String key : storage.keySet()) {
      if (key != null && key.startsWith("sector_bourse.gen.")) {
        return true;
      }
    }
    return false;
  }

  private GenerationId generationIdOf(String key) {
    String prefix = "sector_bourse.gen.";
    if (key == null || !key.startsWith(prefix)) {
      return null;
    }
    int separator = key.lastIndexOf('.');
    if (separator <= prefix.length()) {
      return null;
    }
    String idText = key.substring(prefix.length(), separator);
    String domainText = key.substring(separator + 1);
    try {
      GenerationId id = new GenerationId(idText);
      for (GenerationDomain domain : GenerationDomain.values()) {
        if (domain.keySuffix().equals(domainText) && key.equals(domain.key(id))) {
          return id;
        }
      }
    } catch (IllegalArgumentException exception) {
      return null;
    }
    return null;
  }

  private String firstRecoveryText() {
    return storage.get(StateStore.RECOVERY_KEY);
  }

  private SaveAttemptSidecarRead readSaveAttemptSidecar() {
    try {
      if (!storage.containsKey(StateStore.SAVE_ATTEMPT_KEY)) {
        return new SaveAttemptSidecarRead(false, null, null, false);
      }
      String text = storage.get(StateStore.SAVE_ATTEMPT_KEY);
      if (text == null) {
        return new SaveAttemptSidecarRead(true, null, null, false);
      }
      SaveAttemptRecoveryRecordV1 record;
      try {
        record = SaveAttemptRecoveryRecordCodec.decode(text);
      } catch (RuntimeException exception) {
        record = null;
      }
      return new SaveAttemptSidecarRead(true, text, record, false);
    } catch (RuntimeException exception) {
      return new SaveAttemptSidecarRead(false, null, null, true);
    }
  }

  private String safeStorageGet(String key) {
    try {
      return storage.get(key);
    } catch (RuntimeException exception) {
      return null;
    }
  }

  private static boolean sameLineage(RootEnvelope oldRoot, SaveRequest request) {
    return oldRoot.metadata().lineageId().equals(request.metadata().lineageId());
  }

  private static boolean sameOpeningBasis(RootEnvelope oldRoot, SaveRequest request) {
    if (!oldRoot.metadata().openingBasisId().isPresent()) {
      return true;
    }
    return request.metadata().openingBasisId().isPresent()
        && oldRoot
            .metadata()
            .openingBasisId()
            .get()
            .equals(request.metadata().openingBasisId().get());
  }

  /** 一次精确 sidecar 存在性、来源和已验证记录的观测。 */
  private static final class SaveAttemptSidecarRead {
    /** sidecar key 是否存在。 */
    private final boolean present;

    /** 可读时的精确源文本。 */
    private final String text;

    /** 已验证记录；缺失、空或格式错误时为 {@code null}。 */
    private final SaveAttemptRecoveryRecordV1 record;

    /** 存储读取本身是否失败。 */
    private final boolean readFailed;

    SaveAttemptSidecarRead(
        boolean present, String text, SaveAttemptRecoveryRecordV1 record, boolean readFailed) {
      this.present = present;
      this.text = text;
      this.record = record;
      this.readFailed = readFailed;
    }
  }

  /** 写入前捕获的精确 root、recovery 与独立 save-attempt 快照。 */
  private static final class StorageStateSnapshot {
    /** 旧 root 是否存在。 */
    private final boolean rootPresent;

    /** 精确旧 root String；不存在时为 {@code null}。 */
    private final String rootText;

    /** 旧 recovery 是否存在。 */
    private final boolean recoveryPresent;

    /** 精确旧 recovery String；不存在时为 {@code null}。 */
    private final String recoveryText;

    /** 旧 save-attempt sidecar 是否存在。 */
    private final boolean saveAttemptPresent;

    /** 精确旧 save-attempt sidecar String；不存在时为 {@code null}。 */
    private final String saveAttemptText;

    StorageStateSnapshot(
        boolean rootPresent,
        String rootText,
        boolean recoveryPresent,
        String recoveryText,
        boolean saveAttemptPresent,
        String saveAttemptText) {
      this.rootPresent = rootPresent;
      this.rootText = rootText;
      this.recoveryPresent = recoveryPresent;
      this.recoveryText = recoveryText;
      this.saveAttemptPresent = saveAttemptPresent;
      this.saveAttemptText = saveAttemptText;
    }
  }

  /** 一个内部生成的 save-attempt 身份请求。 */
  private static final class SaveAttemptIntent {
    /** 稳定进程会话 nonce。 */
    private final String sessionNonce;

    /** 正 save-attempt ordinal。 */
    private final long ordinal;

    /** 创建一个已验证身份意图。 */
    private SaveAttemptIntent(String sessionNonce, long ordinal) {
      this.sessionNonce = sessionNonce;
      this.ordinal = ordinal;
    }
  }

  /** 稳定存在性/值回读对。 */
  private static final class StableRead {
    /** 存在性与值读取是否都稳定。 */
    private final boolean stable;

    /** 稳定值或首次观测的存在性。 */
    private final boolean present;

    /** 稳定值或首次观测值。 */
    private final String text;

    /** 回读期间 map 操作是否抛异常。 */
    private final boolean threw;

    StableRead(boolean stable, boolean present, String text, boolean threw) {
      this.stable = stable;
      this.present = present;
      this.text = text;
      this.threw = threw;
    }
  }

  /** 精确 part 校验结果。 */
  private static final class GenerationValidation {
    /** 所有存在且必需的 part 是否匹配。 */
    private final boolean valid;

    /** 有效时的稳定 part 源 String。 */
    private final Map<GenerationDomain, String> texts;

    /** 无效时的稳定失败码。 */
    private final String failureCode;

    private GenerationValidation(
        boolean valid, Map<GenerationDomain, String> texts, String failureCode) {
      this.valid = valid;
      this.texts = texts;
      this.failureCode = failureCode;
    }

    static GenerationValidation valid(Map<GenerationDomain, String> texts) {
      return new GenerationValidation(
          true, Collections.unmodifiableMap(new EnumMap<GenerationDomain, String>(texts)), null);
    }

    static GenerationValidation invalid(String failureCode) {
      return new GenerationValidation(
          false, Collections.<GenerationDomain, String>emptyMap(), failureCode);
    }

    String diagnosticCode(String fallback) {
      if (failureCode != null) {
        return failureCode;
      }
      return fallback;
    }
  }

  /** recovery 引用校验结果。 */
  private static final class RecoveryValidation {
    /** 共享有效结果。 */
    private static final RecoveryValidation VALID = new RecoveryValidation(true, null);

    /** 可选 recovery 引用是否匹配。 */
    private final boolean valid;

    /** 无效时的稳定失败码。 */
    private final String diagnosticCode;

    private RecoveryValidation(boolean valid, String diagnosticCode) {
      this.valid = valid;
      this.diagnosticCode = diagnosticCode;
    }
  }
}
