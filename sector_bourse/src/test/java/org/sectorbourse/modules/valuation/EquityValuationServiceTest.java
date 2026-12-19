/*
 * 职责：基本面估值、证据退化和报价准备情况的确定性测试。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.valuation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.valuation.EquityValuationBatchV1;
import org.sectorbourse.contracts.valuation.EquityValuationCandidateV1;
import org.sectorbourse.contracts.valuation.EquityValuationInputV1;
import org.sectorbourse.contracts.valuation.EquityValuationPolicyV1;
import org.sectorbourse.contracts.valuation.RelativeValuationInputV1;
import org.sectorbourse.contracts.valuation.ValuationCandidateStatusV1;
import org.sectorbourse.contracts.valuation.ValuationComponentV1;
import org.sectorbourse.contracts.valuation.ValuationMethodKindV1;
import org.sectorbourse.contracts.valuation.ValuationQualityV1;
import org.sectorbourse.contracts.valuation.ValuationReasonCodeV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

/** 基本面估值、证据退化和报价准备情况的确定性测试。 */
class EquityValuationServiceTest {
  private static final EconomyCompanyProjectionService PROJECTIONS =
      new EconomyCompanyProjectionService();

  private final EquityValuationService service = new EquityValuationService();

  @Test
  void profitableCompanyCombinesCashFlowRevenueBookAndRelativePe() {
    EconomyCompanyProjectionV1 projection =
        projection("hegemony", "manufacturing", 1_000_000L, 200_000L);
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.of(10_000_000L),
                OptionalLong.of(2_000_000L),
                Optional.of(relative(20_000_000L, 16_000_000L))));

    assertEquals(ValuationCandidateStatusV1.QUOTE_CANDIDATE, candidate.status());
    assertEquals(ValuationQualityV1.HIGH, candidate.quality());
    assertTrue(candidate.quoteEligible());
    assertTrue(candidate.markPrice().isPresent());
    assertTrue(candidate.fairValueRange().isPresent());
    assertTrue(candidate.fairValueRange().get().contains(candidate.markPrice().get()));
    assertEquals(3, candidate.components().size());
    assertTrue(component(candidate, ValuationMethodKindV1.OPERATING_CASH_FLOW).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.REVENUE).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.BOOK_VALUE).isPresent());
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.OPERATING_CASH_FLOW_AVAILABLE));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.REVENUE_AVAILABLE));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.BOOK_VALUE_AVAILABLE));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.RELATIVE_SECTOR_APPLIED));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.RELATIVE_INDEX_APPLIED));
  }

  @Test
  void negativeOperatingCashFlowFallsBackToRevenueAndAssets() {
    EconomyCompanyProjectionV1 projection =
        projection("hegemony", "loss-making", 100_000L, 250_000L);
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.of(5_000_000L),
                OptionalLong.of(1_000_000L),
                Optional.<RelativeValuationInputV1>empty()));

    assertFalse(component(candidate, ValuationMethodKindV1.OPERATING_CASH_FLOW).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.REVENUE).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.BOOK_VALUE).isPresent());
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.OPERATING_CASH_FLOW_NON_POSITIVE));
    assertTrue(candidate.markPrice().isPresent());
    assertNotEquals(ValuationCandidateStatusV1.INSUFFICIENT_DATA, candidate.status());
  }

  @Test
  void partialFinancialCoverageUsesCoverageAdjustedEstimateAndLowersConfidence() {
    EconomyCompanyProjectionV1 projection =
        projectionWithSeries(
            "tritachyon",
            "services",
            new OptionalLong[] {OptionalLong.of(900_000L), OptionalLong.empty()},
            new OptionalLong[] {OptionalLong.of(100_000L), OptionalLong.empty()},
            new OptionalLong[] {OptionalLong.of(0L), OptionalLong.of(0L)});
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.empty(),
                OptionalLong.empty(),
                Optional.<RelativeValuationInputV1>empty()));

    assertTrue(component(candidate, ValuationMethodKindV1.OPERATING_CASH_FLOW).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.REVENUE).isPresent());
    assertFalse(component(candidate, ValuationMethodKindV1.BOOK_VALUE).isPresent());
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.INCOME_COVERAGE_PARTIAL));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.UPKEEP_COVERAGE_PARTIAL));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.REVENUE_AVAILABLE));
    assertEquals(ValuationCandidateStatusV1.QUOTE_CANDIDATE, candidate.status());
    assertEquals(ValuationQualityV1.MEDIUM, candidate.quality());
    assertTrue(candidate.markPrice().isPresent());
  }

  @Test
  void zeroOrNegativeNetAssetsAreExcludedWithoutHidingOtherMethods() {
    EconomyCompanyProjectionV1 projection = projection("persean", "logistics", 400_000L, 100_000L);
    EquityValuationCandidateV1 zero =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.of(1_000_000L),
                OptionalLong.of(1_000_000L),
                Optional.<RelativeValuationInputV1>empty()));
    EquityValuationCandidateV1 negative =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.of(1_000_000L),
                OptionalLong.of(2_000_000L),
                Optional.<RelativeValuationInputV1>empty()));

    assertFalse(component(zero, ValuationMethodKindV1.BOOK_VALUE).isPresent());
    assertFalse(component(negative, ValuationMethodKindV1.BOOK_VALUE).isPresent());
    assertTrue(hasReason(zero, ValuationReasonCodeV1.BOOK_VALUE_NON_POSITIVE));
    assertTrue(hasReason(negative, ValuationReasonCodeV1.BOOK_VALUE_NON_POSITIVE));
    assertTrue(component(zero, ValuationMethodKindV1.OPERATING_CASH_FLOW).isPresent());
    assertTrue(component(negative, ValuationMethodKindV1.REVENUE).isPresent());
  }

  @Test
  void extremeRelativePeIsClampedToPolicyRange() {
    EconomyCompanyProjectionV1 projection = projection("hegemony", "clamped", 1_000_000L, 200_000L);
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.empty(),
                OptionalLong.empty(),
                Optional.of(relative(100_000_000L, 100_000_000L))));

    ValuationComponentV1 cashFlow =
        component(candidate, ValuationMethodKindV1.OPERATING_CASH_FLOW).get();
    assertEquals(40_000_000L, cashFlow.appliedMultiple().ppm());
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.RELATIVE_MULTIPLE_CLAMPED));
  }

  @Test
  void fixedPointOverflowDropsOnlyTheAffectedMethod() {
    EconomyCompanyProjectionV1 projection =
        projection(
            "hegemony",
            "overflow",
            OptionalLong.of(Long.MAX_VALUE),
            OptionalLong.of(Long.MIN_VALUE));
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                Long.MAX_VALUE,
                OptionalLong.empty(),
                OptionalLong.empty(),
                Optional.<RelativeValuationInputV1>empty()));

    assertTrue(hasReason(candidate, ValuationReasonCodeV1.FIXED_POINT_OVERFLOW));
    assertFalse(component(candidate, ValuationMethodKindV1.OPERATING_CASH_FLOW).isPresent());
    assertTrue(component(candidate, ValuationMethodKindV1.REVENUE).isPresent());
    assertTrue(candidate.markPrice().isPresent());
  }

  @Test
  void lifecycleBlockRetainsMarkButPreventsQuoteEligibility() {
    EconomyCompanyProjectionV1 projection = projection("hegemony", "blocked", 1_000_000L, 200_000L);
    CompanyLifecycleStateV1 lifecycle =
        lifecycle(
            projection,
            false,
            ObservationQuality.VALID,
            HistoryMaturity.COLD_START,
            Collections.singleton(CompanyLifecycleBlockerV1.INSUFFICIENT_COMPLETE_WINDOW));
    EquityValuationCandidateV1 candidate =
        service.evaluate(
            input(
                projection,
                lifecycle,
                1_000L,
                OptionalLong.of(10_000_000L),
                OptionalLong.of(2_000_000L),
                Optional.<RelativeValuationInputV1>empty()));

    assertEquals(ValuationCandidateStatusV1.MARK_ONLY, candidate.status());
    assertFalse(candidate.quoteEligible());
    assertTrue(candidate.markPrice().isPresent());
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.LIFECYCLE_NOT_LISTED));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.LIFECYCLE_HISTORY_NOT_MATURE));
    assertTrue(hasReason(candidate, ValuationReasonCodeV1.LIFECYCLE_BLOCKERS_PRESENT));
  }

  @Test
  void inputOrderDoesNotChangeBatchHash() {
    EquityValuationInputV1 first =
        input(
            projection("hegemony", "alpha", 1_000_000L, 200_000L),
            1_000L,
            OptionalLong.of(10_000_000L),
            OptionalLong.of(2_000_000L),
            Optional.<RelativeValuationInputV1>empty());
    EquityValuationInputV1 second =
        input(
            projection("tritachyon", "beta", 500_000L, 100_000L),
            2_000L,
            OptionalLong.of(8_000_000L),
            OptionalLong.of(3_000_000L),
            Optional.<RelativeValuationInputV1>empty());

    EquityValuationBatchV1 forward = service.evaluateBatch(java.util.Arrays.asList(first, second));
    EquityValuationBatchV1 reverse = service.evaluateBatch(java.util.Arrays.asList(second, first));

    assertEquals(forward.batchHash(), reverse.batchHash());
    assertEquals(2, forward.size());
    assertEquals(
        forward.candidates().get(0).candidateHash(), reverse.candidates().get(0).candidateHash());
  }

  @Test
  void hundredCompanyBatchIsDeterministic() {
    List<EquityValuationInputV1> inputs = new ArrayList<EquityValuationInputV1>();
    for (int index = 0; index < 100; index++) {
      EconomyCompanyProjectionV1 projection =
          projection("faction-" + index, "sector-" + index, 200_000L + index, 50_000L + index);
      inputs.add(
          input(
              projection,
              1_000L + index,
              OptionalLong.of(2_000_000L + index),
              OptionalLong.of(500_000L),
              Optional.<RelativeValuationInputV1>empty()));
    }
    List<EquityValuationInputV1> reversed = new ArrayList<EquityValuationInputV1>(inputs);
    Collections.reverse(reversed);

    EquityValuationBatchV1 first = service.evaluateBatch(inputs);
    EquityValuationBatchV1 second = service.evaluateBatch(reversed);

    assertEquals(100, first.size());
    assertEquals(first.batchHash(), second.batchHash());
    for (EquityValuationCandidateV1 candidate : first.candidates()) {
      assertTrue(candidate.markPrice().isPresent());
    }
  }

  @Test
  void shareCountAndPolicyChangesInvalidateHashes() {
    EconomyCompanyProjectionV1 projection =
        projection("hegemony", "hash-sensitive", 1_000_000L, 200_000L);
    EquityValuationCandidateV1 first =
        service.evaluate(
            input(
                projection,
                1_000L,
                OptionalLong.of(10_000_000L),
                OptionalLong.of(2_000_000L),
                Optional.<RelativeValuationInputV1>empty()));
    EquityValuationCandidateV1 second =
        service.evaluate(
            input(
                projection,
                2_000L,
                OptionalLong.of(10_000_000L),
                OptionalLong.of(2_000_000L),
                Optional.<RelativeValuationInputV1>empty()));
    EquityValuationPolicyV1 defaultPolicy = EquityValuationPolicyV1.defaultPolicy();
    EquityValuationPolicyV1 alternatePolicy =
        new EquityValuationPolicyV1(
            "equity-fundamental-v1-alt",
            Optional.of(
                new EquityValuationPolicyV1.EarningsPolicy(
                    RatePpm.ofPpm(20_000_000L),
                    RatePpm.ofPpm(8_000_000L),
                    RatePpm.ofPpm(40_000_000L),
                    RatePpm.ofUnitInterval(200_000L),
                    RatePpm.ofUnitInterval(600_000L),
                    12)),
            defaultPolicy.revenue(),
            defaultPolicy.bookValue(),
            defaultPolicy.relative(),
            defaultPolicy.lifecycle(),
            defaultPolicy.confidence());
    EquityValuationCandidateV1 changedPolicy =
        new EquityValuationService(alternatePolicy)
            .evaluate(
                input(
                    projection,
                    1_000L,
                    OptionalLong.of(10_000_000L),
                    OptionalLong.of(2_000_000L),
                    Optional.<RelativeValuationInputV1>empty()));

    assertNotEquals(first.inputHash(), second.inputHash());
    assertNotEquals(first.candidateHash(), second.candidateHash());
    assertNotEquals(first.markPrice(), second.markPrice());
    assertNotEquals(first.policyHash(), changedPolicy.policyHash());
    assertNotEquals(first.candidateHash(), changedPolicy.candidateHash());
  }

  private static EquityValuationInputV1 input(
      EconomyCompanyProjectionV1 projection,
      long shares,
      OptionalLong assets,
      OptionalLong liabilities,
      Optional<RelativeValuationInputV1> relative) {
    return input(
        projection,
        lifecycle(
            projection,
            true,
            ObservationQuality.VALID,
            HistoryMaturity.MATURE,
            Collections.<CompanyLifecycleBlockerV1>emptySet()),
        shares,
        assets,
        liabilities,
        relative);
  }

  private static EquityValuationInputV1 input(
      EconomyCompanyProjectionV1 projection,
      CompanyLifecycleStateV1 lifecycle,
      long shares,
      OptionalLong assets,
      OptionalLong liabilities,
      Optional<RelativeValuationInputV1> relative) {
    return new EquityValuationInputV1(projection, lifecycle, shares, assets, liabilities, relative);
  }

  private static RelativeValuationInputV1 relative(long sectorPe, long indexPe) {
    return new RelativeValuationInputV1(
        Optional.of(RatePpm.ofPpm(sectorPe)), 10, Optional.of(RatePpm.ofPpm(indexPe)), 20);
  }

  private static EconomyCompanyProjectionV1 projection(
      String faction, String sector, long income, long upkeep) {
    return projection(faction, sector, OptionalLong.of(income), OptionalLong.of(upkeep));
  }

  private static EconomyCompanyProjectionV1 projection(
      String faction, String sector, OptionalLong income, OptionalLong upkeep) {
    return projectionWithSeries(
        faction,
        sector,
        new OptionalLong[] {income},
        new OptionalLong[] {upkeep},
        new OptionalLong[] {OptionalLong.of(0L)});
  }

  private static EconomyCompanyProjectionV1 projectionWithSeries(
      String faction,
      String sector,
      OptionalLong[] incomes,
      OptionalLong[] upkeeps,
      OptionalLong[] disruptions) {
    List<EconomySectorClassificationV1> classifications =
        new ArrayList<EconomySectorClassificationV1>();
    for (int index = 0; index < incomes.length; index++) {
      classifications.add(
          classified(
              faction,
              sector,
              "market-" + index,
              "industry-" + index,
              incomes[index],
              upkeeps[index],
              disruptions[index]));
    }
    return PROJECTIONS
        .project(new EconomySectorClassificationBatchV1(classifications), 12L)
        .companies()
        .get(0);
  }

  private static EconomySectorClassificationV1 classified(
      String faction,
      String sector,
      String market,
      String industry,
      OptionalLong income,
      OptionalLong upkeep,
      OptionalLong disruption) {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            market,
            faction,
            industry,
            Optional.of(industry),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            income,
            upkeep,
            disruption,
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.classified(
        observation,
        new EconomySectorDefinitionV1(sector, EconomySectorRoleV1.MANUFACTURING),
        "rule-" + sector,
        Collections.singletonList("rule-" + sector),
        EconomyAggregationKeyV1.forFactionSector(faction, sector));
  }

  private static CompanyLifecycleStateV1 lifecycle(
      EconomyCompanyProjectionV1 projection,
      boolean listed,
      ObservationQuality quality,
      HistoryMaturity maturity,
      Set<CompanyLifecycleBlockerV1> blockers) {
    String marketId = projection.marketIds().get(0);
    CompanyMarketObservationV1 market =
        new CompanyMarketObservationV1(
            marketId,
            "instance-" + marketId,
            repeat('a'),
            Optional.of(projection.company().factionId()),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            projection.company().normalizedSector(),
            true,
            RatePpm.ofUnitInterval(1_000_000L),
            1_000L,
            5_000L,
            true,
            true,
            1L,
            false);
    return new CompanyLifecycleStateV1(
        projection.company(),
        MarketExistence.PRESENT,
        quality,
        maturity,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        listed,
        7L,
        10,
        10,
        0,
        0,
        3,
        0,
        12L,
        Optional.of(repeat('d')),
        repeat('b'),
        repeat('c'),
        RatePpm.ofUnitInterval(1_000_000L),
        1_000L,
        5_000L,
        Collections.singletonList(marketId),
        Collections.singletonList(market),
        Collections.<String>emptySet(),
        new HashSet<CompanyLifecycleBlockerV1>(blockers),
        repeat('e'));
  }

  private static Optional<ValuationComponentV1> component(
      EquityValuationCandidateV1 candidate, ValuationMethodKindV1 kind) {
    for (ValuationComponentV1 component : candidate.components()) {
      if (component.kind() == kind) {
        return Optional.of(component);
      }
    }
    return Optional.empty();
  }

  private static boolean hasReason(
      EquityValuationCandidateV1 candidate, ValuationReasonCodeV1 reason) {
    return candidate.reasonCodes().contains(reason);
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
