// Stage 2A 市场模式的冻结版本常量：模式版本与规范编码版本均为 1。
// MARKET_MATH_ALGORITHM_VERSION 标识定点数与 StrictMath exp/sqrt Q30 数学算法；
// 纯常量容器，禁止实例化。

package org.sectorbourse.contracts.market;

/** Stage 2A 市场模式共享的版本常量。 */
public final class MarketSchemaVersions {
  /** 当前市场模式版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 当前规范市场编码版本。 */
  public static final int CANONICAL_ENCODING_VERSION = 1;

  /** 冻结的 Stage 2A 市场数学标识。 */
  public static final String MARKET_MATH_ALGORITHM_VERSION =
      "fixedpoint-v1.strictmath-exp-q30-v1.strictmath-sqrt-q30-v1";

  /** 阻止实例化。 */
  private MarketSchemaVersions() {}
}
