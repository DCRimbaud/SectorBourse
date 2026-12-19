// 执行方向枚举，仅含 BUY 与 SELL 两个常量。
// BUY 以正现金成本买入库存，SELL 以正现金收益卖出库存；解释价格优先级时必须结合方向。

package org.sectorbourse.contracts.execution;

/** MVP 执行方向。 */
public enum OrderSide {
  /** 以正现金成本买入库存。 */
  BUY,

  /** 以正现金收益卖出持有的库存。 */
  SELL
}
