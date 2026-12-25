/*
 * 职责：承载 Rust 投影出的公开市场信号不可变 DTO。
 * 边界：只保存字段、规范来源哈希和 Rust 计算的有效加权压力，不校验业务范围，也不计算公式。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 一个带来源和有效期、可重放的公开市场信号。 */
public final class PublicMarketSignalV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final PublicMarketSignalKindV1 kind;
  private final String sourceId;
  private final long sourceDay;
  private final String marketId;
  private final String factionId;
  private final Optional<String> relatedCommodityId;
  private final RatePpm attentionDeltaPpm;
  private final RateBps pressureDeltaBps;
  private final RatePpm factionActivationPpm;
  private final RatePpm liquidityReductionPpm;
  private final RatePpm sourceWeightPpm;
  private final Optional<RatePpm> capacityLossPpm;
  private final Optional<RatePpm> outputLossPpm;
  private final Optional<RatePpm> routeDisruptionPpm;
  private final Optional<RatePpm> marketAccessLossPpm;
  private final Optional<RateBps> expectedDamageBps;
  private final Optional<RatePpm> warIntensityPpm;
  private final int expiresAfterDays;
  private final RateBps effectivePressureDeltaBps;
  private final String sourceHash;

  private PublicMarketSignalV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long sourceDay,
      String marketId,
      String factionId,
      Optional<String> relatedCommodityId,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      RatePpm sourceWeightPpm,
      Optional<RatePpm> capacityLossPpm,
      Optional<RatePpm> outputLossPpm,
      Optional<RatePpm> routeDisruptionPpm,
      Optional<RatePpm> marketAccessLossPpm,
      Optional<RateBps> expectedDamageBps,
      Optional<RatePpm> warIntensityPpm,
      int expiresAfterDays,
      RateBps effectivePressureDeltaBps,
      String sourceHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
    this.sourceDay = sourceDay;
    this.marketId = Objects.requireNonNull(marketId, "marketId");
    this.factionId = Objects.requireNonNull(factionId, "factionId");
    this.relatedCommodityId = Objects.requireNonNull(relatedCommodityId, "relatedCommodityId");
    this.attentionDeltaPpm = Objects.requireNonNull(attentionDeltaPpm, "attentionDeltaPpm");
    this.pressureDeltaBps = Objects.requireNonNull(pressureDeltaBps, "pressureDeltaBps");
    this.factionActivationPpm =
        Objects.requireNonNull(factionActivationPpm, "factionActivationPpm");
    this.liquidityReductionPpm =
        Objects.requireNonNull(liquidityReductionPpm, "liquidityReductionPpm");
    this.sourceWeightPpm = Objects.requireNonNull(sourceWeightPpm, "sourceWeightPpm");
    this.capacityLossPpm = Objects.requireNonNull(capacityLossPpm, "capacityLossPpm");
    this.outputLossPpm = Objects.requireNonNull(outputLossPpm, "outputLossPpm");
    this.routeDisruptionPpm = Objects.requireNonNull(routeDisruptionPpm, "routeDisruptionPpm");
    this.marketAccessLossPpm = Objects.requireNonNull(marketAccessLossPpm, "marketAccessLossPpm");
    this.expectedDamageBps = Objects.requireNonNull(expectedDamageBps, "expectedDamageBps");
    this.warIntensityPpm = Objects.requireNonNull(warIntensityPpm, "warIntensityPpm");
    this.expiresAfterDays = expiresAfterDays;
    this.effectivePressureDeltaBps =
        Objects.requireNonNull(effectivePressureDeltaBps, "effectivePressureDeltaBps");
    this.sourceHash = Objects.requireNonNull(sourceHash, "sourceHash");
  }

  /** 从 Rust 已校验信号投影重建不可变值。 */
  public static PublicMarketSignalV1 fromRustProjection(
      int schemaVersion,
      int canonicalEncodingVersion,
      PublicMarketSignalKindV1 kind,
      String sourceId,
      long sourceDay,
      String marketId,
      String factionId,
      Optional<String> relatedCommodityId,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      RatePpm sourceWeightPpm,
      Optional<RatePpm> capacityLossPpm,
      Optional<RatePpm> outputLossPpm,
      Optional<RatePpm> routeDisruptionPpm,
      Optional<RatePpm> marketAccessLossPpm,
      Optional<RateBps> expectedDamageBps,
      Optional<RatePpm> warIntensityPpm,
      int expiresAfterDays,
      RateBps effectivePressureDeltaBps,
      String sourceHash) {
    return new PublicMarketSignalV1(
        schemaVersion,
        canonicalEncodingVersion,
        kind,
        sourceId,
        sourceDay,
        marketId,
        factionId,
        relatedCommodityId,
        attentionDeltaPpm,
        pressureDeltaBps,
        factionActivationPpm,
        liquidityReductionPpm,
        sourceWeightPpm,
        capacityLossPpm,
        outputLossPpm,
        routeDisruptionPpm,
        marketAccessLossPpm,
        expectedDamageBps,
        warIntensityPpm,
        expiresAfterDays,
        effectivePressureDeltaBps,
        sourceHash);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public PublicMarketSignalKindV1 kind() {
    return kind;
  }

  public String sourceId() {
    return sourceId;
  }

  public long sourceDay() {
    return sourceDay;
  }

  public String marketId() {
    return marketId;
  }

  public String factionId() {
    return factionId;
  }

  public Optional<String> relatedCommodityId() {
    return relatedCommodityId;
  }

  public RatePpm attentionDeltaPpm() {
    return attentionDeltaPpm;
  }

  public RateBps pressureDeltaBps() {
    return pressureDeltaBps;
  }

  public RatePpm factionActivationPpm() {
    return factionActivationPpm;
  }

  public RatePpm liquidityReductionPpm() {
    return liquidityReductionPpm;
  }

  /** 返回 Rust 计算的有效加权来源压力。 */
  public RateBps effectivePressureDeltaBps() {
    return effectivePressureDeltaBps;
  }

  /** 返回来源贡献权重，不是发生概率或统计置信度。 */
  public RatePpm sourceWeightPpm() {
    return sourceWeightPpm;
  }

  /** 兼容旧规范字段的只读访问器。 */
  public RatePpm confidencePpm() {
    return sourceWeightPpm;
  }

  public Optional<RatePpm> capacityLossPpm() {
    return capacityLossPpm;
  }

  public Optional<RatePpm> outputLossPpm() {
    return outputLossPpm;
  }

  public Optional<RatePpm> routeDisruptionPpm() {
    return routeDisruptionPpm;
  }

  public Optional<RatePpm> marketAccessLossPpm() {
    return marketAccessLossPpm;
  }

  public Optional<RateBps> expectedDamageBps() {
    return expectedDamageBps;
  }

  public Optional<RatePpm> warIntensityPpm() {
    return warIntensityPpm;
  }

  public int expiresAfterDays() {
    return expiresAfterDays;
  }

  public String sourceHash() {
    return sourceHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PublicMarketSignalV1)) {
      return false;
    }
    return sourceHash.equals(((PublicMarketSignalV1) other).sourceHash);
  }

  @Override
  public int hashCode() {
    return sourceHash.hashCode();
  }
}
