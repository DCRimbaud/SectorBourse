// 期初余额契约的字段校验工具：标识符必须为 1 到上限长度的可见 ASCII（0x21-0x7e，不含空格），
// SHA-256 值必须为恰好 64 位小写十六进制字符。
// 校验失败一律抛出 IllegalArgumentException，消息包含字段名与具体约束；
// 通过校验时原样返回输入值，不做任何规范化或截断。

package org.sectorbourse.contracts.opening;

import java.util.Objects;

/** 包级私有的期初余额契约校验辅助工具。 */
final class OpeningBalanceContractText {
  /** 防止实例化。 */
  private OpeningBalanceContractText() {}

  static String requireIdentifier(String value, String field, int maximumLength) {
    Objects.requireNonNull(value, field);
    if (value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain 1 to " + maximumLength + " characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(field + " must contain visible ASCII without spaces");
      }
    }
    return value;
  }

  static String requireSha256(String value, String field) {
    String checked = requireIdentifier(value, field, 64);
    if (checked.length() != 64) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < checked.length(); index++) {
      char character = checked.charAt(index);
      boolean decimalDigit = character >= '0' && character <= '9';
      boolean lowerHexLetter = character >= 'a' && character <= 'f';
      if (!decimalDigit && !lowerHexLetter) {
        throw new IllegalArgumentException(field + " must be a lower-case SHA-256 value");
      }
    }
    return checked;
  }
}
