// 回放契约共享的确定性文本校验工具，仅包内可见且禁止实例化。
// 校验稳定 ID（小写字母开头，最长 96 字符）、十位数字生成 ID、64 位小写十六进制 SHA-256 引用及非负长整数。
// 所有校验失败均抛出 IllegalArgumentException，保证契约输入的规范形式。

package org.sectorbourse.contracts.market.replay;

import java.util.Objects;
import java.util.regex.Pattern;

/** 用于无玩家回放契约的共享确定性文本校验。 */
final class ReplayContractText {
  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");
  private static final Pattern GENERATION_ID = Pattern.compile("[0-9]{10}");

  /** 禁止实例化。 */
  private ReplayContractText() {}

  static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical stable ID");
    }
    return value;
  }

  static String requireGenerationId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!GENERATION_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a ten-digit generation ID");
    }
    return value;
  }

  static String requireHashRef(String value, String label) {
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

  static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }
}
