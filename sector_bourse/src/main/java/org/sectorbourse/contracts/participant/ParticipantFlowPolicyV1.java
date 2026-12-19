// 参与者资金流策略：冻结信号权重、覆盖门槛、取整规则和策略哈希。
// 任何阈值或算法版本变化都必须生成新策略身份；旧状态不得静默解释为新策略。
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 不可变的版本化策略，用于确定性的聚合参与者流计算。 */
public final class ParticipantFlowPolicyV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final long participantPolicyVersion;
  private final String modelVersion;
  private final RatePpm retailSentimentWeightPpm;
  private final RatePpm institutionRebalanceWeightPpm;
  private final RatePpm factionActivationWeightPpm;
  private final RateBps retailPressureWeightBps;
  private final RateBps institutionPressureWeightBps;
  private final RateBps factionPressureWeightBps;
  private final RateBps pressureCapBps;
  private final RatePpm baseLiquidityStressPpm;
  private final RatePpm retailStressWeightPpm;
  private final RatePpm institutionStressWeightPpm;
  private final RatePpm factionStressWeightPpm;
  private final RatePpm stressCapPpm;
  private final RatePpm institutionRebalanceRateCapPpm;
  private final Quantity factionBudgetCapUnits;
  private final RatePpm externalFlowInfluencePpm;
  private final String policyHash;

  private ParticipantFlowPolicyV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      long participantPolicyVersion,
      String modelVersion,
      RatePpm retailSentimentWeightPpm,
      RatePpm institutionRebalanceWeightPpm,
      RatePpm factionActivationWeightPpm,
      RateBps retailPressureWeightBps,
      RateBps institutionPressureWeightBps,
      RateBps factionPressureWeightBps,
      RateBps pressureCapBps,
      RatePpm baseLiquidityStressPpm,
      RatePpm retailStressWeightPpm,
      RatePpm institutionStressWeightPpm,
      RatePpm factionStressWeightPpm,
      RatePpm stressCapPpm,
      RatePpm institutionRebalanceRateCapPpm,
      Quantity factionBudgetCapUnits,
      RatePpm externalFlowInfluencePpm) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(
        participantPolicyVersion, "participantPolicyVersion");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.participantPolicyVersion = participantPolicyVersion;
    this.modelVersion = ParticipantContractText.requireStableId(modelVersion, "modelVersion");
    this.retailSentimentWeightPpm =
        Objects.requireNonNull(retailSentimentWeightPpm, "retailSentimentWeightPpm");
    this.institutionRebalanceWeightPpm =
        ParticipantContractText.requireUnitInterval(
            institutionRebalanceWeightPpm, "institutionRebalanceWeightPpm");
    this.factionActivationWeightPpm =
        ParticipantContractText.requireUnitInterval(
            factionActivationWeightPpm, "factionActivationWeightPpm");
    this.retailPressureWeightBps =
        Objects.requireNonNull(retailPressureWeightBps, "retailPressureWeightBps");
    this.institutionPressureWeightBps =
        Objects.requireNonNull(institutionPressureWeightBps, "institutionPressureWeightBps");
    this.factionPressureWeightBps =
        Objects.requireNonNull(factionPressureWeightBps, "factionPressureWeightBps");
    this.pressureCapBps = requireNonNegative(pressureCapBps, "pressureCapBps");
    this.baseLiquidityStressPpm =
        ParticipantContractText.requireUnitInterval(
            baseLiquidityStressPpm, "baseLiquidityStressPpm");
    this.retailStressWeightPpm =
        ParticipantContractText.requireUnitInterval(retailStressWeightPpm, "retailStressWeightPpm");
    this.institutionStressWeightPpm =
        ParticipantContractText.requireUnitInterval(
            institutionStressWeightPpm, "institutionStressWeightPpm");
    this.factionStressWeightPpm =
        ParticipantContractText.requireUnitInterval(
            factionStressWeightPpm, "factionStressWeightPpm");
    this.stressCapPpm = ParticipantContractText.requireUnitInterval(stressCapPpm, "stressCapPpm");
    this.institutionRebalanceRateCapPpm =
        ParticipantContractText.requireUnitInterval(
            institutionRebalanceRateCapPpm, "institutionRebalanceRateCapPpm");
    this.factionBudgetCapUnits =
        Objects.requireNonNull(factionBudgetCapUnits, "factionBudgetCapUnits");
    this.externalFlowInfluencePpm =
        ParticipantContractText.requireUnitInterval(
            externalFlowInfluencePpm, "externalFlowInfluencePpm");
    this.policyHash = CanonicalParticipantHash.policy(this);
  }

  /**
   * 创建一个经过校验的参与者流策略。
   *
   * @param schemaVersion 模式版本，固定为 1
   * @param canonicalEncodingVersion 规范编码版本，固定为 1
   * @param participantPolicyVersion 非负的策略版本
   * @param modelVersion 稳定的参与者模型标识
   * @param retailSentimentWeightPpm 带符号的散户情绪权重
   * @param institutionRebalanceWeightPpm 单位区间内的机构权重
   * @param factionActivationWeightPpm 单位区间内的派系权重
   * @param retailPressureWeightBps 散户压力权重
   * @param institutionPressureWeightBps 机构压力权重
   * @param factionPressureWeightBps 派系压力权重
   * @param pressureCapBps 非负的绝对压力上限
   * @param baseLiquidityStressPpm 单位区间内的基础压力
   * @param retailStressWeightPpm 单位区间内的散户压力权重
   * @param institutionStressWeightPpm 单位区间内的机构压力权重
   * @param factionStressWeightPpm 单位区间内的派系压力权重
   * @param stressCapPpm 单位区间内的压力上限
   * @param institutionRebalanceRateCapPpm 单位区间内的机构速率上限
   * @param factionBudgetCapUnits 非负的派系策略活动上限
   * @param externalFlowInfluencePpm 单位区间内的次日外部流影响
   * @return 带有派生哈希的不可变策略
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果某个字段无效
   */
  public static ParticipantFlowPolicyV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      long participantPolicyVersion,
      String modelVersion,
      RatePpm retailSentimentWeightPpm,
      RatePpm institutionRebalanceWeightPpm,
      RatePpm factionActivationWeightPpm,
      RateBps retailPressureWeightBps,
      RateBps institutionPressureWeightBps,
      RateBps factionPressureWeightBps,
      RateBps pressureCapBps,
      RatePpm baseLiquidityStressPpm,
      RatePpm retailStressWeightPpm,
      RatePpm institutionStressWeightPpm,
      RatePpm factionStressWeightPpm,
      RatePpm stressCapPpm,
      RatePpm institutionRebalanceRateCapPpm,
      Quantity factionBudgetCapUnits,
      RatePpm externalFlowInfluencePpm) {
    return new ParticipantFlowPolicyV1(
        schemaVersion,
        canonicalEncodingVersion,
        participantPolicyVersion,
        modelVersion,
        retailSentimentWeightPpm,
        institutionRebalanceWeightPpm,
        factionActivationWeightPpm,
        retailPressureWeightBps,
        institutionPressureWeightBps,
        factionPressureWeightBps,
        pressureCapBps,
        baseLiquidityStressPpm,
        retailStressWeightPpm,
        institutionStressWeightPpm,
        factionStressWeightPpm,
        stressCapPpm,
        institutionRebalanceRateCapPpm,
        factionBudgetCapUnits,
        externalFlowInfluencePpm);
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
   * 返回策略版本。
   *
   * @return 非负版本
   */
  public long participantPolicyVersion() {
    return participantPolicyVersion;
  }

  /**
   * 返回稳定的模型标识。
   *
   * @return 参与者模型标识
   */
  public String modelVersion() {
    return modelVersion;
  }

  /**
   * 返回散户情绪权重。
   *
   * @return 带符号的情绪权重
   */
  public RatePpm retailSentimentWeightPpm() {
    return retailSentimentWeightPpm;
  }

  /**
   * 返回机构再平衡权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm institutionRebalanceWeightPpm() {
    return institutionRebalanceWeightPpm;
  }

  /**
   * 返回派系激活权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm factionActivationWeightPpm() {
    return factionActivationWeightPpm;
  }

  /**
   * 返回散户压力权重。
   *
   * @return 压力权重
   */
  public RateBps retailPressureWeightBps() {
    return retailPressureWeightBps;
  }

  /**
   * 返回机构压力权重。
   *
   * @return 压力权重
   */
  public RateBps institutionPressureWeightBps() {
    return institutionPressureWeightBps;
  }

  /**
   * 返回派系压力权重。
   *
   * @return 压力权重
   */
  public RateBps factionPressureWeightBps() {
    return factionPressureWeightBps;
  }

  /**
   * 返回绝对压力上限。
   *
   * @return 非负的压力上限
   */
  public RateBps pressureCapBps() {
    return pressureCapBps;
  }

  /**
   * 返回基础流动性压力。
   *
   * @return 单位区间内的压力
   */
  public RatePpm baseLiquidityStressPpm() {
    return baseLiquidityStressPpm;
  }

  /**
   * 返回散户压力权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm retailStressWeightPpm() {
    return retailStressWeightPpm;
  }

  /**
   * 返回机构压力权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm institutionStressWeightPpm() {
    return institutionStressWeightPpm;
  }

  /**
   * 返回派系压力权重。
   *
   * @return 单位区间内的权重
   */
  public RatePpm factionStressWeightPpm() {
    return factionStressWeightPpm;
  }

  /**
   * 返回压力上限。
   *
   * @return 单位区间内的压力上限
   */
  public RatePpm stressCapPpm() {
    return stressCapPpm;
  }

  /**
   * 返回机构再平衡速率上限。
   *
   * @return 单位区间内的上限
   */
  public RatePpm institutionRebalanceRateCapPpm() {
    return institutionRebalanceRateCapPpm;
  }

  /**
   * 返回派系策略活动上限。
   *
   * @return 非负的活动上限
   */
  public Quantity factionBudgetCapUnits() {
    return factionBudgetCapUnits;
  }

  /**
   * 返回仅应用于次日策略的外部流影响。
   *
   * @return 单位区间内的影响
   */
  public RatePpm externalFlowInfluencePpm() {
    return externalFlowInfluencePpm;
  }

  /**
   * 返回派生的规范策略哈希。
   *
   * @return 小写的 SHA-256 值
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 比较每个规范字段。
   *
   * @param other 候选对象
   * @return 当每个规范字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantFlowPolicyV1)) {
      return false;
    }
    ParticipantFlowPolicyV1 that = (ParticipantFlowPolicyV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && participantPolicyVersion == that.participantPolicyVersion
        && modelVersion.equals(that.modelVersion)
        && retailSentimentWeightPpm.equals(that.retailSentimentWeightPpm)
        && institutionRebalanceWeightPpm.equals(that.institutionRebalanceWeightPpm)
        && factionActivationWeightPpm.equals(that.factionActivationWeightPpm)
        && retailPressureWeightBps.equals(that.retailPressureWeightBps)
        && institutionPressureWeightBps.equals(that.institutionPressureWeightBps)
        && factionPressureWeightBps.equals(that.factionPressureWeightBps)
        && pressureCapBps.equals(that.pressureCapBps)
        && baseLiquidityStressPpm.equals(that.baseLiquidityStressPpm)
        && retailStressWeightPpm.equals(that.retailStressWeightPpm)
        && institutionStressWeightPpm.equals(that.institutionStressWeightPpm)
        && factionStressWeightPpm.equals(that.factionStressWeightPpm)
        && stressCapPpm.equals(that.stressCapPpm)
        && institutionRebalanceRateCapPpm.equals(that.institutionRebalanceRateCapPpm)
        && factionBudgetCapUnits.equals(that.factionBudgetCapUnits)
        && externalFlowInfluencePpm.equals(that.externalFlowInfluencePpm);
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
        participantPolicyVersion,
        modelVersion,
        retailSentimentWeightPpm,
        institutionRebalanceWeightPpm,
        factionActivationWeightPpm,
        retailPressureWeightBps,
        institutionPressureWeightBps,
        factionPressureWeightBps,
        pressureCapBps,
        baseLiquidityStressPpm,
        retailStressWeightPpm,
        institutionStressWeightPpm,
        factionStressWeightPpm,
        stressCapPpm,
        institutionRebalanceRateCapPpm,
        factionBudgetCapUnits,
        externalFlowInfluencePpm);
  }

  private static RateBps requireNonNegative(RateBps value, String label) {
    Objects.requireNonNull(value, label);
    if (value.minorUnits() < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
