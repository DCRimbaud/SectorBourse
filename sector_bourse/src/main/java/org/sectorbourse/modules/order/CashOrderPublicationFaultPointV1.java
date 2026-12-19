/*
 * 职责：缩小第 3 阶段聚合发布路径内的测试故障点。
 * 边界：订单、预占、事件和成交必须保持引用闭合；失败时恢复所有 owner，不得发布半订单。
 */
package org.sectorbourse.modules.order;

/** 缩小第 3 阶段聚合发布路径内的测试故障点。 */
enum CashOrderPublicationFaultPointV1 {
  /** 头寸手数已公布，但总数仍是暂定的。 */
  AFTER_LOTS_PUBLISH,

  /** 订单/预订/活动状态已发布，但总数仍是暂定的。 */
  AFTER_ORDER_PUBLISH,

  /** 分类帐的出版是暂定的。 */
  AFTER_LEDGER_COMMIT,

  /** 每个业主都已公布，但结果尚未最终确定。 */
  BEFORE_FINALIZE
}
