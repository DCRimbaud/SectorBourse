/*
 * 职责：对 runtime 组合值计算带 domain separator 和长度前缀的 canonical SHA-256。
 * 边界：编码与 locale 无关；调用方必须提供稳定字段顺序，本类不解释业务身份。
 */
package org.sectorbourse.bootstrap.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** runtime 组合值的确定性 canonical 哈希辅助。 */
final class SessionRuntimeDigest {
  /** 禁止实例化。 */
  private SessionRuntimeDigest() {}

  /**
   * 对一个 domain 与带长度前缀的 UTF-8 值序列计算哈希。
   *
   * @param domain 稳定 domain separator
   * @param values canonical 字段值
   * @return 小写 SHA-256 摘要
   */
  static String sha256(String domain, String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, domain);
      for (String value : values) {
        update(digest, value);
      }
      return lowerHex(digest.digest());
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 添加一个带长度前缀的 UTF-8 值。 */
  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  /** 使用不受 locale 影响的格式编码字节。 */
  private static String lowerHex(byte[] bytes) {
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = Character.forDigit(value >>> 4, 16);
      output[index * 2 + 1] = Character.forDigit(value & 0x0f, 16);
    }
    return new String(output);
  }
}
