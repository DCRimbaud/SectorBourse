// 填充影响过渡策略 V1 的包私有规范哈希计算。
// 以域分隔串 FILL_IMPACT_TRANSITION_POLICY_V1 开头，按大端序写入版本号与各费率字段，输出小写 SHA-256。
// zeroHash 返回 64 个 '0'，供 create 先构造未哈希实例再重算哈希。
// 整数写入要求非负，负数抛 IllegalArgumentException；SHA-256 不可用时抛 IllegalStateException。

package org.sectorbourse.contracts.execution.fill;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;

/** 填充影响过渡策略的包私有规范哈希。 */
final class FillImpactTransitionCanonicalHash {
  private static final String DOMAIN = "FILL_IMPACT_TRANSITION_POLICY_V1";

  private FillImpactTransitionCanonicalHash() {}

  static String policyHash(FillImpactTransitionPolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    text(output, DOMAIN);
    unsignedInt(output, policy.schemaVersion());
    unsignedInt(output, policy.canonicalEncodingVersion());
    signedLong(output, policy.pressureRetentionPpm().ppm());
    signedLong(output, policy.pressurePerTurnoverBps().minorUnits());
    signedLong(output, policy.playerPressureCapBps().minorUnits());
    signedLong(output, policy.regimePressureTargetBps().minorUnits());
    text(output, policy.mathAlgorithmVersion());
    return sha256(output.toByteArray());
  }

  static String zeroHash() {
    char[] zeros = new char[64];
    java.util.Arrays.fill(zeros, '0');
    return new String(zeros);
  }

  private static void text(CanonicalByteArrayOutputStream output, String value) {
    byte[] bytes = Objects.requireNonNull(value, "value").getBytes(StandardCharsets.UTF_8);
    unsignedInt(output, bytes.length);
    output.write(bytes, 0, bytes.length);
  }

  private static void unsignedInt(CanonicalByteArrayOutputStream output, int value) {
    if (value < 0) {
      throw new IllegalArgumentException("canonical integer must be non-negative");
    }
    output.write((value >>> 24) & 0xff);
    output.write((value >>> 16) & 0xff);
    output.write((value >>> 8) & 0xff);
    output.write(value & 0xff);
  }

  private static void signedLong(CanonicalByteArrayOutputStream output, long value) {
    output.write((int) (value >>> 56) & 0xff);
    output.write((int) (value >>> 48) & 0xff);
    output.write((int) (value >>> 40) & 0xff);
    output.write((int) (value >>> 32) & 0xff);
    output.write((int) (value >>> 24) & 0xff);
    output.write((int) (value >>> 16) & 0xff);
    output.write((int) (value >>> 8) & 0xff);
    output.write((int) value & 0xff);
  }

  private static String sha256(byte[] value) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
      char[] alphabet = "0123456789abcdef".toCharArray();
      char[] result = new char[digest.length * 2];
      for (int index = 0; index < digest.length; index++) {
        int unsigned = digest[index] & 0xff;
        result[index * 2] = alphabet[unsigned >>> 4];
        result[index * 2 + 1] = alphabet[unsigned & 0x0f];
      }
      return new String(result);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }
}
