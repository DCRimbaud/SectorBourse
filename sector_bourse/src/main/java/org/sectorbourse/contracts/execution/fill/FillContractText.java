// 成交契约共享的确定性文本校验工具，无状态、不可实例化。
// requireIdentifier 校验非空可见 ASCII（0x21-0x7e）且长度不超过上限；requireSha256 校验 64 位小写十六进制。
// 校验失败抛出 IllegalArgumentException，标签用于诊断信息。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/** 用于填充提交契约的共享确定性文本校验。 */
public final class FillContractText {
  /** 创建一个无状态的校验辅助工具。 */
  private FillContractText() {}

  /** 要求为不含空白字符的可见 ASCII。 */
  /**
   * 要求为不含空白字符的可见 ASCII 文本。
   *
   * @param value 候选值
   * @param label 诊断中使用的字段标签
   * @param maximumLength 可接受的最大长度
   * @return 校验后的值
   * @throws NullPointerException 当 {@code value} 为 {@code null} 时
   * @throws IllegalArgumentException 当值不是可见 ASCII 或超出长度限制时
   */
  public static String requireIdentifier(String value, String label, int maximumLength) {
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

  /** 要求为小写的 SHA-256 引用。 */
  /**
   * 要求为小写的 SHA-256 引用。
   *
   * @param value 候选值
   * @param label 诊断中使用的字段标签
   * @return 校验后的值
   * @throws NullPointerException 当 {@code value} 为 {@code null} 时
   * @throws IllegalArgumentException 当值不是小写的 SHA-256 引用时
   */
  public static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean decimalDigit = character >= '0' && character <= '9';
      boolean lowerHexLetter = character >= 'a' && character <= 'f';
      if (!decimalDigit && !lowerHexLetter) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
      }
    }
    return value;
  }
}
