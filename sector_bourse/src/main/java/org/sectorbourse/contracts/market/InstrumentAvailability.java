// 枚举当前市场 tick 下工具的执行可用性。
// 四个取值：正常交易、仅限降低风险交易、执行暂停、交易时段或入口关闭。
// 供撮合与风控在每 tick 判断订单是否可执行。

package org.sectorbourse.contracts.market;

/** 当前市场 tick 的执行可用性。 */
public enum InstrumentAvailability {
  /** 正常交易可用。 */
  TRADABLE,

  /** 仅可执行降低风险的交易。 */
  RISK_REDUCTION_ONLY,

  /** 当前 tick 的执行已暂停。 */
  HALTED,

  /** 当前市场交易时段或执行入口已关闭。 */
  CLOSED
}
