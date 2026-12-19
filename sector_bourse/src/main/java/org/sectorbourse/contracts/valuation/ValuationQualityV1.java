// 估值数据质量分级枚举：从高到低为高置信、降级、稀疏证据与证据不足。
// 契约：质量分级独立于市场可交易状态，证据不足时不得产出正向候选。

package org.sectorbourse.contracts.valuation;

/** 数据质量分类，独立于市场可交易状态。 */
public enum ValuationQualityV1 {
  /** 多种方法和生命周期证据支持高置信度估值。 */
  HIGH,

  /** 估值可用，但一个或多个政策质量维度已降级。 */
  MEDIUM,

  /** 估值可审计，但依赖稀疏或受限的证据。 */
  LOW,

  /** 无法从所提供的证据中推导出任何正向候选。 */
  INSUFFICIENT
}
