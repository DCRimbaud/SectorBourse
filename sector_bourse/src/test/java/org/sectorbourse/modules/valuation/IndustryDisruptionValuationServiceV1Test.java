/*
 * 职责：验证期限化停产现金流暴露、普通日流逝、提前恢复、延长、永久损伤和重启成本差分。
 * 边界：纯定点域测试，不读取游戏、市场价格或正式存档。
 */
package org.sectorbourse.modules.valuation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1.FacilityValuationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionRevaluationV1.FacilityDeltaV1;

class IndustryDisruptionValuationServiceV1Test {
  private static final String FACILITY = "market-a:industry-a";
  private final IndustryDisruptionValuationServiceV1 service =
      new IndustryDisruptionValuationServiceV1();

  @Test
  void pricesOneSixtyAndOneHundredTwentyDayInterruptionsFromObservedIncome() {
    IndustryDisruptionProjectionV1 projection =
        service.project(Collections.singletonList(evidence(30_000L, 60_000L, 0L, 0L, false, true)));

    assertEquals(IndustryDisruptionValuationServiceV1.POLICY_VERSION, projection.policyVersion());
    assertTrue(projection.fullyComplete());
    assertEquals(OptionalLong.of(1_000L), projection.knownOneDayIncomeLossMinorUnits());
    assertEquals(OptionalLong.of(60_000L), projection.knownSixtyDayIncomeLossMinorUnits());
    assertEquals(
        OptionalLong.of(120_000L), projection.knownOneHundredTwentyDayIncomeLossMinorUnits());
    assertEquals(OptionalLong.of(60_000L), projection.knownCurrentRemainingLossMinorUnits());
    assertEquals(OptionalLong.of(60_000L), projection.knownTotalExposureMinorUnits());
  }

  @Test
  void realObservationMappingKeepsMissingDamageAndRestartCostUnavailable() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "faction-a",
            "industry-a",
            Optional.of("Industry A"),
            OptionalLong.of(1L),
            EconomyIndustryKindV1.INDUSTRY,
            new EconomyIndustryOperationalEvidenceV1(false, false, true, false, false),
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());

    IndustryDisruptionProjectionV1 projection =
        service.projectFromObservations(Collections.singletonList(observation));

    FacilityValuationV1 facility = projection.facility(FACILITY).get();
    assertEquals(OptionalLong.of(60_000L), facility.currentRemainingLostIncomeMinorUnits());
    assertFalse(facility.permanentDamageMinorUnits().isPresent());
    assertFalse(facility.restartCostMinorUnits().isPresent());
    assertFalse(facility.complete());
    assertTrue(facility.reasons().contains(FacilityValuationV1.ReasonV1.PERMANENT_DAMAGE_MISSING));
    assertTrue(facility.reasons().contains(FacilityValuationV1.ReasonV1.RESTART_COST_MISSING));
    assertFalse(projection.fullyComplete());
    assertEquals(0, projection.completeFacilityCount());
  }

  @Test
  void realObservationMappingCarriesExplicitStructuredCostsIntoCompleteProjection() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "faction-a",
            "industry-a",
            Optional.of("Industry A"),
            OptionalLong.of(1L),
            EconomyIndustryKindV1.INDUSTRY,
            new EconomyIndustryOperationalEvidenceV1(false, false, true, false, false),
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList(),
            OptionalLong.of(200L),
            OptionalLong.of(300L));

    IndustryDisruptionProjectionV1 projection =
        service.projectFromObservations(Collections.singletonList(observation));

    assertTrue(projection.fullyComplete());
    FacilityValuationV1 facility = projection.facility(FACILITY).get();
    assertEquals(OptionalLong.of(200L), facility.permanentDamageMinorUnits());
    assertEquals(OptionalLong.of(300L), facility.restartCostMinorUnits());
    assertEquals(OptionalLong.of(60_500L), projection.knownTotalExposureMinorUnits());
  }

  @Test
  void ordinaryPassageOfTimeAndDuplicateObservationDoNotRepriceTwice() {
    IndustryDisruptionProjectionV1 first =
        service.project(Collections.singletonList(evidence(30_000L, 60_000L, 0L, 0L, false, true)));
    IndustryDisruptionProjectionV1 nextDay =
        service.project(Collections.singletonList(evidence(30_000L, 59_000L, 0L, 0L, false, true)));

    IndustryDisruptionRevaluationV1 passage = service.revalue(first, nextDay, 1L);
    FacilityDeltaV1 passageFacility = passage.facility(FACILITY).get();
    assertEquals(OptionalLong.of(59_000L), passageFacility.expectedRemainingDisruptedDaysMilli());
    assertEquals(OptionalLong.of(0L), passageFacility.remainingDisruptedDaysDeltaMilli());
    assertEquals(OptionalLong.of(0L), passageFacility.remainingLossDeltaMinorUnits());
    assertEquals(OptionalLong.of(0L), passageFacility.totalDeltaMinorUnits());
    assertFalse(passage.duplicateStable());

    IndustryDisruptionRevaluationV1 duplicate = service.revalue(nextDay, nextDay, 0L);
    assertTrue(duplicate.fullyComplete());
    assertTrue(duplicate.duplicateStable());
    assertEquals(OptionalLong.of(0L), duplicate.knownTotalDeltaMinorUnits());
  }

  @Test
  void earlyRecoveryAndExtensionOnlyCountDifferenceFromExpectedRemaining() {
    IndustryDisruptionProjectionV1 first =
        service.project(
            Collections.singletonList(evidence(30_000L, 60_000L, 100L, 200L, false, true)));
    IndustryDisruptionProjectionV1 recovered =
        service.project(
            Collections.singletonList(evidence(30_000L, 50_000L, 100L, 200L, false, true)));
    IndustryDisruptionProjectionV1 extended =
        service.project(
            Collections.singletonList(evidence(30_000L, 70_000L, 100L, 200L, false, true)));

    FacilityDeltaV1 recovery = service.revalue(first, recovered, 1L).facility(FACILITY).get();
    assertEquals(OptionalLong.of(-9_000L), recovery.remainingDisruptedDaysDeltaMilli());
    assertEquals(OptionalLong.of(-9_000L), recovery.remainingLossDeltaMinorUnits());
    assertEquals(OptionalLong.of(-9_000L), recovery.totalDeltaMinorUnits());

    FacilityDeltaV1 extension = service.revalue(first, extended, 1L).facility(FACILITY).get();
    assertEquals(OptionalLong.of(11_000L), extension.remainingDisruptedDaysDeltaMilli());
    assertEquals(OptionalLong.of(11_000L), extension.remainingLossDeltaMinorUnits());
    assertEquals(OptionalLong.of(11_000L), extension.totalDeltaMinorUnits());
  }

  @Test
  void permanentDamageAndRestartCostOnlyCountObservedDeltas() {
    IndustryDisruptionProjectionV1 before =
        service.project(
            Collections.singletonList(evidence(30_000L, 60_000L, 100L, 200L, false, true)));
    IndustryDisruptionProjectionV1 after =
        service.project(
            Collections.singletonList(evidence(30_000L, 60_000L, 150L, 500L, false, true)));

    IndustryDisruptionRevaluationV1 delta = service.revalue(before, after, 0L);
    FacilityDeltaV1 facility = delta.facility(FACILITY).get();

    assertEquals(OptionalLong.of(0L), facility.remainingLossDeltaMinorUnits());
    assertEquals(OptionalLong.of(50L), facility.permanentDamageDeltaMinorUnits());
    assertEquals(OptionalLong.of(300L), facility.restartCostDeltaMinorUnits());
    assertEquals(OptionalLong.of(350L), facility.totalDeltaMinorUnits());
    assertEquals(OptionalLong.of(350L), delta.knownTotalDeltaMinorUnits());
    assertTrue(delta.fullyComplete());
  }

  @Test
  void incomeBasisChangeIsNotMixedIntoDisruptionRepricing() {
    IndustryDisruptionProjectionV1 before =
        service.project(Collections.singletonList(evidence(30_000L, 60_000L, 0L, 0L, false, true)));
    IndustryDisruptionProjectionV1 changedIncome =
        service.project(Collections.singletonList(evidence(60_000L, 60_000L, 0L, 0L, false, true)));

    IndustryDisruptionRevaluationV1 delta = service.revalue(before, changedIncome, 0L);
    FacilityDeltaV1 facility = delta.facility(FACILITY).get();

    assertTrue(facility.incomeBasisChanged());
    assertTrue(facility.reasons().contains(FacilityDeltaV1.ReasonV1.INCOME_BASIS_CHANGED));
    assertFalse(facility.totalDeltaMinorUnits().isPresent());
    assertFalse(facility.complete());
    assertFalse(delta.fullyComplete());
  }

  @Test
  void missingEvidenceAndConflictingDurationStayUnavailable() {
    IndustryDisruptionProjectionV1 missing =
        service.project(
            Collections.singletonList(
                IndustryDisruptionFacilityEvidenceV1.of(
                    FACILITY,
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    false,
                    true)));
    FacilityValuationV1 missingFacility = missing.facility(FACILITY).get();
    assertTrue(missingFacility.reasons().contains(FacilityValuationV1.ReasonV1.INCOME_MISSING));
    assertTrue(missingFacility.reasons().contains(FacilityValuationV1.ReasonV1.DURATION_MISSING));
    assertFalse(missing.knownOneDayIncomeLossMinorUnits().isPresent());
    assertFalse(missing.knownCurrentRemainingLossMinorUnits().isPresent());

    IndustryDisruptionProjectionV1 inconsistent =
        service.project(Collections.singletonList(evidence(30_000L, 5_000L, 0L, 0L, true, false)));
    FacilityValuationV1 inconsistentFacility = inconsistent.facility(FACILITY).get();
    assertTrue(
        inconsistentFacility
            .reasons()
            .contains(FacilityValuationV1.ReasonV1.DURATION_INCONSISTENT));
    assertFalse(inconsistentFacility.currentRemainingLostIncomeMinorUnits().isPresent());
  }

  @Test
  void removedFacilityFailsClosedWhileAddedFacilityUsesCurrentExposure() {
    IndustryDisruptionProjectionV1 empty =
        service.project(Collections.<IndustryDisruptionFacilityEvidenceV1>emptyList());
    IndustryDisruptionProjectionV1 one =
        service.project(
            Collections.singletonList(evidence(30_000L, 60_000L, 100L, 200L, false, true)));

    IndustryDisruptionRevaluationV1 removed = service.revalue(one, empty, 1L);
    FacilityDeltaV1 removedFacility = removed.facility(FACILITY).get();
    assertEquals(FacilityDeltaV1.KindV1.REMOVED, removedFacility.kind());
    assertTrue(removedFacility.reasons().contains(FacilityDeltaV1.ReasonV1.REMOVED_FACILITY));
    assertFalse(removedFacility.complete());
    assertFalse(removed.knownTotalDeltaMinorUnits().isPresent());
    assertFalse(removed.fullyComplete());
    assertEquals(1, removed.removedFacilityCount());

    IndustryDisruptionRevaluationV1 added = service.revalue(empty, one, 0L);
    FacilityDeltaV1 addedFacility = added.facility(FACILITY).get();
    assertEquals(FacilityDeltaV1.KindV1.ADDED, addedFacility.kind());
    assertEquals(OptionalLong.of(60_300L), addedFacility.totalDeltaMinorUnits());
    assertEquals(1, added.addedFacilityCount());
    assertTrue(added.fullyComplete());
  }

  @Test
  void proportionalLossUsesHalfUpFixedPointAndRejectsInvalidInput() {
    assertEquals(0L, IndustryDisruptionValuationServiceV1.lostIncomeMinorUnits(1L, 14_999L));
    assertEquals(1L, IndustryDisruptionValuationServiceV1.lostIncomeMinorUnits(1L, 15_000L));
    assertThrows(
        IllegalArgumentException.class,
        () -> IndustryDisruptionValuationServiceV1.lostIncomeMinorUnits(-1L, 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> IndustryDisruptionValuationServiceV1.lostIncomeMinorUnits(1L, -1L));
    assertThrows(
        ArithmeticException.class,
        () ->
            IndustryDisruptionValuationServiceV1.lostIncomeMinorUnits(
                Long.MAX_VALUE, Long.MAX_VALUE));
  }

  @Test
  void mixedFacilityCoverageKeepsKnownTotalsAndCountsIncompleteEvidence() {
    IndustryDisruptionFacilityEvidenceV1 complete = evidence(30_000L, 60_000L, 0L, 0L, false, true);
    IndustryDisruptionFacilityEvidenceV1 missingIncome =
        IndustryDisruptionFacilityEvidenceV1.of(
            "market-b:industry-b",
            OptionalLong.empty(),
            OptionalLong.of(60_000L),
            OptionalLong.of(0L),
            OptionalLong.of(0L),
            false,
            true);
    IndustryDisruptionProjectionV1 projection =
        service.project(Arrays.asList(complete, missingIncome));

    assertEquals(2, projection.facilityCount());
    assertEquals(1, projection.completeFacilityCount());
    assertEquals(OptionalLong.of(60_000L), projection.knownCurrentRemainingLossMinorUnits());
    assertFalse(projection.fullyComplete());
  }

  private static IndustryDisruptionFacilityEvidenceV1 evidence(
      long income,
      long remainingMilli,
      long permanentDamage,
      long restartCost,
      boolean functional,
      boolean disrupted) {
    return IndustryDisruptionFacilityEvidenceV1.of(
        FACILITY,
        OptionalLong.of(income),
        OptionalLong.of(remainingMilli),
        OptionalLong.of(permanentDamage),
        OptionalLong.of(restartCost),
        functional,
        disrupted);
  }
}
