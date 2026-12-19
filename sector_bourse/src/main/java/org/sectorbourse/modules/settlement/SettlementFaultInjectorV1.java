/*
 * 职责：用于沉降发布边界的仅测试断层挂钩。
 * 边界：终止结算要求公司、报价、批次和账本引用闭合；失败不得发布半结算或孤儿预占。
 */
package org.sectorbourse.modules.settlement;

/** 用于沉降发布边界的仅测试断层挂钩。 */
interface SettlementFaultInjectorV1 {
  /**
   * 当达到配置的故障时抛出。
   *
   * @param point 已达到发布边界
   */
  void check(SettlementFaultPointV1 point);
}
