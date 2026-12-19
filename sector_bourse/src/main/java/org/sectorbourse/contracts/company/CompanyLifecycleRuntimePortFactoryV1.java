/*
 * 职责：使用运行时共享屏障、目录和初始快照创建公司生命周期运行时端口。
 * 边界：工厂不持有业务状态；返回的端口必须与传入屏障完全同一实例。
 */
package org.sectorbourse.contracts.company;

import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** 公司生命周期运行时端口工厂。 */
public interface CompanyLifecycleRuntimePortFactoryV1 {
  /** 创建与运行时共享同一屏障的公司生命周期端口。 */
  CompanyLifecycleRuntimePortV1 create(
      MutationBarrierV1 mutationBarrier,
      CompanyCatalogV1 companyCatalog,
      CompanyLifecycleSnapshotV1 initialSnapshot);
}
