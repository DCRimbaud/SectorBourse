// 枚举单个投资组合估值读取的结果状态。
// 仅两个取值：可用表示存在完整已提交估值，不可用表示无法基于已提交证据生成完整估值；取值集合固定。

package org.sectorbourse.contracts.account;

/** 单个投资组合估值读取的结果状态。 */
public enum PortfolioValuationStatusV1 {
  /** 已有完整的已提交估值可用。 */
  AVAILABLE,

  /** 无法基于已提交的证据生成完整估值。 */
  VALUATION_UNAVAILABLE
}
