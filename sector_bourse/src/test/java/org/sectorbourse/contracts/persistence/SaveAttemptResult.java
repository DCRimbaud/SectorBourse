// 单次离线保存尝试的不可变结果，记录最终阶段、旧根/候选根/观测根三类提交证据、写屏障持有状态与重试许可。
// attemptId 经 requireIdentifier 校验；diagnosticCode 为可选稳定诊断码；confirmed() 仅在 CONFIRMED 阶段为真。
// 不包含任何可变候选运行时状态；equals/hashCode 覆盖全部字段。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次离线保存尝试的不可变结果。
 *
 * <p>该结果记录最终阶段、旧根/候选根/观测根证据、写屏障状态、 后续尝试许可，以及可选的稳定诊断码。它绝不包含可变的 候选运行时状态。
 */
public final class SaveAttemptResult {
  /** 保存尝试标识。 */
  private final String attemptId;

  /** 本次尝试的最终阶段。 */
  private final SaveAttemptPhase phase;

  /** 可选的旧根提交证据。 */
  private final RootCommitId oldRootCommitId;

  /** 可选的候选根提交证据。 */
  private final RootCommitId candidateRootCommitId;

  /** 可选的稳定回读根提交证据。 */
  private final RootCommitId observedRootCommitId;

  /** 业务写屏障是否仍保持持有。 */
  private final boolean writeBarrierHeld;

  /** 后续保存尝试是否可以在不重新加载的情况下开始。 */
  private final boolean retryAllowed;

  /** 可选的稳定诊断码。 */
  private final String diagnosticCode;

  /**
   * 创建一个不可变的保存尝试结果。
   *
   * @param attemptId 可见 ASCII 的尝试标识
   * @param phase 最终尝试阶段
   * @param oldRootCommitId 可选的旧根提交
   * @param candidateRootCommitId 可选的候选根提交
   * @param observedRootCommitId 可选的观测根提交
   * @param writeBarrierHeld 业务写入是否仍被冻结
   * @param retryAllowed 后续尝试是否可以在不重新加载的情况下开始
   * @param diagnosticCode 可选的稳定诊断码
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果尝试 id 无效
   */
  public SaveAttemptResult(
      String attemptId,
      SaveAttemptPhase phase,
      RootCommitId oldRootCommitId,
      RootCommitId candidateRootCommitId,
      RootCommitId observedRootCommitId,
      boolean writeBarrierHeld,
      boolean retryAllowed,
      String diagnosticCode) {
    this.attemptId = PersistenceContractText.requireIdentifier(attemptId, "attemptId");
    this.phase = Objects.requireNonNull(phase, "phase");
    this.oldRootCommitId = oldRootCommitId;
    this.candidateRootCommitId = candidateRootCommitId;
    this.observedRootCommitId = observedRootCommitId;
    this.writeBarrierHeld = writeBarrierHeld;
    this.retryAllowed = retryAllowed;
    this.diagnosticCode = diagnosticCode;
  }

  /**
   * 返回尝试标识。
   *
   * @return 可见 ASCII 的尝试 id
   */
  public String attemptId() {
    return attemptId;
  }

  /**
   * 返回最终尝试阶段。
   *
   * @return 最终阶段
   */
  public SaveAttemptPhase phase() {
    return phase;
  }

  /**
   * 返回可选的旧根提交。
   *
   * @return 旧根证据
   */
  public Optional<RootCommitId> oldRootCommitId() {
    return Optional.ofNullable(oldRootCommitId);
  }

  /**
   * 返回可选的候选根提交。
   *
   * @return 候选根证据
   */
  public Optional<RootCommitId> candidateRootCommitId() {
    return Optional.ofNullable(candidateRootCommitId);
  }

  /**
   * 返回可选的稳定回读根提交。
   *
   * @return 观测根证据
   */
  public Optional<RootCommitId> observedRootCommitId() {
    return Optional.ofNullable(observedRootCommitId);
  }

  /**
   * 返回业务写屏障是否仍保持持有。
   *
   * @return 写入被冻结期间为 {@code true}
   */
  public boolean writeBarrierHeld() {
    return writeBarrierHeld;
  }

  /**
   * 返回后续尝试是否可以在不重新加载的情况下开始。
   *
   * @return 仅当适配器能够安全地允许另一次尝试时为 {@code true}
   */
  public boolean retryAllowed() {
    return retryAllowed;
  }

  /**
   * 返回可选的稳定诊断码。
   *
   * @return 可选的诊断码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 测试本次尝试是否达到候选根完全确认。
   *
   * @return 仅对已确认阶段为 {@code true}
   */
  public boolean confirmed() {
    return phase == SaveAttemptPhase.CONFIRMED;
  }

  /**
   * 比较所有尝试字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveAttemptResult)) {
      return false;
    }
    SaveAttemptResult that = (SaveAttemptResult) other;
    return writeBarrierHeld == that.writeBarrierHeld
        && retryAllowed == that.retryAllowed
        && attemptId.equals(that.attemptId)
        && phase == that.phase
        && Objects.equals(oldRootCommitId, that.oldRootCommitId)
        && Objects.equals(candidateRootCommitId, that.candidateRootCommitId)
        && Objects.equals(observedRootCommitId, that.observedRootCommitId)
        && Objects.equals(diagnosticCode, that.diagnosticCode);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        attemptId,
        phase,
        oldRootCommitId,
        candidateRootCommitId,
        observedRootCommitId,
        writeBarrierHeld,
        retryAllowed,
        diagnosticCode);
  }
}
