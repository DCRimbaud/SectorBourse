// 估值候选对象的稳定机器可读解释码：覆盖方法可用性、覆盖缺口、相对倍数、生命周期与中断证据。
// 契约：枚举值一经发布不得重命名或删除，新增只能追加，供下游按码做确定性分支。
// 语义：覆盖类码表示缺失观测不得按零解释；溢出与越界码标记定点计算失败而非静默截断。
// 边界：仅描述解释原因，不携带数值，不参与估值计算本身。

package org.sectorbourse.contracts.valuation;

/** 附加于估值候选对象的稳定机器可读解释。 */
public enum ValuationReasonCodeV1 {
  /** 收入与维护费用覆盖完整，且正经营现金流已被估值。 */
  OPERATING_CASH_FLOW_AVAILABLE,

  /** 至少缺少一条收入观测，因此已知的部分和未被当作零处理。 */
  INCOME_COVERAGE_PARTIAL,

  /** 至少缺少一条维护费用观测，因此未从部分成本推断收益。 */
  UPKEEP_COVERAGE_PARTIAL,

  /** 完整的经营指标得出零或负的月度经营现金流。 */
  OPERATING_CASH_FLOW_NON_POSITIVE,

  /** 完整收入可用，并已用作收入资本化输入。 */
  REVENUE_AVAILABLE,

  /** 收入资本化方法所需的完整收入不可用。 */
  REVENUE_UNAVAILABLE,

  /** 完整的非正收入无法支持正的市销率倍数。 */
  REVENUE_NON_POSITIVE,

  /** 正的净账面价值可用，并已按每股估值。 */
  BOOK_VALUE_AVAILABLE,

  /** 可选的资产负债表配对数据缺失。 */
  BALANCE_SHEET_UNAVAILABLE,

  /** 计入负债后净资产为零或为负。 */
  BOOK_VALUE_NON_POSITIVE,

  /** 有效的行业滚动市盈率样本已混入收益倍数。 */
  RELATIVE_SECTOR_APPLIED,

  /** 有效的宽基指数滚动市盈率样本已混入收益倍数。 */
  RELATIVE_INDEX_APPLIED,

  /** 存在相对市盈率证据，但未达到配置的样本阈值。 */
  RELATIVE_SAMPLE_INSUFFICIENT,

  /** 调整后的相对倍数已被约束在政策范围内。 */
  RELATIVE_MULTIPLE_CLAMPED,

  /** 公司生命周期当前未列出。 */
  LIFECYCLE_NOT_LISTED,

  /** 公司生命周期工具状态未激活。 */
  LIFECYCLE_INSTRUMENT_NOT_ACTIVE,

  /** 工具规格当前未激活。 */
  INSTRUMENT_SPEC_NOT_ACTIVE,

  /** 至少缺少一个覆盖的市场。 */
  LIFECYCLE_MARKET_NOT_PRESENT,

  /** 公司观测质量无效。 */
  LIFECYCLE_OBSERVATION_NOT_VALID,

  /** 公司历史尚未达到配置的成熟度门槛。 */
  LIFECYCLE_HISTORY_NOT_MATURE,

  /** 公司处于未解决的股权审查中。 */
  LIFECYCLE_OWNERSHIP_REVIEW,

  /** 一个或多个生命周期阻碍因素仍处于激活状态。 */
  LIFECYCLE_BLOCKERS_PRESENT,

  /** 完整的中断证据报告了正的中断持续时间。 */
  DISRUPTION_PRESENT,

  /** 中断证据不完整，因此值的缺失不被解释为零。 */
  DISRUPTION_COVERAGE_PARTIAL,

  /** 某个经过检查的定点中间值无法表示为有符号 long。 */
  FIXED_POINT_OVERFLOW,

  /** 计算出的每股价值落在规范的正价格范围之外。 */
  PRICE_OUT_OF_RANGE,

  /** 没有任何已配置的估值方法产出可用的组成部分。 */
  NO_USABLE_VALUATION_METHOD
}
