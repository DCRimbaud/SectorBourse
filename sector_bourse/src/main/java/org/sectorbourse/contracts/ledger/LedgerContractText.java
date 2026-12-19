// 账本契约共享的确定性文本校验工具，包私有且无状态。
// requireIdentifier 校验 1 到上限长度的可见 ASCII（0x21-0x7e，无空格）标识；
// requireSha256 校验 64 位小写十六进制 SHA-256；optionalIdentifier 允许 null 直通。
// 校验失败统一抛出 IllegalArgumentException，保证跨实现文本格式一致。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;

/** 用于不可变账本契约的共享确定性文本校验。 */
final class LedgerContractText {
  /** 创建一个无状态的校验辅助器。 */
  private LedgerContractText() {}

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

  static String optionalIdentifier(String value, String label, int maximumLength) {
    return value == null ? null : requireIdentifier(value, label, maximumLength);
  }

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
