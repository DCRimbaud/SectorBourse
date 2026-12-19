// 包私有的结算合约文本校验工具，仅静态方法。
// requireIdentifier 校验 1 到上限长度的可见 ASCII（0x21-0x7e，无空格）；requireSha256 校验 64 位小写十六进制。
// optionalIdentifier 对空值放行、非空则走标识符校验；所有失败均抛出带字段标签的非法参数异常。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;

/** 包私有的结算合约文本确定性校验。 */
final class SettlementText {
  private SettlementText() {}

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

  static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must contain 64 lower-case hex characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if ((character < '0' || character > '9') && (character < 'a' || character > 'f')) {
        throw new IllegalArgumentException(label + " must contain lower-case hexadecimal");
      }
    }
    return value;
  }

  static String optionalIdentifier(String value, String label, int maximumLength) {
    return value == null ? null : requireIdentifier(value, label, maximumLength);
  }
}
