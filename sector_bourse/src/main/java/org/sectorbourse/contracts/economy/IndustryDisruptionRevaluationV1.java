/*
 * 职责：保存两次停产暴露投影之间仅由期限、永久损伤和重启成本变化产生的差分。
 * 边界：不把普通日流逝计成重估，不释放未匹配设施的旧负债，不用零填补缺失证据。
 * 失败语义：负 elapsed、重复设施、负绝对金额或拆分汇总溢出时拒绝构造。
 */
package org.sectorbourse.contracts.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 一次停产观察的不可变差分重估结果。 */
public final class IndustryDisruptionRevaluationV1 {
  private static final Comparator<FacilityDeltaV1> FACILITY_ORDER =
      Comparator.comparing(FacilityDeltaV1::facilityId);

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

  /** 创建排序且覆盖感知的差分结果。 */
  public IndustryDisruptionRevaluationV1(long elapsedDays, List<FacilityDeltaV1> facilities) {
    if (elapsedDays < 0L) {
      throw new IllegalArgumentException("elapsedDays must be non-negative");
    }
    this.elapsedDays = elapsedDays;
    Objects.requireNonNull(facilities, "facilities");
    List<FacilityDeltaV1> copied = new ArrayList<FacilityDeltaV1>(facilities.size());
    for (FacilityDeltaV1 facility : facilities) {
      copied.add(Objects.requireNonNull(facility, "facility"));
    }
    Collections.sort(copied, FACILITY_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).facilityId().equals(copied.get(index).facilityId())) {
        throw new IllegalArgumentException("duplicate revaluation facility identity");
      }
    }
    int matched = 0;
    int added = 0;
    int removed = 0;
    int complete = 0;
    boolean allDuplicates = true;
    for (FacilityDeltaV1 facility : copied) {
      if (facility.kind() == FacilityDeltaV1.KindV1.MATCHED) {
        matched++;
      } else if (facility.kind() == FacilityDeltaV1.KindV1.ADDED) {
        added++;
      } else {
        removed++;
      }
      if (facility.complete()) {
        complete++;
      }
      allDuplicates &= facility.duplicateStable();
    }
    this.facilities = Collections.unmodifiableList(copied);
    this.matchedFacilityCount = matched;
    this.addedFacilityCount = added;
    this.removedFacilityCount = removed;
    this.completeFacilityCount = complete;
    this.knownExpectedRemainingLossMinorUnits = sum(copied, DeltaMetricV1.EXPECTED_LOSS);
    this.knownRemainingLossDeltaMinorUnits = sum(copied, DeltaMetricV1.REMAINING_LOSS_DELTA);
    this.knownPermanentDamageDeltaMinorUnits = sum(copied, DeltaMetricV1.PERMANENT_DELTA);
    this.knownRestartCostDeltaMinorUnits = sum(copied, DeltaMetricV1.RESTART_DELTA);
    this.knownTotalDeltaMinorUnits = sum(copied, DeltaMetricV1.TOTAL_DELTA);
    this.fullyComplete = removed == 0 && complete == copied.size();
    this.duplicateStable = fullyComplete && allDuplicates;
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

  private enum DeltaMetricV1 {
    EXPECTED_LOSS,
    REMAINING_LOSS_DELTA,
    PERMANENT_DELTA,
    RESTART_DELTA,
    TOTAL_DELTA
  }

  private static OptionalLong sum(List<FacilityDeltaV1> values, DeltaMetricV1 metric) {
    boolean any = false;
    long total = 0L;
    for (FacilityDeltaV1 value : values) {
      OptionalLong selected;
      switch (metric) {
        case EXPECTED_LOSS:
          selected = value.expectedRemainingLossMinorUnits();
          break;
        case REMAINING_LOSS_DELTA:
          selected = value.remainingLossDeltaMinorUnits();
          break;
        case PERMANENT_DELTA:
          selected = value.permanentDamageDeltaMinorUnits();
          break;
        case RESTART_DELTA:
          selected = value.restartCostDeltaMinorUnits();
          break;
        case TOTAL_DELTA:
          selected = value.totalDeltaMinorUnits();
          break;
        default:
          throw new IllegalStateException("unhandled revaluation metric");
      }
      if (!selected.isPresent()) {
        continue;
      }
      total = Math.addExact(total, selected.getAsLong());
      any = true;
    }
    return any ? OptionalLong.of(total) : OptionalLong.empty();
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
