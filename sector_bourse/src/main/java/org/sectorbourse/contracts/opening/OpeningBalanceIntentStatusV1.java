// 单个已冻结期初余额意图的持久化生命周期状态枚举。
// 状态迁移仅允许 PREPARED 到 APPLIED 或 ABANDONED；
// ABANDONED 表示未授权任何账本变更，APPLIED 要求存在匹配的已过账申领记录。

package org.sectorbourse.contracts.opening;

/** 单个已冻结期初余额意图的持久化生命周期状态。 */
public enum OpeningBalanceIntentStatusV1 {
  /** 确切的期初请求已持久化，且尚未授权任何账本变更。 */
  PREPARED,

  /** 已冻结的请求有一条匹配的已过账申领记录，且对于正金额，还有一条账本分录。 */
  APPLIED,

  /** 已冻结的请求被显式放弃，未授权任何账本变更。 */
  ABANDONED
}
