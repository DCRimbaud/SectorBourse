/*
 * 文件职责：保存单标的的战争背景、适应、疲劳、实体损伤 surprise 和已消费来源。
 * 不变量：来源哈希严格排序且唯一；所有状态增量在领域范围内；状态哈希覆盖完整字段。
 * 失败语义：版本、日期、来源数量或哈希不合法时拒绝构造，不做静默修正。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 单标的冲突背景风险和适应状态的不可变快照。 */
public final class ConflictAdaptationStateV1 {
  private static final int MAX_SOURCES = 64;

  private final int schemaVersion;
  private final int canonicalEncodingVersion;
  private final String instrumentId;
  private final long dayId;
  private final long stateVersion;
  private final String policyHash;
  private final RatePpm warIntensityPpm;
  private final RateBps expectedWarRiskBps;
  private final RatePpm warAdaptationPpm;
  private final RatePpm warFatiguePpm;
  private final RateBps materialDamageSurpriseBps;
  private final List<String> appliedDamageSourceHashes;
  private final String stateHash;

  private ConflictAdaptationStateV1(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String policyHash,
      RatePpm warIntensityPpm,
      RateBps expectedWarRiskBps,
      RatePpm warAdaptationPpm,
      RatePpm warFatiguePpm,
      RateBps materialDamageSurpriseBps,
      List<String> appliedDamageSourceHashes) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
    ParticipantContractText.requireNonNegative(dayId, "dayId");
    ParticipantContractText.requireNonNegative(stateVersion, "stateVersion");
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = ParticipantContractText.requireInstrumentId(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.stateVersion = stateVersion;
    this.policyHash = ParticipantContractText.requireHashRef(policyHash, "policyHash");
    this.warIntensityPpm =
        ParticipantContractText.requireUnitInterval(warIntensityPpm, "warIntensityPpm");
    this.expectedWarRiskBps = requireNonNegative(expectedWarRiskBps, "expectedWarRiskBps");
    this.warAdaptationPpm =
        ParticipantContractText.requireUnitInterval(warAdaptationPpm, "warAdaptationPpm");
    this.warFatiguePpm =
        ParticipantContractText.requireUnitInterval(warFatiguePpm, "warFatiguePpm");
    this.materialDamageSurpriseBps =
        requireNonNegative(materialDamageSurpriseBps, "materialDamageSurpriseBps");
    this.appliedDamageSourceHashes = immutableSourceHashes(appliedDamageSourceHashes);
    this.stateHash = CanonicalParticipantHash.conflictState(this);
  }

  public static ConflictAdaptationStateV1 create(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long stateVersion,
      String policyHash,
      RatePpm warIntensityPpm,
      RateBps expectedWarRiskBps,
      RatePpm warAdaptationPpm,
      RatePpm warFatiguePpm,
      RateBps materialDamageSurpriseBps,
      List<String> appliedDamageSourceHashes) {
    return new ConflictAdaptationStateV1(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        policyHash,
        warIntensityPpm,
        expectedWarRiskBps,
        warAdaptationPpm,
        warFatiguePpm,
        materialDamageSurpriseBps,
        appliedDamageSourceHashes);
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

  public String policyHash() {
    return policyHash;
  }

  public RatePpm warIntensityPpm() {
    return warIntensityPpm;
  }

  public RateBps expectedWarRiskBps() {
    return expectedWarRiskBps;
  }

  public RatePpm warAdaptationPpm() {
    return warAdaptationPpm;
  }

  public RatePpm warFatiguePpm() {
    return warFatiguePpm;
  }

  public RateBps materialDamageSurpriseBps() {
    return materialDamageSurpriseBps;
  }

  public List<String> appliedDamageSourceHashes() {
    return Collections.unmodifiableList(new ArrayList<String>(appliedDamageSourceHashes));
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ConflictAdaptationStateV1)) {
      return false;
    }
    ConflictAdaptationStateV1 that = (ConflictAdaptationStateV1) other;
    return schemaVersion == that.schemaVersion
        && canonicalEncodingVersion == that.canonicalEncodingVersion
        && instrumentId.equals(that.instrumentId)
        && dayId == that.dayId
        && stateVersion == that.stateVersion
        && policyHash.equals(that.policyHash)
        && warIntensityPpm.equals(that.warIntensityPpm)
        && expectedWarRiskBps.equals(that.expectedWarRiskBps)
        && warAdaptationPpm.equals(that.warAdaptationPpm)
        && warFatiguePpm.equals(that.warFatiguePpm)
        && materialDamageSurpriseBps.equals(that.materialDamageSurpriseBps)
        && appliedDamageSourceHashes.equals(that.appliedDamageSourceHashes)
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
        policyHash,
        warIntensityPpm,
        expectedWarRiskBps,
        warAdaptationPpm,
        warFatiguePpm,
        materialDamageSurpriseBps,
        appliedDamageSourceHashes,
        stateHash);
  }

  private static List<String> immutableSourceHashes(List<String> values) {
    Objects.requireNonNull(values, "appliedDamageSourceHashes");
    if (values.size() > MAX_SOURCES) {
      throw new IllegalArgumentException("appliedDamageSourceHashes exceeds 64 entries");
    }
    List<String> copied = new ArrayList<String>(values.size());
    String previous = null;
    for (String value : values) {
      String checked = ParticipantContractText.requireHashRef(value, "damageSourceHash");
      if (previous != null && checked.compareTo(previous) <= 0) {
        throw new IllegalArgumentException("appliedDamageSourceHashes must be unique and sorted");
      }
      copied.add(checked);
      previous = checked;
    }
    return Collections.unmodifiableList(copied);
  }

  private static RateBps requireNonNegative(RateBps value, String label) {
    Objects.requireNonNull(value, label);
    ParticipantContractText.requireNonNegative(value.minorUnits(), label);
    return value;
  }
}
