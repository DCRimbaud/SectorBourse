// 无状态辅助类，为订单预占策略计算确定性的小写 SHA-256 标识。
// 每个字段以 4 字节长度为前缀后写入 UTF-8 字节，保证拼接无歧义；
// 若 JVM 缺少 SHA-256 算法则抛出 IllegalStateException。

package org.sectorbourse.contracts.order;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.RateBps;

/** 订单预占策略的确定性内部哈希。 */
final class OrderPolicyHash {
  /** 创建一个无状态辅助类。 */
  private OrderPolicyHash() {}

  /** 计算小写的 SHA-256 策略标识。 */
  static String compute(
      String policyId,
      RateBps priceBufferBps,
      RateBps impactBufferBps,
      RateBps feeRateBps,
      Money minimumFee) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
    update(digest, policyId);
    update(digest, Long.toString(priceBufferBps.minorUnits()));
    update(digest, Long.toString(impactBufferBps.minorUnits()));
    update(digest, Long.toString(feeRateBps.minorUnits()));
    update(digest, Long.toString(minimumFee.minorUnits()));
    byte[] encoded = digest.digest();
    StringBuilder result = new StringBuilder(encoded.length * 2);
    for (byte value : encoded) {
      result.append(String.format("%02x", value & 0xff));
    }
    return result.toString();
  }

  /** 添加一个以长度为前缀的 UTF-8 字段。 */
  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
