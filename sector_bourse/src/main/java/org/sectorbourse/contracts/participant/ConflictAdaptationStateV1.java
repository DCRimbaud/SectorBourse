/*
 * 职责：承载 Rust 投影出的冲突适应状态不可变 DTO。
 * 边界：只保存字段与 Rust 规范状态哈希，不校验排序或业务范围，也不计算哈希。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 单标的冲突背景风险与适应状态的不可变快照。 */
public final class ConflictAdaptationStateV1 {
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
      List<String> appliedDamageSourceHashes,
      String stateHash) {
    this.schemaVersion = schemaVersion;
    this.canonicalEncodingVersion = canonicalEncodingVersion;
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.dayId = dayId;
    this.stateVersion = stateVersion;
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
    this.warIntensityPpm = Objects.requireNonNull(warIntensityPpm, "warIntensityPpm");
    this.expectedWarRiskBps = Objects.requireNonNull(expectedWarRiskBps, "expectedWarRiskBps");
    this.warAdaptationPpm = Objects.requireNonNull(warAdaptationPpm, "warAdaptationPpm");
    this.warFatiguePpm = Objects.requireNonNull(warFatiguePpm, "warFatiguePpm");
    this.materialDamageSurpriseBps =
        Objects.requireNonNull(materialDamageSurpriseBps, "materialDamageSurpriseBps");
    Objects.requireNonNull(appliedDamageSourceHashes, "appliedDamageSourceHashes");
    List<String> copied = new ArrayList<String>(appliedDamageSourceHashes.size());
    for (String sourceHash : appliedDamageSourceHashes) {
      copied.add(Objects.requireNonNull(sourceHash, "damageSourceHash"));
    }
    this.appliedDamageSourceHashes = Collections.unmodifiableList(copied);
    this.stateHash = Objects.requireNonNull(stateHash, "stateHash");
  }

  /** 从 Rust 已校验冲突状态投影重建不可变值。 */
  public static ConflictAdaptationStateV1 fromRustProjection(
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
      List<String> appliedDamageSourceHashes,
      String stateHash) {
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
        appliedDamageSourceHashes,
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
        && dayId == that.dayId
        && stateVersion == that.stateVersion
        && instrumentId.equals(that.instrumentId)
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
}
