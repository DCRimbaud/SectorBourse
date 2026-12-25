/* 测试夹具专用：旧公司生命周期测试的域分隔派生哈希，不属于生产路径。 */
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
