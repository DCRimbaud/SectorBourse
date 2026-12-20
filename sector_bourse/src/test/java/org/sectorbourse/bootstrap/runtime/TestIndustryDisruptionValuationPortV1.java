/*
 * 职责：为不加载原生库的 Java 单元测试提供确定性停产估值端口夹具。
 * 边界：只位于测试源码集，不参与生产构建或正式存档路径。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1.ReasonV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1.FacilityDeltaV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;

/** 停产现金流暴露与差分重估的测试专用确定性端口夹具。 */
public final class TestIndustryDisruptionValuationPortV1
    implements org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1
        .IndustryDisruptionValuationPortV1 {
  /** 共享无状态夹具。 */
  public static final TestIndustryDisruptionValuationPortV1 INSTANCE =
      new TestIndustryDisruptionValuationPortV1();

  private static final String POLICY = "industry-disruption-cashflow-v1";

  private TestIndustryDisruptionValuationPortV1() {}

  @Override
  public IndustryDisruptionProjectionV1 project(
      List<IndustryDisruptionFacilityEvidenceV1> evidence) {
    Objects.requireNonNull(evidence, "evidence");
    List<FacilityValuationV1> facilities = new ArrayList<FacilityValuationV1>(evidence.size());
    for (IndustryDisruptionFacilityEvidenceV1 facility : evidence) {
      OptionalLong income = facility.monthlyIncomeMinorUnits();
      OptionalLong remaining = effectiveRemaining(facility);
      EnumSet<ReasonV1> reasons = EnumSet.noneOf(ReasonV1.class);
      if (!income.isPresent()) {
        reasons.add(ReasonV1.INCOME_MISSING);
      }
      if (!remaining.isPresent()) {
        reasons.add(
            facility.remainingDisruptedDaysMilli().isPresent()
                ? ReasonV1.DURATION_INCONSISTENT
                : ReasonV1.DURATION_MISSING);
      }
      if (!facility.permanentDamageMinorUnits().isPresent()) {
        reasons.add(ReasonV1.PERMANENT_DAMAGE_MISSING);
      }
      if (!facility.restartCostMinorUnits().isPresent()) {
        reasons.add(ReasonV1.RESTART_COST_MISSING);
      }
      facilities.add(
          new FacilityValuationV1(
              facility.facilityId(),
              income,
              remaining,
              loss(income, remaining),
              loss(income, OptionalLong.of(1_000L)),
              loss(income, OptionalLong.of(60_000L)),
              loss(income, OptionalLong.of(120_000L)),
              facility.permanentDamageMinorUnits(),
              facility.restartCostMinorUnits(),
              reasons));
    }
    return projection(facilities);
  }

  @Override
  public IndustryDisruptionProjectionV1 projectFromObservations(
      List<EconomyIndustryObservationV1> observations) {
    List<IndustryDisruptionFacilityEvidenceV1> evidence =
        new ArrayList<IndustryDisruptionFacilityEvidenceV1>(observations.size());
    for (EconomyIndustryObservationV1 observation : observations) {
      evidence.add(IndustryDisruptionFacilityEvidenceV1.from(observation));
    }
    return project(evidence);
  }

  @Override
  public IndustryDisruptionProjectionV1 projectForCompany(
      EconomyCompanyProjectionV1 projection, EconomySectorClassificationBatchV1 classifications) {
    Set<String> required = new TreeSet<String>(projection.sourceClassificationHashes());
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

  @Override
  public Map<String, IndustryDisruptionProjectionV1> projectForCompanies(
      EconomyCompanyProjectionBatchV1 projections,
      EconomySectorClassificationBatchV1 classifications) {
    Map<String, IndustryDisruptionProjectionV1> result =
        new TreeMap<String, IndustryDisruptionProjectionV1>();
    for (EconomyCompanyProjectionV1 projection : projections.companies()) {
      result.put(
          projection.instrument().instrumentSpec().instrumentId(),
          projectForCompany(projection, classifications));
    }
    return Collections.unmodifiableMap(result);
  }

  @Override
  public IndustryDisruptionRevaluationV1 revalue(
      IndustryDisruptionProjectionV1 previous,
      IndustryDisruptionProjectionV1 current,
      long elapsedDays) {
    long elapsedMilli = Math.multiplyExact(elapsedDays, 1_000L);
    TreeSet<String> ids = new TreeSet<String>();
    for (FacilityValuationV1 value : previous.facilities()) {
      ids.add(value.facilityId());
    }
    for (FacilityValuationV1 value : current.facilities()) {
      ids.add(value.facilityId());
    }
    List<FacilityDeltaV1> deltas = new ArrayList<FacilityDeltaV1>(ids.size());
    for (String facilityId : ids) {
      Optional<FacilityValuationV1> before = previous.facility(facilityId);
      Optional<FacilityValuationV1> after = current.facility(facilityId);
      if (before.isPresent() && after.isPresent()) {
        deltas.add(matchedDelta(before.get(), after.get(), elapsedDays, elapsedMilli));
      } else if (after.isPresent()) {
        deltas.add(addedDelta(after.get()));
      } else {
        deltas.add(
            new FacilityDeltaV1(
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
                EnumSet.of(FacilityDeltaV1.ReasonV1.REMOVED_FACILITY)));
      }
    }
    return revaluation(elapsedDays, deltas);
  }

  private static FacilityDeltaV1 addedDelta(FacilityValuationV1 current) {
    EnumSet<FacilityDeltaV1.ReasonV1> reasons = EnumSet.noneOf(FacilityDeltaV1.ReasonV1.class);
    for (ReasonV1 reason : current.reasons()) {
      reasons.add(mapReason(reason));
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

  private static FacilityDeltaV1 matchedDelta(
      FacilityValuationV1 previous,
      FacilityValuationV1 current,
      long elapsedDays,
      long elapsedMilli) {
    EnumSet<FacilityDeltaV1.ReasonV1> reasons = EnumSet.noneOf(FacilityDeltaV1.ReasonV1.class);
    OptionalLong expectedRemaining =
        previous.effectiveRemainingDisruptedDaysMilli().isPresent()
            ? OptionalLong.of(
                Math.max(
                    0L, previous.effectiveRemainingDisruptedDaysMilli().getAsLong() - elapsedMilli))
            : OptionalLong.empty();
    if (previous.monthlyIncomeMinorUnits().isPresent()
        && current.monthlyIncomeMinorUnits().isPresent()
        && previous.monthlyIncomeMinorUnits().getAsLong()
            != current.monthlyIncomeMinorUnits().getAsLong()) {
      reasons.add(FacilityDeltaV1.ReasonV1.INCOME_BASIS_CHANGED);
    }
    OptionalLong durationDelta =
        expectedRemaining.isPresent() && current.effectiveRemainingDisruptedDaysMilli().isPresent()
            ? OptionalLong.of(
                Math.subtractExact(
                    current.effectiveRemainingDisruptedDaysMilli().getAsLong(),
                    expectedRemaining.getAsLong()))
            : OptionalLong.empty();
    OptionalLong expectedLoss = OptionalLong.empty();
    OptionalLong remainingLossDelta = OptionalLong.empty();
    if (previous.monthlyIncomeMinorUnits().isPresent() && expectedRemaining.isPresent()) {
      long expected = loss(previous.monthlyIncomeMinorUnits(), expectedRemaining.getAsLong());
      expectedLoss = OptionalLong.of(expected);
      if (current.effectiveRemainingDisruptedDaysMilli().isPresent()) {
        remainingLossDelta =
            OptionalLong.of(
                Math.subtractExact(
                    loss(
                        previous.monthlyIncomeMinorUnits(),
                        current.effectiveRemainingDisruptedDaysMilli().getAsLong()),
                    expected));
      }
    }
    OptionalLong permanentDelta =
        previous.permanentDamageMinorUnits().isPresent()
                && current.permanentDamageMinorUnits().isPresent()
            ? OptionalLong.of(
                Math.subtractExact(
                    current.permanentDamageMinorUnits().getAsLong(),
                    previous.permanentDamageMinorUnits().getAsLong()))
            : OptionalLong.empty();
    OptionalLong restartDelta =
        previous.restartCostMinorUnits().isPresent() && current.restartCostMinorUnits().isPresent()
            ? OptionalLong.of(
                Math.subtractExact(
                    current.restartCostMinorUnits().getAsLong(),
                    previous.restartCostMinorUnits().getAsLong()))
            : OptionalLong.empty();
    boolean complete =
        remainingLossDelta.isPresent()
            && permanentDelta.isPresent()
            && restartDelta.isPresent()
            && expectedLoss.isPresent()
            && !reasons.contains(FacilityDeltaV1.ReasonV1.INCOME_BASIS_CHANGED);
    OptionalLong total =
        complete
            ? OptionalLong.of(
                Math.addExact(
                    Math.addExact(remainingLossDelta.getAsLong(), permanentDelta.getAsLong()),
                    restartDelta.getAsLong()))
            : OptionalLong.empty();
    boolean duplicateStable =
        complete
            && elapsedDays == 0L
            && durationDelta.orElse(1L) == 0L
            && permanentDelta.orElse(1L) == 0L
            && restartDelta.orElse(1L) == 0L
            && total.orElse(1L) == 0L;
    return new FacilityDeltaV1(
        previous.facilityId(),
        FacilityDeltaV1.KindV1.MATCHED,
        expectedRemaining,
        durationDelta,
        expectedLoss,
        remainingLossDelta,
        permanentDelta,
        restartDelta,
        total,
        reasons.contains(FacilityDeltaV1.ReasonV1.INCOME_BASIS_CHANGED),
        duplicateStable,
        reasons);
  }

  private static FacilityDeltaV1.ReasonV1 mapReason(ReasonV1 reason) {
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
        throw new AssertionError(reason);
    }
  }

  private static IndustryDisruptionProjectionV1 projection(List<FacilityValuationV1> facilities) {
    List<FacilityValuationV1> sorted = new ArrayList<FacilityValuationV1>(facilities);
    sorted.sort((left, right) -> left.facilityId().compareTo(right.facilityId()));
    int complete = 0;
    boolean currentKnown = true;
    boolean scenariosKnown = true;
    boolean permanentKnown = true;
    boolean restartKnown = true;
    for (FacilityValuationV1 value : sorted) {
      complete += value.complete() ? 1 : 0;
      currentKnown &= value.currentRemainingLostIncomeMinorUnits().isPresent();
      scenariosKnown &=
          value.oneDayIncomeLossMinorUnits().isPresent()
              && value.sixtyDayIncomeLossMinorUnits().isPresent()
              && value.oneHundredTwentyDayIncomeLossMinorUnits().isPresent();
      permanentKnown &= value.permanentDamageMinorUnits().isPresent();
      restartKnown &= value.restartCostMinorUnits().isPresent();
    }
    OptionalLong current = sum(sorted, FacilityMetric.CURRENT);
    OptionalLong permanent = sum(sorted, FacilityMetric.PERMANENT);
    OptionalLong restart = sum(sorted, FacilityMetric.RESTART);
    OptionalLong total =
        sum(sorted, FacilityMetric.CURRENT, FacilityMetric.PERMANENT, FacilityMetric.RESTART);
    return new IndustryDisruptionProjectionV1(
        POLICY,
        sorted,
        current,
        sum(sorted, FacilityMetric.ONE_DAY),
        sum(sorted, FacilityMetric.SIXTY_DAY),
        sum(sorted, FacilityMetric.ONE_TWENTY_DAY),
        permanent,
        restart,
        total,
        complete,
        currentKnown,
        scenariosKnown,
        permanentKnown,
        restartKnown,
        complete == sorted.size());
  }

  private static IndustryDisruptionRevaluationV1 revaluation(
      long elapsedDays, List<FacilityDeltaV1> deltas) {
    List<FacilityDeltaV1> sorted = new ArrayList<FacilityDeltaV1>(deltas);
    sorted.sort((left, right) -> left.facilityId().compareTo(right.facilityId()));
    int matched = 0;
    int added = 0;
    int removed = 0;
    int complete = 0;
    boolean duplicates = true;
    for (FacilityDeltaV1 value : sorted) {
      if (value.kind() == FacilityDeltaV1.KindV1.MATCHED) {
        matched++;
      } else if (value.kind() == FacilityDeltaV1.KindV1.ADDED) {
        added++;
      } else {
        removed++;
      }
      complete += value.complete() ? 1 : 0;
      duplicates &= value.duplicateStable();
    }
    OptionalLong expected = sumDeltas(sorted, DeltaMetric.EXPECTED);
    OptionalLong remaining = sumDeltas(sorted, DeltaMetric.REMAINING);
    OptionalLong permanent = sumDeltas(sorted, DeltaMetric.PERMANENT);
    OptionalLong restart = sumDeltas(sorted, DeltaMetric.RESTART);
    OptionalLong total = sumDeltas(sorted, DeltaMetric.TOTAL);
    boolean fullyComplete = removed == 0 && complete == sorted.size();
    return new IndustryDisruptionRevaluationV1(
        elapsedDays,
        sorted,
        matched,
        added,
        removed,
        complete,
        expected,
        remaining,
        permanent,
        restart,
        total,
        fullyComplete,
        fullyComplete && duplicates);
  }

  private enum FacilityMetric {
    CURRENT,
    ONE_DAY,
    SIXTY_DAY,
    ONE_TWENTY_DAY,
    PERMANENT,
    RESTART
  }

  private enum DeltaMetric {
    EXPECTED,
    REMAINING,
    PERMANENT,
    RESTART,
    TOTAL
  }

  private static OptionalLong sum(List<FacilityValuationV1> values, FacilityMetric... metrics) {
    boolean any = false;
    long total = 0L;
    for (FacilityMetric metric : metrics) {
      for (FacilityValuationV1 value : values) {
        OptionalLong selected;
        switch (metric) {
          case CURRENT:
            selected = value.currentRemainingLostIncomeMinorUnits();
            break;
          case ONE_DAY:
            selected = value.oneDayIncomeLossMinorUnits();
            break;
          case SIXTY_DAY:
            selected = value.sixtyDayIncomeLossMinorUnits();
            break;
          case ONE_TWENTY_DAY:
            selected = value.oneHundredTwentyDayIncomeLossMinorUnits();
            break;
          case PERMANENT:
            selected = value.permanentDamageMinorUnits();
            break;
          case RESTART:
            selected = value.restartCostMinorUnits();
            break;
          default:
            throw new AssertionError(metric);
        }
        if (selected.isPresent()) {
          total = Math.addExact(total, selected.getAsLong());
          any = true;
        }
      }
    }
    return any ? OptionalLong.of(total) : OptionalLong.empty();
  }

  private static OptionalLong sumDeltas(List<FacilityDeltaV1> values, DeltaMetric metric) {
    boolean any = false;
    long total = 0L;
    for (FacilityDeltaV1 value : values) {
      OptionalLong selected;
      switch (metric) {
        case EXPECTED:
          selected = value.expectedRemainingLossMinorUnits();
          break;
        case REMAINING:
          selected = value.remainingLossDeltaMinorUnits();
          break;
        case PERMANENT:
          selected = value.permanentDamageDeltaMinorUnits();
          break;
        case RESTART:
          selected = value.restartCostDeltaMinorUnits();
          break;
        case TOTAL:
          selected = value.totalDeltaMinorUnits();
          break;
        default:
          throw new AssertionError(metric);
      }
      if (selected.isPresent()) {
        total = Math.addExact(total, selected.getAsLong());
        any = true;
      }
    }
    return any ? OptionalLong.of(total) : OptionalLong.empty();
  }

  private static OptionalLong effectiveRemaining(IndustryDisruptionFacilityEvidenceV1 facility) {
    if (facility.remainingDisruptedDaysMilli().isPresent()) {
      if (!facility.disrupted() && facility.remainingDisruptedDaysMilli().getAsLong() > 0L) {
        return OptionalLong.empty();
      }
      return facility.remainingDisruptedDaysMilli();
    }
    if (!facility.disrupted() && facility.functional()) {
      return OptionalLong.of(0L);
    }
    return OptionalLong.empty();
  }

  private static OptionalLong loss(OptionalLong income, OptionalLong duration) {
    if (!income.isPresent() || !duration.isPresent()) {
      return OptionalLong.empty();
    }
    long product = Math.multiplyExact(income.getAsLong(), duration.getAsLong());
    return OptionalLong.of(Math.addExact(product, 15_000L) / 30_000L);
  }

  private static long loss(OptionalLong income, long duration) {
    if (!income.isPresent()) {
      throw new IllegalArgumentException("income is unavailable");
    }
    return Math.addExact(Math.multiplyExact(income.getAsLong(), duration), 15_000L) / 30_000L;
  }
}
