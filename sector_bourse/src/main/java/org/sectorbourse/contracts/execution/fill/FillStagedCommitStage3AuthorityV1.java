// 引导程序持有的 Stage 3 签发权威，仅由现金订单生命周期与成交运行时共享。
// 对象身份即权威：新建实例不会给使用不同实例的运行时授权，签发与打开均按引用比较校验。
// issuePermit 依据上下文、额外所有者参与方和已提交批次证据签发一次性许可。
// open 仅当许可由本精确权威签发时返回私有载荷，否则返回 null。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/**
 * 由引导程序持有的权威，仅由现金订单生命周期及其成交运行时共享。
 *
 * <p>该权威是一个对象身份秘密。创建另一个实例并不会授权 给使用不同实例的运行时发放许可。
 */
public final class FillStagedCommitStage3AuthorityV1 {
  // 默认的对象身份即为该权威；不接受任何值或序列化形式。

  /**
   * 向该权威的持有者签发一张精确的 Stage 3 许可。
   *
   * <p>该许可不是值对象，无法通过其 getter 重建。运行时 在消费之前会校验该权威以及精确的许可实例。
   *
   * @param context 不可变的成交上下文
   * @param participant 精确的额外所有者参与方
   * @param evidence 精确的已提交批次证据
   * @return 精确的一次性许可
   */
  public FillStagedCommitStage3PermitV1 issuePermit(
      FillStagedCommitContextV1 context,
      FillStagedCommitParticipantV1 participant,
      FillStagedCommitStage3EvidenceV1 evidence) {
    return new FillStagedCommitStage3PermitV1(
        this, Objects.requireNonNull(context, "context"), participant, evidence);
  }

  /**
   * 当且仅当该许可由这个精确的权威签发时才打开它。
   *
   * @param permit 由生命周期提供的许可
   * @return 协调器的私有载荷，跨权威许可时为 {@code null}
   */
  public FillStagedCommitStage3PermitPayloadV1 open(FillStagedCommitStage3PermitV1 permit) {
    return permit != null && permit.isIssuedBy(this) ? permit.openPayload() : null;
  }
}
