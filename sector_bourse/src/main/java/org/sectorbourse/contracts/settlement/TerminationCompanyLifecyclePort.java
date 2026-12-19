// 终止结算使用的窄生命周期所有者端口，继承共享聚合变更屏障。
// 提供按公司标识查找已提交状态，以及 prepareSettled 预构造最终 SETTLED 转换（需精确匹配当前状态哈希与现金流证据哈希）。
// 发布与回滚必须使用 prepareSettled 返回的同一不透明候选对象，仅在最终现金结算批次保全所有剩余单位时发布。

package org.sectorbourse.contracts.settlement;

import java.util.Optional;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 终止结算所使用的窄生命周期所有者。
 *
 * <p>该端口将已提交的公司状态读取与一个预先构造的最终结算 转换相结合。实现必须使用完全相同的共享聚合屏障，并且仅在 最终现金结算批次已保全所有剩余单位时才发布。
 */
public interface TerminationCompanyLifecyclePort extends MutationBarrierAwareV1 {
  /**
   * 查找一个已提交的公司状态。
   *
   * @param companyId 规范公司标识
   * @return 可选的已提交状态
   */
  Optional<CompanyLifecycleStateV1> find(String companyId);

  /**
   * 准备一个不可变的最终 SETTLED 转换。
   *
   * @param companyId 规范公司标识
   * @param expectedStateHash 当前已提交的精确生命周期哈希
   * @param settlementId 最终结算证据标识
   * @param settlementEvidenceHash 规范现金流证据哈希
   * @param gameDay 非负的结算游戏日
   * @return 不透明的所有者能力
   */
  TerminationCompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay);

  /**
   * 通过引用替换发布一个精确准备好的生命周期候选。
   *
   * @param candidate 由 {@link #prepareSettled} 返回的精确候选
   */
  void publishPrepared(TerminationCompanySettlementCandidate candidate);

  /**
   * 在聚合回滚后恢复一个精确准备好的生命周期候选。
   *
   * @param candidate 由 {@link #prepareSettled} 返回的精确候选
   */
  void rollbackPrepared(TerminationCompanySettlementCandidate candidate);

  /** 不透明的最终公司生命周期发布能力。 */
  interface TerminationCompanySettlementCandidate {
    // 仅由所属生命周期适配器实现的标记能力。
  }
}
