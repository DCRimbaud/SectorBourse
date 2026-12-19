// 暴露所属聚合变更屏障的端口契约。
// mutationBarrier() 必须返回非空的 MutationBarrierV1 实例，且同一聚合的读写方共享同一实例。

package org.sectorbourse.contracts.runtime;

/** 暴露其所参与的精确变更屏障的端口的契约。 */
public interface MutationBarrierAwareV1 {
  /**
   * 返回此端口所使用的精确屏障实例。
   *
   * @return 非空的变更屏障
   */
  MutationBarrierV1 mutationBarrier();
}
