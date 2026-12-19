// 枚举金融工具的长期生命周期状态。
// 取值：活跃、停牌、待退市、待终止、已结算，以及仅供遗留导入路径的只读状态 LEGACY_PRICE_CONTRACT。
// 后三种状态在 InstrumentSpec 中要求提供终止策略标识。

package org.sectorbourse.contracts.market;

/** 金融工具的长期生命周期状态。 */
public enum InstrumentStatus {
  /** 金融工具处于活跃状态。 */
  ACTIVE,

  /** 金融工具被暂时停牌。 */
  SUSPENDED,

  /** 金融工具待退市。 */
  DELIST_PENDING,

  /** 金融工具待终止。 */
  TERMINATION_PENDING,

  /** 金融工具已结算。 */
  SETTLED,

  /** 为显式遗留导入路径保留的只读状态。 */
  LEGACY_PRICE_CONTRACT
}
