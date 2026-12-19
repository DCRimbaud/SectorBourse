// 估值候选的稳定就绪状态枚举，决定下游能否进入报价构建。
// QUOTE_CANDIDATE 可在常规保障措施下生成报价；MARK_ONLY 仅作标记不入市；INSUFFICIENT_DATA 表示无法产生可辩护的正估值。

package org.sectorbourse.contracts.valuation;

/** 单个可审计股权估值候选对象的稳定就绪状态。 */
public enum ValuationCandidateStatusV1 {
  /** 该候选对象可在常规保障措施下进入流动性与市场报价构建。 */
  QUOTE_CANDIDATE,

  /** 估值存在，但生命周期或质量证据阻碍了正常的报价构建。 */
  MARK_ONLY,

  /** 无法生成可辩护的正不动点估值。 */
  INSUFFICIENT_DATA
}
