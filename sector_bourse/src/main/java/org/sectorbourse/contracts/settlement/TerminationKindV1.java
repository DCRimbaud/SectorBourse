// MVP 公司终止类型枚举，当前仅含 STOCK_DELIST
// STOCK_DELIST 表示上市 NPC 股票通过仅限现金的退市结算进行退役

package org.sectorbourse.contracts.settlement;

/** 稳定的 MVP 公司终止类型。 */
public enum TerminationKindV1 {
  /** 上市 NPC 股票通过仅限现金的退市结算进行退役。 */
  STOCK_DELIST
}
