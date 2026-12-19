/*
 * 职责：保存两次停产暴露投影之间仅由期限、永久损伤和重启成本变化产生的差分。
 * 边界：不把普通日流逝计成重估，不释放未匹配设施的旧负债，不用零填补缺失证据。
 * 失败语义：负 elapsed、重复设施、负绝对金额或拆分汇总溢出时拒绝构造。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 一次停产观察的不可变差分重估结果。 */
public final class IndustryDisruptionRevaluationV1 {
  private final long elapsedDays;
  private final List<FacilityDeltaV1> facilities;
  private final int matchedFacilityCount;
  private final int addedFacilityCount;
  private final int removedFacilityCount;
  private final int completeFacilityCount;
  private final OptionalLong knownExpectedRemainingLossMinorUnits;
  private final OptionalLong knownRemainingLossDeltaMinorUnits;
  private final OptionalLong knownPermanentDamageDeltaMinorUnits;
  private final OptionalLong knownRestartCostDeltaMinorUnits;
  private final OptionalLong knownTotalDeltaMinorUnits;
  private final boolean fullyComplete;
  private final boolean duplicateStable;

  /** 创建由 Rust 单源计算并严格回传的排序差分结果。 */
  public IndustryDisruptionRevaluationV1(
      long elapsedDays,
      List<FacilityDeltaV1> facilities,
      int matchedFacilityCount,
      int addedFacilityCount,
      int removedFacilityCount,
      int completeFacilityCount,
      OptionalLong knownExpectedRemainingLossMinorUnits,
      OptionalLong knownRemainingLossDeltaMinorUnits,
      OptionalLong knownPermanentDamageDeltaMinorUnits,
      OptionalLong knownRestartCostDeltaMinorUnits,
      OptionalLong knownTotalDeltaMinorUnits,
      boolean fullyComplete,
      boolean duplicateStable) {
    if (elapsedDays < 0L) {
      throw new IllegalArgumentException("elapsedDays must be non-negative");
    }
    this.elapsedDays = elapsedDays;
    Objects.requireNonNull(facilities, "facilities");
    List<FacilityDeltaV1> copied = new ArrayList<FacilityDeltaV1>(facilities.size());
    for (FacilityDeltaV1 facility : facilities) {
      copied.add(Objects.requireNonNull(facility, "facility"));
    }
    for (int index = 1; index < copied.size(); index++) {
      int order = copied.get(index - 1).facilityId().compareTo(copied.get(index).facilityId());
      if (order >= 0) {
        throw new IllegalArgumentException(
            order == 0
                ? "duplicate revaluation facility identity"
                : "revaluation facilities must be canonically sorted");
      }
    }
    if (matchedFacilityCount < 0
        || addedFacilityCount < 0
        || removedFacilityCount < 0
        || completeFacilityCount < 0
        || completeFacilityCount > copied.size()) {
      throw new IllegalArgumentException("revaluation counts are outside facility range");
    }
    this.facilities = Collections.unmodifiableList(copied);
    this.matchedFacilityCount = matchedFacilityCount;
    this.addedFacilityCount = addedFacilityCount;
    this.removedFacilityCount = removedFacilityCount;
    this.completeFacilityCount = completeFacilityCount;
    this.knownExpectedRemainingLossMinorUnits =
        Objects.requireNonNull(
            knownExpectedRemainingLossMinorUnits, "knownExpectedRemainingLossMinorUnits");
    this.knownRemainingLossDeltaMinorUnits =
        Objects.requireNonNull(
            knownRemainingLossDeltaMinorUnits, "knownRemainingLossDeltaMinorUnits");
    this.knownPermanentDamageDeltaMinorUnits =
        Objects.requireNonNull(
            knownPermanentDamageDeltaMinorUnits, "knownPermanentDamageDeltaMinorUnits");
    this.knownRestartCostDeltaMinorUnits =
        Objects.requireNonNull(knownRestartCostDeltaMinorUnits, "knownRestartCostDeltaMinorUnits");
    this.knownTotalDeltaMinorUnits =
        Objects.requireNonNull(knownTotalDeltaMinorUnits, "knownTotalDeltaMinorUnits");
    this.fullyComplete = fullyComplete;
    this.duplicateStable = duplicateStable;
  }

  public long elapsedDays() {
    return elapsedDays;
  }

  public List<FacilityDeltaV1> facilities() {
    return Collections.unmodifiableList(new ArrayList<FacilityDeltaV1>(facilities));
  }

  public Optional<FacilityDeltaV1> facility(String facilityId) {
    Objects.requireNonNull(facilityId, "facilityId");
    for (FacilityDeltaV1 facility : facilities) {
      if (facility.facilityId().equals(facilityId)) {
        return Optional.of(facility);
      }
    }
    return Optional.empty();
  }

  public int matchedFacilityCount() {
    return matchedFacilityCount;
  }

  public int addedFacilityCount() {
    return addedFacilityCount;
  }

  public int removedFacilityCount() {
    return removedFacilityCount;
  }

  public int completeFacilityCount() {
    return completeFacilityCount;
  }

  public OptionalLong knownExpectedRemainingLossMinorUnits() {
    return knownExpectedRemainingLossMinorUnits;
  }

  public OptionalLong knownRemainingLossDeltaMinorUnits() {
    return knownRemainingLossDeltaMinorUnits;
  }

  public OptionalLong knownPermanentDamageDeltaMinorUnits() {
    return knownPermanentDamageDeltaMinorUnits;
  }

  public OptionalLong knownRestartCostDeltaMinorUnits() {
    return knownRestartCostDeltaMinorUnits;
  }

  public OptionalLong knownTotalDeltaMinorUnits() {
    return knownTotalDeltaMinorUnits;
  }

  public boolean fullyComplete() {
    return fullyComplete;
  }

  public boolean duplicateStable() {
    return duplicateStable;
  }

  /** 单个设施相对预期剩余暴露的差分。 */
  public static final class FacilityDeltaV1 {
    /** 设施相对上一投影的出现状态。 */
    public enum KindV1 {
      MATCHED,
      ADDED,
      REMOVED
    }

    /** 差分无法闭合的稳定原因。 */
    public enum ReasonV1 {
      PREVIOUS_INCOME_MISSING,
      CURRENT_INCOME_MISSING,
      PREVIOUS_DURATION_MISSING,
      CURRENT_DURATION_MISSING,
      PREVIOUS_PERMANENT_DAMAGE_MISSING,
      CURRENT_PERMANENT_DAMAGE_MISSING,
      PREVIOUS_RESTART_COST_MISSING,
      CURRENT_RESTART_COST_MISSING,
      INCOME_BASIS_CHANGED,
      REMOVED_FACILITY
    }

    private final String facilityId;
    private final KindV1 kind;
    private final OptionalLong expectedRemainingDisruptedDaysMilli;
    private final OptionalLong remainingDisruptedDaysDeltaMilli;
    private final OptionalLong expectedRemainingLossMinorUnits;
    private final OptionalLong remainingLossDeltaMinorUnits;
    private final OptionalLong permanentDamageDeltaMinorUnits;
    private final OptionalLong restartCostDeltaMinorUnits;
    private final OptionalLong totalDeltaMinorUnits;
    private final boolean incomeBasisChanged;
    private final boolean duplicateStable;
    private final List<ReasonV1> reasons;

    /** 创建一个设施差分结果；delta 字段允许为负。 */
    public FacilityDeltaV1(
        String facilityId,
        KindV1 kind,
        OptionalLong expectedRemainingDisruptedDaysMilli,
        OptionalLong remainingDisruptedDaysDeltaMilli,
        OptionalLong expectedRemainingLossMinorUnits,
        OptionalLong remainingLossDeltaMinorUnits,
        OptionalLong permanentDamageDeltaMinorUnits,
        OptionalLong restartCostDeltaMinorUnits,
        OptionalLong totalDeltaMinorUnits,
        boolean incomeBasisChanged,
        boolean duplicateStable,
        EnumSet<ReasonV1> reasons) {
      this.facilityId = EconomyContractText.requireIdentifier(facilityId, "facilityId");
      this.kind = Objects.requireNonNull(kind, "kind");
      this.expectedRemainingDisruptedDaysMilli =
          requireOptionalNonNegative(
              expectedRemainingDisruptedDaysMilli, "expectedRemainingDisruptedDaysMilli");
      this.remainingDisruptedDaysDeltaMilli =
          Objects.requireNonNull(
              remainingDisruptedDaysDeltaMilli, "remainingDisruptedDaysDeltaMilli");
      this.expectedRemainingLossMinorUnits =
          requireOptionalNonNegative(
              expectedRemainingLossMinorUnits, "expectedRemainingLossMinorUnits");
      this.remainingLossDeltaMinorUnits =
          Objects.requireNonNull(remainingLossDeltaMinorUnits, "remainingLossDeltaMinorUnits");
      this.permanentDamageDeltaMinorUnits =
          Objects.requireNonNull(permanentDamageDeltaMinorUnits, "permanentDamageDeltaMinorUnits");
      this.restartCostDeltaMinorUnits =
          Objects.requireNonNull(restartCostDeltaMinorUnits, "restartCostDeltaMinorUnits");
      this.totalDeltaMinorUnits =
          Objects.requireNonNull(totalDeltaMinorUnits, "totalDeltaMinorUnits");
      this.incomeBasisChanged = incomeBasisChanged;
      this.duplicateStable = duplicateStable;
      Objects.requireNonNull(reasons, "reasons");
      this.reasons = Collections.unmodifiableList(new ArrayList<ReasonV1>(EnumSet.copyOf(reasons)));
    }

    public String facilityId() {
      return facilityId;
    }

    public KindV1 kind() {
      return kind;
    }

    public OptionalLong expectedRemainingDisruptedDaysMilli() {
      return expectedRemainingDisruptedDaysMilli;
    }

    public OptionalLong remainingDisruptedDaysDeltaMilli() {
      return remainingDisruptedDaysDeltaMilli;
    }

    public OptionalLong expectedRemainingLossMinorUnits() {
      return expectedRemainingLossMinorUnits;
    }

    public OptionalLong remainingLossDeltaMinorUnits() {
      return remainingLossDeltaMinorUnits;
    }

    public OptionalLong permanentDamageDeltaMinorUnits() {
      return permanentDamageDeltaMinorUnits;
    }

    public OptionalLong restartCostDeltaMinorUnits() {
      return restartCostDeltaMinorUnits;
    }

    public OptionalLong totalDeltaMinorUnits() {
      return totalDeltaMinorUnits;
    }

    public boolean incomeBasisChanged() {
      return incomeBasisChanged;
    }

    public boolean duplicateStable() {
      return duplicateStable;
    }

    public List<ReasonV1> reasons() {
      return Collections.unmodifiableList(new ArrayList<ReasonV1>(reasons));
    }

    public boolean complete() {
      return reasons.isEmpty() && kind != KindV1.REMOVED;
    }

    private static OptionalLong requireOptionalNonNegative(OptionalLong value, String field) {
      OptionalLong checked = Objects.requireNonNull(value, field);
      if (checked.isPresent() && checked.getAsLong() < 0L) {
        throw new IllegalArgumentException(field + " must be non-negative");
      }
      return checked;
    }
  }
}
