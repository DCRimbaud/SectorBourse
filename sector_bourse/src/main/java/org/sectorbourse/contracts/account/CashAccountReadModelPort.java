// 现金账户读模型契约：从共享聚合屏障读取已提交账本与持仓批次。
// 返回证据必须绑定账户代际、账本版本与哈希、持仓批次载荷；不得读取未发布候选或界面估值。
package org.sectorbourse.contracts.account;

import java.util.List;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 对已提交现金账户状态的只读访问。
 *
 * <p>实现必须在每次读取时获取共享聚合屏障。绝不能从 UI 状态或未发布的候选项复制值。 绝不能从 UI 状态或未发布的候选项复制值。
 */
public interface CashAccountReadModelPort extends MutationBarrierAwareV1 {
  /**
   * 返回一个已提交的现金账户快照。
   *
   * @param accountId 稳定的账户标识
   * @return 已提交的账户快照
   */
  CashAccountSnapshotV1 snapshot(String accountId);

  /**
   * 返回一个账户的已提交持仓批次。
   *
   * @param accountId 稳定的账户标识
   * @return 不可变的批次列表
   */
  List<PositionLotV1> positions(String accountId);

  /**
   * 重新校验所提供的快照是否完全绑定到当前已提交的账本和批次状态。
   *
   * <p>实现必须获取共享聚合屏障，并重新计算规范账本 证据和由批次推导的持仓价值。它们不得信任调用方提供的哈希或值。
   *
   * @param snapshot 待重新校验的快照
   * @return 稳定的证据验证状态
   * @throws NullPointerException 如果 {@code snapshot} 为 {@code null}
   */
  CashAccountEvidenceStatusV1 verifyEvidence(CashAccountSnapshotV1 snapshot);
}
