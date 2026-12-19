// 关闭一个离线市场日的不可变完整夹具输入，保留实际的日汇总子对象。
// 提交开盘上下文、身份投影、策略、夹具来源等承诺及预期日状态与可选最终快照哈希。
// 规范哈希仅提交到日汇总已验证的汇总哈希，不执行跨对象 DAG 验证。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 用于关闭一个离线市场日的不可变完整夹具输入。
 *
 * <p>该输入保留实际的不可变日汇总子对象。其规范哈希仅提交 到该子对象已验证的汇总哈希，不执行跨对象 DAG 验证。
 */
public final class OfflineMarketDayCloseInputV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String generationId;
  private final long dayId;
  private final long eventTick;
  private final NonGenesisHashRefV1 openContextHash;
  private final NonGenesisHashRefV1 identityProjectionHash;
  private final NonGenesisHashRefV1 policyHash;
  private final NonGenesisHashRefV1 fixtureProvenanceHash;
  private final NonGenesisHashRefV1 expectedDayStateHash;
  private final Optional<HashRefV1> expectedLastSnapshotHash;
  private final OfflineMarketDaySummaryV1 daySummary;
  private final NonGenesisHashRefV1 closeInputHash;

  private OfflineMarketDayCloseInputV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String generationId,
      long dayId,
      long eventTick,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      NonGenesisHashRefV1 expectedDayStateHash,
      Optional<HashRefV1> expectedLastSnapshotHash,
      OfflineMarketDaySummaryV1 daySummary) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(eventTick, "eventTick");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.generationId = OfflineContractValidation.requireGenerationId(generationId, "generationId");
    this.dayId = dayId;
    this.eventTick = eventTick;
    this.openContextHash = Objects.requireNonNull(openContextHash, "openContextHash");
    this.identityProjectionHash =
        Objects.requireNonNull(identityProjectionHash, "identityProjectionHash");
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
    this.fixtureProvenanceHash =
        Objects.requireNonNull(fixtureProvenanceHash, "fixtureProvenanceHash");
    this.expectedDayStateHash =
        Objects.requireNonNull(expectedDayStateHash, "expectedDayStateHash");
    this.expectedLastSnapshotHash =
        OfflineContractValidation.requireOptionalNonGenesisHash(
            expectedLastSnapshotHash, "expectedLastSnapshotHash");
    this.daySummary = Objects.requireNonNull(daySummary, "daySummary");
    this.closeInputHash = OfflineCanonicalHash.dayCloseInput(this);
  }

  /**
   * 创建已验证的不可变日收盘输入并派生其规范哈希。
   *
   * @param schemaVersion 模式版本，固定为当前市场模式版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param generationId 精确十位的生成标识符
   * @param dayId 非负市场日标识符
   * @param eventTick 非负收盘事件 tick
   * @param openContextHash 非创世的开盘上下文承诺
   * @param identityProjectionHash 非创世的身份投影承诺
   * @param policyHash 非创世的保留 tick 策略承诺
   * @param fixtureProvenanceHash 非创世的夹具来源承诺
   * @param expectedDayStateHash 非创世的预期日状态哈希
   * @param expectedLastSnapshotHash 可选的非创世最终快照承诺
   * @param daySummary 不可变的完整日汇总子对象
   * @return 带有派生规范哈希的不可变日收盘输入
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、生成、边界或哈希无效
   */
  public static OfflineMarketDayCloseInputV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String generationId,
      long dayId,
      long eventTick,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      NonGenesisHashRefV1 expectedDayStateHash,
      Optional<HashRefV1> expectedLastSnapshotHash,
      OfflineMarketDaySummaryV1 daySummary) {
    return new OfflineMarketDayCloseInputV1(
        schemaVersion,
        canonicalEncodingVersion,
        generationId,
        dayId,
        eventTick,
        openContextHash,
        identityProjectionHash,
        policyHash,
        fixtureProvenanceHash,
        expectedDayStateHash,
        expectedLastSnapshotHash,
        daySummary);
  }

  /**
   * 返回模式版本。
   *
   * @return 当前市场模式版本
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
   * @return 非负日 ID
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回显式收盘事件 tick。
   *
   * @return 非负事件 tick
   */
  public long eventTick() {
    return eventTick;
  }

  /**
   * 返回开盘上下文承诺。
   *
   * @return 非创世上下文哈希
   */
  public NonGenesisHashRefV1 openContextHash() {
    return openContextHash;
  }

  /**
   * 返回身份投影承诺。
   *
   * @return 非创世身份哈希
   */
  public NonGenesisHashRefV1 identityProjectionHash() {
    return identityProjectionHash;
  }

  /**
   * 返回保留策略承诺。
   *
   * @return 非创世策略哈希
   */
  public NonGenesisHashRefV1 policyHash() {
    return policyHash;
  }

  /**
   * 返回夹具来源承诺。
   *
   * @return 非创世来源哈希
   */
  public NonGenesisHashRefV1 fixtureProvenanceHash() {
    return fixtureProvenanceHash;
  }

  /**
   * 返回预期的流动性日状态哈希。
   *
   * @return 非创世预期日状态哈希
   */
  public NonGenesisHashRefV1 expectedDayStateHash() {
    return expectedDayStateHash;
  }

  /**
   * 返回可选的预期最终快照哈希。
   *
   * @return 可选的非创世最终快照哈希
   */
  public Optional<HashRefV1> expectedLastSnapshotHash() {
    return expectedLastSnapshotHash;
  }

  /**
   * 返回完整的日汇总子对象。
   *
   * @return 不可变的市场日汇总
   */
  public OfflineMarketDaySummaryV1 daySummary() {
    return daySummary;
  }

  /**
   * 返回派生的规范日收盘输入哈希。
   *
   * @return 非创世规范输入哈希
   */
  public NonGenesisHashRefV1 closeInputHash() {
    return closeInputHash;
  }

  /**
   * 比较每个规范日收盘输入字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketDayCloseInputV1)) {
      return false;
    }
    OfflineMarketDayCloseInputV1 that = (OfflineMarketDayCloseInputV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && eventTick == that.eventTick
        && generationId.equals(that.generationId)
        && openContextHash.value().equals(that.openContextHash.value())
        && identityProjectionHash.value().equals(that.identityProjectionHash.value())
        && policyHash.value().equals(that.policyHash.value())
        && fixtureProvenanceHash.value().equals(that.fixtureProvenanceHash.value())
        && expectedDayStateHash.value().equals(that.expectedDayStateHash.value())
        && optionalHashEquals(expectedLastSnapshotHash, that.expectedLastSnapshotHash)
        && daySummary.equals(that.daySummary)
        && closeInputHash.value().equals(that.closeInputHash.value());
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的内存中哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        generationId,
        dayId,
        eventTick,
        openContextHash.value(),
        identityProjectionHash.value(),
        policyHash.value(),
        fixtureProvenanceHash.value(),
        expectedDayStateHash.value(),
        optionalHashValue(expectedLastSnapshotHash),
        daySummary,
        closeInputHash.value());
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
