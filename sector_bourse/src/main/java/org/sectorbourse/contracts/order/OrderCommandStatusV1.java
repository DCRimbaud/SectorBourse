// 单个订单生命周期命令的稳定结果类别枚举。
// 取值覆盖接受、重放、更新、取消、过期、需恢复与拒绝；RECOVERY_REQUIRED 表示发布已回滚但仍需显式恢复证据。

package org.sectorbourse.contracts.order;

/** 单个订单生命周期命令的稳定结果类别。 */
public enum OrderCommandStatusV1 {
  /** 新订单已提交。 */
  ACCEPTED,

  /** 返回了完全相同的先前命令，未产生新的变更。 */
  REPLAYED,

  /** 更新了非终态的订单状态。 */
  UPDATED,

  /** 订单已取消，其预占已释放。 */
  CANCELLED,

  /** DAY 订单已过期，其预占已释放。 */
  EXPIRED,

  /** 发布已回滚，但仍需显式的恢复证据。 */
  RECOVERY_REQUIRED,

  /** 命令被拒绝，未产生变更。 */
  REJECTED
}
