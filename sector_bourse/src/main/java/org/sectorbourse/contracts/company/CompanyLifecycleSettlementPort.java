// 公司生命周期结算端口：在退市候选与最终结算之间提交生命周期状态。
// 实现必须校验公司状态哈希和保存代际；结算重复执行或状态迁移失败不得改写已提交证据。
package org.sectorbourse.contracts.company;

import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 仅供 NPC 公司最终结算转换使用的窄化暂存生命周期接口。
 *
 * <p>生命周期所有者在共享变更屏障下预先构造完整状态和只追加事件。调用方可以发布或回滚确切的候选对象，但不能直接修改 生命周期。 生命周期。
 */
public interface CompanyLifecycleSettlementPort extends MutationBarrierAwareV1 {
  /**
   * 查找一条已提交的公司状态。
   *
   * @param companyId 规范的公司标识
   * @return 可选的已提交状态
   */
  Optional<CompanyLifecycleStateV1> find(String companyId);

  /**
   * 准备一条最终结算转换但不发布它。
   *
   * @param companyId 规范的公司标识
   * @param expectedStateHash 当前已提交的确切生命周期哈希
   * @param settlementId 稳定的结算幂等标识
   * @param settlementEvidenceHash 规范的现金流证据哈希
   * @param gameDay 非负的结算游戏日
   * @return 不透明的生命周期发布能力
   */
  CompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay);

  /**
   * 发布一条确切的已准备结算转换。
   *
   * @param candidate 由 {@link #prepareSettled} 返回的确切候选对象
   */
  void publishPrepared(CompanySettlementCandidate candidate);

  /**
   * 在聚合回滚后恢复确切的候选前生命周期状态。
   *
   * @param candidate 由 {@link #prepareSettled} 返回的确切候选对象
   */
  void rollbackPrepared(CompanySettlementCandidate candidate);

  /** 由生命周期所有者实现的不透明生命周期发布能力。 */
  interface CompanySettlementCandidate {
    // 仅作为标记能力。
  }
}
