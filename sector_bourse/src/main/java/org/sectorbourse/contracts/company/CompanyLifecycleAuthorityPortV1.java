/*
 * 职责：把公司生命周期命令与规范快照读取抽象为可注入的权威端口。
 * 边界：只定义值型 DTO 接口，不包含游戏 API、JNI 或业务状态。
 * 失败语义：任一命令或快照不一致都必须显式失败，不得以空状态回退。
 */
package org.sectorbourse.contracts.company;

import java.util.Collections;
import java.util.Optional;

/** 公司生命周期权威端口。 */
public interface CompanyLifecycleAuthorityPortV1 {
  /** 应用一个观察批次。 */
  CompanyLifecycleMutationResultV1 observe(
      CompanyCatalogV1 catalog, CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy);

  /** 安装一份完整规范快照。 */
  void installSnapshot(CompanyLifecycleSnapshotV1 snapshot, CompanyCatalogV1 catalog);

  /** 读取当前规范快照；尚未安装时为空。 */
  Optional<CompanyLifecycleSnapshotV1> readSnapshot();

  /**
   * 读取公司日观察装配所需的最小上下文。
   *
   * <p>默认实现只回退到完整快照中的状态列表，生产 live 适配器覆盖为轻量 ABI159。
   */
  default CompanyDailyObservationContextV1 readDailyObservationContext() {
    return new CompanyDailyObservationContextV1(
        readSnapshot()
            .map(CompanyLifecycleSnapshotV1::states)
            .orElse(Collections.<CompanyLifecycleStateV1>emptyList()),
        Optional.empty());
  }

  /** 标记工具已经结算。 */
  CompanyLifecycleMutationResultV1 markSettled(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy);

  /** 在稳定窗口后显式解决所有权审查。 */
  CompanyLifecycleMutationResultV1 resolveOwnership(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy);

  /** 准备最终结算候选，但不发布。 */
  CompanyLifecycleSettlementPort.CompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay);

  /** 发布已准备候选。 */
  void publishPrepared(CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate);

  /** 回滚已经发布的候选。 */
  void rollbackPrepared(CompanyLifecycleSettlementPort.CompanySettlementCandidate candidate);
}
