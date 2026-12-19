/*
 * 职责：保存最近一次完整产业观察的停产基线、观察日与规范哈希。
 * 边界：只保存可证明的设施证据，不补造永久损伤或重启成本，不读取游戏对象或写存档。
 * 失败语义：负观察日、重复设施、超限设施或非法证据在构造时拒绝。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 停产恢复差分使用的不可变已提交基线。 */
public final class IndustryDisruptionLedgerSnapshotV1 {
  /** 单份基线最多保留的设施数。 */
  public static final int MAX_FACILITIES = 10_000;

  private static final Comparator<IndustryDisruptionFacilityEvidenceV1> FACILITY_ORDER =
      Comparator.comparing(IndustryDisruptionFacilityEvidenceV1::facilityId);

  private final long lastGameDay;
  private final String observationHash;
  private final List<IndustryDisruptionFacilityEvidenceV1> facilities;
  private final String stateHash;

  private IndustryDisruptionLedgerSnapshotV1() {
    this.lastGameDay = -1L;
    this.observationHash = "";
    this.facilities = Collections.emptyList();
    this.stateHash = EconomyCanonicalHash.disruptionLedger(this);
  }

  /** 创建最近一次完整设施观察的不可变基线。 */
  public IndustryDisruptionLedgerSnapshotV1(
      long lastGameDay, List<IndustryDisruptionFacilityEvidenceV1> source) {
    if (lastGameDay < 0L) {
      throw new IllegalArgumentException("lastGameDay must be non-negative");
    }
    Objects.requireNonNull(source, "facilities");
    if (source.size() > MAX_FACILITIES) {
      throw new IllegalArgumentException("disruption ledger exceeds facility limit");
    }
    List<IndustryDisruptionFacilityEvidenceV1> copied =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(source.size());
    Set<String> seen = new HashSet<String>();
    for (IndustryDisruptionFacilityEvidenceV1 value : source) {
      IndustryDisruptionFacilityEvidenceV1 checked =
          Objects.requireNonNull(value, "facilityEvidence");
      if (!seen.add(checked.facilityId())) {
        throw new IllegalArgumentException("duplicate disruption facility identity");
      }
      copied.add(checked);
    }
    Collections.sort(copied, FACILITY_ORDER);
    this.lastGameDay = lastGameDay;
    this.facilities = Collections.unmodifiableList(copied);
    this.observationHash =
        EconomyCanonicalHash.disruptionObservationSet(lastGameDay, this.facilities);
    this.stateHash = EconomyCanonicalHash.disruptionLedger(this);
  }

  /** 返回尚未记录任何观察的空基线。 */
  public static IndustryDisruptionLedgerSnapshotV1 empty() {
    return new IndustryDisruptionLedgerSnapshotV1();
  }

  public long lastGameDay() {
    return lastGameDay;
  }

  public String observationHash() {
    return observationHash;
  }

  public List<IndustryDisruptionFacilityEvidenceV1> facilities() {
    return Collections.unmodifiableList(
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(facilities));
  }

  public boolean isEmpty() {
    return lastGameDay < 0L;
  }

  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof IndustryDisruptionLedgerSnapshotV1
            && stateHash.equals(((IndustryDisruptionLedgerSnapshotV1) other).stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }
}
