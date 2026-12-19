/*
 * 文件职责：冻结战争背景风险、适应、疲劳和实体损伤 surprise 的整数策略。
 * 不变量：所有比率在单位区间内，策略哈希覆盖完整字段；修改任何参数必须提升策略版本。
 * 边界：不读取游戏 API、不拥有市场报价或参与者账本。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 冲突背景风险与适应的不可变版本化策略。 */
public final class ConflictAdaptationPolicyV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long policyVersion;
  private final String modelVersion;
  private final RateBps backgroundRiskWeightBps;
  private final RateBps materialDamageWeightBps;
  private final RatePpm adaptationGainPpm;
  private final RatePpm adaptationDecayPpm;
  private final RatePpm fatigueGainPpm;
  private final RatePpm fatigueDecayPpm;
  private final RateBps maximumExpectedWarRiskBps;
  private final int maximumAppliedDamageSources;
  private final String policyHash;

  private ConflictAdaptationPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long policyVersion,
      String modelVersion,
      RateBps backgroundRiskWeightBps,
      RateBps materialDamageWeightBps,
      RatePpm adaptationGainPpm,
      RatePpm adaptationDecayPpm,
      RatePpm fatigueGainPpm,
      RatePpm fatigueDecayPpm,
      RateBps maximumExpectedWarRiskBps,
      int maximumAppliedDamageSources) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(policyVersion, "policyVersion");
    if (maximumAppliedDamageSources < 1 || maximumAppliedDamageSources > 64) {
      throw new IllegalArgumentException("maximumAppliedDamageSources must be between one and 64");
    }
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.policyVersion = policyVersion;
    this.modelVersion = ParticipantContractText.requireStableId(modelVersion, "modelVersion");
    this.backgroundRiskWeightBps =
        requireNonNegative(backgroundRiskWeightBps, "backgroundRiskWeightBps");
    this.materialDamageWeightBps =
        requireNonNegative(materialDamageWeightBps, "materialDamageWeightBps");
    this.adaptationGainPpm =
        ParticipantContractText.requireUnitInterval(adaptationGainPpm, "adaptationGainPpm");
    this.adaptationDecayPpm =
        ParticipantContractText.requireUnitInterval(adaptationDecayPpm, "adaptationDecayPpm");
    this.fatigueGainPpm =
        ParticipantContractText.requireUnitInterval(fatigueGainPpm, "fatigueGainPpm");
    this.fatigueDecayPpm =
        ParticipantContractText.requireUnitInterval(fatigueDecayPpm, "fatigueDecayPpm");
    this.maximumExpectedWarRiskBps =
        requireNonNegative(maximumExpectedWarRiskBps, "maximumExpectedWarRiskBps");
    this.maximumAppliedDamageSources = maximumAppliedDamageSources;
    this.policyHash = CanonicalParticipantHash.conflictPolicy(this);
  }

  /** 返回当前推荐的版本化默认策略。 */
  public static ConflictAdaptationPolicyV1 currentDefault() {
    return create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        1L,
        "conflict-adaptation-v1",
        RateBps.ofMinorUnits(25_000_000L),
        RateBps.ofMinorUnits(100_000_000L),
        RatePpm.ofUnitInterval(10000L),
        RatePpm.ofUnitInterval(20000L),
        RatePpm.ofUnitInterval(5000L),
        RatePpm.ofUnitInterval(10000L),
        RateBps.ofMinorUnits(30_000_000L),
        64);
  }

  public static ConflictAdaptationPolicyV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long policyVersion,
      String modelVersion,
      RateBps backgroundRiskWeightBps,
      RateBps materialDamageWeightBps,
      RatePpm adaptationGainPpm,
      RatePpm adaptationDecayPpm,
      RatePpm fatigueGainPpm,
      RatePpm fatigueDecayPpm,
      RateBps maximumExpectedWarRiskBps,
      int maximumAppliedDamageSources) {
    return new ConflictAdaptationPolicyV1(
        schemaVersion,
        canonicalEncodingVersion,
        policyVersion,
        modelVersion,
        backgroundRiskWeightBps,
        materialDamageWeightBps,
        adaptationGainPpm,
        adaptationDecayPpm,
        fatigueGainPpm,
        fatigueDecayPpm,
        maximumExpectedWarRiskBps,
        maximumAppliedDamageSources);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public long policyVersion() {
    return policyVersion;
  }

  public String modelVersion() {
    return modelVersion;
  }

  public RateBps backgroundRiskWeightBps() {
    return backgroundRiskWeightBps;
  }

  public RateBps materialDamageWeightBps() {
    return materialDamageWeightBps;
  }

  public RatePpm adaptationGainPpm() {
    return adaptationGainPpm;
  }

  public RatePpm adaptationDecayPpm() {
    return adaptationDecayPpm;
  }

  public RatePpm fatigueGainPpm() {
    return fatigueGainPpm;
  }

  public RatePpm fatigueDecayPpm() {
    return fatigueDecayPpm;
  }

  public RateBps maximumExpectedWarRiskBps() {
    return maximumExpectedWarRiskBps;
  }

  public int maximumAppliedDamageSources() {
    return maximumAppliedDamageSources;
  }

  public String policyHash() {
    return policyHash;
  }

  private static RateBps requireNonNegative(RateBps value, String label) {
    Objects.requireNonNull(value, label);
    ParticipantContractText.requireNonNegative(value.minorUnits(), label);
    return value;
  }
}
