// 估值方法类型枚举：标识现金流资本化、收入资本化与每股净资产三类独立方法。
// 契约：多种方法可共同贡献同一候选对象，枚举值跨版本保持稳定，不得重命名或删除。

package org.sectorbourse.contracts.valuation;

/** 可能共同贡献于同一候选对象的独立估值方法。 */
public enum ValuationMethodKindV1 {
  /** 按调整后的市现率倍数对年化经营现金流进行资本化。 */
  OPERATING_CASH_FLOW,

  /** 按明确的市销率倍数对年化收入进行资本化。 */
  REVENUE,

  /** 经政策折减调整后的净资产，并按流通股每股表示。 */
  BOOK_VALUE
}
