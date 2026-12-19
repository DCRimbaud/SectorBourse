// 成交暂存日志端口：准备、提交、回滚、丢弃日志候选，并按幂等键或成交标识查找已提交条目与记录。
// prepare 接收不可变日志条目与完全预构建的已提交记录；commit 发布已准备候选，可能返回先前已提交结果。
// rollback 默认委托 discard，将候选恢复到捕获的先前状态；discard 为幂等操作。
// 继承 MutationBarrierAwareV1，实现须遵守变更屏障约束；查找方法返回 Optional，未命中为空。

package org.sectorbourse.contracts.execution.fill;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 用于成交幂等性与已提交记录查找的窄化暂存日志端口。 */
public interface FillStagedJournalPort extends MutationBarrierAwareV1 {
  /**
   * 准备一条日志条目及其未来的已提交记录。
   *
   * @param entry 不可变的日志标识
   * @param record 完全预构建的已提交成交记录
   * @return 已准备或已拒绝的组件结果
   */
  FillStagedComponentResultV1 prepare(FillJournalEntryV1 entry, FillStagedCommitRecordV1 record);

  /**
   * 发布一个已准备的日志候选。
   *
   * @param candidate 不透明的已准备候选
   * @return 已提交、先前已提交或已拒绝的结果
   */
  FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate);

  /**
   * 将一个已提交候选恢复到其捕获的先前状态。
   *
   * @param candidate 此前由该所有者发布的精确候选
   * @return 已丢弃或已处于丢弃状态的组件结果
   */
  default FillStagedComponentResultV1 rollback(FillStagedComponentCandidateV1 candidate) {
    return discard(candidate);
  }

  /**
   * 丢弃一个已准备的日志候选。
   *
   * @param candidate 不透明的已准备候选
   * @return 幂等丢弃、先前提交或拒绝
   */
  FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate);

  /**
   * 按幂等键查找一条已提交的日志条目。
   *
   * @param journalIdempotencyKey 稳定的日志键
   * @return 可选的已提交条目
   */
  Optional<FillJournalEntryV1> findByKey(String journalIdempotencyKey);

  /**
   * 按成交标识查找一条已提交的日志条目。
   *
   * @param fillId 稳定的成交标识
   * @return 可选的已提交条目
   */
  Optional<FillJournalEntryV1> findByFillId(String fillId);

  /**
   * 查找与日志键关联的已提交记录。
   *
   * @param journalIdempotencyKey 稳定的日志键
   * @return 可选的已提交成交记录
   */
  Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey);
}
