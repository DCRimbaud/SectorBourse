// 包私有工具类，负责保存尝试标识符的校验与确定性构建。
// 标识符必须为 1-128 个可见 ASCII 字符且不含空格，序号必须为正并以 20 位定宽填充以保持字符串序。
// 序号达到 Long.MAX_VALUE 时 nextAttemptId 抛出 IllegalStateException，表示尝试序号耗尽。

package org.sectorbourse.contracts.save;

import java.util.Objects;

/** 共享校验与确定性的尝试标识构建。 */
final class SaveContractText {
  /** 尝试序号使用固定宽度，使标识符作为字符串时仍保持数字顺序。 */
  private static final int ORDINAL_WIDTH = 20;

  /** 禁止实例化。 */
  private SaveContractText() {}

  static String requireIdentifier(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > 128) {
      throw new IllegalArgumentException(label + " must contain between 1 and 128 characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must use visible ASCII without spaces");
      }
    }
    return value;
  }

  static long requirePositiveOrdinal(long ordinal) {
    if (ordinal < 1L) {
      throw new IllegalArgumentException("ordinal must be positive");
    }
    return ordinal;
  }

  static String attemptId(String sessionNonce, long ordinal) {
    String nonce = requireIdentifier(sessionNonce, "sessionNonce");
    requirePositiveOrdinal(ordinal);
    return "sxb-save-" + nonce + "-" + paddedOrdinal(ordinal);
  }

  static String nextAttemptId(String sessionNonce, long priorOrdinal) {
    if (priorOrdinal == Long.MAX_VALUE) {
      throw new IllegalStateException("save-attempt ordinal exhausted");
    }
    return attemptId(sessionNonce, priorOrdinal + 1L);
  }

  private static String paddedOrdinal(long ordinal) {
    String value = Long.toString(ordinal);
    StringBuilder output = new StringBuilder(ORDINAL_WIDTH);
    for (int index = value.length(); index < ORDINAL_WIDTH; index++) {
      output.append('0');
    }
    return output.append(value).toString();
  }
}
