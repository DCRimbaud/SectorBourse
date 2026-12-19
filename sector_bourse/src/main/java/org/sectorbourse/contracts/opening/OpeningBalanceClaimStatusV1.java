// 已持久化期初余额认领的稳定状态枚举，仅含 POSTED 与 POSTED_ZERO 两个终态。
// POSTED_ZERO 表示零金额不产生账簿过账，是账簿与认领投影一致性校验的依据。

package org.sectorbourse.contracts.opening;

/** 显式期初余额认领的持久化结果。 */
public enum OpeningBalanceClaimStatusV1 {
  /** 一笔正的期初余额已提交到账簿。 */
  POSTED,

  /** 显式期初金额为零，因此未创建任何账簿过账。 */
  POSTED_ZERO
}
