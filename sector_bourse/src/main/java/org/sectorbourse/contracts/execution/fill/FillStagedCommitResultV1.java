// FillStagedCommit 协调器调用的只读结果契约，不提供公开的成功构造入口。
// status 为稳定顶层状态；record 仅在已提交或重放时存在，reasonCode 仅在拒绝时存在。
// guarantee 显式声明证据范围；发布歧义时通过 recoveryEvidence 提供恢复证据。
// 运行时只返回协调器签发的已提交或重放结果，调用者可自行实现该接口。

package org.sectorbourse.contracts.execution.fill;

import java.util.Optional;

/**
 * 一次 FillStagedCommit 协调器调用的只读结果。
 *
 * <p>不暴露任何公开的具体成功构造入口。调用者可以实现此 接口，但受支持的运行时只返回由协调器签发的已提交或重放 结果。
 */
public interface FillStagedCommitResultV1 {
  /**
   * 返回稳定的结果状态。
   *
   * @return 稳定的结果状态
   */
  FillStagedCommitStatusV1 status();

  /**
   * 当存在时返回已提交或重放记录。
   *
   * @return 可选的已提交或重放记录
   */
  Optional<FillStagedCommitRecordV1> record();

  /**
   * 当存在时返回拒绝原因。
   *
   * @return 可选的拒绝原因
   */
  Optional<FillStagedCommitReasonCodeV1> reasonCode();

  /**
   * 返回显式的证据范围。
   *
   * @return 证据范围
   */
  FillStagedCommitGuaranteeV1 guarantee();

  /**
   * 当发生最终发布歧义时返回恢复证据。
   *
   * @return 可选的恢复证据
   */
  Optional<FillStagedRecoveryEvidenceV1> recoveryEvidence();
}
