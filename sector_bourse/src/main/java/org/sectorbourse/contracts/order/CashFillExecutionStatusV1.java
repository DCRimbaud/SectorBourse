// 现金成交执行的四种稳定终态枚举。
// COMMITTED 表示一次性原子提交；REPLAYED 表示相同成交已提交且无变更；REJECTED 表示发布前失败；RECOVERY_REQUIRED 表示发布后校验失败需显式恢复。

package org.sectorbourse.contracts.order;

/** 单笔窄口径现金成交执行的稳定结果。 */
public enum CashFillExecutionStatusV1 {
  /** 成交、订单、预占、批次与账本一次性提交。 */
  COMMITTED,

  /** 相同成交已提交，直接返回且未做任何变更。 */
  REPLAYED,

  /** 校验或暂存发布失败，未发生预期的领域发布。 */
  REJECTED,

  /** 发布后校验失败，需要显式恢复。 */
  RECOVERY_REQUIRED
}
