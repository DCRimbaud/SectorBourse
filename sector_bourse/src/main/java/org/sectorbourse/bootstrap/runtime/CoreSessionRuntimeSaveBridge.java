/*
 * 文件职责：把游戏保存 before/after/failed 回调接到 runtime 六域保存与 save-attempt sidecar。
 * 关键契约：同一未决 attempt 重复 before 不创建新代际；成功回调同时具备已确认存储结果与引擎成功证据时可在内存中进入安全 tombstone。
 * 恢复语义：失败或证据不完整的回调保持写门禁并等待重载裁决；不得把回调成功单独宣称为物理落盘已证明。
 * 失败边界：ordinal、callback 和 sidecar 任一不一致时拒绝恢复/继续写入。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.bootstrap.runtime;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.RootCommitId;
import org.sectorbourse.contracts.persistence.RootEnvelope;
import org.sectorbourse.contracts.persistence.RootMetadata;
import org.sectorbourse.contracts.persistence.SaveAttemptControlStateV1;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.SaveWriteModeV1;
import org.sectorbourse.contracts.save.SaveAdjudicationDecisionV1;
import org.sectorbourse.contracts.save.SaveAttemptPhaseV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1.RecordState;
import org.sectorbourse.contracts.save.SaveAttemptV1;
import org.sectorbourse.contracts.save.SaveCallbackEvidenceV1;
import org.sectorbourse.contracts.save.SaveCallbackOutcomeV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceKindV1;
import org.sectorbourse.contracts.save.SaveDiskEvidenceV1;
import org.sectorbourse.contracts.wallet.WalletPersistenceScopeV1;
import org.sectorbourse.contracts.wallet.WalletSagaJournalSnapshotV1;

/**
 * 连接运行时协调器与共享 physical-map 持久化 façade 的有状态桥接器。
 *
 * <p>代际捕获和发布仍由 {@link CoreSessionRuntimePersistenceCoordinator} 与 {@link SaveAttemptStateStore}
 * 负责。本桥接器只选择 save-attempt ordinal、记录回调证据， 并根据已校验的 active-root observation 结算 sidecar。
 */
public final class CoreSessionRuntimeSaveBridge {
  /** 由状态机替换为确定性会话序号的占位 attempt id。 */
  private static final String PENDING_ATTEMPT_ID = "sxb-save-pending";

  /** 运行时快照与 journal 捕获边界。 */
  private final CoreSessionRuntimePersistenceCoordinator coordinator;

  /** 与协调器共用、扩展了 sidecar-aware save 的存储。 */
  private final SaveAttemptStateStore stateStore;

  /** 稳定的进程会话 nonce。 */
  private final String sessionNonce;

  /** 下一个单调递增 save-attempt ordinal。 */
  private long nextOrdinal;

  /** 一次游戏保存回调未决期间保留的存储结果。 */
  private SaveAttemptResult pendingStorageResult;

  /** 一次游戏保存回调未决期间保留的 attempt id。 */
  private String pendingAttemptId;

  private CoreSessionRuntimeSaveBridge(
      CoreSessionRuntimePersistenceCoordinator coordinator,
      SaveAttemptStateStore stateStore,
      String sessionNonce,
      long nextOrdinal) {
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
    this.sessionNonce = Objects.requireNonNull(sessionNonce, "sessionNonce");
    this.nextOrdinal = nextOrdinal;
  }

  /**
   * 挂接到一个已恢复或已创建且可写的运行时存储。
   *
   * @param coordinator 运行时协调器
   * @param stateStore 同一 sidecar-aware 存储
   * @param sessionNonce 稳定进程会话 nonce
   * @return 位于最近一次已序列化 attempt 之后的保存桥接器
   * @throws IllegalStateException 存储仍存在未决 sidecar 时抛出
   */
  public static CoreSessionRuntimeSaveBridge attach(
      CoreSessionRuntimePersistenceCoordinator coordinator,
      SaveAttemptStateStore stateStore,
      String sessionNonce) {
    Objects.requireNonNull(coordinator, "coordinator");
    Objects.requireNonNull(stateStore, "stateStore");
    LoadOutcome loaded = stateStore.load();
    if (!loaded.writeAllowed()) {
      throw new IllegalStateException(
          "cannot attach save bridge while persistence is write-blocked: "
              + loaded.diagnosticCode().orElse(loaded.status().name()));
    }
    SaveAttemptRecoveryRecordV1 previous = loaded.saveAttemptRecoveryRecord().orElse(null);
    long nextOrdinal = 1L;
    if (previous != null) {
      if (previous.ordinal() == Long.MAX_VALUE) {
        throw new IllegalStateException("save-attempt ordinal exhausted");
      }
      nextOrdinal = previous.ordinal() + 1L;
    }
    return new CoreSessionRuntimeSaveBridge(coordinator, stateStore, sessionNonce, nextOrdinal);
  }

  /**
   * 运行时恢复前，从已选 root 结算一个未决 sidecar。
   *
   * @param stateStore sidecar-aware 存储
   * @param loaded 当前加载结果
   * @return 重新加载后的已结算结果；无法安全结算时返回原输入
   */
  public static LoadOutcome resolvePendingAttempt(
      SaveAttemptStateStore stateStore, LoadOutcome loaded) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(loaded, "loaded");
    SaveAttemptRecoveryRecordV1 current = loaded.saveAttemptRecoveryRecord().orElse(null);
    RootEnvelope root = loaded.root().orElse(null);
    if (current == null || root == null || current.writesAllowed()) {
      return loaded;
    }

    if (current.recordState() == RecordState.ACTIVE) {
      SaveDiskEvidenceV1 evidence = evidenceFor(current, loaded, root);
      if (evidence == null) {
        return loaded;
      }
      SaveAttemptSettlementResultV1 applied =
          settle(stateStore, root, current, current.withEvidence(evidence));
      if (!isAppliedOrReplayed(applied)) {
        return stateStore.load();
      }
      current =
          applied
              .currentRecord()
              .orElseThrow(() -> new IllegalStateException("settled evidence disappeared"));
    }

    if (current.recordState() == RecordState.EVIDENCE_PERSISTED) {
      SaveAdjudicationDecisionV1 decision = decisionFor(current);
      if (decision == null) {
        return loaded;
      }
      SaveAttemptSettlementResultV1 applied =
          settle(stateStore, root, current, current.withDecision(decision));
      if (!isAppliedOrReplayed(applied)) {
        return stateStore.load();
      }
      current =
          applied
              .currentRecord()
              .orElseThrow(() -> new IllegalStateException("settled decision disappeared"));
    }

    if (current.recordState() == RecordState.SETTLING) {
      SaveAttemptSettlementResultV1 applied =
          settle(stateStore, root, current, current.markTombstone());
      if (!isAppliedOrReplayed(applied) || !applied.writesAllowed()) {
        return stateStore.load();
      }
      return stateStore.load();
    }
    return stateStore.load();
  }

  /**
   * 捕获运行时并写入一个带未决 sidecar 的游戏保存候选。
   *
   * <p>同一未决 attempt 的 before 回调重复到达时，返回保留的存储结果，不创建新代际。
   *
   * @param metadata 本次引擎保存的 root metadata
   * @param writeMode 普通保存或 Save As
   * @param recoveryText 可选恢复证据
   * @return 不可变存储结果
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "SaveAttemptResult is deeply immutable.")
  public synchronized SaveAttemptResult beforeGameSave(
      RootMetadata metadata, SaveWriteModeV1 writeMode, String recoveryText) {
    if (pendingStorageResult != null) {
      return pendingStorageResult;
    }
    SaveRequest prepared =
        coordinator.prepareSaveRequest(PENDING_ATTEMPT_ID, metadata, writeMode, recoveryText);
    SaveAttemptResult result = stateStore.saveWithAttempt(prepared, sessionNonce, nextOrdinal);
    coordinator.observeSaveAttemptStorage(result, prepared, true);
    if (result.confirmed()) {
      pendingStorageResult = result;
      pendingAttemptId = result.attemptId();
    }
    return result;
  }

  /**
   * 持久化一次成功的引擎回调，并在当前进程内完成安全收尾。
   *
   * <p>只有候选 root 已稳定写入且 Starsector 报告保存成功时，本方法才把边车推进到 ADOPT 墓碑并释放运行时写入。
   * 该墓碑本身可能在下次游戏保存前尚未落入磁盘；若进程此时崩溃，重载会依据磁盘上保留的候选证据重新裁决，因此不会把 内存收尾误写成“物理多键原子性已证明”。
   *
   * @return sidecar 结算结果
   */
  public synchronized SaveAttemptSettlementResultV1 afterGameSave() {
    SaveAttemptSettlementResultV1 callback =
        recordCallback(SaveAttemptPhaseV1.CALLBACK_SUCCEEDED, SaveCallbackEvidenceV1.succeeded());
    if (callback.writesAllowed()) {
      coordinator.observeSaveAttemptSettlement(callback);
      return callback;
    }
    SaveAttemptRecoveryRecordV1 current = callback.currentRecord().orElse(null);
    if (current == null || current.recordState() != RecordState.ACTIVE) {
      coordinator.observeSaveAttemptSettlement(callback);
      return callback;
    }
    SaveAttemptSettlementResultV1 result = adoptSuccessfulCallback(current);
    coordinator.observeSaveAttemptSettlement(result);
    return result;
  }

  /**
   * 持久化一次失败的引擎回调，但不释放写门禁。
   *
   * @param failureCode 稳定失败码
   * @return sidecar 结算结果
   */
  public synchronized SaveAttemptSettlementResultV1 onGameSaveFailed(String failureCode) {
    SaveAttemptSettlementResultV1 result =
        recordCallback(
            SaveAttemptPhaseV1.CALLBACK_FAILED, SaveCallbackEvidenceV1.failed(failureCode));
    coordinator.observeSaveAttemptSettlement(result);
    return result;
  }

  /**
   * 保存一个内部钱包 checkpoint，并立即用已验证候选完成结算。
   *
   * @param walletJournal 完整钱包 journal 快照
   * @param metadata checkpoint 元数据
   * @return 已确认存储结果
   * @throws IllegalStateException 候选结算未到达安全 tombstone 时抛出
   */
  public synchronized SaveAttemptResult checkpointWalletJournal(
      WalletSagaJournalSnapshotV1 walletJournal,
      RootMetadata metadata,
      WalletPersistenceScopeV1 scope) {
    SaveRequest prepared =
        coordinator.prepareWalletJournalRequest(walletJournal, PENDING_ATTEMPT_ID, metadata, scope);
    SaveAttemptResult result = stateStore.saveWithAttempt(prepared, sessionNonce, nextOrdinal);
    coordinator.observeSaveAttemptStorage(result, prepared, true);
    if (!result.confirmed()) {
      return result;
    }
    coordinator.observeSaveAttemptSettlement(adoptConfirmedCheckpoint(result));
    return result;
  }

  private SaveAttemptSettlementResultV1 recordCallback(
      SaveAttemptPhaseV1 phase, SaveCallbackEvidenceV1 evidence) {
    if (pendingAttemptId == null) {
      throw new IllegalStateException("no unresolved game save attempt");
    }
    LoadOutcome loaded = stateStore.load();
    RootEnvelope root =
        loaded
            .root()
            .orElseThrow(
                () -> new IllegalStateException("active root disappeared during save callback"));
    SaveAttemptRecoveryRecordV1 current =
        loaded
            .saveAttemptRecoveryRecord()
            .orElseThrow(() -> new IllegalStateException("save-attempt sidecar disappeared"));
    if (!pendingAttemptId.equals(current.attemptId())) {
      throw new IllegalStateException("save callback attempt identity changed");
    }
    if (current.recordState() != RecordState.ACTIVE) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.REPLAYED, current, null, current.writesAllowed());
    }
    if (current.phase() == phase && current.callbackEvidence().equals(evidence)) {
      return new SaveAttemptSettlementResultV1(
          SaveAttemptSettlementStatusV1.REPLAYED, current, null, false);
    }
    SaveAttemptV1 nextAttempt =
        new SaveAttemptV1(
            current.sessionNonce(),
            current.ordinal(),
            current.basis(),
            phase,
            evidence,
            null,
            null,
            null);
    SaveAttemptRecoveryRecordV1 next = current.withAttemptSnapshot(nextAttempt);
    return settle(stateStore, root, current, next);
  }

  private SaveAttemptSettlementResultV1 adoptSuccessfulCallback(
      SaveAttemptRecoveryRecordV1 current) {
    LoadOutcome loaded = stateStore.load();
    RootEnvelope root =
        loaded
            .root()
            .orElseThrow(
                () -> new IllegalStateException("active root disappeared during save callback"));
    SaveDiskEvidenceV1 evidence =
        SaveDiskEvidenceV1.candidateComplete(
            current.attemptId(), current.candidateRootCommitId(), current.openingBasisId());
    SaveAttemptSettlementResultV1 evidenceResult =
        settle(stateStore, root, current, current.withEvidence(evidence));
    if (!isAppliedOrReplayed(evidenceResult)) {
      return evidenceResult;
    }
    SaveAttemptRecoveryRecordV1 evidenceRecord =
        evidenceResult
            .currentRecord()
            .orElseThrow(() -> new IllegalStateException("callback evidence disappeared"));
    SaveAttemptSettlementResultV1 decisionResult =
        settle(
            stateStore,
            root,
            evidenceRecord,
            evidenceRecord.withDecision(SaveAdjudicationDecisionV1.ADOPT));
    if (!isAppliedOrReplayed(decisionResult)) {
      return decisionResult;
    }
    SaveAttemptRecoveryRecordV1 settling =
        decisionResult
            .currentRecord()
            .orElseThrow(() -> new IllegalStateException("callback decision disappeared"));
    SaveAttemptSettlementResultV1 tombstoneResult =
        settle(stateStore, root, settling, settling.markTombstone());
    if (!isAppliedOrReplayed(tombstoneResult) || !tombstoneResult.writesAllowed()) {
      return tombstoneResult;
    }
    pendingStorageResult = null;
    if (tombstoneResult.currentRecord().isPresent()) {
      SaveAttemptRecoveryRecordV1 tombstone = tombstoneResult.currentRecord().get();
      if (tombstone.ordinal() == Long.MAX_VALUE) {
        throw new IllegalStateException("save-attempt ordinal exhausted");
      }
      nextOrdinal = tombstone.ordinal() + 1L;
    }
    return tombstoneResult;
  }

  private SaveAttemptSettlementResultV1 adoptConfirmedCheckpoint(SaveAttemptResult storageResult) {
    SaveAttemptSettlementResultV1 tombstoneResult =
        completeConfirmedInternalAttempt(stateStore, storageResult);
    pendingStorageResult = null;
    pendingAttemptId = null;
    if (tombstoneResult.currentRecord().isPresent()) {
      SaveAttemptRecoveryRecordV1 tombstone = tombstoneResult.currentRecord().get();
      if (tombstone.ordinal() == Long.MAX_VALUE) {
        throw new IllegalStateException("save-attempt ordinal exhausted");
      }
      nextOrdinal = tombstone.ordinal() + 1L;
    }
    return tombstoneResult;
  }

  /**
   * 为同进程内部已确认代次生成磁盘证据、ADOPT 决定和 tombstone，并确认写门恢复。
   *
   * <p>供迁移事务和钱包 checkpoint 共用；调用前候选 root 必须已由同一 {@link SaveAttemptStateStore}
   * 确认稳定回读。任何阶段不确定或写门未恢复时抛出，不能把已写 root 当作可用代次。
   */
  static SaveAttemptSettlementResultV1 completeConfirmedInternalAttempt(
      SaveAttemptStateStore stateStore, SaveAttemptResult storageResult) {
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(storageResult, "storageResult");
    if (!storageResult.confirmed()) {
      throw new IllegalStateException("internal attempt is not confirmed");
    }
    SaveAttemptControlStateV1 control = stateStore.loadControlState();
    RootEnvelope root = control.root();
    SaveAttemptRecoveryRecordV1 current = control.record();
    if (!storageResult.attemptId().equals(current.attemptId())) {
      throw new IllegalStateException("checkpoint attempt identity changed");
    }
    SaveDiskEvidenceV1 evidence =
        SaveDiskEvidenceV1.candidateComplete(
            current.attemptId(), current.candidateRootCommitId(), current.openingBasisId());
    SaveAttemptSettlementResultV1 evidenceResult =
        settle(stateStore, root, current, current.withEvidence(evidence));
    if (!isAppliedOrReplayed(evidenceResult)) {
      throw blockedCheckpoint(evidenceResult);
    }
    SaveAttemptRecoveryRecordV1 evidenceRecord =
        evidenceResult
            .currentRecord()
            .orElseThrow(() -> new IllegalStateException("checkpoint evidence disappeared"));
    SaveAttemptSettlementResultV1 decisionResult =
        settle(
            stateStore,
            root,
            evidenceRecord,
            evidenceRecord.withDecision(SaveAdjudicationDecisionV1.ADOPT));
    if (!isAppliedOrReplayed(decisionResult)) {
      throw blockedCheckpoint(decisionResult);
    }
    SaveAttemptRecoveryRecordV1 settling =
        decisionResult
            .currentRecord()
            .orElseThrow(() -> new IllegalStateException("checkpoint decision disappeared"));
    SaveAttemptSettlementResultV1 tombstoneResult =
        settle(stateStore, root, settling, settling.markTombstone());
    if (!isAppliedOrReplayed(tombstoneResult) || !tombstoneResult.writesAllowed()) {
      throw blockedInternalAttempt(tombstoneResult);
    }
    return tombstoneResult;
  }

  private static SaveAttemptSettlementResultV1 settle(
      SaveAttemptStateStore stateStore,
      RootEnvelope root,
      SaveAttemptRecoveryRecordV1 current,
      SaveAttemptRecoveryRecordV1 next) {
    return stateStore.settleSaveAttempt(
        new SaveAttemptSettlementRequestV1(
            current.attemptId(),
            current.recordVersion(),
            current.recordHash(),
            root.rootCommitId(),
            next));
  }

  private static SaveDiskEvidenceV1 evidenceFor(
      SaveAttemptRecoveryRecordV1 record, LoadOutcome loaded, RootEnvelope root) {
    if (!loaded.selectedGeneration().isPresent()) {
      return null;
    }
    try {
      record.validateAgainstCandidate(loaded.selectedGeneration().get(), root);
      return SaveDiskEvidenceV1.candidateComplete(
          record.attemptId(), record.candidateRootCommitId(), record.openingBasisId());
    } catch (RuntimeException candidateMismatch) {
      RootCommitId oldRoot = record.oldRootCommitId().orElse(null);
      if (oldRoot != null && oldRoot.equals(root.rootCommitId())) {
        return SaveDiskEvidenceV1.oldRootComplete(
            record.attemptId(), oldRoot, record.openingBasisId());
      }
      return null;
    }
  }

  private static SaveAdjudicationDecisionV1 decisionFor(SaveAttemptRecoveryRecordV1 record) {
    SaveDiskEvidenceV1 evidence = record.diskEvidence().orElse(null);
    if (evidence == null) {
      return null;
    }
    if (evidence.kind() == SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE) {
      return SaveAdjudicationDecisionV1.ADOPT;
    }
    if (evidence.kind() == SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
        || evidence.kind() == SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE) {
      return record.callbackEvidence().outcome() == SaveCallbackOutcomeV1.SUCCEEDED
          ? SaveAdjudicationDecisionV1.REPLAY
          : SaveAdjudicationDecisionV1.DISCARD;
    }
    return null;
  }

  private static boolean isAppliedOrReplayed(SaveAttemptSettlementResultV1 result) {
    return result.status() == SaveAttemptSettlementStatusV1.APPLIED
        || result.status() == SaveAttemptSettlementStatusV1.REPLAYED;
  }

  private static IllegalStateException blockedCheckpoint(SaveAttemptSettlementResultV1 result) {
    return blockedInternalAttempt(result);
  }

  private static IllegalStateException blockedInternalAttempt(
      SaveAttemptSettlementResultV1 result) {
    return new IllegalStateException(
        "internal save-attempt settlement did not release writes: "
            + result.status().name()
            + " "
            + result.diagnosticCode().orElse("no diagnostic"));
  }
}
