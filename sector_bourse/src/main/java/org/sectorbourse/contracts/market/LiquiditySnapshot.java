/*
 * 职责：承载 Rust ABI154 已校验并派生哈希的每 tick 最终流动性快照 DTO。
 * 边界：Java 只保存不可变字段；预算、冲击、价差约束与哈希均由 Rust 单源负责。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import sxb.protocol.SxbMarketOrderRiskLiquiditySnapshotProjectionV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/** 不可变的每 tick 最终流动性快照。 */
public final class LiquiditySnapshot {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long tick;
  private final long dayId;
  private final String generationId;
  private final Price cleanMark;
  private final Price bid;
  private final Price ask;
  private final RateBps spreadBps;
  private final RateBps effectiveSpreadBps;
  private final Quantity lotSizeUnits;
  private final Quantity baseVolumeAtOpen;
  private final Quantity tickBudget;
  private final Quantity dailyPlayerBudget;
  private final Quantity dailyPlayerConsumed;
  private final RateBps permanentImpact;
  private final RateBps temporaryImpactCapBps;
  private final RateBps permanentImpactCapBps;
  private final RateBps inventoryPressureBps;
  private final RateBps inventoryPressureCapBps;
  private final long impactStateVersion;
  private final String impactStateHash;
  private final long liquidityPolicyVersion;
  private final String liquidityPolicyHash;
  private final String marketBaseSnapshotHash;
  private final String participantOpenInputId;
  private final String participantOpenInputHash;
  private final String participantLiquidityInputId;
  private final String participantLiquidityInputHash;
  private final long stateVersion;
  private final String snapshotHash;

  private LiquiditySnapshot(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long tick,
      long dayId,
      String generationId,
      Price cleanMark,
      Price bid,
      Price ask,
      RateBps spreadBps,
      RateBps effectiveSpreadBps,
      Quantity lotSizeUnits,
      Quantity baseVolumeAtOpen,
      Quantity tickBudget,
      Quantity dailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      RateBps permanentImpact,
      RateBps temporaryImpactCapBps,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      long impactStateVersion,
      String impactStateHash,
      long liquidityPolicyVersion,
      String liquidityPolicyHash,
      String marketBaseSnapshotHash,
      String participantOpenInputId,
      String participantOpenInputHash,
      String participantLiquidityInputId,
      String participantLiquidityInputHash,
      long stateVersion,
      String snapshotHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.tick = tick;
    this.dayId = dayId;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
    this.bid = Objects.requireNonNull(bid, "bid");
    this.ask = Objects.requireNonNull(ask, "ask");
    this.spreadBps = Objects.requireNonNull(spreadBps, "spreadBps");
    this.effectiveSpreadBps = Objects.requireNonNull(effectiveSpreadBps, "effectiveSpreadBps");
    this.lotSizeUnits = Objects.requireNonNull(lotSizeUnits, "lotSizeUnits");
    this.baseVolumeAtOpen = Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen");
    this.tickBudget = Objects.requireNonNull(tickBudget, "tickBudget");
    this.dailyPlayerBudget = Objects.requireNonNull(dailyPlayerBudget, "dailyPlayerBudget");
    this.dailyPlayerConsumed = Objects.requireNonNull(dailyPlayerConsumed, "dailyPlayerConsumed");
    this.permanentImpact = Objects.requireNonNull(permanentImpact, "permanentImpact");
    this.temporaryImpactCapBps =
        Objects.requireNonNull(temporaryImpactCapBps, "temporaryImpactCapBps");
    this.permanentImpactCapBps =
        Objects.requireNonNull(permanentImpactCapBps, "permanentImpactCapBps");
    this.inventoryPressureBps =
        Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps");
    this.inventoryPressureCapBps =
        Objects.requireNonNull(inventoryPressureCapBps, "inventoryPressureCapBps");
    this.impactStateVersion = impactStateVersion;
    this.impactStateHash = Objects.requireNonNull(impactStateHash, "impactStateHash");
    this.liquidityPolicyVersion = liquidityPolicyVersion;
    this.liquidityPolicyHash = Objects.requireNonNull(liquidityPolicyHash, "liquidityPolicyHash");
    this.marketBaseSnapshotHash =
        Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.participantOpenInputId =
        Objects.requireNonNull(participantOpenInputId, "participantOpenInputId");
    this.participantOpenInputHash =
        Objects.requireNonNull(participantOpenInputHash, "participantOpenInputHash");
    this.participantLiquidityInputId =
        Objects.requireNonNull(participantLiquidityInputId, "participantLiquidityInputId");
    this.participantLiquidityInputHash =
        Objects.requireNonNull(participantLiquidityInputHash, "participantLiquidityInputHash");
    this.stateVersion = stateVersion;
    this.snapshotHash = Objects.requireNonNull(snapshotHash, "snapshotHash");
  }

  /**
   * 创建一个经过校验的最终流动性快照。
   *
   * @param schemaVersion schema 版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param instrumentId 规范标的标识
   * @param tick 非负 tick
   * @param dayId 非负日标识
   * @param generationId 十位数字的代标识
   * @param cleanMark 正的干净标记价
   * @param bid 正的买价
   * @param ask 正的卖价，且不低于买价
   * @param spreadBps 非负基础价差
   * @param effectiveSpreadBps 非负有效价差
   * @param lotSizeUnits 正的手数大小
   * @param baseVolumeAtOpen 非负开盘基础成交量
   * @param tickBudget 非负 tick 预算
   * @param dailyPlayerBudget 非负日预算
   * @param dailyPlayerConsumed 非负已消耗预算
   * @param permanentImpact 带符号的永久冲击
   * @param temporaryImpactCapBps 非负临时冲击上限
   * @param permanentImpactCapBps 非负永久冲击上限
   * @param inventoryPressureBps 带符号的库存压力
   * @param inventoryPressureCapBps 非负库存压力上限
   * @param impactStateVersion 非负来源冲击版本
   * @param impactStateHash 非创世来源冲击哈希
   * @param liquidityPolicyVersion 非负策略版本
   * @param liquidityPolicyHash 非创世策略哈希
   * @param marketBaseSnapshotHash 非创世基础快照哈希
   * @param participantOpenInputId 稳定的参与者开盘输入标识
   * @param participantOpenInputHash 非创世参与者开盘输入哈希
   * @param participantLiquidityInputId 稳定的参与者流动性输入标识
   * @param participantLiquidityInputHash 非创世参与者流动性输入哈希
   * @param stateVersion 非负快照状态版本
   * @return 带有派生哈希的不可变快照
   * @throws NullPointerException 当必需参数为 {@code null} 时
   * @throws IllegalArgumentException 当某字段违反 schema 时
   */
  public static LiquiditySnapshot create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long tick,
      long dayId,
      String generationId,
      Price cleanMark,
      Price bid,
      Price ask,
      RateBps spreadBps,
      RateBps effectiveSpreadBps,
      Quantity lotSizeUnits,
      Quantity baseVolumeAtOpen,
      Quantity tickBudget,
      Quantity dailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      RateBps permanentImpact,
      RateBps temporaryImpactCapBps,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      long impactStateVersion,
      String impactStateHash,
      long liquidityPolicyVersion,
      String liquidityPolicyHash,
      String marketBaseSnapshotHash,
      String participantOpenInputId,
      String participantOpenInputHash,
      String participantLiquidityInputId,
      String participantLiquidityInputHash,
      long stateVersion) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_LIQUIDITY_SNAPSHOT");
    SxbMarketOrderRiskLiquiditySnapshotProjectionV1T input =
        new SxbMarketOrderRiskLiquiditySnapshotProjectionV1T();
    input.setSchemaVersion(schemaVersion);
    input.setCanonicalEncodingVersion(canonicalEncodingVersion);
    input.setInstrumentId(Objects.requireNonNull(instrumentId, "instrumentId"));
    input.setTick(tick);
    input.setDayId(dayId);
    input.setGenerationId(Objects.requireNonNull(generationId, "generationId"));
    input.setCleanMark(Objects.requireNonNull(cleanMark, "cleanMark").raw());
    input.setBid(Objects.requireNonNull(bid, "bid").raw());
    input.setAsk(Objects.requireNonNull(ask, "ask").raw());
    input.setSpreadBps(Objects.requireNonNull(spreadBps, "spreadBps").minorUnits());
    input.setEffectiveSpreadBps(
        Objects.requireNonNull(effectiveSpreadBps, "effectiveSpreadBps").minorUnits());
    input.setLotSizeUnits(Objects.requireNonNull(lotSizeUnits, "lotSizeUnits").units());
    input.setBaseVolumeAtOpen(Objects.requireNonNull(baseVolumeAtOpen, "baseVolumeAtOpen").units());
    input.setTickBudget(Objects.requireNonNull(tickBudget, "tickBudget").units());
    input.setDailyPlayerBudget(
        Objects.requireNonNull(dailyPlayerBudget, "dailyPlayerBudget").units());
    input.setDailyPlayerConsumed(
        Objects.requireNonNull(dailyPlayerConsumed, "dailyPlayerConsumed").units());
    input.setPermanentImpact(
        Objects.requireNonNull(permanentImpact, "permanentImpact").minorUnits());
    input.setTemporaryImpactCapBps(
        Objects.requireNonNull(temporaryImpactCapBps, "temporaryImpactCapBps").minorUnits());
    input.setPermanentImpactCapBps(
        Objects.requireNonNull(permanentImpactCapBps, "permanentImpactCapBps").minorUnits());
    input.setInventoryPressureBps(
        Objects.requireNonNull(inventoryPressureBps, "inventoryPressureBps").minorUnits());
    input.setInventoryPressureCapBps(
        Objects.requireNonNull(inventoryPressureCapBps, "inventoryPressureCapBps").minorUnits());
    input.setImpactStateVersion(impactStateVersion);
    input.setImpactStateHash(Objects.requireNonNull(impactStateHash, "impactStateHash"));
    input.setLiquidityPolicyVersion(liquidityPolicyVersion);
    input.setLiquidityPolicyHash(
        Objects.requireNonNull(liquidityPolicyHash, "liquidityPolicyHash"));
    input.setMarketBaseSnapshotHash(
        Objects.requireNonNull(marketBaseSnapshotHash, "marketBaseSnapshotHash"));
    input.setParticipantOpenInputId(
        Objects.requireNonNull(participantOpenInputId, "participantOpenInputId"));
    input.setParticipantOpenInputHash(
        Objects.requireNonNull(participantOpenInputHash, "participantOpenInputHash"));
    input.setParticipantLiquidityInputId(
        Objects.requireNonNull(participantLiquidityInputId, "participantLiquidityInputId"));
    input.setParticipantLiquidityInputHash(
        Objects.requireNonNull(participantLiquidityInputHash, "participantLiquidityInputHash"));
    input.setStateVersion(stateVersion);
    request.setLiquiditySnapshot(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    return new LiquiditySnapshot(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        tick,
        dayId,
        generationId,
        cleanMark,
        bid,
        ask,
        spreadBps,
        effectiveSpreadBps,
        lotSizeUnits,
        baseVolumeAtOpen,
        tickBudget,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        permanentImpact,
        temporaryImpactCapBps,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        impactStateVersion,
        impactStateHash,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        marketBaseSnapshotHash,
        participantOpenInputId,
        participantOpenInputHash,
        participantLiquidityInputId,
        participantLiquidityInputHash,
        stateVersion,
        Objects.requireNonNull(result.getProjectedHash(), "snapshotHash"));
  }

  /** 映射 Rust 已校验并携带规范哈希的最终流动性快照字段。 */
  public static LiquiditySnapshot fromAuthoritativeFields(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long tick,
      long dayId,
      String generationId,
      Price cleanMark,
      Price bid,
      Price ask,
      RateBps spreadBps,
      RateBps effectiveSpreadBps,
      Quantity lotSizeUnits,
      Quantity baseVolumeAtOpen,
      Quantity tickBudget,
      Quantity dailyPlayerBudget,
      Quantity dailyPlayerConsumed,
      RateBps permanentImpact,
      RateBps temporaryImpactCapBps,
      RateBps permanentImpactCapBps,
      RateBps inventoryPressureBps,
      RateBps inventoryPressureCapBps,
      long impactStateVersion,
      String impactStateHash,
      long liquidityPolicyVersion,
      String liquidityPolicyHash,
      String marketBaseSnapshotHash,
      String participantOpenInputId,
      String participantOpenInputHash,
      String participantLiquidityInputId,
      String participantLiquidityInputHash,
      long stateVersion,
      String snapshotHash) {
    return new LiquiditySnapshot(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        tick,
        dayId,
        generationId,
        cleanMark,
        bid,
        ask,
        spreadBps,
        effectiveSpreadBps,
        lotSizeUnits,
        baseVolumeAtOpen,
        tickBudget,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        permanentImpact,
        temporaryImpactCapBps,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        impactStateVersion,
        impactStateHash,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        marketBaseSnapshotHash,
        participantOpenInputId,
        participantOpenInputHash,
        participantLiquidityInputId,
        participantLiquidityInputHash,
        stateVersion,
        snapshotHash);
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
   * @return 固定的规范编码版本
   */
  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  /**
   * 返回规范标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回快照 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回快照日标识。
   *
   * @return 非负日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回代标识。
   *
   * @return 十位数字的代 ID
   */
  public String generationId() {
    return generationId;
  }

  /**
   * 返回干净标记价。
   *
   * @return 正的不可变标记价
   */
  public Price cleanMark() {
    return cleanMark;
  }

  /**
   * 返回买价。
   *
   * @return 正的不可变买价
   */
  public Price bid() {
    return bid;
  }

  /**
   * 返回卖价。
   *
   * @return 正的不可变卖价
   */
  public Price ask() {
    return ask;
  }

  /**
   * 返回基础价差。
   *
   * @return 非负基点费率
   */
  public RateBps spreadBps() {
    return spreadBps;
  }

  /**
   * 返回有效价差。
   *
   * @return 非负基点费率
   */
  public RateBps effectiveSpreadBps() {
    return effectiveSpreadBps;
  }

  /**
   * 返回交易手数大小。
   *
   * @return 正的数量
   */
  public Quantity lotSizeUnits() {
    return lotSizeUnits;
  }

  /**
   * 返回冻结的开盘基础成交量。
   *
   * @return 非负数量
   */
  public Quantity baseVolumeAtOpen() {
    return baseVolumeAtOpen;
  }

  /**
   * 返回 tick 预算。
   *
   * @return 非负数量
   */
  public Quantity tickBudget() {
    return tickBudget;
  }

  /**
   * 返回玩家日预算。
   *
   * @return 非负数量
   */
  public Quantity dailyPlayerBudget() {
    return dailyPlayerBudget;
  }

  /**
   * 返回已消耗的玩家日预算。
   *
   * @return 非负数量
   */
  public Quantity dailyPlayerConsumed() {
    return dailyPlayerConsumed;
  }

  /**
   * 返回永久冲击投影。
   *
   * @return 带符号的永久冲击
   */
  public RateBps permanentImpact() {
    return permanentImpact;
  }

  /**
   * 返回临时冲击上限。
   *
   * @return 非负上限
   */
  public RateBps temporaryImpactCapBps() {
    return temporaryImpactCapBps;
  }

  /**
   * 返回永久冲击上限。
   *
   * @return 非负上限
   */
  public RateBps permanentImpactCapBps() {
    return permanentImpactCapBps;
  }

  /**
   * 返回库存压力投影。
   *
   * @return 带符号的库存压力
   */
  public RateBps inventoryPressureBps() {
    return inventoryPressureBps;
  }

  /**
   * 返回库存压力上限。
   *
   * @return 非负上限
   */
  public RateBps inventoryPressureCapBps() {
    return inventoryPressureCapBps;
  }

  /**
   * 返回投影的冲击状态版本。
   *
   * @return 非负版本
   */
  public long impactStateVersion() {
    return impactStateVersion;
  }

  /**
   * 返回投影的冲击状态哈希。
   *
   * @return 非创世哈希
   */
  public String impactStateHash() {
    return impactStateHash;
  }

  /**
   * 返回流动性策略版本。
   *
   * @return 非负版本
   */
  public long liquidityPolicyVersion() {
    return liquidityPolicyVersion;
  }

  /**
   * 返回流动性策略哈希。
   *
   * @return 非创世哈希
   */
  public String liquidityPolicyHash() {
    return liquidityPolicyHash;
  }

  /**
   * 返回市场基础快照哈希。
   *
   * @return 非创世基础哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回参与者开盘输入标识。
   *
   * @return 稳定 ID
   */
  public String participantOpenInputId() {
    return participantOpenInputId;
  }

  /**
   * 返回参与者开盘输入哈希。
   *
   * @return 非创世哈希
   */
  public String participantOpenInputHash() {
    return participantOpenInputHash;
  }

  /**
   * 返回参与者流动性输入标识。
   *
   * @return 稳定 ID
   */
  public String participantLiquidityInputId() {
    return participantLiquidityInputId;
  }

  /**
   * 返回参与者流动性输入哈希。
   *
   * @return 非创世哈希
   */
  public String participantLiquidityInputHash() {
    return participantLiquidityInputHash;
  }

  /**
   * 返回快照状态版本。
   *
   * @return 非负版本
   */
  public long stateVersion() {
    return stateVersion;
  }

  /**
   * 返回派生的最终快照哈希。
   *
   * @return 小写 SHA-256 值
   */
  public String snapshotHash() {
    return snapshotHash;
  }

  /**
   * 比较每一个规范字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LiquiditySnapshot)) {
      return false;
    }
    LiquiditySnapshot that = (LiquiditySnapshot) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && tick == that.tick
        && dayId == that.dayId
        && impactStateVersion == that.impactStateVersion
        && liquidityPolicyVersion == that.liquidityPolicyVersion
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
        && generationId.equals(that.generationId)
        && cleanMark.equals(that.cleanMark)
        && bid.equals(that.bid)
        && ask.equals(that.ask)
        && spreadBps.equals(that.spreadBps)
        && effectiveSpreadBps.equals(that.effectiveSpreadBps)
        && lotSizeUnits.equals(that.lotSizeUnits)
        && baseVolumeAtOpen.equals(that.baseVolumeAtOpen)
        && tickBudget.equals(that.tickBudget)
        && dailyPlayerBudget.equals(that.dailyPlayerBudget)
        && dailyPlayerConsumed.equals(that.dailyPlayerConsumed)
        && permanentImpact.equals(that.permanentImpact)
        && temporaryImpactCapBps.equals(that.temporaryImpactCapBps)
        && permanentImpactCapBps.equals(that.permanentImpactCapBps)
        && inventoryPressureBps.equals(that.inventoryPressureBps)
        && inventoryPressureCapBps.equals(that.inventoryPressureCapBps)
        && impactStateHash.equals(that.impactStateHash)
        && liquidityPolicyHash.equals(that.liquidityPolicyHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash)
        && participantOpenInputId.equals(that.participantOpenInputId)
        && participantOpenInputHash.equals(that.participantOpenInputHash)
        && participantLiquidityInputId.equals(that.participantLiquidityInputId)
        && participantLiquidityInputHash.equals(that.participantLiquidityInputHash);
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
        instrumentId,
        tick,
        dayId,
        generationId,
        cleanMark,
        bid,
        ask,
        spreadBps,
        effectiveSpreadBps,
        lotSizeUnits,
        baseVolumeAtOpen,
        tickBudget,
        dailyPlayerBudget,
        dailyPlayerConsumed,
        permanentImpact,
        temporaryImpactCapBps,
        permanentImpactCapBps,
        inventoryPressureBps,
        inventoryPressureCapBps,
        impactStateVersion,
        impactStateHash,
        liquidityPolicyVersion,
        liquidityPolicyHash,
        marketBaseSnapshotHash,
        participantOpenInputId,
        participantOpenInputHash,
        participantLiquidityInputId,
        participantLiquidityInputHash,
        stateVersion);
  }
}
