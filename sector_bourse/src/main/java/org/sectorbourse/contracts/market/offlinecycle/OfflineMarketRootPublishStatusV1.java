// 离线市场根发布尝试的稳定外部状态枚举。
// COMMITTED 表示候选根已替换当前根；REPLAYED 表示幂等命令返回原始回执且未发布新根；REJECTED 表示被拒绝且当前根未变更。

package org.sectorbourse.contracts.market.offlinecycle;

/** 一次离线市场根发布尝试的稳定外部状态。 */
public enum OfflineMarketRootPublishStatusV1 {
  /** 候选根已替换预期的当前根。 */
  COMMITTED,

  /** 已存在的幂等命令返回其原始回执，未发布新根。 */
  REPLAYED,

  /** 发布尝试被拒绝，当前根未发生变更。 */
  REJECTED
}
