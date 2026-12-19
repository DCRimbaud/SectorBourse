// MVP 终止参考价支持的稳定价值来源枚举。
// 当前仅含 OFFICIAL_CLOSE，即官方承诺的日终收盘价。

package org.sectorbourse.contracts.settlement;

/** MVP 终止参考价所支持的稳定价值来源。 */
public enum TerminationValueKindV1 {
  /** 官方承诺的日终收盘价。 */
  OFFICIAL_CLOSE
}
