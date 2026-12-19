// 一次 Stage 3 成交发布的不透明许可，只能由引导程序持有的权威创建。
// 由协调器最终发布调用按对象身份消费；值等价许可、其他权威签发的许可均不可替代。
// 有意不暴露权限、上下文、参与方、证据或发布方法，仅公开最小路由标识 instrumentId。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/**
 * 用于一次 Stage 3 填充发布的不透明许可。
 *
 * <p>该许可只能由 bootstrap 持有的 {@link FillStagedCommitStage3AuthorityV1} 创建。 它由协调器的最终发布调用按对象身份消费。它有意
 * 不暴露任何权限、上下文、参与者、证据或发布方法。某个上下文、某个 值等价的许可，或来自其他权限的许可，都不能替代这个确切的 已签发对象。
 */
public final class FillStagedCommitStage3PermitV1 {
  private final FillStagedCommitStage3AuthorityV1 authority;
  private final FillStagedCommitStage3PermitPayloadV1 payload;

  /**
   * 通过 bootstrap 权限创建许可。
   *
   * @param authority 签发该许可的确切权限
   * @param context 不可变的填充上下文
   * @param participant 确切的额外所有者参与者
   * @param evidence 确切的已提交批次证据
   */
  FillStagedCommitStage3PermitV1(
      FillStagedCommitStage3AuthorityV1 authority,
      FillStagedCommitContextV1 context,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    this.authority = Objects.requireNonNull(authority, "authority");
    this.payload =
        new FillStagedCommitStage3PermitPayloadV1(
            Objects.requireNonNull(context, "context"),
            Objects.requireNonNull(participant, "participant"),
            Objects.requireNonNull(evidence, "evidence"));
  }

  /** 返回该许可是否由确切的权限签发。 */
  boolean isIssuedBy(FillStagedCommitStage3AuthorityV1 expected) {
    return authority == expected;
  }

  /** 为签发权限打开私有载荷。 */
  FillStagedCommitStage3PermitPayloadV1 openPayload() {
    return payload;
  }

  /**
   * 在不暴露许可载荷的情况下返回最小路由标识。
   *
   * @return 可见 ASCII 的工具标识
   */
  public String instrumentId() {
    return payload.context().instrumentId();
  }
}
