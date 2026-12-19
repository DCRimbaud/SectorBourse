// 跨 schema 版本共享的结算模式枚举，取值为 NONE、CASH_ONLY、MARKET_THEN_CASH。
// MARKET_THEN_CASH 表示市场结算先于现金结算，枚举顺序参与规范编码，不可随意调整。

package org.sectorbourse.contracts.market;

/** 当前及未来 schema 版本共享的规范结算模式名称。 */
public enum SettlementMode {
  /** 未附加任何合约结算。 */
  NONE,

  /** 结算仅限现金。 */
  CASH_ONLY,

  /** 市场结算先于现金结算。 */
  MARKET_THEN_CASH
}
