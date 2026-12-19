// 股票风险契约包内共享的确定性文本校验工具，仅限包内使用，禁止实例化。
// 标识符必须为 1 到上限长度之间的可见 ASCII 且不含空白，哈希必须为恰好 64 位小写十六进制，失败时抛出带字段名的 IllegalArgumentException。

package org.sectorbourse.contracts.risk;

import java.util.Objects;

/** 股票风险契约共享的确定性文本校验。 */
final class StockRiskContractText {
  /** 禁止实例化。 */
  private StockRiskContractText() {}

  /**
   * 要求标识符在保存、日志和诊断输出中保持稳定。
   *
   * @param value 候选标识符
   * @param label 失败消息中使用的字段名
   * @param maximumLength 包含上限在内的最大字符数
   * @return 原始标识符
   * @throws IllegalArgumentException 如果值为空、过长、包含空白字符，或 包含非 ASCII 字符
   */
  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " must contain 1 to " + maximumLength + " chars");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII without spaces");
      }
    }
    return value;
  }

  /**
   * 要求规范的小写 SHA-256 十六进制值。
   *
   * @param value 候选哈希
   * @param label 失败消息中使用的字段名
   * @return 原始哈希
   * @throws IllegalArgumentException 如果值不是恰好 64 个小写十六进制字符
   */
  static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 hex value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean decimalDigit = character >= '0' && character <= '9';
      boolean lowerHexLetter = character >= 'a' && character <= 'f';
      if (!decimalDigit && !lowerHexLetter) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 hex value");
      }
    }
    return value;
  }
}
