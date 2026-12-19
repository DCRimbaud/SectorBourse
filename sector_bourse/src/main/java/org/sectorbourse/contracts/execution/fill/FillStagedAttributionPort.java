// 参与者影响归因记录的窄化暂存端口，继承变更屏障感知契约。
// prepare 接收不可变 FillParticipantImpactRecordV1，返回已准备或已拒绝结果；commit 发布候选并区分已提交与先前已提交。
// rollback 默认委托 discard；discard 幂等，可能返回先前提交结果。
// find 按稳定记录标识查找已提交记录，找不到返回空 Optional。

package org.sectorbourse.contracts.execution.fill;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 用于不可变参与者影响归因记录的窄化暂存端口。 */
public interface FillStagedAttributionPort extends MutationBarrierAwareV1 {
  /**
   * 准备一条私有归因记录。
   *
   * @param record 不可变归因记录
   * @return 已准备或已拒绝的组件结果
   */
  FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record);

  /**
   * 发布一条已准备的归因候选记录。
   *
   * @param candidate 不透明的已准备候选记录
   * @return 已提交、先前已提交或已拒绝的结果
   */
  FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate);

  /**
   * 将一条已提交的候选记录恢复到其捕获的先前状态。
   *
   * @param candidate 此所有者先前发布的精确候选记录
   * @return 已丢弃或已处于丢弃状态的组件结果
   */
  default FillStagedComponentResultV1 rollback(FillStagedComponentCandidateV1 candidate) {
    return discard(candidate);
  }

  /**
   * 丢弃一条已准备的归因候选记录。
   *
   * @param candidate 不透明的已准备候选记录
   * @return 幂等丢弃、先前提交或拒绝
   */
  FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate);

  /**
   * 按稳定标识查找一条已提交的归因记录。
   *
   * @param participantImpactRecordId 稳定记录标识
   * @return 可选的已提交记录
   */
  Optional<FillParticipantImpactRecordV1> find(String participantImpactRecordId);
}
