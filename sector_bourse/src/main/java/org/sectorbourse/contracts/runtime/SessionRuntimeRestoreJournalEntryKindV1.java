// 会话运行时恢复日志条目的稳定类别枚举。
// 六个值：SUBMIT、CANCEL、PROCESS_TICK、ADVANCE_MARKET_TICK、
// CLOSE_MARKET_DAY、OPEN_MARKET_DAY，仅记录已接受且会变更已提交状态的命令。

package org.sectorbourse.contracts.runtime;

/** 由单个会话运行时恢复日志存储的稳定命令类别。 */
public enum SessionRuntimeRestoreJournalEntryKindV1 {
  /** 一条已接受的订单提交命令。 */
  SUBMIT,

  /** 一条已接受的撤销或过期命令。 */
  CANCEL,

  /** 一次已接受的订单处理节拍。 */
  PROCESS_TICK,

  /** 一次已提交的仅市场推进到指定节拍。 */
  ADVANCE_MARKET_TICK,

  /** 一次已提交的完整同步市场日收盘。 */
  CLOSE_MARKET_DAY,

  /** 一个经外部验证的完整次日开盘包。 */
  OPEN_MARKET_DAY
}
