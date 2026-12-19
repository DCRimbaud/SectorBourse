// 终止流动性报价的三态枚举：CERTIFIED 可授权结算批次，DEFERRED 暂不可授权，STALE 代次或证据围栏已失效。
// STALE 表示报价曾有效但不再最新，不可用于构造结算命令。

package org.sectorbourse.contracts.settlement;

/** 一笔已提交的终止流动性报价的结构化状态。 */
public enum TerminationLiquidityQuoteStatusV1 {
  /** 该报价可在其到期 tick 之前授权一个或多个结算批次。 */
  CERTIFIED,

  /** 报价存在，但尚不能授权结算批次。 */
  DEFERRED,

  /** 报价曾有效，但其执行代次或证据围栏已不再是最新的。 */
  STALE
}
