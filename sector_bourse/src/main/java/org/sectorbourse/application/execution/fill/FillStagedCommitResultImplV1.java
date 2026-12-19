/*
 * 职责：封装 committed、replayed、rejected 等 fill 提交结果的不可变具体实现。
 * 边界：成功结果只能由 owner 路径构造；recovery 证据不得在普通拒绝中伪装存在。
 */
package org.sectorbourse.application.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitGuaranteeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStatusV1;
import org.sectorbourse.contracts.execution.fill.FillStagedRecoveryEvidenceV1;

/** 由 fill 协调器拥有的包内具体结果。 */
final class FillStagedCommitResultImplV1 implements FillStagedCommitResultV1 {
  private final FillStagedCommitStatusV1 status;
  private final FillStagedCommitRecordV1 record;
  private final FillStagedCommitReasonCodeV1 reasonCode;
  private final FillStagedRecoveryEvidenceV1 recoveryEvidence;
  private final FillStagedCommitGuaranteeV1 guarantee;

  private FillStagedCommitResultImplV1(
      FillStagedCommitStatusV1 status,
      FillStagedCommitRecordV1 record,
      FillStagedCommitReasonCodeV1 reasonCode,
      FillStagedRecoveryEvidenceV1 recoveryEvidence) {
    this.status = Objects.requireNonNull(status, "status");
    this.record = record;
    this.reasonCode = reasonCode;
    this.recoveryEvidence = recoveryEvidence;
    this.guarantee = FillStagedCommitGuaranteeV1.IN_PROCESS_LOGICAL_ONLY;
    validatePayload();
  }

  /**
   * 创建 committed 结果。
   *
   * @param record 已提交记录
   * @return committed 结果
   */
  static FillStagedCommitResultV1 committed(FillStagedCommitRecordV1 record) {
    return new FillStagedCommitResultImplV1(
        FillStagedCommitStatusV1.COMMITTED, Objects.requireNonNull(record, "record"), null, null);
  }

  /**
   * 创建 replay 结果。
   *
   * @param record 原始已提交记录
   * @return replay 结果
   */
  static FillStagedCommitResultV1 replayed(FillStagedCommitRecordV1 record) {
    return new FillStagedCommitResultImplV1(
        FillStagedCommitStatusV1.REPLAYED, Objects.requireNonNull(record, "record"), null, null);
  }

  /**
   * 创建 rejected 结果。
   *
   * @param reasonCode 稳定拒绝原因
   * @return rejected 结果
   */
  static FillStagedCommitResultV1 rejected(FillStagedCommitReasonCodeV1 reasonCode) {
    return rejected(reasonCode, null);
  }

  /**
   * 创建带可选 recovery 证据的 rejected 结果。
   *
   * @param reasonCode 稳定拒绝原因
   * @param recoveryEvidence 可选 recovery 证据
   * @return rejected 结果
   */
  static FillStagedCommitResultV1 rejected(
      FillStagedCommitReasonCodeV1 reasonCode, FillStagedRecoveryEvidenceV1 recoveryEvidence) {
    return new FillStagedCommitResultImplV1(
        FillStagedCommitStatusV1.REJECTED,
        null,
        Objects.requireNonNull(reasonCode, "reasonCode"),
        recoveryEvidence);
  }

  @Override
  public FillStagedCommitStatusV1 status() {
    return status;
  }

  @Override
  public Optional<FillStagedCommitRecordV1> record() {
    return Optional.ofNullable(record);
  }

  @Override
  public Optional<FillStagedCommitReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  @Override
  public FillStagedCommitGuaranteeV1 guarantee() {
    return guarantee;
  }

  @Override
  public Optional<FillStagedRecoveryEvidenceV1> recoveryEvidence() {
    return Optional.ofNullable(recoveryEvidence);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedCommitResultV1)) {
      return false;
    }
    FillStagedCommitResultV1 that = (FillStagedCommitResultV1) other;
    return status == that.status()
        && Objects.equals(record, that.record().orElse(null))
        && Objects.equals(reasonCode, that.reasonCode().orElse(null))
        && Objects.equals(recoveryEvidence, that.recoveryEvidence().orElse(null))
        && guarantee == that.guarantee();
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, record, reasonCode, recoveryEvidence, guarantee);
  }

  private void validatePayload() {
    boolean accepted =
        status == FillStagedCommitStatusV1.COMMITTED || status == FillStagedCommitStatusV1.REPLAYED;
    if (accepted != (record != null && reasonCode == null)
        || (status == FillStagedCommitStatusV1.REJECTED) != (record == null && reasonCode != null)
        || recoveryEvidence != null && status != FillStagedCommitStatusV1.REJECTED) {
      throw new IllegalArgumentException("fill commit status has an invalid payload");
    }
  }
}
