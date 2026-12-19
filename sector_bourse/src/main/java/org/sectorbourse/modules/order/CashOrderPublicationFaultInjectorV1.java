/*
 * 职责：用于重点第 3 阶段原子性测试的包私有故障注入挂钩。
 * 边界：订单、预占、事件和成交必须保持引用闭合；失败时恢复所有 owner，不得发布半订单。
 */
package org.sectorbourse.modules.order;

/** 用于重点第 3 阶段原子性测试的包私有故障注入挂钩。 */
interface CashOrderPublicationFaultInjectorV1 {
  /**
   * 当达到配置的故障点时抛出。
   *
   * @param point 已到达发布点
   */
  void check(CashOrderPublicationFaultPointV1 point);
}
