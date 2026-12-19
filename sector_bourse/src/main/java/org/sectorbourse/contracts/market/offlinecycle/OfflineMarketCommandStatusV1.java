// 单次离线市场命令尝试的稳定外部状态枚举：COMMITTED 生成并发布新根，
// REPLAYED 返回已有命令的原始回执且不推进根，REJECTED 拒绝且根不变。

package org.sectorbourse.contracts.market.offlinecycle;

/** 单次离线市场命令尝试的稳定外部状态。 */
public enum OfflineMarketCommandStatusV1 {
  /** 该命令已生成并发布新的根。 */
  COMMITTED,

  /** 已存在的命令返回其原始回执，未推进根。 */
  REPLAYED,

  /** 该命令被拒绝，权威根未发生变更。 */
  REJECTED
}
