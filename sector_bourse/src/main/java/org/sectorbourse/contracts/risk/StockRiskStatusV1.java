// 由已提交账户快照派生的五级风险状态枚举，从无敞口、健康、警告、追保到强制清算单调递进。
// 阈值判定边界为：处于或低于警告阈值进入 WARNING，处于或低于维持阈值进入 MARGIN_CALL，处于或低于硬清算阈值或权益非正进入 LIQUIDATION_REQUIRED。

package org.sectorbourse.contracts.risk;

/** 由已提交的账户快照派生的稳定风险状态。 */
public enum StockRiskStatusV1 {
  /** 不存在已签署的风险敞口。 */
  NO_EXPOSURE,

  /** 保证金比率高于警告阈值。 */
  HEALTHY,

  /** 保证金比率处于或低于警告阈值但高于维持阈值。 */
  WARNING,

  /** 保证金比率处于或低于维持阈值但高于硬清算阈值。 */
  MARGIN_CALL,

  /** 保证金比率处于或低于硬清算阈值，或权益为非正值。 */
  LIQUIDATION_REQUIRED
}
