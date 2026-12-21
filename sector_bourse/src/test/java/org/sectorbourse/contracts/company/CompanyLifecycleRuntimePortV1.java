/*
 * 职责：组合公司生命周期只读、变更、结算和快照能力，作为运行时的单一端口。
 * 边界：实现只能转发已提交权威或缓存其规范快照，不保留第二套业务规则。
 */
package org.sectorbourse.contracts.company;

/** 公司生命周期运行时端口。 */
public interface CompanyLifecycleRuntimePortV1
    extends CompanyLifecycleMutationPort,
        CompanyLifecycleRegistryPort,
        CompanyLifecycleSettlementPort {
  /** 返回完整规范快照。 */
  CompanyLifecycleSnapshotV1 captureSnapshot();

  /** 绑定实际权威端口。 */
  void bindAuthority(CompanyLifecycleAuthorityPortV1 authority);
}
