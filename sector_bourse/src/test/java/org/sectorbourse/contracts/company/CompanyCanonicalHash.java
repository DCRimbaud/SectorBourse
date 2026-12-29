/*
 * 测试职责：为公司生命周期夹具提供稳定的域分隔派生哈希校验值。
 * 边界：只服务测试向量核对，不进入生产业务、持久化或 UI 数据路径。
 * 失败语义：输入非法字符时抛出测试异常，不能静默改写或截断。
 */
package org.sectorbourse.contracts.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 测试夹具使用的历史派生哈希 oracle。 */
final class CompanyCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private CompanyCanonicalHash() {}

  static String derivedKey(String domain, String first, String second) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, domain);
      update(digest, first);
      update(digest, second);
      byte[] encoded = digest.digest();
      char[] output = new char[encoded.length * 2];
      for (int index = 0; index < encoded.length; index++) {
        int value = encoded[index] & 0xff;
        output[index * 2] = HEX[value >>> 4];
        output[index * 2 + 1] = HEX[value & 0x0f];
      }
      return new String(output);
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
