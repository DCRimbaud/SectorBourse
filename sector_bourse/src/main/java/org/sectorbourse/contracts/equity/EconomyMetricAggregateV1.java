// 具备覆盖感知的定点经济指标聚合 DTO。
// 计数校验、完整性与 aggregateHash 由 Rust ABI102 单源计算，Java 只按权威结果返回可选总和。

package org.sectorbourse.contracts.equity;

import java.util.Objects;
import java.util.OptionalLong;

/** 可选定点经济指标的不可变、具备覆盖感知的汇总。 */
public final class EconomyMetricAggregateV1 {
  private final long knownSumMinorUnits;
  private final int sourceCount;
  private final int presentSourceCount;
  private final String aggregateHash;
  private final boolean complete;

  /**
   * 映射一个由 Rust 计算的定点聚合。
   *
   * @param knownSumMinorUnits 所有已存在观测值的经检查总和
   * @param sourceCount 非负的已观测来源计数
   * @param presentSourceCount 已存在观测计数不大于来源计数
   * @throws NullPointerException 如果聚合哈希为 {@code null}
   */
  public EconomyMetricAggregateV1(
      long knownSumMinorUnits,
      int sourceCount,
      int presentSourceCount,
      String aggregateHash,
      boolean complete) {
    this.knownSumMinorUnits = knownSumMinorUnits;
    this.sourceCount = sourceCount;
    this.presentSourceCount = presentSourceCount;
    this.aggregateHash = Objects.requireNonNull(aggregateHash, "aggregateHash");
    this.complete = complete;
  }

  /**
   * 返回仅由已存在来源值组成的经检查总和。
   *
   * @return 已知的定点总和
   */
  public long knownSumMinorUnits() {
    return knownSumMinorUnits;
  }

  /**
   * 返回聚合组中的来源数量。
   *
   * @return 来源计数
   */
  public int sourceCount() {
    return sourceCount;
  }

  /**
   * 返回有多少来源提供了此指标。
   *
   * @return 已存在来源计数
   */
  public int presentSourceCount() {
    return presentSourceCount;
  }

  /**
   * 返回是否每个来源都提供了此指标。
   *
   * @return 当总和完整时为 {@code true}
   */
  public boolean complete() {
    return complete;
  }

  /**
   * 仅在覆盖完整时返回总和。
   *
   * @return 完整的总和，或当至少缺少一个来源时为空
   */
  public OptionalLong completeSumMinorUnits() {
    return complete() ? OptionalLong.of(knownSumMinorUnits) : OptionalLong.empty();
  }

  /**
   * 返回规范的聚合哈希。
   *
   * @return 小写的 SHA-256 聚合哈希
   */
  public String aggregateHash() {
    return aggregateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyMetricAggregateV1)) {
      return false;
    }
    EconomyMetricAggregateV1 that = (EconomyMetricAggregateV1) other;
    return knownSumMinorUnits == that.knownSumMinorUnits
        && sourceCount == that.sourceCount
        && presentSourceCount == that.presentSourceCount;
  }

  @Override
  public int hashCode() {
    return Objects.hash(knownSumMinorUnits, sourceCount, presentSourceCount);
  }
}
