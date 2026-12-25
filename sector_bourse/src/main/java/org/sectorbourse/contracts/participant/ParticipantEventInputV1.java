/*
 * 职责：承载 Rust 投影出的参与者事件输入不可变 DTO。
 * 边界：只保存字段与 Rust 提供的规范哈希，不校验业务范围，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.Objects;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 单个 tick 内影响参与者注意力、压力、派系激活与流动性削减的不可变事件输入。 */
public final class ParticipantEventInputV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String eventId;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final RatePpm attentionDeltaPpm;
  private final RateBps pressureDeltaBps;
  private final RatePpm factionActivationPpm;
  private final RatePpm liquidityReductionPpm;
  private final String inputHash;

  private ParticipantEventInputV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String eventId,
      String instrumentId,
      long dayId,
      long tick,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      String inputHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.eventId = Objects.requireNonNull(eventId, "eventId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.attentionDeltaPpm = Objects.requireNonNull(attentionDeltaPpm, "attentionDeltaPpm");
    this.pressureDeltaBps = Objects.requireNonNull(pressureDeltaBps, "pressureDeltaBps");
    this.factionActivationPpm =
        Objects.requireNonNull(factionActivationPpm, "factionActivationPpm");
    this.liquidityReductionPpm =
        Objects.requireNonNull(liquidityReductionPpm, "liquidityReductionPpm");
    this.inputHash = Objects.requireNonNull(inputHash, "inputHash");
  }

  /** 从 Rust 已校验投影重建不可变值。 */
  public static ParticipantEventInputV1 fromRustProjection(
      int schemaVersion,
      int canonicalEncodingVersion,
      String eventId,
      String instrumentId,
      long dayId,
      long tick,
      RatePpm attentionDeltaPpm,
      RateBps pressureDeltaBps,
      RatePpm factionActivationPpm,
      RatePpm liquidityReductionPpm,
      String inputHash) {
    return new ParticipantEventInputV1(
        schemaVersion,
        canonicalEncodingVersion,
        eventId,
        instrumentId,
        dayId,
        tick,
        attentionDeltaPpm,
        pressureDeltaBps,
        factionActivationPpm,
        liquidityReductionPpm,
        inputHash);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public String eventId() {
    return eventId;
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

  public String inputHash() {
    return inputHash;
  }
}
