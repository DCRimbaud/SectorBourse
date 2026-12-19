// 不可变的已提交净价报价值对象，仅承载已提交净价及其市场证据哈希。
// 构造时强制校验：schema 与规范编码版本为正、工具标识为可见 ASCII 且不超过 128 字符、tick/日/状态版本非负、三个状态哈希为小写 SHA-256。
// markQuoteHash 在构造时由规范字段重算得出，之后不可变，保证对象自洽且 equals/hashCode 覆盖全部字段。
// 刻意排除买价、卖价、可执行价格与可变市场引用，防止读模型依赖未提交或易变数据。

package org.sectorbourse.contracts.account;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/**
 * 投资组合读模型使用的不可变已提交净价（clean-mark）报价。
 *
 * <p>该值仅包含已提交的净价及其市场证据。它刻意不包含 买价、卖价、可执行订单价格、UI 值、成交候选或可变的市场引用。
 */
public final class MarkPriceQuoteV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final Price cleanMark;
  private final long tick;
  private final long dayId;
  private final long snapshotStateVersion;
  private final String snapshotHash;
  private final String dayStateHash;
  private final String impactStateHash;
  private final String markQuoteHash;

  /**
   * 创建一个已提交的净价报价。
   *
   * @param schemaVersion 正的市场 schema 版本
   * @param canonicalEncodingVersion 正的规范编码版本
   * @param instrumentId 稳定的可见 ASCII 工具标识
   * @param cleanMark 已提交的净价（clean mark）
   * @param tick 非负的已提交市场 tick
   * @param dayId 非负的已提交市场日
   * @param snapshotStateVersion 非负的已提交快照状态版本
   * @param snapshotHash 已提交的流动性快照哈希
   * @param dayStateHash 已提交的流动性日状态哈希
   * @param impactStateHash 已提交的冲击状态哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、tick、日或哈希无效
   */
  public MarkPriceQuoteV1(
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
    if (schemaVersion <= 0 || canonicalEncodingVersion <= 0) {
      throw new IllegalArgumentException("market schema and canonical versions must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = AccountContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
    if (tick < 0L || dayId < 0L || snapshotStateVersion < 0L) {
      throw new IllegalArgumentException("mark tick, day, and state version must be non-negative");
    }
    this.tick = tick;
    this.dayId = dayId;
    this.snapshotStateVersion = snapshotStateVersion;
    this.snapshotHash = AccountContractText.requireSha256(snapshotHash, "snapshotHash");
    this.dayStateHash = AccountContractText.requireSha256(dayStateHash, "dayStateHash");
    this.impactStateHash = AccountContractText.requireSha256(impactStateHash, "impactStateHash");
    this.markQuoteHash =
        MarkPriceQuoteHashVerifier.recomputeFields(
            schemaVersion,
            canonicalEncodingVersion,
            this.instrumentId,
            this.cleanMark,
            tick,
            dayId,
            snapshotStateVersion,
            this.snapshotHash,
            this.dayStateHash,
            this.impactStateHash);
  }

  /**
   * 返回市场 schema 版本。
   *
   * @return 正的 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 正的规范版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回工具标识。
   *
   * @return 可见 ASCII 工具 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回已提交的净价（clean mark）。
   *
   * @return 已提交的净价（clean mark）
   */
  public Price cleanMark() {
    return cleanMark;
  }

  /**
   * 返回已提交的市场 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回已提交的市场日。
   *
   * @return 非负的日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回已提交的快照状态版本。
   *
   * @return 非负的快照状态版本
   */
  public long snapshotStateVersion() {
    return snapshotStateVersion;
  }

  /**
   * 返回已提交的流动性快照哈希。
   *
   * @return 小写 SHA-256 快照哈希
   */
  public String snapshotHash() {
    return snapshotHash;
  }

  /**
   * 返回已提交的流动性日状态哈希。
   *
   * @return 小写 SHA-256 日状态哈希
   */
  public String dayStateHash() {
    return dayStateHash;
  }

  /**
   * 返回已提交的冲击状态哈希。
   *
   * @return 小写 SHA-256 冲击哈希
   */
  public String impactStateHash() {
    return impactStateHash;
  }

  /**
   * 返回规范的净价报价证据哈希。
   *
   * @return 小写 SHA-256 报价哈希
   */
  public String markQuoteHash() {
    return markQuoteHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarkPriceQuoteV1)) {
      return false;
    }
    MarkPriceQuoteV1 that = (MarkPriceQuoteV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && tick == that.tick
        && dayId == that.dayId
        && snapshotStateVersion == that.snapshotStateVersion
        && instrumentId.equals(that.instrumentId)
        && cleanMark.equals(that.cleanMark)
        && snapshotHash.equals(that.snapshotHash)
        && dayStateHash.equals(that.dayStateHash)
        && impactStateHash.equals(that.impactStateHash)
        && markQuoteHash.equals(that.markQuoteHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        cleanMark,
        tick,
        dayId,
        snapshotStateVersion,
        snapshotHash,
        dayStateHash,
        impactStateHash,
        markQuoteHash);
  }
}
