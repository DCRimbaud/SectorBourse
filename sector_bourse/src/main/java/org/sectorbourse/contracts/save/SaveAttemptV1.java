// 一次引擎保存回调的不可变生命周期记录，由会话随机数与单调序数派生确定性 attemptId。
// 刻意无已确认阶段：回调仅被上报，裁定只能由下次加载的磁盘证据作出。
// 阶段与载荷强一致：FROZEN/回调各阶段要求对应回调证据且不得含裁定；ADJUDICATED 需安全决定且证据根须匹配候选或旧根。
// 写入门：仅 ADJUDICATED 且决定非 RECOVERY_REQUIRED 时允许业务写入；构造时计算规范 attemptHash。

package org.sectorbourse.contracts.save;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.RootCommitId;

/**
 * 一次引擎保存回调的不可变生命周期记录。
 *
 * <p>该记录刻意没有已确认阶段。回调可以被上报，但只有外部的 下次加载磁盘证据才能裁定该次尝试。
 */
public final class SaveAttemptV1 {
  private final String sessionNonce;
  private final long ordinal;
  private final String attemptId;
  private final SaveAttemptBasisV1 basis;
  private final SaveAttemptPhaseV1 phase;
  private final SaveCallbackEvidenceV1 callbackEvidence;
  private final SaveDiskEvidenceV1 diskEvidence;
  private final SaveAdjudicationDecisionV1 decision;
  private final String diagnosticCode;
  private final String attemptHash;

  /**
   * 为一个会话序数构建确定性的尝试标识。
   *
   * @param sessionNonce 稳定的进程会话随机数
   * @param ordinal 单调递增的正数尝试序数
   * @return 确定性的可见 ASCII 尝试标识
   * @throws NullPointerException 如果 {@code sessionNonce} 为 {@code null}
   * @throws IllegalArgumentException 如果随机数或序数无效
   */
  public static String attemptId(String sessionNonce, long ordinal) {
    return SaveContractText.attemptId(sessionNonce, ordinal);
  }

  /**
   * 创建一个已校验的不可变保存尝试。
   *
   * @param sessionNonce 稳定的进程会话随机数
   * @param ordinal 单调递增的正数尝试序数
   * @param basis 不可变的保存标识
   * @param phase 当前生命周期阶段
   * @param callbackEvidence 与该阶段关联的回调证据
   * @param diskEvidence 可选的下次加载磁盘证据
   * @param decision 可选的裁定决定
   * @param diagnosticCode 可选的稳定恢复或裁定代码
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果阶段载荷不一致
   */
  public SaveAttemptV1(
      String sessionNonce,
      long ordinal,
      SaveAttemptBasisV1 basis,
      SaveAttemptPhaseV1 phase,
      SaveCallbackEvidenceV1 callbackEvidence,
      SaveDiskEvidenceV1 diskEvidence,
      SaveAdjudicationDecisionV1 decision,
      String diagnosticCode) {
    this.sessionNonce = SaveContractText.requireIdentifier(sessionNonce, "sessionNonce");
    this.ordinal = SaveContractText.requirePositiveOrdinal(ordinal);
    this.attemptId = SaveContractText.attemptId(sessionNonce, ordinal);
    this.basis = Objects.requireNonNull(basis, "basis");
    this.phase = Objects.requireNonNull(phase, "phase");
    this.callbackEvidence = Objects.requireNonNull(callbackEvidence, "callbackEvidence");
    this.diskEvidence = diskEvidence;
    this.decision = decision;
    this.diagnosticCode =
        diagnosticCode == null
            ? null
            : SaveContractText.requireIdentifier(diagnosticCode, "diagnosticCode");
    validatePayload();
    this.attemptHash = SaveCanonicalHash.attempt(this);
  }

  /**
   * 返回进程会话随机数。
   *
   * @return 会话随机数
   */
  public String sessionNonce() {
    return sessionNonce;
  }

  /**
   * 返回正数尝试序数。
   *
   * @return 单调序数
   */
  public long ordinal() {
    return ordinal;
  }

  /**
   * 返回零填充的确定性尝试标识。
   *
   * @return 尝试标识
   */
  public String attemptId() {
    return attemptId;
  }

  /**
   * 返回冻结的尝试标识。
   *
   * @return 不可变基础
   */
  public SaveAttemptBasisV1 basis() {
    return basis;
  }

  /**
   * 返回稳定的战役世系。
   *
   * @return 世系标识
   */
  public String lineageId() {
    return basis.lineageId();
  }

  /**
   * 返回持久化的开局基础。
   *
   * @return 开局基础标识
   */
  public String openingBasisId() {
    return basis.openingBasisId();
  }

  /**
   * 返回可选的旧根。
   *
   * @return 存在时的旧根
   */
  public Optional<RootCommitId> oldRootCommitId() {
    return basis.oldRootCommitId();
  }

  /**
   * 返回候选根。
   *
   * @return 候选根
   */
  public RootCommitId candidateRootCommitId() {
    return basis.candidateRootCommitId();
  }

  /**
   * 返回当前生命周期阶段。
   *
   * @return 生命周期阶段
   */
  public SaveAttemptPhaseV1 phase() {
    return phase;
  }

  /**
   * 返回保留的回调证据。
   *
   * @return 不可变的回调证据
   */
  public SaveCallbackEvidenceV1 callbackEvidence() {
    return callbackEvidence;
  }

  /**
   * 返回可选的外部磁盘证据。
   *
   * @return 可选的磁盘证据
   */
  public Optional<SaveDiskEvidenceV1> diskEvidence() {
    return Optional.ofNullable(diskEvidence);
  }

  /**
   * 返回可选的裁定决定。
   *
   * @return 可选的决定
   */
  public Optional<SaveAdjudicationDecisionV1> decision() {
    return Optional.ofNullable(decision);
  }

  /**
   * 返回可选的稳定诊断代码。
   *
   * @return 可选的诊断代码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 返回规范化的尝试哈希。
   *
   * @return 小写 SHA-256 尝试哈希
   */
  public String attemptHash() {
    return attemptHash;
  }

  /**
   * 测试不可变的尝试标识是否等于候选基础。
   *
   * @param candidate 候选基础
   * @return 当所有冻结标识都匹配时为 {@code true}
   */
  public boolean matches(SaveAttemptBasisV1 candidate) {
    return basis.equals(candidate);
  }

  /**
   * 测试裁定之后是否允许业务写入继续。
   *
   * @return 仅当为非恢复的已裁定尝试时为 {@code true}
   */
  public boolean writesAllowed() {
    return phase == SaveAttemptPhaseV1.ADJUDICATED
        && decision != null
        && decision != SaveAdjudicationDecisionV1.RECOVERY_REQUIRED;
  }

  /**
   * 测试该尝试是否已落定且后续尝试可以开始。
   *
   * @return 在安全的采纳、重放或丢弃决定之后为 {@code true}
   */
  public boolean settled() {
    return writesAllowed();
  }

  private void validatePayload() {
    if (diskEvidence != null && !diskEvidence.attemptId().equals(attemptId)) {
      throw new IllegalArgumentException("disk evidence belongs to another attempt");
    }
    switch (phase) {
      case FROZEN:
        requireCallback(SaveCallbackOutcomeV1.NOT_REPORTED);
        requireNoSettlement();
        break;
      case CALLBACK_SUCCEEDED:
        requireCallback(SaveCallbackOutcomeV1.SUCCEEDED);
        requireNoSettlement();
        break;
      case CALLBACK_FAILED:
        requireCallback(SaveCallbackOutcomeV1.FAILED);
        requireNoSettlement();
        break;
      case UNKNOWN:
        requireCallback(SaveCallbackOutcomeV1.MISSING);
        requireNoSettlement();
        break;
      case ADJUDICATED:
        if (diskEvidence == null
            || decision == null
            || decision == SaveAdjudicationDecisionV1.RECOVERY_REQUIRED) {
          throw new IllegalArgumentException("adjudicated attempt requires a safe disk decision");
        }
        requireSafeAdjudication();
        break;
      case RECOVERY_REQUIRED:
        if (decision != SaveAdjudicationDecisionV1.RECOVERY_REQUIRED || diagnosticCode == null) {
          throw new IllegalArgumentException(
              "recovery-required attempt needs a recovery decision and code");
        }
        break;
      default:
        throw new IllegalArgumentException("unsupported save-attempt phase");
    }
  }

  private void requireCallback(SaveCallbackOutcomeV1 expected) {
    if (callbackEvidence.outcome() != expected) {
      throw new IllegalArgumentException("phase and callback evidence disagree");
    }
  }

  private void requireNoSettlement() {
    if (diskEvidence != null || decision != null || diagnosticCode != null) {
      throw new IllegalArgumentException("unsettled attempt cannot contain a disk decision");
    }
  }

  private void requireSafeAdjudication() {
    if (!diskEvidence.openingBasisId().isPresent()
        || !diskEvidence.openingBasisId().get().equals(openingBasisId())) {
      throw new IllegalArgumentException("adjudicated evidence changed the opening basis");
    }
    if (decision == SaveAdjudicationDecisionV1.ADOPT) {
      if (diskEvidence.kind() != SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE
          || !diskEvidence.observedRootCommitId().isPresent()
          || !diskEvidence.observedRootCommitId().get().equals(candidateRootCommitId())) {
        throw new IllegalArgumentException("adopt decision requires the complete candidate root");
      }
      return;
    }
    boolean oldRootEvidence =
        diskEvidence.kind() == SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
            || diskEvidence.kind() == SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE;
    if (!oldRootEvidence
        || !oldRootCommitId().isPresent()
        || !diskEvidence.observedRootCommitId().isPresent()
        || !diskEvidence.observedRootCommitId().get().equals(oldRootCommitId().get())) {
      throw new IllegalArgumentException("replay or discard requires the complete old root");
    }
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveAttemptV1)) {
      return false;
    }
    SaveAttemptV1 that = (SaveAttemptV1) other;
    return ordinal == that.ordinal
        && sessionNonce.equals(that.sessionNonce)
        && basis.equals(that.basis)
        && phase == that.phase
        && callbackEvidence.equals(that.callbackEvidence)
        && Objects.equals(diskEvidence, that.diskEvidence)
        && decision == that.decision
        && Objects.equals(diagnosticCode, that.diagnosticCode);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        sessionNonce,
        ordinal,
        basis,
        phase,
        callbackEvidence,
        diskEvidence,
        decision,
        diagnosticCode);
  }
}
