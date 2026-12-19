// 执行契约共享的确定性文本校验工具，无状态且仅包内可见。
// requireIdentifier 校验非空、不超过最大长度且仅含可见 ASCII（0x21-0x7e，不含空格）的标识符。
// requireSha256 校验恰好 64 位的小写十六进制 SHA-256 引用。
// 校验失败一律抛出 IllegalArgumentException，返回原值供构造器直接赋值。

package org.sectorbourse.contracts.execution;

import java.util.Objects;

/** 用于不可变执行契约的共享确定性文本校验。 */
final class ExecutionContractText {
  /** 创建一个无状态的校验辅助器。 */
  private ExecutionContractText() {}

  /** 要求一个不含空白字符的可见 ASCII 标识符。 */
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

  /** 要求一个小写的 SHA-256 十六进制引用。 */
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
