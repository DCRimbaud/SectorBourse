// 无玩家市场回放完整运行的不可变结果，绑定源夹具哈希、覆盖哈希与逐日摘要。
// 校验 instrumentCount 与 totalTicks 为正、日摘要非空且 dayId 严格递增。
// runHash 在构造时由 CanonicalReplayHash 基于日摘要哈希列表派生，用于运行级一致性比对。

package org.sectorbourse.contracts.market.replay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 确定性无玩家市场回放的不可变完整结果。 */
public final class NoPlayerMarketReplayResultV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String fixtureHash;
  private final int instrumentCount;
  private final int totalTicks;
  private final String participantCoverageHash;
  private final List<NoPlayerMarketReplayDaySummaryV1> daySummaries;
  private final String runHash;

  private NoPlayerMarketReplayResultV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureHash,
      int instrumentCount,
      int totalTicks,
      String participantCoverageHash,
      List<NoPlayerMarketReplayDaySummaryV1> daySummaries) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    if (instrumentCount <= 0 || totalTicks <= 0) {
      throw new IllegalArgumentException("instrumentCount and totalTicks must be positive");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.fixtureHash = ReplayContractText.requireHashRef(fixtureHash, "fixtureHash");
    this.instrumentCount = instrumentCount;
    this.totalTicks = totalTicks;
    this.participantCoverageHash =
        ReplayContractText.requireHashRef(participantCoverageHash, "participantCoverageHash");
    this.daySummaries = immutableDays(daySummaries);
    this.runHash = CanonicalReplayHash.result(this);
  }

  /**
   * 创建一个经过校验的完整回放结果。
   *
   * @param schemaVersion 模式版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param fixtureHash 源测试数据哈希
   * @param instrumentCount 正的品种数量
   * @param totalTicks 正的品种 tick 总数
   * @param participantCoverageHash 聚合参与者覆盖哈希
   * @param daySummaries 有序且非空的日汇总列表
   * @return 带有派生运行哈希的不可变结果
   * @throws NullPointerException 如果参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果数量、哈希或日期顺序无效
   */
  public static NoPlayerMarketReplayResultV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String fixtureHash,
      int instrumentCount,
      int totalTicks,
      String participantCoverageHash,
      List<NoPlayerMarketReplayDaySummaryV1> daySummaries) {
    return new NoPlayerMarketReplayResultV1(
        schemaVersion,
        canonicalEncodingVersion,
        fixtureHash,
        instrumentCount,
        totalTicks,
        participantCoverageHash,
        daySummaries);
  }

  /**
   * 返回模式版本。
   *
   * @return 固定的模式版本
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
   * 返回源测试数据哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String fixtureHash() {
    return fixtureHash;
  }

  /**
   * 返回品种数量。
   *
   * @return 正数
   */
  public int instrumentCount() {
    return instrumentCount;
  }

  /**
   * 返回已处理的品种 tick 总数。
   *
   * @return 正数
   */
  public int totalTicks() {
    return totalTicks;
  }

  /**
   * 返回聚合参与者覆盖哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String participantCoverageHash() {
    return participantCoverageHash;
  }

  /**
   * 返回不可变的有序日汇总列表。
   *
   * @return 不可修改的日汇总列表
   */
  public List<NoPlayerMarketReplayDaySummaryV1> daySummaries() {
    return Collections.unmodifiableList(
        new ArrayList<NoPlayerMarketReplayDaySummaryV1>(daySummaries));
  }

  /**
   * 返回派生的完整运行哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String runHash() {
    return runHash;
  }

  List<String> daySummaryHashes() {
    List<String> hashes = new ArrayList<String>(daySummaries.size());
    for (NoPlayerMarketReplayDaySummaryV1 summary : daySummaries) {
      hashes.add(summary.dayHash());
    }
    return hashes;
  }

  private static List<NoPlayerMarketReplayDaySummaryV1> immutableDays(
      List<NoPlayerMarketReplayDaySummaryV1> values) {
    Objects.requireNonNull(values, "daySummaries");
    if (values.isEmpty()) {
      throw new IllegalArgumentException("daySummaries must not be empty");
    }
    List<NoPlayerMarketReplayDaySummaryV1> copied =
        new ArrayList<NoPlayerMarketReplayDaySummaryV1>(values.size());
    long previousDay = -1L;
    for (NoPlayerMarketReplayDaySummaryV1 value : values) {
      NoPlayerMarketReplayDaySummaryV1 checked = Objects.requireNonNull(value, "day summary");
      if (checked.dayId() <= previousDay) {
        throw new IllegalArgumentException("day summaries must be strictly increasing");
      }
      copied.add(checked);
      previousDay = checked.dayId();
    }
    return Collections.unmodifiableList(copied);
  }
}
