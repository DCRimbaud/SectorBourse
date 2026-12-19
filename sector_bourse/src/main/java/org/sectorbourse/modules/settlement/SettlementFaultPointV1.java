/*
 * 职责：原子终止结算回调内的仅测试故障位置。
 * 边界：终止结算要求公司、报价、批次和账本引用闭合；失败不得发布半结算或孤儿预占。
 */
package org.sectorbourse.modules.settlement;

/** 原子终止结算回调内的仅测试故障位置。 */
enum SettlementFaultPointV1 {
  /** 在调用账本原子批次之前。 */
  BEFORE_LEDGER,

  /** 当暂定账本候选在回调中变得可见之后。 */
  AFTER_LEDGER,

  /** 准备好位置后，批次就会被公布。 */
  AFTER_LOTS,

  /** 终端存储候选发布后。 */
  AFTER_STORE,

  /** 最终公司生命周期候选人发布后。 */
  AFTER_COMPANY,

  /** 就在回调返回成功之前。 */
  BEFORE_FINALIZE
}
