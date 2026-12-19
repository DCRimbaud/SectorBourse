// 运行时快照共享的确定性域分离 SHA-256 工具，包私有且禁止实例化。
// 对域分隔符与每个字段值先写入 4 字节大端 UTF-8 长度前缀再写入内容，
// 避免字段拼接歧义；输出为不依赖区域设置的小写十六进制摘要。
// SHA-256 不可用时抛出 IllegalStateException。

package org.sectorbourse.contracts.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 由不可变运行时快照共享的确定性域分离哈希。 */
final class RuntimeSnapshotDigest {
  /** 阻止实例化。 */
  private RuntimeSnapshotDigest() {}

  /**
   * 对一个域和带长度前缀的 UTF-8 值序列进行哈希。
   *
   * @param domain 稳定的域分隔符
   * @param values 规范化的字段值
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

  /** 将字节编码为小写十六进制，不使用区域设置敏感的格式化。 */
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
