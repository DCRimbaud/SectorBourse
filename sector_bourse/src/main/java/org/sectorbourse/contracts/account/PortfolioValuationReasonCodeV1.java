// 枚举投资组合估值不可用的稳定原因码，作为对外契约的一部分。
// 取值集合固定：缺少标价、标价过期、市场证据不一致、标的未知、算术溢出、账户证据无效；新增取值属于契约变更。

package org.sectorbourse.contracts.account;

/** 投资组合估值不可用的稳定原因。 */
public enum PortfolioValuationReasonCodeV1 {
  /** 某个持仓缺少已提交标价。 */
  MISSING_MARK,

  /** 标价早于请求的市场围栏。 */
  STALE_MARK,

  /** 已提交市场证据彼此不一致。 */
  INCONSISTENT_MARK,

  /** 账户持有的标的缺少已提交市场来源。 */
  UNKNOWN_INSTRUMENT,

  /** 精确估值算术发生溢出。 */
  OVERFLOW,

  /** 账户或已提交读数证据无效。 */
  INVALID_ACCOUNT
}
