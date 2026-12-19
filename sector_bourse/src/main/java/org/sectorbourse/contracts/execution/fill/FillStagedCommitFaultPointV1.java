// 枚举分阶段成交提交流程中最终发布边界之前的普通故障注入点。
// 覆盖账本暂存准备前后、市场/归属/日志候选构建、最终回调内各发布之后以及第一个最终发布操作之前共十个位置。
// 仅用于测试注入，不得映射到生产控制流。

package org.sectorbourse.contracts.execution.fill;

/** 最终发布边界之前的普通故障注入点。 */
public enum FillStagedCommitFaultPointV1 {
  /** 紧接在账本暂存准备之前。 */
  BEFORE_LEDGER_PREPARE,

  /** 在账本暂存准备之后、市场候选构建之前。 */
  AFTER_LEDGER_PREPARE,

  /** 在市场候选构建之后。 */
  AFTER_MARKET_CANDIDATE,

  /** 在归属候选构建之后。 */
  AFTER_ATTRIBUTION_CANDIDATE,

  /** 在日志候选构建之后。 */
  AFTER_JOURNAL_CANDIDATE,

  /** 在最终回调内市场状态候选发布之后。 */
  AFTER_MARKET_PUBLISH,

  /** 在最终回调内归属候选发布之后。 */
  AFTER_ATTRIBUTION_PUBLISH,

  /** 在最终回调内日志候选发布之后。 */
  AFTER_JOURNAL_PUBLISH,

  /** 在最终回调内附加的 Stage 3 所有者发布之后。 */
  AFTER_ADDITIONAL_OWNER_PUBLISH,

  /** 紧接在第一个最终发布操作之前。 */
  BEFORE_FINAL_PUBLISH
}
