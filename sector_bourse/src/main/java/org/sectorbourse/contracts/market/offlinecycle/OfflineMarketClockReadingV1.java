// 不可变确定性时钟读数：schemaVersion 与 canonicalEncodingVersion 固定为 1，
// gameDay 非负，nextTick 限定 [0,96]，monotonicOrdinal 为非负诊断序号。
// 通过 create() 工厂校验边界，非法值抛 IllegalArgumentException。

package org.sectorbourse.contracts.market.offlinecycle;

import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 提供给离线市场协调器的不可变确定性时钟读数。 */
public final class OfflineMarketClockReadingV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long gameDay;
  private final long nextTick;
  private final long monotonicOrdinal;

  private OfflineMarketClockReadingV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long gameDay,
      long nextTick,
      long monotonicOrdinal) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    if (nextTick < 0L || nextTick > OfflineTickPolicyV1.MAX_TICKS_PER_DAY) {
      throw new IllegalArgumentException("nextTick must be in [0, 96]");
    }
    if (monotonicOrdinal < 0L) {
      throw new IllegalArgumentException("monotonicOrdinal must be non-negative");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.gameDay = gameDay;
    this.nextTick = nextTick;
    this.monotonicOrdinal = monotonicOrdinal;
  }

  /**
   * 创建一个经过校验的确定性时钟读数。
   *
   * @param schemaVersion 离线市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param gameDay 非负的外部游戏日
   * @param nextTick 从 0 到 96 的下一个 tick
   * @param monotonicOrdinal 非负的仅用于诊断的序号
   * @return 不可变的时钟读数
   * @throws IllegalArgumentException 如果版本或数值边界无效
   */
  public static OfflineMarketClockReadingV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long gameDay,
      long nextTick,
      long monotonicOrdinal) {
    return new OfflineMarketClockReadingV1(
        schemaVersion, canonicalEncodingVersion, gameDay, nextTick, monotonicOrdinal);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前离线市场 schema 版本
   */
  public int schemaVersion() {
    return schemaVersion;
  }

  /**
   * 返回规范编码版本。
   *
   * @return 当前规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回外部确定性游戏日。
   *
   * @return 非负的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回下一个预期的市场 tick。
   *
   * @return 从 0 到 96 的 tick
   */
  public long nextTick() {
    return nextTick;
  }

  /**
   * 返回仅用于诊断的单调递增序号。
   *
   * @return 非负的单调递增序号
   */
  public long monotonicOrdinal() {
    return monotonicOrdinal;
  }
}
