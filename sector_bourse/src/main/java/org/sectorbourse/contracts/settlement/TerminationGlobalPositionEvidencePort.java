// 查询全公司剩余多头持仓的窄化已提交证据端口，持仓所有权仍在账户/投资组合存储
// hasOutstandingLongPosition 仅暴露布尔型结算围栏，按公司状态哈希做乐观校验并可排除指定账户的已提交批次
// 返回 true 表示至少存在一个剩余多头批次，用于判定公司生命周期能否变为全局已结算

package org.sectorbourse.contracts.settlement;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 用于查询全公司剩余多头持仓的窄化已提交证据端口。
 *
 * <p>持仓的所有者仍是账户/投资组合存储。此端口仅暴露布尔型 结算围栏，用于决定公司生命周期是否可以变为全局已结算。
 */
public interface TerminationGlobalPositionEvidencePort extends MutationBarrierAwareV1 {
  /**
   * 返回是否仍有任何账户在该标的上持有已提交的多头持仓。
   *
   * @param companyId 规范的 NPC 公司身份
   * @param instrumentId 股票标的身份
   * @param expectedCompanyStateHash 精确的已提交公司状态哈希
   * @param excludedAccountId 其已提交批次被排除在查询之外的账户
   * @return 当至少存在一个剩余多头批次时为 {@code true}
   */
  boolean hasOutstandingLongPosition(
      String companyId,
      String instrumentId,
      String expectedCompanyStateHash,
      String excludedAccountId);
}
