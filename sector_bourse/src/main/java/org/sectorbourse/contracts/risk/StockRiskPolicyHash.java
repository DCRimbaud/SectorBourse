/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：StockRiskPolicyHash.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：StockRiskPolicyHash
 *
 * 职责：
 *   为完整股票风险策略计算跨语言共享的规范 SHA-256，覆盖 schema、策略身份、全部保证金阈值和
 *   最大 mark 时效。
 *
 * 边界与不变量：
 *   每个字段使用领域标签、长度前缀或大端整数写入；字段顺序一旦进入 journal 或存档即构成 ABI。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 股票风险策略的确定性内部哈希。 */
final class StockRiskPolicyHash {
  private static final String DOMAIN = "SXB_STOCK_RISK_POLICY_V1";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private StockRiskPolicyHash() {}

  static String compute(
      String policyId,
      long initialMarginRatePpm,
      long maintenanceMarginRatePpm,
      long warningMarginRatePpm,
      long liquidationMarginRatePpm,
      long liquidationTargetMarginRatePpm,
      long maximumMarkAgeTicks) {
    MessageDigest digest = sha256();
    writeText(digest, DOMAIN);
    writeUnsignedInt(digest, "canonicalEncodingVersion", StockRiskPolicyV1.SCHEMA_VERSION);
    writeTextField(digest, "policyId", policyId);
    writeSignedLong(digest, "initialMarginRatePpm", initialMarginRatePpm);
    writeSignedLong(digest, "maintenanceMarginRatePpm", maintenanceMarginRatePpm);
    writeSignedLong(digest, "warningMarginRatePpm", warningMarginRatePpm);
    writeSignedLong(digest, "liquidationMarginRatePpm", liquidationMarginRatePpm);
    writeSignedLong(digest, "liquidationTargetMarginRatePpm", liquidationTargetMarginRatePpm);
    writeSignedLong(digest, "maximumMarkAgeTicks", maximumMarkAgeTicks);
    return toHex(digest.digest());
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("Required SHA-256 algorithm is unavailable", exception);
    }
  }

  private static void writeUnsignedInt(MessageDigest digest, String tag, int value) {
    writeText(digest, tag);
    digest.update((byte) (value >>> 24));
    digest.update((byte) (value >>> 16));
    digest.update((byte) (value >>> 8));
    digest.update((byte) value);
  }

  private static void writeSignedLong(MessageDigest digest, String tag, long value) {
    writeText(digest, tag);
    digest.update((byte) (value >>> 56));
    digest.update((byte) (value >>> 48));
    digest.update((byte) (value >>> 40));
    digest.update((byte) (value >>> 32));
    digest.update((byte) (value >>> 24));
    digest.update((byte) (value >>> 16));
    digest.update((byte) (value >>> 8));
    digest.update((byte) value);
  }

  private static void writeTextField(MessageDigest digest, String tag, String value) {
    writeText(digest, tag);
    writeText(digest, value);
  }

  private static void writeText(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String toHex(byte[] bytes) {
    char[] output = new char[bytes.length * 2];
    for (int index = 0; index < bytes.length; index++) {
      int value = bytes[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
