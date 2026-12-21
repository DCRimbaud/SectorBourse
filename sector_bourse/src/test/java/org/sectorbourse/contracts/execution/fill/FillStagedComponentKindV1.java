// 暂存组件候选的稳定种类：市场状态复合体、参与者影响归因记录、成交提交日志条目。
// 枚举值用于候选标识的归属区分，不得增删已有值以保持 ABI 稳定。

package org.sectorbourse.contracts.execution.fill;

/** 单个私有成交暂存组件候选者的稳定种类。 */
public enum FillStagedComponentKindV1 {
  /** 流动性快照、日状态与影响状态的复合体。 */
  MARKET_STATE,

  /** 参与者影响归因记录。 */
  ATTRIBUTION,

  /** 成交提交日志条目。 */
  JOURNAL
}
