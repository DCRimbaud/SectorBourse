/*
 * 职责：从稳定 Mod、势力、商品类别和公司画像键派生跨机器确定的公司编号。
 * 输入/输出：四个稳定文本键输出 company.v1.<十六进制 SHA-256>；不使用显示名、语言或加载顺序。
 * 边界：只证明公司身份命名空间；不处理旧档迁移、目录冲突或显示名解析。
 * 失败语义：空键、控制字符或超长键直接拒绝，绝不生成依赖缺省值的半稳定编号。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.contracts.company;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/** 版本化、语言无关的公司编号派生器。 */
public final class CompanyPortableIdV1 {
  /** 可移植目录公司身份的稳定前缀。 */
  public static final String PREFIX = "company.v1.";

  private static final String DOMAIN = "sxb.company.identity.v1";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private CompanyPortableIdV1() {}

  /** 派生稳定公司编号；字段顺序固定，任何键变化都会产生不同编号。 */
  public static String derive(
      String sourceModId, String factionId, String categoryId, String profileId) {
    MessageDigest digest = digest();
    update(digest, DOMAIN);
    update(digest, stableKey(sourceModId, "sourceModId"));
    update(digest, stableKey(factionId, "factionId"));
    update(digest, stableKey(categoryId, "categoryId"));
    update(digest, stableKey(profileId, "profileId"));
    return PREFIX + hexadecimal(digest.digest());
  }

  private static String stableKey(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > 256) {
      throw new IllegalArgumentException(field + " must contain 1 to 256 characters");
    }
    for (int index = 0; index < checked.length(); index++) {
      if (Character.isISOControl(checked.charAt(index))) {
        throw new IllegalArgumentException(field + " contains a control character");
      }
    }
    return checked;
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is unavailable", failure);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
    digest.update(bytes);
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
}
