/*
 * 职责：承载 Rust 投影出的参与者覆盖不可变 DTO。
 * 边界：只保存字段与 Rust 规范覆盖哈希，不校验业务范围或列表顺序，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.DataQuality;

/** 单个行情 tick 的不可变参与者类别覆盖。 */
public final class ParticipantCoverageV1 {
  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String coverageId;
  private final String instrumentId;
  private final long dayId;
  private final long tick;
  private final String generationId;
  private final List<ParticipantClassV1> coveredClasses;
  private final int eventInputCount;
  private final DataQuality dataQuality;
  private final String coverageHash;

  private ParticipantCoverageV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String coverageId,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      List<ParticipantClassV1> coveredClasses,
      int eventInputCount,
      DataQuality dataQuality,
      String coverageHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.coverageId = Objects.requireNonNull(coverageId, "coverageId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.tick = tick;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(coveredClasses, "coveredClasses");
    List<ParticipantClassV1> copied = new ArrayList<ParticipantClassV1>(coveredClasses.size());
    for (ParticipantClassV1 value : coveredClasses) {
      copied.add(Objects.requireNonNull(value, "participantClass"));
    }
    this.coveredClasses = Collections.unmodifiableList(copied);
    this.eventInputCount = eventInputCount;
    this.dataQuality = Objects.requireNonNull(dataQuality, "dataQuality");
    this.coverageHash = Objects.requireNonNull(coverageHash, "coverageHash");
  }

  /** 从 Rust 已校验覆盖投影重建不可变值。 */
  public static ParticipantCoverageV1 fromRustProjection(
      int schemaVersion,
      int canonicalEncodingVersion,
      String coverageId,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      List<ParticipantClassV1> coveredClasses,
      int eventInputCount,
      DataQuality dataQuality,
      String coverageHash) {
    return new ParticipantCoverageV1(
        schemaVersion,
        canonicalEncodingVersion,
        coverageId,
        instrumentId,
        dayId,
        tick,
        generationId,
        coveredClasses,
        eventInputCount,
        dataQuality,
        coverageHash);
  }

  public int schemaVersion() {
    return schemaVersion;
  }

  public int canonicalEncodingVersion() {
    return canonicalEncodingVersion;
  }

  public String coverageId() {
    return coverageId;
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

  public List<ParticipantClassV1> coveredClasses() {
    return Collections.unmodifiableList(new ArrayList<ParticipantClassV1>(coveredClasses));
  }

  public int eventInputCount() {
    return eventInputCount;
  }

  public DataQuality dataQuality() {
    return dataQuality;
  }

  public String coverageHash() {
    return coverageHash;
  }
}
