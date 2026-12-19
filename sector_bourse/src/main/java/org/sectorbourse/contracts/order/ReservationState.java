// 枚举 ReservationState 表示单个订单预占的生命周期状态。
// 状态流转为 HELD 到 CONSUMED、RELEASED 或 QUARANTINED。
// 边界：QUARANTINED 的预占在复用前必须显式恢复。

package org.sectorbourse.contracts.order;

/** 单个订单预占的生命周期状态。 */
public enum ReservationState {
  /** 预占当前阻塞现金或自有数量。 */
  HELD,

  /** 预占数量已被一笔已完成的成交完全消耗。 */
  CONSUMED,

  /** 预占被释放，未消耗全部剩余容量。 */
  RELEASED,

  /** 预占在复用前需要显式恢复。 */
  QUARANTINED
}
