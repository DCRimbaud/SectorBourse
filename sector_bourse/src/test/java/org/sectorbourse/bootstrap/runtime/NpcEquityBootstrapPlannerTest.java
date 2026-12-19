/*
 * 测试职责：验证 NPC 股票选择、排序、估值证据和 fallback 定价。
 * 边界：fallback 必须显式标记非基本面，不得伪造公允价值或重复工具。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.market.InstrumentKind;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;
import org.sectorbourse.modules.valuation.IndustryDisruptionValuationServiceV1;

/** NPC 股票选择与 fallback 定价的确定性 bootstrap 测试。 */
class NpcEquityBootstrapPlannerTest {
  private static final Price FALLBACK = Price.ofRaw(10_000L);

  @Test
  void plansFundamentallyPricedStockFromClassifiedCompany() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Collections.singletonList(
                        classified(
                            "hegemony",
                            "manufacturing",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-a",
                            "heavy-industry",
                            OptionalLong.of(3_600_000_000L),
                            OptionalLong.of(1_200_000_000L),
                            OptionalLong.of(0L)))),
                12L);

    NpcEquityBootstrapPlanV1 plan =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    assertTrue(plan.hasSelection());
    NpcEquityBootstrapPlanV1.SelectionV1 selection = plan.primary();
    assertEquals(InstrumentKind.STOCK, selection.instrument().instrumentSpec().kind());
    assertTrue(selection.instrumentId().startsWith("eq."));
    assertTrue(selection.fundamentalPriceAvailable());
    assertTrue(selection.referencePrice().raw() > 0L);
    assertTrue(selection.referencePrice().raw() >= 6_300_000L);
    assertTrue(selection.referencePrice().raw() <= 20_000_000L);
    assertEquals(plan.planHash(), planAgain(projections).planHash());
  }

  @Test
  void missingFinancialEvidenceUsesTheExplicitFallbackPrice() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Collections.singletonList(
                        classified(
                            "persean",
                            "logistics",
                            EconomySectorRoleV1.LOGISTICS,
                            "market-a",
                            "spaceport",
                            OptionalLong.empty(),
                            OptionalLong.empty(),
                            OptionalLong.empty()))),
                12L);

    NpcEquityBootstrapPlanV1.SelectionV1 selection =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS)
            .primary();

    assertFalse(selection.fundamentalPriceAvailable());
    assertEquals(FALLBACK, selection.referencePrice());
  }

  @Test
  void primarySelectionPrefersACompanyWithFundamentalPrice() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Arrays.asList(
                        classified(
                            "persean",
                            "logistics",
                            EconomySectorRoleV1.LOGISTICS,
                            "market-a",
                            "spaceport",
                            OptionalLong.empty(),
                            OptionalLong.empty(),
                            OptionalLong.empty()),
                        classified(
                            "hegemony",
                            "manufacturing",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-b",
                            "heavy-industry",
                            OptionalLong.of(4_800_000_000L),
                            OptionalLong.of(1_600_000_000L),
                            OptionalLong.of(0L)))),
                12L);

    NpcEquityBootstrapPlanV1 plan =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    assertEquals(2, plan.selections().size());
    assertTrue(plan.primary().fundamentalPriceAvailable());
    assertTrue(plan.selections().get(0).fundamentalPriceAvailable());
  }

  @Test
  void catalogPlannerKeepsOneSelectionForCompaniesSharingOnePortableIdentity() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Arrays.asList(
                        classified(
                            "hegemony",
                            "heavy_industry",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-a",
                            "heavy-industry",
                            OptionalLong.of(3_600_000_000L),
                            OptionalLong.of(1_200_000_000L),
                            OptionalLong.of(0L)),
                        classified(
                            "hegemony",
                            "defense",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-b",
                            "patrol-hq",
                            OptionalLong.of(4_800_000_000L),
                            OptionalLong.of(1_600_000_000L),
                            OptionalLong.of(0L)),
                        classified(
                            "pirates",
                            "mining",
                            EconomySectorRoleV1.PRODUCTIVE,
                            "market-c",
                            "pirate-mine",
                            OptionalLong.of(2_400_000_000L),
                            OptionalLong.of(800_000_000L),
                            OptionalLong.of(0L)))),
                12L);
    String profile = "company.hegemony.industry_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "hegemony", "industry", profile),
            profile,
            "vanilla",
            "hegemony",
            "industry",
            "测试工业集团",
            "Test Industry Group",
            "HEG",
            "MANUAL",
            "PUBLIC");
    NpcEquityBootstrapPlanner catalogPlanner =
        new NpcEquityBootstrapPlanner(
            TestEquityValuationPortV1.INSTANCE,
            TestEconomyCompanyProjectionPortV1.INSTANCE,
            new TestNpcEquityBootstrapValuationPortV1(),
            CompanyCatalogV1.of(Collections.singletonList(entry)),
            TestMarketLiquidityPolicyPortV1.INSTANCE,
            TestEconomyCompanyObservationFactoryPortV1.INSTANCE);

    assertEquals(
        3,
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS)
            .selections()
            .size());
    NpcEquityBootstrapPlanV1 catalogPlan =
        catalogPlanner.plan(
            projections,
            12L,
            FALLBACK,
            NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);
    assertEquals(1, catalogPlan.selections().size());
    assertEquals("defense", catalogPlan.primary().instrument().company().normalizedSector());
  }

  @Test
  void catalogPlannerConsumesCatalogBackedProjectionWithoutChangingItsIdentity() {
    String profile = "company.hegemony.industry_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "hegemony", "industry", profile),
            profile,
            "vanilla",
            "hegemony",
            "industry",
            "测试工业集团",
            "Test Industry Group",
            "HEG",
            "MANUAL",
            "PUBLIC");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService(catalog)
            .project(
                new EconomySectorClassificationBatchV1(
                    Collections.singletonList(
                        classified(
                            "hegemony",
                            "heavy_industry",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-a",
                            "heavy-industry",
                            OptionalLong.of(3_600_000_000L),
                            OptionalLong.of(1_200_000_000L),
                            OptionalLong.of(0L)))),
                12L);

    NpcEquityBootstrapPlanV1 plan =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                TestEconomyCompanyProjectionPortV1.INSTANCE,
                100L,
                new TestNpcEquityBootstrapValuationPortV1(),
                catalog,
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    assertEquals(1, plan.selections().size());
    assertEquals(entry.companyId(), plan.primary().companyId());
    assertEquals(
        CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY,
        plan.primary().instrument().company().aggregationKind());
  }

  @Test
  void differentCompanyFundamentalsProduceDifferentModeledMarketCaps() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Arrays.asList(
                        classified(
                            "modded_dominion",
                            "heavy-manufacturing",
                            EconomySectorRoleV1.MANUFACTURING,
                            "market-a",
                            "heavy-industry",
                            OptionalLong.of(3_600_000_000L),
                            OptionalLong.of(1_200_000_000L),
                            OptionalLong.of(0L)),
                        classified(
                            "modded_frontier",
                            "deep-space-logistics",
                            EconomySectorRoleV1.LOGISTICS,
                            "market-b",
                            "spaceport",
                            OptionalLong.of(36_000_000_000L),
                            OptionalLong.of(12_000_000_000L),
                            OptionalLong.of(0L)))),
                12L);
    NpcEquityBootstrapPlanV1 plan =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    long manufacturingCap =
        modeledMarketCapCredits(selectionForSector(plan, "heavy-manufacturing"));
    long logisticsCap = modeledMarketCapCredits(selectionForSector(plan, "deep-space-logistics"));

    assertTrue(manufacturingCap >= 6_300_000_000L);
    assertTrue(logisticsCap <= 20_000_000_000L);
    assertTrue(manufacturingCap < logisticsCap);
    assertTrue(
        selectionForSector(plan, "heavy-manufacturing").referencePrice().raw()
            < selectionForSector(plan, "deep-space-logistics").referencePrice().raw());
    assertTrue(
        selectionForSector(plan, "deep-space-logistics").liquidityPolicy().totalSpreadRate().ppm()
            < selectionForSector(plan, "heavy-manufacturing")
                .liquidityPolicy()
                .totalSpreadRate()
                .ppm());
  }

  @Test
  void noEligibleCompanyProducesAnEmptyPlan() {
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(
                    Collections.singletonList(
                        classified(
                            "hegemony",
                            "defense",
                            EconomySectorRoleV1.DEFENSE,
                            "market-a",
                            "patrol-hq",
                            OptionalLong.of(10L),
                            OptionalLong.of(5L),
                            OptionalLong.of(0L)))),
                12L);

    NpcEquityBootstrapPlanV1 plan =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                new TestNpcEquityBootstrapValuationPortV1(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .plan(
                projections,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    assertFalse(plan.hasSelection());
    assertTrue(plan.selections().isEmpty());
  }

  @Test
  void fallbackPlanIsExplicitlyNonFundamental() {
    CompanyIdentityV1 company =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "heavy-industry",
            Optional.of("market-a"),
            0L,
            "sxb.company.equity.fallback");

    NpcEquityBootstrapPlanV1.SelectionV1 selection =
        new NpcEquityBootstrapPlanner(
                TestEquityValuationPortV1.INSTANCE,
                TestEconomyCompanyProjectionPortV1.INSTANCE,
                1L,
                new TestNpcEquityBootstrapValuationPortV1(),
                CompanyCatalogV1.empty(),
                TestMarketLiquidityPolicyPortV1.INSTANCE,
                TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
            .fallback(
                company,
                12L,
                FALLBACK,
                NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS,
                sha('a'))
            .primary();

    assertFalse(selection.fundamentalPriceAvailable());
    assertEquals(FALLBACK, selection.referencePrice());
    assertEquals("market-a", company.independentMarketId().get());
  }

  @Test
  void completeStructuredDisruptionExposureRepricesReferencePriceAndEvidence() {
    EconomySectorClassificationBatchV1 classificationBatch =
        new EconomySectorClassificationBatchV1(
            Collections.singletonList(
                classifiedWithCosts(
                    "hegemony",
                    "manufacturing",
                    EconomySectorRoleV1.MANUFACTURING,
                    "market-a",
                    "heavy-industry",
                    OptionalLong.of(3_600_000_000L),
                    OptionalLong.of(1_200_000_000L),
                    OptionalLong.of(60_000L),
                    true,
                    OptionalLong.of(1_000_000_000_000L),
                    OptionalLong.of(500_000_000_000L))));
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService().project(classificationBatch, 12L);
    Map<String, IndustryDisruptionProjectionV1> disruptions =
        new IndustryDisruptionValuationServiceV1()
            .projectForCompanies(projections, classificationBatch);
    NpcEquityBootstrapPlanner planner =
        new NpcEquityBootstrapPlanner(
            TestEquityValuationPortV1.INSTANCE,
            new TestNpcEquityBootstrapValuationPortV1(),
            TestMarketLiquidityPolicyPortV1.INSTANCE,
            TestEconomyCompanyObservationFactoryPortV1.INSTANCE);
    NpcEquityBootstrapPlanV1 before =
        planner.plan(
            projections,
            12L,
            FALLBACK,
            NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);
    NpcEquityBootstrapPlanV1 repriced =
        planner.plan(
            projections,
            disruptions,
            12L,
            FALLBACK,
            NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);

    assertEquals(1, disruptions.size());
    NpcEquityBootstrapPlanV1.SelectionV1 baseSelection = before.primary();
    NpcEquityBootstrapPlanV1.SelectionV1 repricedSelection = repriced.primary();
    assertTrue(repricedSelection.fundamentalPriceAvailable());
    assertTrue(repricedSelection.referencePrice().raw() < baseSelection.referencePrice().raw());
    assertNotEquals(
        baseSelection.valuationEvidenceHash(), repricedSelection.valuationEvidenceHash());
    assertTrue(disruptions.containsKey(baseSelection.instrumentId()));
  }

  private static NpcEquityBootstrapPlanV1 planAgain(EconomyCompanyProjectionBatchV1 projections) {
    return new NpcEquityBootstrapPlanner(
            TestEquityValuationPortV1.INSTANCE,
            new TestNpcEquityBootstrapValuationPortV1(),
            TestMarketLiquidityPolicyPortV1.INSTANCE,
            TestEconomyCompanyObservationFactoryPortV1.INSTANCE)
        .plan(
            projections,
            12L,
            FALLBACK,
            NpcEquityBootstrapPlanner.BOOTSTRAP_SHARES_OUTSTANDING_UNITS);
  }

  private static NpcEquityBootstrapPlanV1.SelectionV1 selectionForSector(
      NpcEquityBootstrapPlanV1 plan, String sector) {
    for (NpcEquityBootstrapPlanV1.SelectionV1 selection : plan.selections()) {
      if (sector.equals(selection.instrument().company().normalizedSector())) {
        return selection;
      }
    }
    throw new AssertionError("missing sector " + sector);
  }

  private static long modeledMarketCapCredits(NpcEquityBootstrapPlanV1.SelectionV1 selection) {
    return BigInteger.valueOf(selection.referencePrice().raw())
        .multiply(BigInteger.valueOf(selection.sharesOutstandingUnits()))
        .divide(BigInteger.valueOf(Price.SCALE))
        .longValueExact();
  }

  private static EconomySectorClassificationV1 classified(
      String faction,
      String sector,
      EconomySectorRoleV1 role,
      String market,
      String industry,
      OptionalLong income,
      OptionalLong upkeep,
      OptionalLong disruption) {
    return classifiedWithCosts(
        faction,
        sector,
        role,
        market,
        industry,
        income,
        upkeep,
        disruption,
        false,
        OptionalLong.empty(),
        OptionalLong.empty());
  }

  private static EconomySectorClassificationV1 classifiedWithCosts(
      String faction,
      String sector,
      EconomySectorRoleV1 role,
      String market,
      String industry,
      OptionalLong income,
      OptionalLong upkeep,
      OptionalLong disruption,
      boolean disrupted,
      OptionalLong permanentDamage,
      OptionalLong restartCost) {
    EconomyIndustryOperationalEvidenceV1 operationalEvidence =
        disrupted
            ? new EconomyIndustryOperationalEvidenceV1(false, true, true, false, false)
            : EconomyIndustryOperationalEvidenceV1.npcOperating();
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            market,
            faction,
            industry,
            Optional.of(industry),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            operationalEvidence,
            income,
            upkeep,
            disruption,
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList(),
            permanentDamage,
            restartCost);
    return EconomySectorClassificationV1.classified(
        observation,
        new EconomySectorDefinitionV1(sector, role),
        "rule-" + sector,
        Collections.singletonList("rule-" + sector),
        EconomyAggregationKeyV1.forFactionSector(faction, sector));
  }

  private static String sha(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }
}
