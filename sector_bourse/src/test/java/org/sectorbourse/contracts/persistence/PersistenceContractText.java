/*
 * 测试职责：为持久化契约测试提供稳定标识文本的固定校验规则。
 * 边界：只服务测试夹具，不进入生产业务、存档写入或恢复实现。
 * 失败语义：空串或含不可见字符的输入立即拒绝，避免固定向量被静默改写。
 */
package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 测试夹具使用的历史规范文本校验。 */
final class PersistenceContractText {
  static final String SHA256_PREFIX = "sha256:";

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
