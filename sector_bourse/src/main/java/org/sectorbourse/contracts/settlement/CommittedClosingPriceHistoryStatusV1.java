// 已提交收盘历史读取的完整性枚举：完整、部分、有缺口、过期四种状态。
// 语义：STALE 表示最新观测早于请求的新鲜度栅栏，与缺口状态互斥判定。

package org.sectorbourse.contracts.settlement;

/** 一次已提交官方收盘历史读取的结构化完整性。 */
public enum CommittedClosingPriceHistoryStatusV1 {
  /** 请求的窗口完整且连续。 */
  COMPLETE,

  /** 部分请求的观测不可用。 */
  PARTIAL,

  /** 请求的窗口内部存在缺口。 */
  GAPPED,

  /** 最新观测早于请求的新鲜度栅栏。 */
  STALE
}
