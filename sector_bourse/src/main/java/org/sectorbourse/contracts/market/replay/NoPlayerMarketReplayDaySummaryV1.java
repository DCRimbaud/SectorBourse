// 无玩家市场回放单个交易日的不可变摘要，聚合各品种日摘要并派生日哈希。
// 构造时校验 schema 与规范编码版本固定为 1、dayId 非负、品种摘要非空且 instrumentId 唯一。
// dayHash 在构造时由 CanonicalReplayHash 基于品种摘要哈希列表计算，之后不可变。

package org.sectorbourse.contracts.market.replay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 单个无玩家市场回放的不可变完成日摘要。 */
public final class NoPlayerMarketReplayDaySummaryV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long dayId;
  private final List<NoPlayerMarketInstrumentDaySummaryV1> instrumentSummaries;
  private final String dayHash;

  private NoPlayerMarketReplayDaySummaryV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long dayId,
      List<NoPlayerMarketInstrumentDaySummaryV1> instrumentSummaries) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ReplayContractText.requireNonNegative(dayId, "dayId");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.dayId = dayId;
    this.instrumentSummaries = immutableSummaries(instrumentSummaries);
    this.dayHash = CanonicalReplayHash.daySummary(this);
  }

  /**
   * 创建一个经过校验的回放日摘要。
   *
   * @param schemaVersion schema 版本，固定为一
   * @param canonicalEncodingVersion 规范编码版本，固定为一
   * @param dayId 非负游戏日
   * @param instrumentSummaries 非空的品种摘要
   * @return 带有派生哈希的不可变日摘要
   * @throws NullPointerException 如果参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识无效或重复
   */
  public static NoPlayerMarketReplayDaySummaryV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long dayId,
      List<NoPlayerMarketInstrumentDaySummaryV1> instrumentSummaries) {
    return new NoPlayerMarketReplayDaySummaryV1(
        schemaVersion, canonicalEncodingVersion, dayId, instrumentSummaries);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 固定的 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 固定的编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回游戏日。
   *
   * @return 非负游戏日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回不可变的品种摘要。
   *
   * @return 不可修改的摘要列表
   */
  public List<NoPlayerMarketInstrumentDaySummaryV1> instrumentSummaries() {
    return Collections.unmodifiableList(
        new ArrayList<NoPlayerMarketInstrumentDaySummaryV1>(instrumentSummaries));
  }

  /**
   * 返回派生的日哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String dayHash() {
    return dayHash;
  }

  List<String> instrumentSummaryHashes() {
    List<String> hashes = new ArrayList<String>(instrumentSummaries.size());
    for (NoPlayerMarketInstrumentDaySummaryV1 summary : instrumentSummaries) {
      hashes.add(summary.summaryHash());
    }
    return hashes;
  }

  private static List<NoPlayerMarketInstrumentDaySummaryV1> immutableSummaries(
      List<NoPlayerMarketInstrumentDaySummaryV1> values) {
    Objects.requireNonNull(values, "instrumentSummaries");
    if (values.isEmpty()) {
      throw new IllegalArgumentException("instrumentSummaries must not be empty");
    }
    List<NoPlayerMarketInstrumentDaySummaryV1> copied =
        new ArrayList<NoPlayerMarketInstrumentDaySummaryV1>(values.size());
    java.util.Set<String> identities = new java.util.HashSet<String>();
    for (NoPlayerMarketInstrumentDaySummaryV1 value : values) {
      NoPlayerMarketInstrumentDaySummaryV1 checked =
          Objects.requireNonNull(value, "instrument summary");
      if (!identities.add(checked.instrumentId())) {
        throw new IllegalArgumentException("instrument summaries must have unique identities");
      }
      copied.add(checked);
    }
    return Collections.unmodifiableList(copied);
  }
}
