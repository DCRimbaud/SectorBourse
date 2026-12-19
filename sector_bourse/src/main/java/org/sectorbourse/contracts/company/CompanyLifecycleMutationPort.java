// 公司生命周期变更端口：把观察批次应用到公司注册表。
// 实现必须保证状态、事件和批次记录同批提交；版本或代际冲突不得留下部分变更。
package org.sectorbourse.contracts.company;

/** 与游戏无关的 NPC 公司生命周期的窄化变更端口。 */
public interface CompanyLifecycleMutationPort {
  /**
   * 在版本化生命周期策略下应用一个规范化观测批次。
   *
   * @param batch 规范化观测批次
   * @param policy 生命周期策略
   * @return 已应用、已重放、冲突或被拒绝的结果
   */
  CompanyLifecycleMutationResultV1 observe(
      CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy);
}
