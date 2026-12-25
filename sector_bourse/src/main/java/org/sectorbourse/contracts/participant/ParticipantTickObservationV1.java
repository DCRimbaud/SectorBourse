/*
 * 职责：承载 Rust 投影出的参与者 tick 观测不可变 DTO。
 * 边界：只保存字段与 Rust 规范观测哈希，不校验业务范围，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 针对单个标的 tick 的不可变聚合参与者观测。 */
public final class ParticipantTickObservationV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String generationId;
  private final RatePpm retailFlowPpm;
  private final RatePpm institutionFlowPpm;
  private final RatePpm factionFlowPpm;
  private final RatePpm retailParticipationPpm;
  private final RatePpm institutionParticipationPpm;
  private final RatePpm factionParticipationPpm;
  private final Quantity borrowSupplyHintUnits;
  private final RateBps flowPressureBps;
  private final RatePpm attentionPpm;
  private final RatePpm liquidityStressPpm;
  private final DataQuality dataQuality;
  private final String coverageHash;
  private final String observationHash;

  private ParticipantTickObservationV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      RatePpm retailFlowPpm,
      RatePpm institutionFlowPpm,
      RatePpm factionFlowPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      Quantity borrowSupplyHintUnits,
      RateBps flowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      DataQuality dataQuality,
      String coverageHash,
      String observationHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.retailFlowPpm = Objects.requireNonNull(retailFlowPpm, "retailFlowPpm");
    this.institutionFlowPpm = Objects.requireNonNull(institutionFlowPpm, "institutionFlowPpm");
    this.factionFlowPpm = Objects.requireNonNull(factionFlowPpm, "factionFlowPpm");
    this.retailParticipationPpm =
        Objects.requireNonNull(retailParticipationPpm, "retailParticipationPpm");
    this.institutionParticipationPpm =
        Objects.requireNonNull(institutionParticipationPpm, "institutionParticipationPpm");
    this.factionParticipationPpm =
        Objects.requireNonNull(factionParticipationPpm, "factionParticipationPpm");
    this.borrowSupplyHintUnits =
        Objects.requireNonNull(borrowSupplyHintUnits, "borrowSupplyHintUnits");
    this.flowPressureBps = Objects.requireNonNull(flowPressureBps, "flowPressureBps");
    this.attentionPpm = Objects.requireNonNull(attentionPpm, "attentionPpm");
    this.liquidityStressPpm = Objects.requireNonNull(liquidityStressPpm, "liquidityStressPpm");
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.coverageHash = Objects.requireNonNull(coverageHash, "coverageHash");
    this.observationHash = Objects.requireNonNull(observationHash, "observationHash");
  }

  /** 从 Rust 已校验 tick 观测投影重建不可变值。 */
  public static ParticipantTickObservationV1 fromRustProjection(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      RatePpm retailFlowPpm,
      RatePpm institutionFlowPpm,
      RatePpm factionFlowPpm,
      RatePpm retailParticipationPpm,
      RatePpm institutionParticipationPpm,
      RatePpm factionParticipationPpm,
      Quantity borrowSupplyHintUnits,
      RateBps flowPressureBps,
      RatePpm attentionPpm,
      RatePpm liquidityStressPpm,
      DataQuality dataQuality,
      String coverageHash,
      String observationHash) {
    return new ParticipantTickObservationV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        tick,
        generationId,
        retailFlowPpm,
        institutionFlowPpm,
        factionFlowPpm,
        retailParticipationPpm,
        institutionParticipationPpm,
        factionParticipationPpm,
        borrowSupplyHintUnits,
        flowPressureBps,
        attentionPpm,
        liquidityStressPpm,
        dataQuality,
        coverageHash,
        observationHash);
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

  public long tick() {
    return tick;
  }

  public String generationId() {
    return generationId;
  }

  public RatePpm retailFlowPpm() {
    return retailFlowPpm;
  }

  public RatePpm institutionFlowPpm() {
    return institutionFlowPpm;
  }

  public RatePpm factionFlowPpm() {
    return factionFlowPpm;
  }

  public RatePpm retailParticipationPpm() {
    return retailParticipationPpm;
  }

  public RatePpm institutionParticipationPpm() {
    return institutionParticipationPpm;
  }

  public RatePpm factionParticipationPpm() {
    return factionParticipationPpm;
  }

  public Quantity borrowSupplyHintUnits() {
    return borrowSupplyHintUnits;
  }

  public RateBps flowPressureBps() {
    return flowPressureBps;
  }

  public RatePpm attentionPpm() {
    return attentionPpm;
  }

  public RatePpm liquidityStressPpm() {
    return liquidityStressPpm;
  }

  public DataQuality dataQuality() {
    return dataQuality;
  }

  public String coverageHash() {
    return coverageHash;
  }

  public String observationHash() {
    return observationHash;
  }
}
