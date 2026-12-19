// Stage 3 订单契约共享的确定性文本校验工具，包私有且无状态。
// requireIdentifier 强制 1 到上限长度的无空格可见 ASCII；optionalIdentifier 允许 null 直通。
// requireSha256 强制 64 位小写十六进制 SHA-256；所有失败均抛出带字段标签的 IllegalArgumentException。

package org.sectorbourse.contracts.order;

import java.util.Objects;

/** Stage 3 订单契约共享的确定性文本校验。 */
final class OrderContractText {
  /** 创建一个无状态校验辅助器。 */
  private OrderContractText() {}

  /** 要求一个可见 ASCII 标识符。 */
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

  /** 校验一个可选的可见 ASCII 标识符。 */
  static String optionalIdentifier(String value, String label, int maximumLength) {
    return value == null ? null : requireIdentifier(value, label, maximumLength);
  }

  /** 要求一个小写 SHA-256 值。 */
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
