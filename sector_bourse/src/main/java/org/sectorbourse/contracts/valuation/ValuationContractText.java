// 估值契约共享的包私有校验工具：统一文本、哈希与数值字段的校验规则。
// 不变量：requireText 返回去除首尾空白且长度不超过上限的非空文本，requireSha256 仅接受 64 位小写十六进制。
// 失败语义：输入为 null 抛出 NullPointerException，违反约束抛出 IllegalArgumentException，消息包含字段名。
// 边界：仅做校验与规范化，不承载业务计算，禁止被包外引用。

package org.sectorbourse.contracts.valuation;

import java.util.Objects;

/** 由估值值契约共享的包私有校验辅助工具。 */
final class ValuationContractText {
  private ValuationContractText() {}

  static String requireText(String value, String field, int maximumLength) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > maximumLength) {
      throw new IllegalArgumentException(field + " must be non-empty and bounded");
    }
    return trimmed;
  }

  static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }

  static long requirePositive(long value, String field) {
    if (value <= 0L) {
      throw new IllegalArgumentException(field + " must be positive");
    }
    return value;
  }

  static int requireNonNegative(int value, String field) {
    if (value < 0) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
    return value;
  }
}
