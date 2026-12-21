// 一次市场、归因或日志暂存操作的不可变结果，状态与载荷严格互斥。
// PREPARED/COMMITTED/DISCARDED 必须携带候选且无原因码，REJECTED 必须携带原因码且无候选，违反即抛 IllegalArgumentException。
// 通过 prepared/committed/discarded/rejected 四个工厂方法构造，外部无法创建非法组合。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import java.util.Optional;

/** 一次市场、归因或日志暂存操作的不可变结果。 */
public final class FillStagedComponentResultV1 {
  /** 操作状态。 */
  private final FillStagedComponentStatusV1 status;

  /** 用于已准备或已提交结果的候选对象。 */
  private final FillStagedComponentCandidateV1 candidate;

  /** 拒绝原因。 */
  private final FillStagedCommitReasonCodeV1 reasonCode;

  /** 创建一个已校验的组件结果。 */
  private FillStagedComponentResultV1(
      FillStagedComponentStatusV1 status,
      FillStagedComponentCandidateV1 candidate,
      FillStagedCommitReasonCodeV1 reasonCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.candidate = candidate;
    this.reasonCode = reasonCode;
    validatePayload();
  }

  /**
   * 创建一个已准备的结果。
   *
   * @param candidate 私有候选标识
   * @return 已准备的组件结果
   */
  public static FillStagedComponentResultV1 prepared(FillStagedComponentCandidateV1 candidate) {
    return new FillStagedComponentResultV1(
        FillStagedComponentStatusV1.PREPARED, Objects.requireNonNull(candidate, "candidate"), null);
  }

  /**
   * 创建一个已提交的结果。
   *
   * @param candidate 已发布的候选标识
   * @return 已提交的组件结果
   */
  public static FillStagedComponentResultV1 committed(FillStagedComponentCandidateV1 candidate) {
    return new FillStagedComponentResultV1(
        FillStagedComponentStatusV1.COMMITTED,
        Objects.requireNonNull(candidate, "candidate"),
        null);
  }

  /**
   * 创建一个已丢弃的结果。
   *
   * @param candidate 已丢弃的候选标识
   * @return 已丢弃的组件结果
   */
  public static FillStagedComponentResultV1 discarded(FillStagedComponentCandidateV1 candidate) {
    return new FillStagedComponentResultV1(
        FillStagedComponentStatusV1.DISCARDED,
        Objects.requireNonNull(candidate, "candidate"),
        null);
  }

  /**
   * 创建一个已拒绝的结果。
   *
   * @param reasonCode 稳定的拒绝原因
   * @return 已拒绝的组件结果
   */
  public static FillStagedComponentResultV1 rejected(FillStagedCommitReasonCodeV1 reasonCode) {
    return new FillStagedComponentResultV1(
        FillStagedComponentStatusV1.REJECTED,
        null,
        Objects.requireNonNull(reasonCode, "reasonCode"));
  }

  /**
   * 返回操作状态。
   *
   * @return 组件状态
   */
  public FillStagedComponentStatusV1 status() {
    return status;
  }

  /**
   * 当存在时返回候选对象。
   *
   * @return 可选的候选对象
   */
  public Optional<FillStagedComponentCandidateV1> candidate() {
    return Optional.ofNullable(candidate);
  }

  /**
   * 当存在时返回拒绝原因。
   *
   * @return 可选的原因
   */
  public Optional<FillStagedCommitReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  /** 强制候选对象或原因载荷互斥。 */
  private void validatePayload() {
    boolean hasCandidate =
        status == FillStagedComponentStatusV1.PREPARED
            || status == FillStagedComponentStatusV1.COMMITTED
            || status == FillStagedComponentStatusV1.DISCARDED;
    if (hasCandidate != (candidate != null && reasonCode == null)
        || (status == FillStagedComponentStatusV1.REJECTED)
            != (candidate == null && reasonCode != null)) {
      throw new IllegalArgumentException("component status has an invalid payload");
    }
  }
}
