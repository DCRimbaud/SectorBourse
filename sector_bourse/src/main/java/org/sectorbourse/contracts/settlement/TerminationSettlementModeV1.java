// 终止执行模式枚举，当前仅 CASH_ONLY。
// CASH_ONLY 表示禁止进一步市场执行，剩余多头一律按认证参考价纯现金结算。

package org.sectorbourse.contracts.settlement;

/** 稳定的终止执行模式。 */
public enum TerminationSettlementModeV1 {
  /** 不允许进一步的市场执行；剩余多头按认证价格结算。 */
  CASH_ONLY
}
