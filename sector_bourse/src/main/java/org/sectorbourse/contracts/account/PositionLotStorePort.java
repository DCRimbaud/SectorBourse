// 持仓批次持久化端口：按账户版本准备、发布和回滚批次候选。
// 读取必须持有共享聚合屏障；过期候选、回滚失败和部分发布必须失败关闭。
package org.sectorbourse.contracts.account;

import java.util.List;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 由成交撮合协调器使用的已提交持仓批次存储的窄接口。
 *
 * <p>此端口不是 UI 变更入口。成交适配器必须在发布一份预构建的批次列表之前完成账本和订单的 预校验，并持有与账本和订单所有者相同的聚合 屏障。
 */
public interface PositionLotStorePort extends MutationBarrierAwareV1 {
  /**
   * 返回一份已提交的账户批次列表。
   *
   * @param accountId 稳定的账户标识
   * @return 不可变的批次列表
   */
  List<PositionLotV1> lots(String accountId);

  /**
   * 发布一份完全预校验的已提交批次列表。
   *
   * @param accountId 稳定的账户标识
   * @param expectedCommittedVersion 调用方期望的已提交账本版本
   * @param committedLots 完整的替换批次列表
   */
  void commitLots(
      String accountId, long expectedCommittedVersion, List<PositionLotV1> committedLots);

  /**
   * 返回某个账户最后一次已提交的批次发布版本。
   *
   * @param accountId 稳定的账户标识
   * @return 非负的已提交版本
   */
  long committedVersion(String accountId);

  /**
   * 返回当前已提交批次列表的确定性载荷哈希。
   *
   * @param accountId 稳定的账户标识
   * @return 小写 SHA-256 载荷哈希
   */
  String committedPayloadHash(String accountId);

  /**
   * 构建一份私有的批次发布候选，包括其载荷哈希。
   *
   * @param accountId 稳定的账户标识
   * @param expectedCommittedVersion 期望的下一个已提交版本
   * @param committedLots 完整的替换批次列表
   * @return 不透明的预构建发布候选
   */
  PositionLotCandidate prepareLots(
      String accountId, long expectedCommittedVersion, List<PositionLotV1> committedLots);

  /**
   * 仅通过引用赋值发布一份预构建的批次候选。
   *
   * @param candidate 由 {@link #prepareLots} 返回的确切候选
   */
  void publishPrepared(PositionLotCandidate candidate);

  /**
   * 将一份已发布的候选回滚到其捕获的先前批次快照。
   *
   * @param candidate 由 {@link #prepareLots} 返回的确切候选
   */
  void rollbackPrepared(PositionLotCandidate candidate);

  /**
   * 在聚合回滚期间恢复一份确切的先前批次快照。
   *
   * <p>此方法仅在调用方持有相同聚合屏障且 正在立即撤销一次试探性现金订单发布时才有效。
   *
   * @param accountId 稳定的账户标识
   * @param restoredVersion 先前的已提交版本
   * @param restoredLots 确切的先前批次列表
   */
  void rollbackLots(String accountId, long restoredVersion, List<PositionLotV1> restoredLots);

  /** 不透明的持仓批次发布能力。 */
  interface PositionLotCandidate {
    // 仅由拥有该存储的实现实现的标记能力。
  }
}
