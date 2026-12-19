// 单次跨所有者聚合提交的窄化端口：在共享聚合屏障租约内原子执行账本批次与发布回调，
// 准备、发布、终结不可拆分为独立步骤；回调失败时回滚回调与账本候选两者。
// 提交前重新检查代次、账户版本与已准备索引；不提供物理崩溃持久性。
// 另提供 currentVersion 与 findCommittedTransaction 用于重放证明。

package org.sectorbourse.contracts.ledger;

import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 针对单次跨所有者聚合提交的窄化、不可分割的发布能力。
 *
 * <p>实现会获取确切的共享屏障，构建每个账本候选，发布 账本与回调持有的所有者引用，并在释放该屏障之前完成或恢复完整的 聚合。调用方无法将准备、发布和
 * 终结拆分为可单独调用的步骤。此端口不提供物理崩溃 持久性。
 */
public interface LedgerAtomicStagingPort extends MutationBarrierAwareV1 {
  /**
   * 原子地执行一个完整账本批次和一次跨所有者发布回调。
   *
   * <p>回调在聚合屏障保持持有期间运行。实现会在调用回调之前发布一个 私有账本候选，并在返回成功之前重新检查代次、账户 版本以及每个已准备的索引。任何回调失败都会导致
   * 回调和账本候选两者被回滚。
   *
   * @param requests 非空的、完全构建的带围栏事务批次
   * @param publication 预先构建的非账本发布回调
   * @return 已提交、已重放、已拒绝或需要恢复的结果
   * @throws NullPointerException 如果参数或请求元素为 {@code null}
   * @throws IllegalArgumentException 如果 {@code requests} 为空
   */
  LedgerAtomicCommitResultV1 executeAtomically(
      List<LedgerAtomicTransactionRequestV1> requests, LedgerAtomicPublicationV1 publication);

  /**
   * 返回当前已提交的账户分区版本。
   *
   * @param accountId 稳定的账户标识
   * @return 当前版本
   */
  LedgerPartitionVersion currentVersion(String accountId);

  /**
   * 查找一个已提交的事务作为重放证明。
   *
   * @param accountId 稳定的账户标识
   * @param transactionId 稳定的事务标识
   * @return 可选的已提交事务
   */
  Optional<LedgerTransaction> findCommittedTransaction(String accountId, String transactionId);

  /**
   * 返回确切的聚合屏障。
   *
   * @return 聚合屏障
   */
  @Override
  MutationBarrierV1 mutationBarrier();
}
