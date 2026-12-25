/*
 * 职责：承载 Rust 投影出的参与者流状态不可变 DTO。
 * 边界：只保存字段与 Rust 规范状态哈希，不校验字段关系，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 单个标的的不可变聚合参与者状态。 */
public final class ParticipantFlowStateV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final long stateVersion;
  private final String participantModelVersion;
  private final String sourceGeneration;
  private final RatePpm retailAttentionPpm;
  private final RatePpm retailSentimentPpm;
  private final RatePpm institutionValuationGapPpm;
  private final RatePpm institutionTargetExposurePpm;
  private final RatePpm institutionRebalanceRatePpm;
  private final Quantity factionBudgetUnits;
  private final RatePpm factionStrategicTargetPpm;
  private final RateBps factionStrategicPressureBps;
  private final RatePpm externalSavingsRatePpm;
  private final RatePpm externalWithdrawalRatePpm;
  private final String lastPolicyHash;
  private final String stateHash;

  private ParticipantFlowStateV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String participantModelVersion,
      String sourceGeneration,
      RatePpm retailAttentionPpm,
      RatePpm retailSentimentPpm,
      RatePpm institutionValuationGapPpm,
      RatePpm institutionTargetExposurePpm,
      RatePpm institutionRebalanceRatePpm,
      Quantity factionBudgetUnits,
      RatePpm factionStrategicTargetPpm,
      RateBps factionStrategicPressureBps,
      RatePpm externalSavingsRatePpm,
      RatePpm externalWithdrawalRatePpm,
      String lastPolicyHash,
      String stateHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.stateVersion = stateVersion;
    this.participantModelVersion =
        Objects.requireNonNull(participantModelVersion, "participantModelVersion");
    this.sourceGeneration = Objects.requireNonNull(sourceGeneration, "sourceGeneration");
    this.retailAttentionPpm = Objects.requireNonNull(retailAttentionPpm, "retailAttentionPpm");
    this.retailSentimentPpm = Objects.requireNonNull(retailSentimentPpm, "retailSentimentPpm");
    this.institutionValuationGapPpm =
        Objects.requireNonNull(institutionValuationGapPpm, "institutionValuationGapPpm");
    this.institutionTargetExposurePpm =
        Objects.requireNonNull(institutionTargetExposurePpm, "institutionTargetExposurePpm");
    this.institutionRebalanceRatePpm =
        Objects.requireNonNull(institutionRebalanceRatePpm, "institutionRebalanceRatePpm");
    this.factionBudgetUnits = Objects.requireNonNull(factionBudgetUnits, "factionBudgetUnits");
    this.factionStrategicTargetPpm =
        Objects.requireNonNull(factionStrategicTargetPpm, "factionStrategicTargetPpm");
    this.factionStrategicPressureBps =
        Objects.requireNonNull(factionStrategicPressureBps, "factionStrategicPressureBps");
    this.externalSavingsRatePpm =
        Objects.requireNonNull(externalSavingsRatePpm, "externalSavingsRatePpm");
    this.externalWithdrawalRatePpm =
        Objects.requireNonNull(externalWithdrawalRatePpm, "externalWithdrawalRatePpm");
    this.lastPolicyHash = Objects.requireNonNull(lastPolicyHash, "lastPolicyHash");
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /** 从 Rust 已校验流状态投影重建不可变值。 */
  public static ParticipantFlowStateV1 fromRustProjection(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String participantModelVersion,
      String sourceGeneration,
      RatePpm retailAttentionPpm,
      RatePpm retailSentimentPpm,
      RatePpm institutionValuationGapPpm,
      RatePpm institutionTargetExposurePpm,
      RatePpm institutionRebalanceRatePpm,
      Quantity factionBudgetUnits,
      RatePpm factionStrategicTargetPpm,
      RateBps factionStrategicPressureBps,
      RatePpm externalSavingsRatePpm,
      RatePpm externalWithdrawalRatePpm,
      String lastPolicyHash,
      String stateHash) {
    return new ParticipantFlowStateV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        participantModelVersion,
        sourceGeneration,
        retailAttentionPpm,
        retailSentimentPpm,
        institutionValuationGapPpm,
        institutionTargetExposurePpm,
        institutionRebalanceRatePpm,
        factionBudgetUnits,
        factionStrategicTargetPpm,
        factionStrategicPressureBps,
        externalSavingsRatePpm,
        externalWithdrawalRatePpm,
        lastPolicyHash,
        stateHash);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public String instrumentId() {
    return instrumentId;
  }

  public long dayId() {
    return dayId;
  }

  public long stateVersion() {
    return stateVersion;
  }

  public String participantModelVersion() {
    return participantModelVersion;
  }

  public String sourceGeneration() {
    return sourceGeneration;
  }

  public RatePpm retailAttentionPpm() {
    return retailAttentionPpm;
  }

  public RatePpm retailSentimentPpm() {
    return retailSentimentPpm;
  }

  public RatePpm institutionValuationGapPpm() {
    return institutionValuationGapPpm;
  }

  public RatePpm institutionTargetExposurePpm() {
    return institutionTargetExposurePpm;
  }

  public RatePpm institutionRebalanceRatePpm() {
    return institutionRebalanceRatePpm;
  }

  public Quantity factionBudgetUnits() {
    return factionBudgetUnits;
  }

  public RatePpm factionStrategicTargetPpm() {
    return factionStrategicTargetPpm;
  }

  public RateBps factionStrategicPressureBps() {
    return factionStrategicPressureBps;
  }

  public RatePpm externalSavingsRatePpm() {
    return externalSavingsRatePpm;
  }

  public RatePpm externalWithdrawalRatePpm() {
    return externalWithdrawalRatePpm;
  }

  public String lastPolicyHash() {
    return lastPolicyHash;
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ParticipantFlowStateV1)) {
      return false;
    }
    ParticipantFlowStateV1 that = (ParticipantFlowStateV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && dayId == that.dayId
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
        && participantModelVersion.equals(that.participantModelVersion)
        && sourceGeneration.equals(that.sourceGeneration)
        && retailAttentionPpm.equals(that.retailAttentionPpm)
        && retailSentimentPpm.equals(that.retailSentimentPpm)
        && institutionValuationGapPpm.equals(that.institutionValuationGapPpm)
        && institutionTargetExposurePpm.equals(that.institutionTargetExposurePpm)
        && institutionRebalanceRatePpm.equals(that.institutionRebalanceRatePpm)
        && factionBudgetUnits.equals(that.factionBudgetUnits)
        && factionStrategicTargetPpm.equals(that.factionStrategicTargetPpm)
        && factionStrategicPressureBps.equals(that.factionStrategicPressureBps)
        && externalSavingsRatePpm.equals(that.externalSavingsRatePpm)
        && externalWithdrawalRatePpm.equals(that.externalWithdrawalRatePpm)
        && lastPolicyHash.equals(that.lastPolicyHash)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        participantModelVersion,
        sourceGeneration,
        retailAttentionPpm,
        retailSentimentPpm,
        institutionValuationGapPpm,
        institutionTargetExposurePpm,
        institutionRebalanceRatePpm,
        factionBudgetUnits,
        factionStrategicTargetPpm,
        factionStrategicPressureBps,
        externalSavingsRatePpm,
        externalWithdrawalRatePpm,
        lastPolicyHash,
        stateHash);
  }
}
