/*
 * 职责：承载 Rust 投影出的参与者流策略不可变 DTO。
 * 边界：只保存字段与 Rust 规范策略哈希，不校验业务范围，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 单个标的的不可变版本化参与者流策略。 */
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
      RatePpm externalFlowInfluencePpm,
      String policyHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.participantPolicyVersion = participantPolicyVersion;
    this.modelVersion = Objects.requireNonNull(modelVersion, "modelVersion");
    this.retailSentimentWeightPpm =
        Objects.requireNonNull(retailSentimentWeightPpm, "retailSentimentWeightPpm");
    this.institutionRebalanceWeightPpm =
        Objects.requireNonNull(institutionRebalanceWeightPpm, "institutionRebalanceWeightPpm");
    this.factionActivationWeightPpm =
        Objects.requireNonNull(factionActivationWeightPpm, "factionActivationWeightPpm");
    this.retailPressureWeightBps =
        Objects.requireNonNull(retailPressureWeightBps, "retailPressureWeightBps");
    this.institutionPressureWeightBps =
        Objects.requireNonNull(institutionPressureWeightBps, "institutionPressureWeightBps");
    this.factionPressureWeightBps =
        Objects.requireNonNull(factionPressureWeightBps, "factionPressureWeightBps");
    this.pressureCapBps = Objects.requireNonNull(pressureCapBps, "pressureCapBps");
    this.baseLiquidityStressPpm =
        Objects.requireNonNull(baseLiquidityStressPpm, "baseLiquidityStressPpm");
    this.retailStressWeightPpm =
        Objects.requireNonNull(retailStressWeightPpm, "retailStressWeightPpm");
    this.institutionStressWeightPpm =
        Objects.requireNonNull(institutionStressWeightPpm, "institutionStressWeightPpm");
    this.factionStressWeightPpm =
        Objects.requireNonNull(factionStressWeightPpm, "factionStressWeightPpm");
    this.stressCapPpm = Objects.requireNonNull(stressCapPpm, "stressCapPpm");
    this.institutionRebalanceRateCapPpm =
        Objects.requireNonNull(institutionRebalanceRateCapPpm, "institutionRebalanceRateCapPpm");
    this.factionBudgetCapUnits =
        Objects.requireNonNull(factionBudgetCapUnits, "factionBudgetCapUnits");
    this.externalFlowInfluencePpm =
        Objects.requireNonNull(externalFlowInfluencePpm, "externalFlowInfluencePpm");
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
  }

  /** 从 Rust 已校验策略投影重建不可变值。 */
  public static ParticipantFlowPolicyV1 fromRustProjection(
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
      RatePpm externalFlowInfluencePpm,
      String policyHash) {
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
        externalFlowInfluencePpm,
        policyHash);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public long participantPolicyVersion() {
    return participantPolicyVersion;
  }

  public String modelVersion() {
    return modelVersion;
  }

  public RatePpm retailSentimentWeightPpm() {
    return retailSentimentWeightPpm;
  }

  public RatePpm institutionRebalanceWeightPpm() {
    return institutionRebalanceWeightPpm;
  }

  public RatePpm factionActivationWeightPpm() {
    return factionActivationWeightPpm;
  }

  public RateBps retailPressureWeightBps() {
    return retailPressureWeightBps;
  }

  public RateBps institutionPressureWeightBps() {
    return institutionPressureWeightBps;
  }

  public RateBps factionPressureWeightBps() {
    return factionPressureWeightBps;
  }

  public RateBps pressureCapBps() {
    return pressureCapBps;
  }

  public RatePpm baseLiquidityStressPpm() {
    return baseLiquidityStressPpm;
  }

  public RatePpm retailStressWeightPpm() {
    return retailStressWeightPpm;
  }

  public RatePpm institutionStressWeightPpm() {
    return institutionStressWeightPpm;
  }

  public RatePpm factionStressWeightPpm() {
    return factionStressWeightPpm;
  }

  public RatePpm stressCapPpm() {
    return stressCapPpm;
  }

  public RatePpm institutionRebalanceRateCapPpm() {
    return institutionRebalanceRateCapPpm;
  }

  public Quantity factionBudgetCapUnits() {
    return factionBudgetCapUnits;
  }

  public RatePpm externalFlowInfluencePpm() {
    return externalFlowInfluencePpm;
  }

  public String policyHash() {
    return policyHash;
  }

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
        && externalFlowInfluencePpm.equals(that.externalFlowInfluencePpm)
        && policyHash.equals(that.policyHash);
  }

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
        externalFlowInfluencePpm,
        policyHash);
  }
}
