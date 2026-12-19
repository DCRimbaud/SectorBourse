// 现金账户合约共享的确定性输入校验工具，无状态且仅限包内使用。
// 标识符校验：非空、长度不超过上限、每个字符均为可见 ASCII（0x21 至 0x7e），禁止空格与控制字符。
// SHA-256 校验：长度必须为 64 且仅含小写十六进制字符，拒绝大写与其他字符。
// 所有失败均以 IllegalArgumentException 抛出，消息以字段标签开头，便于定位违规字段。

package org.sectorbourse.contracts.account;

import java.util.Objects;

/** 已提交现金账户合约的共享确定性校验。 */
final class AccountContractText {
  /** 创建一个无状态的校验辅助类。 */
  private AccountContractText() {}

  /** 要求一个可见的 ASCII 标识符。 */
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

  /** 要求一个小写的 SHA-256 值。 */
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
