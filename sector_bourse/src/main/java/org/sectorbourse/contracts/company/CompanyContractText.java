// 公司契约的内部文本与数值校验工具，包私有，无状态。
// 定义稳定标识符、展示资源键与小写 SHA-256 的字符集与长度上限，违规时抛出带字段标签的非法参数异常。
// 所有契约构造器在进入哈希计算前必须先经过本类校验，保证哈希输入的字符域不变量。

package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.regex.Pattern;

/** 公司合同的内部文本校验。 */
final class CompanyContractText {
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.:-]+");
  private static final Pattern DISPLAY_KEY = Pattern.compile("[A-Za-z0-9_.-]+");
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private CompanyContractText() {}

  static String requireIdentifier(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > maximumLength || !IDENTIFIER.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a visible stable identifier");
    }
    return value;
  }

  static String requireDisplayKey(String value, String label, int maximumLength) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()
        || value.length() > maximumLength
        || !DISPLAY_KEY.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a stable resource key");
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

  static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }

  static void requirePositive(int value, String label) {
    if (value <= 0) {
      throw new IllegalArgumentException(label + " must be positive");
    }
  }
}
