// 单个已关闭离线市场日的不可变摘要，承诺开盘与收盘子哈希及紧邻前序摘要。
// 校验本地边界、序列关系（序列零前序哈希必须为空，之后必须存在）与哈希形状。
// 仓库与 DAG 历史校验不在本类型范围内。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 单个已关闭离线市场日的不可变摘要。
 *
 * <p>该摘要承诺开盘与收盘子哈希，以及紧邻的前一个 摘要。此契约仅校验本地边界、与前序的序列关系、哈希形状， 以及非创世规则；仓库与 DAG 历史不在此类型范围内。
 */
public final class OfflineMarketDaySummaryV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long summarySequence;
  private final String generationId;
  private final long dayId;
  private final long dayOpenRootSequence;
  private final long dayCloseRootSequence;
  private final NonGenesisHashRefV1 openContextHash;
  private final NonGenesisHashRefV1 participantOpenInputHash;
  private final NonGenesisHashRefV1 openingBaseSnapshotHash;
  private final NonGenesisHashRefV1 closingBaseSnapshotHash;
  private final NonGenesisHashRefV1 openingImpactStateHash;
  private final NonGenesisHashRefV1 closingImpactStateHash;
  private final NonGenesisHashRefV1 finalLiquiditySnapshotHash;
  private final NonGenesisHashRefV1 closingLiquidityDayStateHash;
  private final Optional<HashRefV1> previousSummaryHash;
  private final NonGenesisHashRefV1 fixtureProvenanceHash;
  private final NonGenesisHashRefV1 tickPolicyHash;
  private final NonGenesisHashRefV1 summaryHash;

  private OfflineMarketDaySummaryV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long summarySequence,
      String generationId,
      long dayId,
      long dayOpenRootSequence,
      long dayCloseRootSequence,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 participantOpenInputHash,
      NonGenesisHashRefV1 openingBaseSnapshotHash,
      NonGenesisHashRefV1 closingBaseSnapshotHash,
      NonGenesisHashRefV1 openingImpactStateHash,
      NonGenesisHashRefV1 closingImpactStateHash,
      NonGenesisHashRefV1 finalLiquiditySnapshotHash,
      NonGenesisHashRefV1 closingLiquidityDayStateHash,
      Optional<HashRefV1> previousSummaryHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      NonGenesisHashRefV1 tickPolicyHash) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(summarySequence, "summarySequence");
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(dayOpenRootSequence, "dayOpenRootSequence");
    OfflineContractValidation.requireNonNegative(dayCloseRootSequence, "dayCloseRootSequence");
    Optional<HashRefV1> checkedPreviousSummaryHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            previousSummaryHash, "previousSummaryHash");
    if (summarySequence == 0L && checkedPreviousSummaryHash.isPresent()) {
      throw new IllegalArgumentException("previousSummaryHash must be empty for sequence zero");
    }
    if (summarySequence > 0L && !checkedPreviousSummaryHash.isPresent()) {
      throw new IllegalArgumentException("previousSummaryHash must be present after sequence zero");
    }

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.summarySequence = summarySequence;
    this.generationId = OfflineContractValidation.requireGenerationId(generationId, "generationId");
    this.dayId = dayId;
    this.dayOpenRootSequence = dayOpenRootSequence;
    this.dayCloseRootSequence = dayCloseRootSequence;
    this.openContextHash = Objects.requireNonNull(openContextHash, "openContextHash");
    this.participantOpenInputHash =
        Objects.requireNonNull(participantOpenInputHash, "participantOpenInputHash");
    this.openingBaseSnapshotHash =
        Objects.requireNonNull(openingBaseSnapshotHash, "openingBaseSnapshotHash");
    this.closingBaseSnapshotHash =
        Objects.requireNonNull(closingBaseSnapshotHash, "closingBaseSnapshotHash");
    this.openingImpactStateHash =
        Objects.requireNonNull(openingImpactStateHash, "openingImpactStateHash");
    this.closingImpactStateHash =
        Objects.requireNonNull(closingImpactStateHash, "closingImpactStateHash");
    this.finalLiquiditySnapshotHash =
        Objects.requireNonNull(finalLiquiditySnapshotHash, "finalLiquiditySnapshotHash");
    this.closingLiquidityDayStateHash =
        Objects.requireNonNull(closingLiquidityDayStateHash, "closingLiquidityDayStateHash");
    this.previousSummaryHash = checkedPreviousSummaryHash;
    this.fixtureProvenanceHash =
        Objects.requireNonNull(fixtureProvenanceHash, "fixtureProvenanceHash");
    this.tickPolicyHash = Objects.requireNonNull(tickPolicyHash, "tickPolicyHash");
    this.summaryHash = OfflineCanonicalHash.daySummary(this);
  }

  /**
   * 创建一个经过校验的不可变市场日摘要，并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param summarySequence 非负的时间顺序摘要序列
   * @param generationId 精确十位的生成标识符
   * @param dayId 非负的市场日标识符
   * @param dayOpenRootSequence 日开盘时的非负根序列
   * @param dayCloseRootSequence 日收盘时的非负根序列
   * @param openContextHash 非创世的开盘上下文哈希
   * @param participantOpenInputHash 非创世的参与者开盘输入哈希
   * @param openingBaseSnapshotHash 非创世的开盘基础快照哈希
   * @param closingBaseSnapshotHash 非创世的收盘基础快照哈希
   * @param openingImpactStateHash 非创世的开盘冲击状态哈希
   * @param closingImpactStateHash 非创世的收盘冲击状态哈希
   * @param finalLiquiditySnapshotHash 非创世的最终流动性快照哈希
   * @param closingLiquidityDayStateHash 非创世的收盘流动性日状态哈希
   * @param previousSummaryHash 可选的非创世紧邻前一个摘要哈希
   * @param fixtureProvenanceHash 非创世的 fixture 来源哈希
   * @param tickPolicyHash 非创世的保留 tick 策略哈希
   * @return 带有推导规范哈希的不可变日摘要
   * @throws NullPointerException 如果必需引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、生成标识、边界、序列关系或 哈希无效
   */
  public static OfflineMarketDaySummaryV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long summarySequence,
      String generationId,
      long dayId,
      long dayOpenRootSequence,
      long dayCloseRootSequence,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 participantOpenInputHash,
      NonGenesisHashRefV1 openingBaseSnapshotHash,
      NonGenesisHashRefV1 closingBaseSnapshotHash,
      NonGenesisHashRefV1 openingImpactStateHash,
      NonGenesisHashRefV1 closingImpactStateHash,
      NonGenesisHashRefV1 finalLiquiditySnapshotHash,
      NonGenesisHashRefV1 closingLiquidityDayStateHash,
      Optional<HashRefV1> previousSummaryHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      NonGenesisHashRefV1 tickPolicyHash) {
    return new OfflineMarketDaySummaryV1(
        schemaVersion,
        canonicalEncodingVersion,
        summarySequence,
        generationId,
        dayId,
        dayOpenRootSequence,
        dayCloseRootSequence,
        openContextHash,
        participantOpenInputHash,
        openingBaseSnapshotHash,
        closingBaseSnapshotHash,
        openingImpactStateHash,
        closingImpactStateHash,
        finalLiquiditySnapshotHash,
        closingLiquidityDayStateHash,
        previousSummaryHash,
        fixtureProvenanceHash,
        tickPolicyHash);
  }

  /**
   * 返回 schema 版本。
   *
   * @return 当前市场 schema 版本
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
   * 返回时间顺序摘要序列。
   *
   * @return 非负的摘要序列
   */
  public long summarySequence() {
    return summarySequence;
  }

  /**
   * 返回生成标识符。
   *
   * @return 精确十位的生成 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回市场日标识符。
   *
   * @return 非负的日 ID
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回日开盘时的根序列。
   *
   * @return 非负的开盘根序列
   */
  public long dayOpenRootSequence() {
    return dayOpenRootSequence;
  }

  /**
   * 返回日收盘时的根序列。
   *
   * @return 非负的收盘根序列
   */
  public long dayCloseRootSequence() {
    return dayCloseRootSequence;
  }

  /**
   * 返回开盘上下文哈希。
   *
   * @return 非创世的上下文哈希
   */
  public NonGenesisHashRefV1 openContextHash() {
    return openContextHash;
  }

  /**
   * 返回参与者开盘输入哈希。
   *
   * @return 非创世的参与者开盘哈希
   */
  public NonGenesisHashRefV1 participantOpenInputHash() {
    return participantOpenInputHash;
  }

  /**
   * 返回开盘基础快照哈希。
   *
   * @return 非创世的开盘基础哈希
   */
  public NonGenesisHashRefV1 openingBaseSnapshotHash() {
    return openingBaseSnapshotHash;
  }

  /**
   * 返回收盘基础快照哈希。
   *
   * @return 非创世的收盘基础哈希
   */
  public NonGenesisHashRefV1 closingBaseSnapshotHash() {
    return closingBaseSnapshotHash;
  }

  /**
   * 返回开盘冲击状态哈希。
   *
   * @return 非创世的开盘冲击哈希
   */
  public NonGenesisHashRefV1 openingImpactStateHash() {
    return openingImpactStateHash;
  }

  /**
   * 返回收盘冲击状态哈希。
   *
   * @return 非创世的收盘冲击哈希
   */
  public NonGenesisHashRefV1 closingImpactStateHash() {
    return closingImpactStateHash;
  }

  /**
   * 返回最终流动性快照哈希。
   *
   * @return 非创世的最终快照哈希
   */
  public NonGenesisHashRefV1 finalLiquiditySnapshotHash() {
    return finalLiquiditySnapshotHash;
  }

  /**
   * 返回收盘流动性日状态哈希。
   *
   * @return 非创世的收盘日状态哈希
   */
  public NonGenesisHashRefV1 closingLiquidityDayStateHash() {
    return closingLiquidityDayStateHash;
  }

  /**
   * 返回可选的紧邻前一个摘要哈希。
   *
   * @return 序列为零时为空，否则为非创世的前一个摘要哈希
   */
  public Optional<HashRefV1> previousSummaryHash() {
    return previousSummaryHash;
  }

  /**
   * 返回 fixture 来源哈希。
   *
   * @return 非创世的来源哈希
   */
  public NonGenesisHashRefV1 fixtureProvenanceHash() {
    return fixtureProvenanceHash;
  }

  /**
   * 返回保留 tick 策略哈希。
   *
   * @return 非创世的 tick 策略哈希
   */
  public NonGenesisHashRefV1 tickPolicyHash() {
    return tickPolicyHash;
  }

  /**
   * 返回推导的规范摘要哈希。
   *
   * @return 非创世的规范摘要哈希
   */
  public NonGenesisHashRefV1 summaryHash() {
    return summaryHash;
  }

  /**
   * 比较所有规范摘要字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketDaySummaryV1)) {
      return false;
    }
    OfflineMarketDaySummaryV1 that = (OfflineMarketDaySummaryV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && summarySequence == that.summarySequence
        && dayId == that.dayId
        && dayOpenRootSequence == that.dayOpenRootSequence
        && dayCloseRootSequence == that.dayCloseRootSequence
        && generationId.equals(that.generationId)
        && openContextHash.value().equals(that.openContextHash.value())
        && participantOpenInputHash.value().equals(that.participantOpenInputHash.value())
        && openingBaseSnapshotHash.value().equals(that.openingBaseSnapshotHash.value())
        && closingBaseSnapshotHash.value().equals(that.closingBaseSnapshotHash.value())
        && openingImpactStateHash.value().equals(that.openingImpactStateHash.value())
        && closingImpactStateHash.value().equals(that.closingImpactStateHash.value())
        && finalLiquiditySnapshotHash.value().equals(that.finalLiquiditySnapshotHash.value())
        && closingLiquidityDayStateHash.value().equals(that.closingLiquidityDayStateHash.value())
        && optionalHashEquals(previousSummaryHash, that.previousSummaryHash)
        && fixtureProvenanceHash.value().equals(that.fixtureProvenanceHash.value())
        && tickPolicyHash.value().equals(that.tickPolicyHash.value())
        && summaryHash.value().equals(that.summaryHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        summarySequence,
        generationId,
        dayId,
        dayOpenRootSequence,
        dayCloseRootSequence,
        openContextHash.value(),
        participantOpenInputHash.value(),
        openingBaseSnapshotHash.value(),
        closingBaseSnapshotHash.value(),
        openingImpactStateHash.value(),
        closingImpactStateHash.value(),
        finalLiquiditySnapshotHash.value(),
        closingLiquidityDayStateHash.value(),
        optionalHashValue(previousSummaryHash),
        fixtureProvenanceHash.value(),
        tickPolicyHash.value(),
        summaryHash.value());
  }

  private static boolean optionalHashEquals(Optional<HashRefV1> first, Optional<HashRefV1> second) {
    if (first.isPresent() != second.isPresent()) {
      return false;
    }
    return !first.isPresent() || first.get().value().equals(second.get().value());
  }

  private static String optionalHashValue(Optional<HashRefV1> value) {
    return value.isPresent() ? value.get().value() : "";
  }
}
