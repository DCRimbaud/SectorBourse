// 单个有序离线市场 tick 的不可变完整 fixture 输入，保留 Stage 2A 实际子对象。
// 持有指向开盘上下文、身份投影、tick 策略和 fixture 来源的四个非创世冻结哈希承诺。
// 不校验跨对象相等性，也不修改被引用对象；tickInputHash 在构造时由 OfflineCanonicalHash.tickInput 派生。
// dayId 与 tick 必须非负，generationId 必须为精确十位数。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketBaseSnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;

/**
 * 单个有序离线市场 tick 的不可变完整 fixture 输入。
 *
 * <p>该输入保留实际的 Stage 2A 子对象以及指向开盘 上下文、身份投影、tick 策略和 fixture 来源的冻结哈希承诺。它不校验 跨对象相等性，也不修改被引用的对象。
 */
public final class OfflineMarketTickInputV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String generationId;
  private final long dayId;
  private final long tick;
  private final NonGenesisHashRefV1 openContextHash;
  private final NonGenesisHashRefV1 identityProjectionHash;
  private final NonGenesisHashRefV1 policyHash;
  private final NonGenesisHashRefV1 fixtureProvenanceHash;
  private final MarketBaseSnapshot marketBaseSnapshot;
  private final ParticipantLiquidityInput participantLiquidityInput;
  private final LiquiditySnapshot liquiditySnapshot;
  private final ImpactState impactState;
  private final LiquidityDayState liquidityDayState;
  private final NonGenesisHashRefV1 tickInputHash;

  private OfflineMarketTickInputV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String generationId,
      long dayId,
      long tick,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      MarketBaseSnapshot marketBaseSnapshot,
      ParticipantLiquidityInput participantLiquidityInput,
      LiquiditySnapshot liquiditySnapshot,
      ImpactState impactState,
      LiquidityDayState liquidityDayState) {
    OfflineContractValidation.requireVersions(schemaVersion, canonicalEncodingVersion);
    OfflineContractValidation.requireNonNegative(dayId, "dayId");
    OfflineContractValidation.requireNonNegative(tick, "tick");

    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.generationId = OfflineContractValidation.requireGenerationId(generationId, "generationId");
    this.dayId = dayId;
    this.tick = tick;
    this.openContextHash = Objects.requireNonNull(openContextHash, "openContextHash");
    this.identityProjectionHash =
        Objects.requireNonNull(identityProjectionHash, "identityProjectionHash");
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
    this.fixtureProvenanceHash =
        Objects.requireNonNull(fixtureProvenanceHash, "fixtureProvenanceHash");
    this.marketBaseSnapshot = Objects.requireNonNull(marketBaseSnapshot, "marketBaseSnapshot");
    this.participantLiquidityInput =
        Objects.requireNonNull(participantLiquidityInput, "participantLiquidityInput");
    this.liquiditySnapshot = Objects.requireNonNull(liquiditySnapshot, "liquiditySnapshot");
    this.impactState = Objects.requireNonNull(impactState, "impactState");
    this.liquidityDayState = Objects.requireNonNull(liquidityDayState, "liquidityDayState");
    this.tickInputHash = OfflineCanonicalHash.tickInput(this);
  }

  /**
   * 创建经过校验的不可变 tick 输入并推导其规范哈希。
   *
   * @param schemaVersion schema 版本，固定为当前市场 schema 版本
   * @param canonicalEncodingVersion 规范编码版本，固定为当前版本
   * @param generationId 精确的十位生成标识符
   * @param dayId 非负市场日标识符
   * @param tick 非负有序 tick 标识符
   * @param openContextHash 非创世的开盘上下文承诺
   * @param identityProjectionHash 非创世的身份投影承诺
   * @param policyHash 非创世的保留 tick 策略承诺
   * @param fixtureProvenanceHash 非创世的 fixture 来源承诺
   * @param marketBaseSnapshot 此 tick 的市场基础快照
   * @param participantLiquidityInput 完整的参与者流动性输入
   * @param liquiditySnapshot 此 tick 的流动性快照
   * @param impactState 此 tick 的冲击状态
   * @param liquidityDayState 此 tick 的流动性日状态
   * @return 带有推导出的规范哈希的不可变 tick 输入
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本、生成标识或非负边界无效
   */
  public static OfflineMarketTickInputV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String generationId,
      long dayId,
      long tick,
      NonGenesisHashRefV1 openContextHash,
      NonGenesisHashRefV1 identityProjectionHash,
      NonGenesisHashRefV1 policyHash,
      NonGenesisHashRefV1 fixtureProvenanceHash,
      MarketBaseSnapshot marketBaseSnapshot,
      ParticipantLiquidityInput participantLiquidityInput,
      LiquiditySnapshot liquiditySnapshot,
      ImpactState impactState,
      LiquidityDayState liquidityDayState) {
    return new OfflineMarketTickInputV1(
        schemaVersion,
        canonicalEncodingVersion,
        generationId,
        dayId,
        tick,
        openContextHash,
        identityProjectionHash,
        policyHash,
        fixtureProvenanceHash,
        marketBaseSnapshot,
        participantLiquidityInput,
        liquiditySnapshot,
        impactState,
        liquidityDayState);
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
   * 返回生成标识符。
   *
   * @return 精确的十位生成 ID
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
   * 返回有序 tick 标识符。
   *
   * @return 非负 tick ID
   */
  public long tick() {
    return tick;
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
   * 返回保留的策略承诺。
   *
   * @return 非创世策略哈希
   */
  public NonGenesisHashRefV1 policyHash() {
    return policyHash;
  }

  /**
   * 返回 fixture 来源承诺。
   *
   * @return 非创世来源哈希
   */
  public NonGenesisHashRefV1 fixtureProvenanceHash() {
    return fixtureProvenanceHash;
  }

  /**
   * 返回市场基础快照。
   *
   * @return 不可变基础快照
   */
  public MarketBaseSnapshot marketBaseSnapshot() {
    return marketBaseSnapshot;
  }

  /**
   * 返回参与者流动性输入。
   *
   * @return 不可变参与者流动性输入
   */
  public ParticipantLiquidityInput participantLiquidityInput() {
    return participantLiquidityInput;
  }

  /**
   * 返回流动性快照。
   *
   * @return 不可变流动性快照
   */
  public LiquiditySnapshot liquiditySnapshot() {
    return liquiditySnapshot;
  }

  /**
   * 返回冲击状态。
   *
   * @return 不可变冲击状态
   */
  public ImpactState impactState() {
    return impactState;
  }

  /**
   * 返回流动性日状态。
   *
   * @return 不可变流动性日状态
   */
  public LiquidityDayState liquidityDayState() {
    return liquidityDayState;
  }

  /**
   * 返回推导出的规范 tick 输入哈希。
   *
   * @return 非创世规范输入哈希
   */
  public NonGenesisHashRefV1 tickInputHash() {
    return tickInputHash;
  }

  /**
   * 比较每个规范 tick 输入字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OfflineMarketTickInputV1)) {
      return false;
    }
    OfflineMarketTickInputV1 that = (OfflineMarketTickInputV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && tick == that.tick
        && generationId.equals(that.generationId)
        && openContextHash.value().equals(that.openContextHash.value())
        && identityProjectionHash.value().equals(that.identityProjectionHash.value())
        && policyHash.value().equals(that.policyHash.value())
        && fixtureProvenanceHash.value().equals(that.fixtureProvenanceHash.value())
        && marketBaseSnapshot.equals(that.marketBaseSnapshot)
        && participantLiquidityInput.equals(that.participantLiquidityInput)
        && liquiditySnapshot.equals(that.liquiditySnapshot)
        && impactState.equals(that.impactState)
        && liquidityDayState.equals(that.liquidityDayState)
        && tickInputHash.value().equals(that.tickInputHash.value());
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
        tick,
        openContextHash.value(),
        identityProjectionHash.value(),
        policyHash.value(),
        fixtureProvenanceHash.value(),
        marketBaseSnapshot,
        participantLiquidityInput,
        liquiditySnapshot,
        impactState,
        liquidityDayState,
        tickInputHash.value());
  }
}
