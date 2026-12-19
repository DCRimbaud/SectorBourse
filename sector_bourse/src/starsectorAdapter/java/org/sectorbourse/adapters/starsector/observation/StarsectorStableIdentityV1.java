/*
 * 职责：把 Starsector Mod、商品和运行时对象的原始身份转换成可见 ASCII 稳定键。
 * 输入输出：合法且不含空白的原始身份原样保留；需要转义的 UTF-8 身份使用带前缀的十六进制，
 * 超长身份使用带前缀的 SHA-256。相同输入始终得到相同输出，不同短输入不会发生十六进制碰撞。
 * 边界：只处理身份编码，不读取游戏对象、不持久化对象引用，也不替代 Rust 的 canonical 校验。
 * 失败语义：空白输入或非法上限返回 null；SHA-256 不可用时抛出不可恢复的运行时错误。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Starsector 公共身份到交易契约可见 ASCII 身份的唯一编码入口。 */
public final class StarsectorStableIdentityV1 {
  /** 原版商品在缺少 ModSpecAPI 来源时使用的稳定来源身份。 */
  public static final String CORE_SOURCE_MOD_ID = "starsector-core";

  private static final String HEX_PREFIX = "~sxb-hex~";
  private static final String SHA_PREFIX = "~sxb-sha256~";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private StarsectorStableIdentityV1() {}

  /**
   * 规范化 Mod 来源身份。
   *
   * @param raw 原始 Mod id，允许包含空格或非 ASCII 字符
   * @return 最长 128 字符的可见 ASCII 身份；空白输入返回 null
   */
  public static String sourceModId(String raw) {
    return canonicalOrNull(raw, 128);
  }

  /**
   * 规范化商品身份。
   *
   * @param raw 原始商品 id，允许包含空格或非 ASCII 字符
   * @return 最长 160 字符的可见 ASCII 身份；空白输入返回 null
   */
  public static String commodityId(String raw) {
    return canonicalOrNull(raw, 160);
  }

  /**
   * 返回一个稳定的可见 ASCII 身份。
   *
   * <p>合法且不占用保留前缀的原始 id 保持不变，以避免破坏现有目录和本地化键。需要转义时， 短输入编码为完整 UTF-8 十六进制；编码结果超出上限时改用
   * SHA-256。保留前缀本身也会被 转义，因此未转义身份不会与转义结果碰撞。
   *
   * @param raw 原始身份
   * @param maximumLength 输出最大长度
   * @return 可见 ASCII 身份；空白输入或非法上限返回 null
   */
  public static String canonicalOrNull(String raw, int maximumLength) {
    if (raw == null || raw.isEmpty() || maximumLength <= 0) {
      return null;
    }
    if (isVisibleAsciiWithoutWhitespace(raw)
        && !raw.startsWith(HEX_PREFIX)
        && !raw.startsWith(SHA_PREFIX)
        && raw.length() <= maximumLength) {
      return raw;
    }
    String encoded = HEX_PREFIX + hexadecimal(raw.getBytes(StandardCharsets.UTF_8));
    if (encoded.length() <= maximumLength) {
      return encoded;
    }
    String hashed = SHA_PREFIX + sha256Hex(raw);
    if (hashed.length() > maximumLength) {
      throw new IllegalArgumentException(
          "maximumLength=" + maximumLength + " is too small for a stable identity digest");
    }
    return hashed;
  }

  private static boolean isVisibleAsciiWithoutWhitespace(String value) {
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        return false;
      }
    }
    return true;
  }

  private static String hexadecimal(byte[] bytes) {
    char[] result = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      result[index * 2] = HEX[value >>> 4];
      result[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(result);
  }

  private static String sha256Hex(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return hexadecimal(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }
}
