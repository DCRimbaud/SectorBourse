/*
 * 职责：保存当前设施的期限化停产现金流暴露、1/60/120 日场景与显式永久损失。
 * 边界：只做覆盖感知汇总，不用零填补缺失值；所有设施按稳定身份排序。
 * 失败语义：重复设施、非法 policy version 或汇总溢出时拒绝构造。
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

/** 公司或设施集合的停产现金流暴露投影。 */
public final class IndustryDisruptionProjectionV1 {
  private static final Comparator<FacilityValuationV1> FACILITY_ORDER =
      Comparator.comparing(FacilityValuationV1::facilityId);

  private final String policyVersion;
  private final List<FacilityValuationV1> facilities;
  private final OptionalLong knownCurrentRemainingLossMinorUnits;
  private final OptionalLong knownOneDayIncomeLossMinorUnits;
  private final OptionalLong knownSixtyDayIncomeLossMinorUnits;
  private final OptionalLong knownOneHundredTwentyDayIncomeLossMinorUnits;
  private final OptionalLong knownPermanentDamageMinorUnits;
  private final OptionalLong knownRestartCostMinorUnits;
  private final OptionalLong knownTotalExposureMinorUnits;
  private final int completeFacilityCount;
  private final boolean allCurrentRemainingLossKnown;
  private final boolean allScenariosKnown;
  private final boolean allPermanentDamageKnown;
  private final boolean allRestartCostKnown;
  private final boolean fullyComplete;

  /** 创建不可变停产暴露投影。 */
  public IndustryDisruptionProjectionV1(
      String policyVersion, List<FacilityValuationV1> facilities) {
    this.policyVersion = EconomyContractText.requireIdentifier(policyVersion, "policyVersion");
    Objects.requireNonNull(facilities, "facilities");
    List<FacilityValuationV1> copied = new ArrayList<FacilityValuationV1>(facilities.size());
    for (FacilityValuationV1 facility : facilities) {
      copied.add(Objects.requireNonNull(facility, "facility"));
    }
    Collections.sort(copied, FACILITY_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).facilityId().equals(copied.get(index).facilityId())) {
        throw new IllegalArgumentException("duplicate disruption facility identity");
      }
    }
    this.facilities = Collections.unmodifiableList(copied);
    this.knownCurrentRemainingLossMinorUnits = sum(copied, MetricV1.CURRENT);
    this.knownOneDayIncomeLossMinorUnits = sum(copied, MetricV1.ONE_DAY);
    this.knownSixtyDayIncomeLossMinorUnits = sum(copied, MetricV1.SIXTY_DAY);
    this.knownOneHundredTwentyDayIncomeLossMinorUnits =
        sum(copied, MetricV1.ONE_HUNDRED_TWENTY_DAY);
    this.knownPermanentDamageMinorUnits = sum(copied, MetricV1.PERMANENT_DAMAGE);
    this.knownRestartCostMinorUnits = sum(copied, MetricV1.RESTART_COST);
    this.knownTotalExposureMinorUnits =
        sumOptional(
            knownCurrentRemainingLossMinorUnits,
            knownPermanentDamageMinorUnits,
            knownRestartCostMinorUnits);
    int complete = 0;
    boolean currentKnown = true;
    boolean scenariosKnown = true;
    boolean permanentKnown = true;
    boolean restartKnown = true;
    for (FacilityValuationV1 facility : copied) {
      if (facility.complete()) {
        complete++;
      }
      currentKnown &= facility.currentRemainingLostIncomeMinorUnits().isPresent();
      scenariosKnown &=
          facility.oneDayIncomeLossMinorUnits().isPresent()
              && facility.sixtyDayIncomeLossMinorUnits().isPresent()
              && facility.oneHundredTwentyDayIncomeLossMinorUnits().isPresent();
      permanentKnown &= facility.permanentDamageMinorUnits().isPresent();
      restartKnown &= facility.restartCostMinorUnits().isPresent();
    }
    this.completeFacilityCount = complete;
    this.allCurrentRemainingLossKnown = currentKnown;
    this.allScenariosKnown = scenariosKnown;
    this.allPermanentDamageKnown = permanentKnown;
    this.allRestartCostKnown = restartKnown;
    this.fullyComplete = complete == copied.size();
  }

  public String policyVersion() {
    return policyVersion;
  }

  public List<FacilityValuationV1> facilities() {
    return Collections.unmodifiableList(new ArrayList<FacilityValuationV1>(facilities));
  }

  public Optional<FacilityValuationV1> facility(String facilityId) {
    Objects.requireNonNull(facilityId, "facilityId");
    int low = 0;
    int high = facilities.size() - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      FacilityValuationV1 value = facilities.get(middle);
      int compared = value.facilityId().compareTo(facilityId);
      if (compared == 0) {
        return Optional.of(value);
      }
      if (compared < 0) {
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    return Optional.empty();
  }

  public int facilityCount() {
    return facilities.size();
  }

  public int completeFacilityCount() {
    return completeFacilityCount;
  }

  public OptionalLong knownCurrentRemainingLossMinorUnits() {
    return knownCurrentRemainingLossMinorUnits;
  }

  public OptionalLong knownOneDayIncomeLossMinorUnits() {
    return knownOneDayIncomeLossMinorUnits;
  }

  public OptionalLong knownSixtyDayIncomeLossMinorUnits() {
    return knownSixtyDayIncomeLossMinorUnits;
  }

  public OptionalLong knownOneHundredTwentyDayIncomeLossMinorUnits() {
    return knownOneHundredTwentyDayIncomeLossMinorUnits;
  }

  public OptionalLong knownPermanentDamageMinorUnits() {
    return knownPermanentDamageMinorUnits;
  }

  public OptionalLong knownRestartCostMinorUnits() {
    return knownRestartCostMinorUnits;
  }

  public OptionalLong knownTotalExposureMinorUnits() {
    return knownTotalExposureMinorUnits;
  }

  public boolean allCurrentRemainingLossKnown() {
    return allCurrentRemainingLossKnown;
  }

  public boolean allScenariosKnown() {
    return allScenariosKnown;
  }

  public boolean allPermanentDamageKnown() {
    return allPermanentDamageKnown;
  }

  public boolean allRestartCostKnown() {
    return allRestartCostKnown;
  }

  public boolean fullyComplete() {
    return fullyComplete;
  }

  private enum MetricV1 {
    CURRENT,
    ONE_DAY,
    SIXTY_DAY,
    ONE_HUNDRED_TWENTY_DAY,
    PERMANENT_DAMAGE,
    RESTART_COST
  }

  private static OptionalLong sum(List<FacilityValuationV1> facilities, MetricV1 metric) {
    boolean any = false;
    long total = 0L;
    for (FacilityValuationV1 facility : facilities) {
      OptionalLong value;
      switch (metric) {
        case CURRENT:
          value = facility.currentRemainingLostIncomeMinorUnits();
          break;
        case ONE_DAY:
          value = facility.oneDayIncomeLossMinorUnits();
          break;
        case SIXTY_DAY:
          value = facility.sixtyDayIncomeLossMinorUnits();
          break;
        case ONE_HUNDRED_TWENTY_DAY:
          value = facility.oneHundredTwentyDayIncomeLossMinorUnits();
          break;
        case PERMANENT_DAMAGE:
          value = facility.permanentDamageMinorUnits();
          break;
        case RESTART_COST:
          value = facility.restartCostMinorUnits();
          break;
        default:
          throw new IllegalStateException("unhandled projection metric");
      }
      if (!value.isPresent()) {
        continue;
      }
      total = Math.addExact(total, value.getAsLong());
      any = true;
    }
    return any ? OptionalLong.of(total) : OptionalLong.empty();
  }

  private static OptionalLong sumOptional(OptionalLong... values) {
    boolean any = false;
    long total = 0L;
    for (OptionalLong value : values) {
      if (value != null && value.isPresent()) {
        total = Math.addExact(total, value.getAsLong());
        any = true;
      }
    }
    return any ? OptionalLong.of(total) : OptionalLong.empty();
  }

  /** 单个设施的停产现金流估值与显式缺失原因。 */
  public static final class FacilityValuationV1 {
    /** 缺失证据原因，不以默认零替代。 */
    public enum ReasonV1 {
      INCOME_MISSING,
      DURATION_MISSING,
      DURATION_INCONSISTENT,
      PERMANENT_DAMAGE_MISSING,
      RESTART_COST_MISSING
    }

    private final String facilityId;
    private final OptionalLong monthlyIncomeMinorUnits;
    private final OptionalLong effectiveRemainingDisruptedDaysMilli;
    private final OptionalLong currentRemainingLostIncomeMinorUnits;
    private final OptionalLong oneDayIncomeLossMinorUnits;
    private final OptionalLong sixtyDayIncomeLossMinorUnits;
    private final OptionalLong oneHundredTwentyDayIncomeLossMinorUnits;
    private final OptionalLong permanentDamageMinorUnits;
    private final OptionalLong restartCostMinorUnits;
    private final List<ReasonV1> reasons;

    /** 创建一个设施的不可变估值结果。 */
    public FacilityValuationV1(
        String facilityId,
        OptionalLong monthlyIncomeMinorUnits,
        OptionalLong effectiveRemainingDisruptedDaysMilli,
        OptionalLong currentRemainingLostIncomeMinorUnits,
        OptionalLong oneDayIncomeLossMinorUnits,
        OptionalLong sixtyDayIncomeLossMinorUnits,
        OptionalLong oneHundredTwentyDayIncomeLossMinorUnits,
        OptionalLong permanentDamageMinorUnits,
        OptionalLong restartCostMinorUnits,
        EnumSet<ReasonV1> reasons) {
      this.facilityId = EconomyContractText.requireIdentifier(facilityId, "facilityId");
      this.monthlyIncomeMinorUnits =
          requireOptionalNonNegative(monthlyIncomeMinorUnits, "monthlyIncomeMinorUnits");
      this.effectiveRemainingDisruptedDaysMilli =
          requireOptionalNonNegative(
              effectiveRemainingDisruptedDaysMilli, "effectiveRemainingDisruptedDaysMilli");
      this.currentRemainingLostIncomeMinorUnits =
          requireOptionalNonNegative(
              currentRemainingLostIncomeMinorUnits, "currentRemainingLostIncomeMinorUnits");
      this.oneDayIncomeLossMinorUnits =
          requireOptionalNonNegative(oneDayIncomeLossMinorUnits, "oneDayIncomeLossMinorUnits");
      this.sixtyDayIncomeLossMinorUnits =
          requireOptionalNonNegative(sixtyDayIncomeLossMinorUnits, "sixtyDayIncomeLossMinorUnits");
      this.oneHundredTwentyDayIncomeLossMinorUnits =
          requireOptionalNonNegative(
              oneHundredTwentyDayIncomeLossMinorUnits, "oneHundredTwentyDayIncomeLossMinorUnits");
      this.permanentDamageMinorUnits =
          requireOptionalNonNegative(permanentDamageMinorUnits, "permanentDamageMinorUnits");
      this.restartCostMinorUnits =
          requireOptionalNonNegative(restartCostMinorUnits, "restartCostMinorUnits");
      Objects.requireNonNull(reasons, "reasons");
      this.reasons = Collections.unmodifiableList(new ArrayList<ReasonV1>(EnumSet.copyOf(reasons)));
    }

    public String facilityId() {
      return facilityId;
    }

    public OptionalLong monthlyIncomeMinorUnits() {
      return monthlyIncomeMinorUnits;
    }

    public OptionalLong effectiveRemainingDisruptedDaysMilli() {
      return effectiveRemainingDisruptedDaysMilli;
    }

    public OptionalLong currentRemainingLostIncomeMinorUnits() {
      return currentRemainingLostIncomeMinorUnits;
    }

    public OptionalLong oneDayIncomeLossMinorUnits() {
      return oneDayIncomeLossMinorUnits;
    }

    public OptionalLong sixtyDayIncomeLossMinorUnits() {
      return sixtyDayIncomeLossMinorUnits;
    }

    public OptionalLong oneHundredTwentyDayIncomeLossMinorUnits() {
      return oneHundredTwentyDayIncomeLossMinorUnits;
    }

    public OptionalLong permanentDamageMinorUnits() {
      return permanentDamageMinorUnits;
    }

    public OptionalLong restartCostMinorUnits() {
      return restartCostMinorUnits;
    }

    public List<ReasonV1> reasons() {
      return Collections.unmodifiableList(new ArrayList<ReasonV1>(reasons));
    }

    public boolean complete() {
      return reasons.isEmpty();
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
