// 观测窗口不可用时终止定价的回退策略枚举。
// DEFER 允许在策略窗口内接受经认证的截止后样本并推迟结算；FORBID 拒绝截止后采样。

package org.sectorbourse.contracts.settlement;

/** 当完整的观测窗口不可用时保持稳定行为。 */
public enum TerminationPriceFallbackV1 {
  /** 推迟结算，并允许在策略窗口内接受经认证的截止后样本。 */
  DEFER,

  /** 拒绝截止后的样本采集。 */
  FORBID
}
