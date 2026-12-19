// 索引契约包内部共享的文本与数值校验工具：稳定标识符模式、小写 SHA-256 模式及非负数校验。
// 不变量：仅包内可见，无状态且不可实例化；校验失败一律抛出带字段标签的 IllegalArgumentException。

package org.sectorbourse.contracts.index;

import java.util.Objects;
import java.util.regex.Pattern;

/** 不可变索引契约的内部文本与范围校验。 */
final class IndexContractText {
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.:-]+");
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private IndexContractText() {}

  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength || !IDENTIFIER.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a visible stable identifier");
    }
    return value;
  }

  static String requireSha256(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!SHA256.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 hash");
    }
    return value;
  }

  static long requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }

  static int requireNonNegative(int value, String label) {
    if (value < 0) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
