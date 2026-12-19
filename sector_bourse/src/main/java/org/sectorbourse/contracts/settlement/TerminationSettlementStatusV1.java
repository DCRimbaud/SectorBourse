// 单个 NPC 仅现金多头股票终止结算批次的稳定结果枚举。
// APPLIED 表示批次、现金流、队列、份额批次与生命周期转换一次性提交；REPLAYED 表示返回与之前完全相同的已提交批次。
// DEFERRED 表示正现金预算不足以购买一整单位且状态未变；REJECTED 表示校验在任何状态变更前失败。
// CONFLICT 表示命令标识与其他已提交的不同载荷冲突；RECOVERY_REQUIRED 表示可能残留部分发布，需恢复证据。

package org.sectorbourse.contracts.settlement;

/** 单个 NPC 仅现金多头股票结算批次的稳定结果。 */
public enum TerminationSettlementStatusV1 {
  /** 批次、现金流、队列、份额批次（lots）以及最终生命周期转换一次性提交。 */
  APPLIED,

  /** 返回了与之前完全相同的已提交批次，未发生新的变更。 */
  REPLAYED,

  /** 正现金预算不足以购买一整单位，状态未发生任何变化。 */
  DEFERRED,

  /** 在任何状态变更之前校验失败。 */
  REJECTED,

  /** 命令标识与另一个已提交的不同载荷冲突。 */
  CONFLICT,

  /** 可能残留部分发布，需要恢复证据。 */
  RECOVERY_REQUIRED
}
