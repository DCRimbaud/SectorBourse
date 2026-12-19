/*
 * 职责：从真实行业观察计算 1/60/120 日停产现金流暴露，并对相邻证据做可证明差分。
 * 边界：不读价格/市值/流动性反推财务，不把日流逝或重复 observation 当重估；缺失证据不补零。
 * 失败语义：非法时长、负金额或定点溢出拒绝；设施消失保留未匹配状态，不自动释放负债。
 */
package org.sectorbourse.modules.valuation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1.FacilityDeltaV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;

/** 期限化产业停产现金流暴露与差分估值服务。 */
public final class IndustryDisruptionValuationServiceV1 {
  /** 当前停产现金流政策的规范版本。 */
  public static final String POLICY_VERSION = "industry-disruption-cashflow-v1";

  /** 月收入换算口径；不按实际月份天数变化。 */
  public static final int DAYS_PER_MONTH = 30;

  /** 剩余期限内部单位。 */
  public static final long MILLI_DAYS_PER_DAY = 1_000L;

  public static final long ONE_DAY_MILLI = 1L * MILLI_DAYS_PER_DAY;
  public static final long SIXTY_DAY_MILLI = 60L * MILLI_DAYS_PER_DAY;
  public static final long ONE_HUNDRED_TWENTY_DAY_MILLI = 120L * MILLI_DAYS_PER_DAY;
  private static final BigInteger DENOMINATOR =
      BigInteger.valueOf((long) DAYS_PER_MONTH * MILLI_DAYS_PER_DAY);

  /** 从真实经济行业观察构建停产现金流投影。 */
  public IndustryDisruptionProjectionV1 projectFromObservations(
      List<EconomyIndustryObservationV1> observations) {
    Objects.requireNonNull(observations, "observations");
    List<IndustryDisruptionFacilityEvidenceV1> evidence =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(observations.size());
    for (EconomyIndustryObservationV1 observation : observations) {
      evidence.add(
          IndustryDisruptionFacilityEvidenceV1.from(
              Objects.requireNonNull(observation, "observation")));
    }
    return project(evidence);
  }

  /** 只取与公司投影来源哈希闭合的行业观察，避免混入同批其他公司的停产暴露。 */
  public IndustryDisruptionProjectionV1 projectForCompany(
      EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projection, "projection");
    Objects.requireNonNull(classifications, "classifications");
    TreeSet<String> required = new TreeSet<String>(projection.sourceClassificationHashes());
    List<EconomyIndustryObservationV1> observations =
        new ArrayList<EconomyIndustryObservationV1>(required.size());
    for (EconomySectorClassificationV1 result : classifications.results()) {
      if (required.remove(result.classificationHash())) {
        observations.add(result.observation());
      }
    }
    if (!required.isEmpty()) {
      throw new IllegalArgumentException(
          "classification batch does not cover company projection sources: " + required);
    }
    return projectFromObservations(observations);
  }

  /**
   * 一次索引完整分类批次，为所有待定价公司生成停产暴露投影。
   *
   * @param projections 待定价公司投影批次
   * @param classifications 覆盖全部公司来源的同一分类批次
   * @return 按股票 instrument 身份稳定排序的停产投影
   */
  public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
      EconomyCompanyProjectionBatchV1 projections,
      EconomySectorClassificationBatchV1 classifications) {
    Objects.requireNonNull(projections, "projections");
    Objects.requireNonNull(classifications, "classifications");
    Map<String, EconomyIndustryObservationV1> byClassificationHash =
        new HashMap<String, EconomyIndustryObservationV1>();
    for (EconomySectorClassificationV1 result : classifications.results()) {
      String hash = result.classificationHash();
      if (byClassificationHash.put(hash, result.observation()) != null) {
        throw new IllegalArgumentException(
            "classification batch contains duplicate classification hash: " + hash);
      }
    }
    Map<String, IndustryDisruptionProjectionV1> result =
        new TreeMap<String, IndustryDisruptionProjectionV1>();
    for (EconomyCompanyProjectionV1 projection : projections.companies()) {
      TreeSet<String> required = new TreeSet<String>(projection.sourceClassificationHashes());
      List<EconomyIndustryObservationV1> observations =
          new ArrayList<EconomyIndustryObservationV1>(required.size());
      for (String hash : required) {
        EconomyIndustryObservationV1 observation = byClassificationHash.get(hash);
        if (observation == null) {
          throw new IllegalArgumentException(
              "classification batch does not cover company projection source: " + hash);
        }
        observations.add(observation);
      }
      String instrumentId = projection.instrument().instrumentSpec().instrumentId();
      if (result.put(instrumentId, projectFromObservations(observations)) != null) {
        throw new IllegalArgumentException(
            "multiple company projections share instrument identity: " + instrumentId);
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** 从显式设施证据构建覆盖感知的停产现金流投影。 */
  public IndustryDisruptionProjectionV1 project(
      List<IndustryDisruptionFacilityEvidenceV1> evidence) {
    Objects.requireNonNull(evidence, "evidence");
    List<FacilityValuationV1> values = new ArrayList<FacilityValuationV1>(evidence.size());
    for (IndustryDisruptionFacilityEvidenceV1 facility : evidence) {
      values.add(value(Objects.requireNonNull(facility, "facility")));
    }
    return new IndustryDisruptionProjectionV1(POLICY_VERSION, values);
  }

  /** 比较两次停产投影，只计价期限、永久损伤与重启成本的差分。 */
  public IndustryDisruptionRevaluationV1 revalue(
      IndustryDisruptionProjectionV1 previous,
      IndustryDisruptionProjectionV1 current,
      long elapsedDays) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(current, "current");
    if (elapsedDays < 0L) {
      throw new IllegalArgumentException("elapsedDays must be non-negative");
    }
    long elapsedMilli = Math.multiplyExact(elapsedDays, MILLI_DAYS_PER_DAY);
    TreeSet<String> facilityIds = new TreeSet<String>();
    for (FacilityValuationV1 value : previous.facilities()) {
      facilityIds.add(value.facilityId());
    }
    for (FacilityValuationV1 value : current.facilities()) {
      facilityIds.add(value.facilityId());
    }
    List<FacilityDeltaV1> deltas = new ArrayList<FacilityDeltaV1>(facilityIds.size());
    for (String facilityId : facilityIds) {
      Optional<FacilityValuationV1> oldValue = previous.facility(facilityId);
      Optional<FacilityValuationV1> newValue = current.facility(facilityId);
      if (oldValue.isPresent() && newValue.isPresent()) {
        deltas.add(matchedDelta(oldValue.get(), newValue.get(), elapsedDays, elapsedMilli));
      } else if (newValue.isPresent()) {
        deltas.add(addedDelta(newValue.get()));
      } else {
        deltas.add(removedDelta(facilityId));
      }
    }
    return new IndustryDisruptionRevaluationV1(elapsedDays, deltas);
  }

  /** 按固定 30 日/月口径计算期限损失的半远离零舍入值。 */
  public static long lostIncomeMinorUnits(long monthlyIncomeMinorUnits, long durationMilli) {
    if (monthlyIncomeMinorUnits < 0L) {
      throw new IllegalArgumentException("monthlyIncomeMinorUnits must be non-negative");
    }
    if (durationMilli < 0L) {
      throw new IllegalArgumentException("durationMilli must be non-negative");
    }
    if (monthlyIncomeMinorUnits == 0L || durationMilli == 0L) {
      return 0L;
    }
    BigInteger product =
        BigInteger.valueOf(monthlyIncomeMinorUnits).multiply(BigInteger.valueOf(durationMilli));
    return product
        .add(DENOMINATOR.divide(BigInteger.valueOf(2L)))
        .divide(DENOMINATOR)
        .longValueExact();
  }

  private static FacilityValuationV1 value(IndustryDisruptionFacilityEvidenceV1 facility) {
    EnumSet<FacilityValuationV1.ReasonV1> reasons =
        EnumSet.noneOf(FacilityValuationV1.ReasonV1.class);
    OptionalLong income = facility.monthlyIncomeMinorUnits();
    OptionalLong effectiveRemaining = effectiveRemaining(facility, reasons);
    if (!income.isPresent()) {
      reasons.add(FacilityValuationV1.ReasonV1.INCOME_MISSING);
    }
    OptionalLong oneDay = OptionalLong.empty();
    OptionalLong sixtyDay = OptionalLong.empty();
    OptionalLong oneTwentyDay = OptionalLong.empty();
    OptionalLong currentLoss = OptionalLong.empty();
    if (income.isPresent()) {
      long monthly = income.getAsLong();
      oneDay = OptionalLong.of(lostIncomeMinorUnits(monthly, ONE_DAY_MILLI));
      sixtyDay = OptionalLong.of(lostIncomeMinorUnits(monthly, SIXTY_DAY_MILLI));
      oneTwentyDay = OptionalLong.of(lostIncomeMinorUnits(monthly, ONE_HUNDRED_TWENTY_DAY_MILLI));
      if (effectiveRemaining.isPresent()) {
        currentLoss =
            OptionalLong.of(lostIncomeMinorUnits(monthly, effectiveRemaining.getAsLong()));
      }
    }
    OptionalLong permanentDamage = facility.permanentDamageMinorUnits();
    if (!permanentDamage.isPresent()) {
      reasons.add(FacilityValuationV1.ReasonV1.PERMANENT_DAMAGE_MISSING);
    }
    OptionalLong restartCost = facility.restartCostMinorUnits();
    if (!restartCost.isPresent()) {
      reasons.add(FacilityValuationV1.ReasonV1.RESTART_COST_MISSING);
    }
    return new FacilityValuationV1(
        facility.facilityId(),
        income,
        effectiveRemaining,
        currentLoss,
        oneDay,
        sixtyDay,
        oneTwentyDay,
        permanentDamage,
        restartCost,
        reasons);
  }

  private static OptionalLong effectiveRemaining(
      IndustryDisruptionFacilityEvidenceV1 facility,
      EnumSet<FacilityValuationV1.ReasonV1> reasons) {
    OptionalLong observed = facility.remainingDisruptedDaysMilli();
    if (observed.isPresent()) {
      if (!facility.disrupted() && observed.getAsLong() > 0L) {
        reasons.add(FacilityValuationV1.ReasonV1.DURATION_INCONSISTENT);
        return OptionalLong.empty();
      }
      return observed;
    }
    if (!facility.disrupted() && facility.functional()) {
      return OptionalLong.of(0L);
    }
    reasons.add(FacilityValuationV1.ReasonV1.DURATION_MISSING);
    return OptionalLong.empty();
  }

  private static FacilityDeltaV1 matchedDelta(
      FacilityValuationV1 previous,
      FacilityValuationV1 current,
      long elapsedDays,
      long elapsedMilli) {
    EnumSet<FacilityDeltaV1.ReasonV1> reasons = EnumSet.noneOf(FacilityDeltaV1.ReasonV1.class);
    OptionalLong previousIncome = previous.monthlyIncomeMinorUnits();
    OptionalLong currentIncome = current.monthlyIncomeMinorUnits();
    if (!previousIncome.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.PREVIOUS_INCOME_MISSING);
    }
    if (!currentIncome.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.CURRENT_INCOME_MISSING);
    }
    boolean incomeChanged =
        previousIncome.isPresent()
            && currentIncome.isPresent()
            && previousIncome.getAsLong() != currentIncome.getAsLong();
    if (incomeChanged) {
      reasons.add(FacilityDeltaV1.ReasonV1.INCOME_BASIS_CHANGED);
    }

    OptionalLong expectedRemaining = OptionalLong.empty();
    OptionalLong previousRemaining = previous.effectiveRemainingDisruptedDaysMilli();
    if (!previousRemaining.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.PREVIOUS_DURATION_MISSING);
    } else {
      expectedRemaining =
          OptionalLong.of(Math.max(0L, previousRemaining.getAsLong() - elapsedMilli));
    }
    OptionalLong currentRemaining = current.effectiveRemainingDisruptedDaysMilli();
    if (!currentRemaining.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.CURRENT_DURATION_MISSING);
    }

    OptionalLong durationDelta = OptionalLong.empty();
    if (expectedRemaining.isPresent() && currentRemaining.isPresent()) {
      durationDelta =
          OptionalLong.of(
              Math.subtractExact(currentRemaining.getAsLong(), expectedRemaining.getAsLong()));
    }

    OptionalLong expectedLoss = OptionalLong.empty();
    OptionalLong remainingLossDelta = OptionalLong.empty();
    if (previousIncome.isPresent() && expectedRemaining.isPresent()) {
      long income = previousIncome.getAsLong();
      long expected = lostIncomeMinorUnits(income, expectedRemaining.getAsLong());
      expectedLoss = OptionalLong.of(expected);
      if (currentRemaining.isPresent()) {
        remainingLossDelta =
            OptionalLong.of(
                Math.subtractExact(
                    lostIncomeMinorUnits(income, currentRemaining.getAsLong()), expected));
      }
    }

    OptionalLong permanentDelta = OptionalLong.empty();
    OptionalLong previousPermanent = previous.permanentDamageMinorUnits();
    OptionalLong currentPermanent = current.permanentDamageMinorUnits();
    if (!previousPermanent.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.PREVIOUS_PERMANENT_DAMAGE_MISSING);
    }
    if (!currentPermanent.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.CURRENT_PERMANENT_DAMAGE_MISSING);
    }
    if (previousPermanent.isPresent() && currentPermanent.isPresent()) {
      permanentDelta =
          OptionalLong.of(
              Math.subtractExact(currentPermanent.getAsLong(), previousPermanent.getAsLong()));
    }

    OptionalLong restartDelta = OptionalLong.empty();
    OptionalLong previousRestart = previous.restartCostMinorUnits();
    OptionalLong currentRestart = current.restartCostMinorUnits();
    if (!previousRestart.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.PREVIOUS_RESTART_COST_MISSING);
    }
    if (!currentRestart.isPresent()) {
      reasons.add(FacilityDeltaV1.ReasonV1.CURRENT_RESTART_COST_MISSING);
    }
    if (previousRestart.isPresent() && currentRestart.isPresent()) {
      restartDelta =
          OptionalLong.of(
              Math.subtractExact(currentRestart.getAsLong(), previousRestart.getAsLong()));
    }

    OptionalLong totalDelta = OptionalLong.empty();
    if (!incomeChanged
        && remainingLossDelta.isPresent()
        && permanentDelta.isPresent()
        && restartDelta.isPresent()) {
      totalDelta =
          OptionalLong.of(
              Math.addExact(
                  Math.addExact(remainingLossDelta.getAsLong(), permanentDelta.getAsLong()),
                  restartDelta.getAsLong()));
    }
    boolean duplicateStable =
        reasons.isEmpty()
            && elapsedDays == 0L
            && durationDelta.isPresent()
            && durationDelta.getAsLong() == 0L
            && permanentDelta.isPresent()
            && permanentDelta.getAsLong() == 0L
            && restartDelta.isPresent()
            && restartDelta.getAsLong() == 0L
            && totalDelta.isPresent()
            && totalDelta.getAsLong() == 0L;
    return new FacilityDeltaV1(
        previous.facilityId(),
        FacilityDeltaV1.KindV1.MATCHED,
        expectedRemaining,
        durationDelta,
        expectedLoss,
        remainingLossDelta,
        permanentDelta,
        restartDelta,
        totalDelta,
        incomeChanged,
        duplicateStable,
        reasons);
  }

  private static FacilityDeltaV1 addedDelta(FacilityValuationV1 current) {
    EnumSet<FacilityDeltaV1.ReasonV1> reasons = EnumSet.noneOf(FacilityDeltaV1.ReasonV1.class);
    for (FacilityValuationV1.ReasonV1 reason : current.reasons()) {
      reasons.add(mapAddedReason(reason));
    }
    OptionalLong expectedLoss =
        current.currentRemainingLostIncomeMinorUnits().isPresent()
            ? OptionalLong.of(0L)
            : OptionalLong.empty();
    OptionalLong total = OptionalLong.empty();
    if (current.currentRemainingLostIncomeMinorUnits().isPresent()
        && current.permanentDamageMinorUnits().isPresent()
        && current.restartCostMinorUnits().isPresent()) {
      total =
          OptionalLong.of(
              Math.addExact(
                  Math.addExact(
                      current.currentRemainingLostIncomeMinorUnits().getAsLong(),
                      current.permanentDamageMinorUnits().getAsLong()),
                  current.restartCostMinorUnits().getAsLong()));
    }
    return new FacilityDeltaV1(
        current.facilityId(),
        FacilityDeltaV1.KindV1.ADDED,
        current.effectiveRemainingDisruptedDaysMilli(),
        current.effectiveRemainingDisruptedDaysMilli(),
        expectedLoss,
        current.currentRemainingLostIncomeMinorUnits(),
        current.permanentDamageMinorUnits(),
        current.restartCostMinorUnits(),
        total,
        false,
        false,
        reasons);
  }

  private static FacilityDeltaV1 removedDelta(String facilityId) {
    EnumSet<FacilityDeltaV1.ReasonV1> reasons =
        EnumSet.of(FacilityDeltaV1.ReasonV1.REMOVED_FACILITY);
    return new FacilityDeltaV1(
        facilityId,
        FacilityDeltaV1.KindV1.REMOVED,
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        false,
        false,
        reasons);
  }

  private static FacilityDeltaV1.ReasonV1 mapAddedReason(FacilityValuationV1.ReasonV1 reason) {
    switch (reason) {
      case INCOME_MISSING:
        return FacilityDeltaV1.ReasonV1.CURRENT_INCOME_MISSING;
      case DURATION_MISSING:
      case DURATION_INCONSISTENT:
        return FacilityDeltaV1.ReasonV1.CURRENT_DURATION_MISSING;
      case PERMANENT_DAMAGE_MISSING:
        return FacilityDeltaV1.ReasonV1.CURRENT_PERMANENT_DAMAGE_MISSING;
      case RESTART_COST_MISSING:
        return FacilityDeltaV1.ReasonV1.CURRENT_RESTART_COST_MISSING;
      default:
        throw new IllegalStateException("unhandled disruption reason");
    }
  }
}
