// 包内共享的文本校验工具：requireIdentifier 要求非空且仅含可见 ASCII（0x21-0x7e，无空格）。
// requireSha256 要求值以 sha256: 开头且后接恰好 64 个小写十六进制字符，否则抛出 IllegalArgumentException。
// 无状态工具类，构造器私有，校验通过时原样返回输入值。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 用于规范持久化标识符和哈希的共享校验。 */
final class PersistenceContractText {
  /** 每个持久化 SHA-256 值所需的前缀。 */
  static final String SHA256_PREFIX = "sha256:";

  /** 创建一个无状态的校验辅助类。 */
  private PersistenceContractText() {}

  static String requireIdentifier(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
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
    if (!value.startsWith(SHA256_PREFIX) || value.length() != SHA256_PREFIX.length() + 64) {
      throw new IllegalArgumentException(label + " must use sha256: followed by 64 hex digits");
    }
    for (int index = SHA256_PREFIX.length(); index < value.length(); index++) {
      char character = value.charAt(index);
      boolean digit = character >= '0' && character <= '9';
      boolean lowerHex = character >= 'a' && character <= 'f';
      if (!digit && !lowerHex) {
        throw new IllegalArgumentException(label + " must use lower-case SHA-256 hex digits");
      }
    }
    return value;
  }
}
