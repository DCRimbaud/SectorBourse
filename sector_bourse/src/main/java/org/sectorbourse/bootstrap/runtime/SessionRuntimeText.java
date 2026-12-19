/*
 * 职责：集中校验 runtime 可见 ASCII 标识、SHA-256 和文本边界。
 * 边界：只执行格式与长度校验，不推断业务身份，也不修复非法输入。
 */
package org.sectorbourse.bootstrap.runtime;

/** runtime 组合值的校验辅助。 */
final class SessionRuntimeText {
  /** 禁止实例化。 */
  private SessionRuntimeText() {}

  /**
   * 要求一个可见 ASCII 标识。
   *
   * @param value 候选值
   * @param label 诊断字段名
   * @param maximumLength 包含端点的最大长度
   * @return 已验证值
   */
  static String requireIdentifier(String value, String label, int maximumLength) {
    if (value == null || value.isEmpty() || value.length() > maximumLength) {
      throw new IllegalArgumentException(label + " must be non-empty and bounded");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII only");
      }
    }
    return value;
  }

  /**
   * 要求一个小写 SHA-256 值。
   *
   * @param value 候选值
   * @param label 诊断字段名
   * @return 已验证值
   */
  static String requireSha256(String value, String label) {
    if (value == null || value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
      }
    }
    return value;
  }
}
