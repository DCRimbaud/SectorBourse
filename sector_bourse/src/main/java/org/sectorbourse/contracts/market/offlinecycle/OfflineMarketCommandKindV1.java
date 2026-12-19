// 离线行情命令种类枚举：OPEN_DAY 开启交易日，PROCESS_TICK 处理有序 tick，
// CLOSE_DAY 关闭当前交易日；种类集合对 MVS 外部保持稳定。

package org.sectorbourse.contracts.market.offlinecycle;

/** 离线行情 MVS 接受的稳定命令种类。 */
public enum OfflineMarketCommandKindV1 {
  /** 开启一个行情交易日。 */
  OPEN_DAY,

  /** 处理一条有序行情 tick。 */
  PROCESS_TICK,

  /** 关闭当前行情交易日。 */
  CLOSE_DAY
}
