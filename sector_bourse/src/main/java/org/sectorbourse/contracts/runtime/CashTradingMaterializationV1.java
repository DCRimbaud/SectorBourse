// 单个权威现金交易读取字段的物化状态枚举。
// MATERIALIZED 表示已提供，NOT_MATERIALIZED 表示未来快照将提供，UNSUPPORTED 表示当前传输无法提供完整契约。

package org.sectorbourse.contracts.runtime;

/** 单个权威现金交易读取字段的物化状态。 */
public enum CashTradingMaterializationV1 {
  /** 权威实现已提供该字段。 */
  MATERIALIZED,

  /** 未来的快照操作预计将提供该字段。 */
  NOT_MATERIALIZED,

  /** 当前传输无法提供完整的字段契约。 */
  UNSUPPORTED
}
