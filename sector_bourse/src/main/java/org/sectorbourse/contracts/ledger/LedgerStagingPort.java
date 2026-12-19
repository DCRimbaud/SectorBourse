// 私有账本候选的两阶段暂存端口：prepare 校验并构建候选，commit 仅由协调者在全部跨域候选通过验证后调用。
// prepare 以事务标识做幂等重放，复用全局标识但内容不同或标识被他人占用则拒绝；discard 幂等且无公共效果。
// 不变量：prepare、discard 及一切失败路径对公共快照、投影、哈希和索引读取不可见。
// 预期账本版本为目标账户分区的已提交事务计数，空分区从零开始；findCommittedTransaction 是重放证明的必要读取。

package org.sectorbourse.contracts.ledger;

import java.util.Optional;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 私有账本候选的窄化两阶段端口。
 *
 * <p>预期账本版本是目标账户分区的已提交事务计数。空 分区从版本零开始。预期代次是拥有当前内存中账本状态的固定宽度十位保存 代次。实现必须保持 prepare、 discard
 * 以及所有失败的操作对公共快照、投影、哈希和 索引读取不可见。只有协调者可以在所有 跨域候选通过验证后调用 {@link #commit(LedgerStagingToken)}。
 */
public interface LedgerStagingPort extends MutationBarrierAwareV1 {
  /**
   * 校验一个事务并构建私有候选。
   *
   * <p>以相同载荷重试同一事务标识会返回相同的令牌。复用 任一全局标识但内容不同，或使用已被另一账户拥有的标识， 都会被拒绝。
   *
   * @param transaction candidate 已提交的账本事务
   * @param expectedGenerationId current 十位保存代次
   * @param expectedLedgerVersion current 目标账户已提交事务计数
   * @return prepared、replay 或 rejected 的暂存结果
   */
  LedgerStagingResult prepare(
      LedgerTransaction transaction,
      GenerationId expectedGenerationId,
      LedgerPartitionVersion expectedLedgerVersion);

  /**
   * 发布一个已准备的候选或返回其原始已提交结果。
   *
   * <p>对同一令牌重复此调用会返回相同结果，且不会发布两次。 未知、已丢弃、过期或标识冲突的候选会被拒绝。
   *
   * @param token opaque 已准备的暂存令牌
   * @return committed 或 rejected 的暂存结果
   */
  LedgerStagingResult commit(LedgerStagingToken token);

  /**
   * 丢弃一个已准备的候选，不产生公共账本效果。
   *
   * @param token opaque 已准备的暂存令牌
   * @return 幂等 discard、先前 commit 或拒绝结果
   */
  LedgerStagingResult discard(LedgerStagingToken token);

  /**
   * 返回一个账户分区当前的已提交事务计数。
   *
   * @param accountId 稳定的账户标识
   * @return 当前已提交的分区版本
   * @throws NullPointerException 如果 {@code accountId} 为 {@code null}
   */
  LedgerPartitionVersion currentVersion(String accountId);

  /**
   * 按所有者和事务标识查找已提交的事务。
   *
   * <p>此读取是重放证明的一部分：仅凭日志记录本身不足以 断言其账本事务已提交。
   *
   * @param accountId 稳定的所有者账户标识
   * @param transactionId 稳定的账本事务标识
   * @return 存在时的精确已提交事务
   * @throws NullPointerException 如果任一参数为 {@code null}
   */
  Optional<LedgerTransaction> findCommittedTransaction(String accountId, String transactionId);
}
