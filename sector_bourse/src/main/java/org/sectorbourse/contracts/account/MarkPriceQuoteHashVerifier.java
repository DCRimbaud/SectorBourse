// 标记报价证据哈希的规范重算器，定义已提交报价的确定性哈希编码。
// 编码规则：按固定字段顺序依次写入 UTF-8 字节，每段前缀 4 字节大端长度，字段缺失或乱序都会产生不同哈希。
// 输出为小写 SHA-256 十六进制串；matches 方法要求存储哈希与重算结果完全一致，任何不一致都视为证据被篡改或编码漂移。
// SHA-256 算法不可用时抛出 IllegalStateException，属于环境级失败而非输入校验失败。

package org.sectorbourse.contracts.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/** 已提交清洁标价证据的类型化校验器。 */
public final class MarkPriceQuoteHashVerifier {
  private MarkPriceQuoteHashVerifier() {}

  /**
   * 为单个标记报价重新计算规范证据哈希。
   *
   * @param quote 要验证的标记报价
   * @return 小写 SHA-256 报价哈希
   * @throws NullPointerException 如果 {@code quote} 为 {@code null}
   */
  public static String recompute(MarkPriceQuoteV1 quote) {
    Objects.requireNonNull(quote, "quote");
    return recomputeFields(
        quote.schemaVersion(),
        quote.canonicalEncodingVersion(),
        quote.instrumentId(),
        quote.cleanMark(),
        quote.tick(),
        quote.dayId(),
        quote.snapshotStateVersion(),
        quote.snapshotHash(),
        quote.dayStateHash(),
        quote.impactStateHash());
  }

  /**
   * 返回标记报价存储的哈希是否与其完整规范前像匹配。
   *
   * @param quote 要验证的标记报价
   * @return 当存储的哈希与重新计算的哈希匹配时返回 {@code true}
   * @throws NullPointerException 如果 {@code quote} 为 {@code null}
   */
  public static boolean matches(MarkPriceQuoteV1 quote) {
    return Objects.requireNonNull(quote, "quote").markQuoteHash().equals(recompute(quote));
  }

  static String recomputeFields(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      Price cleanMark,
      long tick,
      long dayId,
      long snapshotStateVersion,
      String snapshotHash,
      String dayStateHash,
      String impactStateHash) {
    MessageDigest digest = digest();
    update(digest, Integer.toString(schemaVersion));
    update(digest, Integer.toString(canonicalEncodingVersion));
    update(digest, instrumentId);
    update(digest, Long.toString(cleanMark.raw()));
    update(digest, Long.toString(tick));
    update(digest, Long.toString(dayId));
    update(digest, Long.toString(snapshotStateVersion));
    update(digest, snapshotHash);
    update(digest, dayStateHash);
    update(digest, impactStateHash);
    return finish(digest);
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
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

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    StringBuilder result = new StringBuilder(encoded.length * 2);
    for (byte value : encoded) {
      result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      result.append(Character.forDigit(value & 0x0f, 16));
    }
    return result.toString();
  }
}
