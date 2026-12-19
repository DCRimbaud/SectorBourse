/*
 * 职责：枚举完整候选记录与旧前缀归档封条的比对结论。
 * 边界：只表达无重叠、精确匹配或身份/摘要冲突，不携带旧市场状态或完整记录。
 * 失败语义：任一身份部分重叠或记录摘要不同都只能归为冲突，不能视为可重播。
 */
package org.sectorbourse.contracts.execution.fill;

/** 成交提交请求与归档封条的稳定匹配结论。 */
public enum FillStagedCommitArchiveMatchV1 {
  /** 候选的 journal、fill 与 ledger 交易身份都未出现在归档中。 */
  ABSENT,

  /** 三类身份指向同一封条且完整记录与前后市场摘要均一致。 */
  EXACT_MATCH,

  /** 任一身份命中归档，但存在部分重叠、跨封条绑定或完整摘要差异。 */
  CONFLICT
}
