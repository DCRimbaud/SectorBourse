// 枚举 TimeInForce 定义订单有效期：DAY 在模拟日结束时使未完成数量过期，GTC 保持有效直至撤销或完成。
// 不变量：未完成数量在 DAY 模式下不得跨模拟日存续。

package org.sectorbourse.contracts.order;

/** MVP 订单有效期。 */
public enum TimeInForce {
  /** 在当前模拟日结束时使未完成数量过期。 */
  DAY,

  /** 未完成数量保持有效，直到被撤销或完成。 */
  GTC
}
