// 已提交市场时钟：聚合至少一个标价，并强制所有标的共享同一 tick 和日期。
// 证据哈希绑定标的身份与完整报价哈希，防止同时点其他有效报价替换。
package org.sectorbourse.contracts.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 由已提交的干净标记证据派生的不可变公共市场时钟。
 *
 * <p>该时钟要求至少一条已提交的报价。每条提供的报价必须属于唯一的 品种并共享相同的 tick 和 day。其证据哈希绑定每个品种标识和
 * 完整的标记报价哈希。它还暴露一个不可变的品种到报价哈希的绑定，因此 调用者无法在同一 tick 和 day 替换为另一个其他方面有效的报价。
 */
public final class CommittedMarketClockV1 {
  private static final Comparator<MarkPriceQuoteV1> QUOTE_ORDER =
      new Comparator<MarkPriceQuoteV1>() {
        @Override
        public int compare(MarkPriceQuoteV1 left, MarkPriceQuoteV1 right) {
          return left.instrumentId().compareTo(right.instrumentId());
        }
      };

  private final long tick;
  private final long dayId;
  private final int instrumentCount;
  private final Map<String, String> markQuoteHashesByInstrument;
  private final String marketEvidenceHash;

  /**
   * 创建一个公共的已提交市场时钟。
   *
   * @param quotes 来自聚合市场来源的非空已提交干净标记报价
   * @throws NullPointerException 如果 {@code quotes} 或某条报价为 {@code null}
   * @throws IllegalArgumentException 如果报价为空、重复、证据无效，或 在 tick/day 上不一致
   */
  public CommittedMarketClockV1(List<MarkPriceQuoteV1> quotes) {
    Objects.requireNonNull(quotes, "quotes");
    if (quotes.isEmpty()) {
      throw new IllegalArgumentException("committed market clock requires at least one quote");
    }
    List<MarkPriceQuoteV1> copied = new ArrayList<MarkPriceQuoteV1>(quotes.size());
    for (MarkPriceQuoteV1 quote : quotes) {
      copied.add(Objects.requireNonNull(quote, "quote"));
    }
    Collections.sort(copied, QUOTE_ORDER);
    MarkPriceQuoteV1 first = copied.get(0);
    this.tick = first.tick();
    this.dayId = first.dayId();
    for (int index = 0; index < copied.size(); index++) {
      MarkPriceQuoteV1 quote = copied.get(index);
      if (!MarkPriceQuoteHashVerifier.matches(quote)) {
        throw new IllegalArgumentException(
            "committed market quote hash does not match its preimage");
      }
      if (quote.tick() != tick || quote.dayId() != dayId) {
        throw new IllegalArgumentException("committed market quotes must share one tick and day");
      }
      if (index > 0 && copied.get(index - 1).instrumentId().equals(quote.instrumentId())) {
        throw new IllegalArgumentException("committed market quotes require unique instruments");
      }
    }
    this.instrumentCount = copied.size();
    Map<String, String> quoteHashes = new TreeMap<String, String>();
    for (MarkPriceQuoteV1 quote : copied) {
      quoteHashes.put(quote.instrumentId(), quote.markQuoteHash());
    }
    this.markQuoteHashesByInstrument = Collections.unmodifiableMap(quoteHashes);
    this.marketEvidenceHash = computeHash(copied);
  }

  /**
   * 返回公共的已提交市场 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回公共的已提交市场 day。
   *
   * @return 非负 day
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回该时钟绑定的已提交品种数量。
   *
   * @return 正的品种数量
   */
  public int instrumentCount() {
    return instrumentCount;
  }

  /**
   * 返回完整的不可变品种到标记报价哈希的绑定。
   *
   * @return 按品种标识排序的不可变映射
   */
  public Map<String, String> markQuoteHashesByInstrument() {
    return Collections.unmodifiableMap(new TreeMap<String, String>(markQuoteHashesByInstrument));
  }

  /**
   * 返回绑定所有来源品种标识和标记报价哈希的证据。
   *
   * @return 小写 SHA-256 市场证据哈希
   */
  public String marketEvidenceHash() {
    return marketEvidenceHash;
  }

  private static String computeHash(List<MarkPriceQuoteV1> quotes) {
    MessageDigest digest = digest();
    update(digest, "COMMITTED_MARKET_CLOCK_V1");
    update(digest, Long.toString(quotes.get(0).tick()));
    update(digest, Long.toString(quotes.get(0).dayId()));
    update(digest, Integer.toString(quotes.size()));
    for (MarkPriceQuoteV1 quote : quotes) {
      update(digest, quote.instrumentId());
      update(digest, quote.markQuoteHash());
    }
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

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CommittedMarketClockV1)) {
      return false;
    }
    CommittedMarketClockV1 that = (CommittedMarketClockV1) other;
    return tick == that.tick
        && dayId == that.dayId
        && instrumentCount == that.instrumentCount
        && markQuoteHashesByInstrument.equals(that.markQuoteHashesByInstrument)
        && marketEvidenceHash.equals(that.marketEvidenceHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        tick, dayId, instrumentCount, markQuoteHashesByInstrument, marketEvidenceHash);
  }
}
