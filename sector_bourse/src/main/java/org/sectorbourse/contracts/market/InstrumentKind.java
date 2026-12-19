// 枚举 Stage 2A 市场模式中允许的工具种类。
// 仅含 STOCK（普通股票）与 INDEX（市场指数）两种取值。

package org.sectorbourse.contracts.market;

/** Stage 2A 市场模式中可用的工具种类。 */
public enum InstrumentKind {
  /** 普通股票工具。 */
  STOCK,

  /** 市场指数工具。 */
  INDEX
}
