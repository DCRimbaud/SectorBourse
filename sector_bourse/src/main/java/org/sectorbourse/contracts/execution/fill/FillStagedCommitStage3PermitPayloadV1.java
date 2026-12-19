// 仅由权威 open 返回的私有载荷，携带暂存成交上下文、额外所有者参与方和已提交批次证据。
// 不随许可的公开表面传递，仅收到许可不会暴露权限或参与方；构造为包私有且各字段不可为 null。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/**
 * 由 Stage 3 权限为所属协调者打开的私有载荷。
 *
 * <p>此值仅由 {@link FillStagedCommitStage3AuthorityV1#open( FillStagedCommitStage3PermitV1)}
 * 返回。它不会随许可的公开表面携带，因此仅收到 许可并不会暴露该权限或额外的所有者参与者。
 */
public final class FillStagedCommitStage3PermitPayloadV1 {
  private final FillStagedCommitContextV1 context;
  private final FillStagedCommitParticipantV1 participant;
  private final FillStagedCommitStage3EvidenceV1 evidence;

  /** 创建一个由权限拥有的载荷。 */
  FillStagedCommitStage3PermitPayloadV1(
      FillStagedCommitContextV1 context,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    this.context = Objects.requireNonNull(context, "context");
    this.participant = Objects.requireNonNull(participant, "participant");
    this.evidence = Objects.requireNonNull(evidence, "evidence");
  }

  /**
   * 返回暂存的成交上下文。
   *
   * @return 不可变上下文
   */
  public FillStagedCommitContextV1 context() {
    return context;
  }

  /**
   * 返回确切的额外所有者参与者。
   *
   * @return 参与者实例
   */
  public FillStagedCommitParticipantV1 participant() {
    return participant;
  }

  /**
   * 返回已提交的批次证据。
   *
   * @return 不可变证据
   */
  public FillStagedCommitStage3EvidenceV1 evidence() {
    return evidence;
  }
}
