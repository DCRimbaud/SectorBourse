// 单个离线市场交易日的持久化阶段枚举：DAY_OPEN（已开盘可继续处理 tick）与 DAY_CLOSED（已显式收盘）。
// 用于仓库状态机判断命令合法性，枚举名即持久化 ABI，不得改名。

package org.sectorbourse.contracts.market.offlinecycle;

/** 单个离线市场交易日的持久化阶段。 */
public enum OfflineMarketPhaseV1 {
  /** 交易日已开盘，可继续处理剩余的 tick。 */
  DAY_OPEN,

  /** 交易日已被显式关闭。 */
  DAY_CLOSED
}
