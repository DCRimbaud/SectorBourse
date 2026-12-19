/*
 * 职责：测试真实经济聚合、资格、确定性和定点安全性。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.equity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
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
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionReasonV1;
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityCanonicalHash;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.modules.valuation.IndustryDisruptionValuationServiceV1;

/** 测试真实经济聚合、资格、确定性和定点安全性。 */
class EconomyCompanyProjectionServiceTest {
  private final EconomyCompanyProjectionService service = new EconomyCompanyProjectionService();

  @Test
  void aggregatesFinancialEvidenceWithoutTurningMissingValuesIntoObservations() {
    EconomyCompanyProjectionBatchV1 batch =
        project(
            classified(
                "Hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-a",
                "heavy-industry",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(100L),
                OptionalLong.of(20L),
                OptionalLong.of(0L)),
            classified(
                "Hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-b",
                "orbital-works",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(250L),
                OptionalLong.empty(),
                OptionalLong.of(500L)),
            classified(
                "Hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-c",
                "station-structure",
                EconomyIndustryKindV1.STRUCTURE,
                OptionalLong.of(999L),
                OptionalLong.of(999L),
                OptionalLong.of(999L)),
            unclassified("Hegemony", "market-d", "unknown-workshop"));

    assertEquals(1, batch.companyCount());
    assertEquals(2, batch.exclusionCount());
    EconomyCompanyProjectionV1 company = batch.companies().get(0);
    assertEquals(2, company.income().sourceCount());
    assertEquals(2, company.income().presentSourceCount());
    assertTrue(company.income().complete());
    assertEquals(350L, company.income().knownSumMinorUnits());
    assertEquals(OptionalLong.of(350L), company.income().completeSumMinorUnits());
    assertEquals(2, company.upkeep().sourceCount());
    assertEquals(1, company.upkeep().presentSourceCount());
    assertFalse(company.upkeep().complete());
    assertEquals(20L, company.upkeep().knownSumMinorUnits());
    assertEquals(OptionalLong.empty(), company.upkeep().completeSumMinorUnits());
    assertTrue(company.disruption().complete());
    assertEquals(OptionalLong.of(500L), company.disruption().completeSumMinorUnits());
    assertEquals(2, company.disruption().presentSourceCount());
    assertEquals(500L, company.disruption().knownSumMinorUnits());
    assertEquals(Arrays.asList("market-a", "market-b"), company.marketIds());
    assertTrue(hasReason(batch, EconomyCompanyExclusionReasonV1.NON_OPERATING_INDUSTRY_KIND));
    assertTrue(hasReason(batch, EconomyCompanyExclusionReasonV1.UNCLASSIFIED));
  }

  @Test
  void disruptionProjectionForCompanyUsesOnlyItsMatchingClassificationHashes() {
    EconomySectorClassificationV1 first =
        classifiedWithEvidence(
            "hegemony",
            "manufacturing",
            EconomySectorRoleV1.MANUFACTURING,
            "market-a",
            "heavy-industry",
            EconomyIndustryKindV1.INDUSTRY,
            new EconomyIndustryOperationalEvidenceV1(false, true, true, false, false),
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L));
    EconomySectorClassificationV1 other =
        classified(
            "hegemony",
            "logistics",
            EconomySectorRoleV1.LOGISTICS,
            "market-b",
            "spaceport",
            EconomyIndustryKindV1.INDUSTRY,
            OptionalLong.of(90_000L),
            OptionalLong.of(20_000L),
            OptionalLong.of(120_000L));
    EconomySectorClassificationBatchV1 classifications =
        new EconomySectorClassificationBatchV1(Arrays.asList(first, other));
    EconomyCompanyProjectionBatchV1 companies = service.project(classifications, 12L);
    EconomyCompanyProjectionV1 heavyCompany = null;
    for (EconomyCompanyProjectionV1 company : companies.companies()) {
      if (company.sourceClassificationHashes().contains(first.classificationHash())) {
        heavyCompany = company;
        break;
      }
    }
    assertTrue(heavyCompany != null);
    final EconomyCompanyProjectionV1 selectedCompany = heavyCompany;
    IndustryDisruptionProjectionV1 exposure =
        new IndustryDisruptionValuationServiceV1()
            .projectForCompany(selectedCompany, classifications);

    assertEquals(1, exposure.facilityCount());
    assertTrue(exposure.facility("market-a:heavy-industry").isPresent());
    assertEquals(OptionalLong.of(1_000L), exposure.knownOneDayIncomeLossMinorUnits());
    assertEquals(OptionalLong.of(60_000L), exposure.knownSixtyDayIncomeLossMinorUnits());
    assertEquals(
        OptionalLong.of(120_000L), exposure.knownOneHundredTwentyDayIncomeLossMinorUnits());
    assertEquals(OptionalLong.of(60_000L), exposure.knownCurrentRemainingLossMinorUnits());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new IndustryDisruptionValuationServiceV1()
                .projectForCompany(
                    selectedCompany,
                    new EconomySectorClassificationBatchV1(Collections.singletonList(other))));
  }

  @Test
  void missingMetricCoverageRemainsExplicitlyIncomplete() {
    EconomyCompanyProjectionBatchV1 batch =
        project(
            classified(
                "persean",
                "logistics",
                EconomySectorRoleV1.LOGISTICS,
                "market-a",
                "spaceport",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.empty(),
                OptionalLong.empty(),
                OptionalLong.empty()));

    EconomyCompanyProjectionV1 company = batch.companies().get(0);
    assertEquals(0L, company.income().knownSumMinorUnits());
    assertEquals(0, company.income().presentSourceCount());
    assertFalse(company.income().complete());
    assertEquals(OptionalLong.empty(), company.income().completeSumMinorUnits());
    assertEquals(OptionalLong.empty(), company.upkeep().completeSumMinorUnits());
    assertEquals(OptionalLong.empty(), company.disruption().completeSumMinorUnits());
  }

  @Test
  void unsupportedRolesAndNonOperatingKindsAreExplicitlyExcluded() {
    EconomyCompanyProjectionBatchV1 batch =
        project(
            classified(
                "hegemony",
                "defense",
                EconomySectorRoleV1.DEFENSE,
                "market-a",
                "patrol-hq",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classified(
                "hegemony",
                "government",
                EconomySectorRoleV1.GOVERNANCE,
                "market-b",
                "government-center",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classified(
                "hegemony",
                "social",
                EconomySectorRoleV1.SOCIAL,
                "market-c",
                "welfare-center",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classified(
                "hegemony",
                "capital-project",
                EconomySectorRoleV1.CAPITAL_PROJECT,
                "market-d",
                "orbital-construction",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classified(
                "hegemony",
                "refining",
                EconomySectorRoleV1.PROCESSING,
                "market-e",
                "refinery-structure",
                EconomyIndustryKindV1.STRUCTURE,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classificationConflict("hegemony", "market-f", "ambiguous-industry"));

    assertEquals(0, batch.companyCount());
    assertEquals(6, batch.exclusionCount());
    assertEquals(4, countReason(batch, EconomyCompanyExclusionReasonV1.ROLE_NOT_ADMISSIBLE));
    assertEquals(
        1, countReason(batch, EconomyCompanyExclusionReasonV1.NON_OPERATING_INDUSTRY_KIND));
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.CLASSIFICATION_CONFLICT));
  }

  @Test
  void playerOwnedOperatingIndustriesAreListedByDefault() {
    EconomyCompanyProjectionBatchV1 batch =
        project(
            classifiedWithEvidence(
                "hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "player-market",
                "player-industry",
                EconomyIndustryKindV1.INDUSTRY,
                new EconomyIndustryOperationalEvidenceV1(true, true, false, false, false),
                OptionalLong.of(100L),
                OptionalLong.of(20L),
                OptionalLong.of(0L)),
            classifiedWithEvidence(
                "hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-b",
                "stopped-industry",
                EconomyIndustryKindV1.INDUSTRY,
                new EconomyIndustryOperationalEvidenceV1(false, false, false, false, false),
                OptionalLong.of(100L),
                OptionalLong.of(20L),
                OptionalLong.of(0L)),
            classifiedWithEvidence(
                "hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-c",
                "building-industry",
                EconomyIndustryKindV1.INDUSTRY,
                new EconomyIndustryOperationalEvidenceV1(false, true, false, true, false),
                OptionalLong.of(100L),
                OptionalLong.of(20L),
                OptionalLong.of(0L)),
            classifiedWithEvidence(
                "hegemony",
                "manufacturing",
                EconomySectorRoleV1.MANUFACTURING,
                "market-d",
                "upgrading-industry",
                EconomyIndustryKindV1.INDUSTRY,
                new EconomyIndustryOperationalEvidenceV1(false, true, false, false, true),
                OptionalLong.of(100L),
                OptionalLong.of(20L),
                OptionalLong.of(0L)));

    assertEquals(1, batch.companyCount());
    assertEquals("player-market", batch.companies().get(0).marketIds().get(0));
    assertEquals(0, countReason(batch, EconomyCompanyExclusionReasonV1.PLAYER_OWNED));
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.NON_FUNCTIONAL));
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.UNDER_CONSTRUCTION));
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.UPGRADING));
  }

  @Test
  void playerOwnedSourcesCanStillBeExcludedByAnExplicitPolicy() {
    EconomyCompanyProjectionPolicyV1 policy =
        new EconomyCompanyProjectionPolicyV1(
            "test-no-player-owned",
            EconomyCompanyProjectionPolicyV1.defaultPolicy().eligibleRoles(),
            EconomyCompanyProjectionPolicyV1.defaultPolicy().eligibleKinds(),
            false,
            false,
            false,
            false,
            EquityCanonicalHash.projectionPolicy(
                "test-no-player-owned",
                EconomyCompanyProjectionPolicyV1.defaultPolicy().eligibleRoles(),
                EconomyCompanyProjectionPolicyV1.defaultPolicy().eligibleKinds(),
                false,
                false,
                false,
                false));
    EconomyCompanyProjectionBatchV1 batch =
        service.project(
            new EconomySectorClassificationBatchV1(
                Collections.singletonList(
                    classifiedWithEvidence(
                        "hegemony",
                        "manufacturing",
                        EconomySectorRoleV1.MANUFACTURING,
                        "player-market",
                        "player-industry",
                        EconomyIndustryKindV1.INDUSTRY,
                        new EconomyIndustryOperationalEvidenceV1(true, true, false, false, false),
                        OptionalLong.of(100L),
                        OptionalLong.of(20L),
                        OptionalLong.of(0L)))),
            policy,
            12L);

    assertEquals(0, batch.companyCount());
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.PLAYER_OWNED));
  }

  @Test
  void inconsistentRolesForOneSectorNeverBecomeACompany() {
    EconomyCompanyProjectionBatchV1 batch =
        project(
            classified(
                "hegemony",
                "mixed",
                EconomySectorRoleV1.MANUFACTURING,
                "market-a",
                "factory",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)),
            classified(
                "hegemony",
                "mixed",
                EconomySectorRoleV1.DEFENSE,
                "market-b",
                "fortress",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(20L),
                OptionalLong.of(7L),
                OptionalLong.of(0L)));

    assertEquals(0, batch.companyCount());
    assertEquals(2, countReason(batch, EconomyCompanyExclusionReasonV1.INCONSISTENT_SECTOR_ROLE));
  }

  @Test
  void inputOrderDoesNotChangeTheProjectionBatch() {
    EconomySectorClassificationV1 first =
        classified(
            "tritachyon",
            "services",
            EconomySectorRoleV1.SERVICES,
            "market-b",
            "commerce",
            EconomyIndustryKindV1.INDUSTRY,
            OptionalLong.of(40L),
            OptionalLong.of(10L),
            OptionalLong.of(0L));
    EconomySectorClassificationV1 second =
        classified(
            "tritachyon",
            "services",
            EconomySectorRoleV1.SERVICES,
            "market-a",
            "brokerage",
            EconomyIndustryKindV1.INDUSTRY,
            OptionalLong.of(60L),
            OptionalLong.of(15L),
            OptionalLong.of(25L));

    EconomyCompanyProjectionBatchV1 forward = project(first, second);
    EconomyCompanyProjectionBatchV1 reverse = project(second, first);

    assertEquals(forward.projectionBatchHash(), reverse.projectionBatchHash());
    assertEquals(
        forward.companies().get(0).projectionHash(), reverse.companies().get(0).projectionHash());
  }

  @Test
  void catalogProjectionCollapsesSameCategoryAndKeepsHighestIncomeCandidate() {
    CompanyCatalogEntryV1 entry = catalogEntry("vanilla", "hegemony", "industry");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    EconomyCompanyProjectionService catalogService = new EconomyCompanyProjectionService(catalog);
    EconomyCompanyProjectionBatchV1 batch =
        catalogService.project(
            new EconomySectorClassificationBatchV1(
                Arrays.asList(
                    classified(
                        "hegemony",
                        "heavy_industry",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-a",
                        "heavy-industry",
                        EconomyIndustryKindV1.INDUSTRY,
                        OptionalLong.of(360_000L),
                        OptionalLong.of(120_000L),
                        OptionalLong.of(0L)),
                    classified(
                        "hegemony",
                        "defense",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-b",
                        "patrol-hq",
                        EconomyIndustryKindV1.INDUSTRY,
                        OptionalLong.of(480_000L),
                        OptionalLong.of(160_000L),
                        OptionalLong.of(0L)))),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            12L);

    assertEquals(1, batch.companyCount());
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.DUPLICATE_CATALOG_COMPANY));
    EconomyCompanyProjectionV1 company = batch.companies().get(0);
    assertEquals(
        CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY, company.company().aggregationKind());
    assertEquals(entry.companyId(), company.company().companyId());
    assertEquals("defense", company.company().normalizedSector());
    assertEquals(480_000L, company.income().knownSumMinorUnits());
    assertEquals(company.company(), company.instrument().company());
    assertEquals(
        EquityInstrumentIdentityV1.forCompanyId(entry.companyId()),
        company.instrument().instrumentSpec().instrumentId());
  }

  @Test
  void catalogProjectionExplicitlyExcludesMissingDirectoryEntry() {
    CompanyCatalogV1 catalog =
        CompanyCatalogV1.of(Collections.singletonList(catalogEntry("vanilla", "persean", "civil")));
    EconomyCompanyProjectionService catalogService = new EconomyCompanyProjectionService(catalog);
    EconomyCompanyProjectionBatchV1 batch =
        catalogService.project(
            new EconomySectorClassificationBatchV1(
                Collections.singletonList(
                    classified(
                        "hegemony",
                        "manufacturing",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-a",
                        "heavy-industry",
                        EconomyIndustryKindV1.INDUSTRY,
                        OptionalLong.of(100L),
                        OptionalLong.of(20L),
                        OptionalLong.of(0L)))),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            12L);

    assertEquals(0, batch.companyCount());
    assertEquals(1, countReason(batch, EconomyCompanyExclusionReasonV1.CATALOG_ENTRY_MISSING));
  }

  @Test
  void cardinalityChangesDoNotChangeStableFactionSectorIdentity() {
    EconomyCompanyProjectionBatchV1 upper =
        project(
            classified(
                "Hegemony",
                "heavy_industry",
                EconomySectorRoleV1.MANUFACTURING,
                "market-a",
                "factory",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(10L),
                OptionalLong.of(5L),
                OptionalLong.of(0L)));
    EconomyCompanyProjectionBatchV1 lower =
        project(
            classified(
                "hegemony",
                "heavy_industry",
                EconomySectorRoleV1.MANUFACTURING,
                "market-b",
                "different-source",
                EconomyIndustryKindV1.INDUSTRY,
                OptionalLong.of(20L),
                OptionalLong.of(7L),
                OptionalLong.of(0L)));

    String upperCompany = upper.companies().get(0).company().companyId();
    String lowerCompany = lower.companies().get(0).company().companyId();
    assertEquals(upperCompany, lowerCompany);
    assertEquals(
        upper.companies().get(0).instrument().instrumentSpec().instrumentId(),
        lower.companies().get(0).instrument().instrumentSpec().instrumentId());
  }

  @Test
  void fixedPointOverflowIsRejectedInsteadOfSaturating() {
    assertThrows(
        ArithmeticException.class,
        () ->
            project(
                classified(
                    "hegemony",
                    "manufacturing",
                    EconomySectorRoleV1.MANUFACTURING,
                    "market-a",
                    "factory-a",
                    EconomyIndustryKindV1.INDUSTRY,
                    OptionalLong.of(Long.MAX_VALUE),
                    OptionalLong.of(0L),
                    OptionalLong.of(0L)),
                classified(
                    "hegemony",
                    "manufacturing",
                    EconomySectorRoleV1.MANUFACTURING,
                    "market-b",
                    "factory-b",
                    EconomyIndustryKindV1.INDUSTRY,
                    OptionalLong.of(1L),
                    OptionalLong.of(0L),
                    OptionalLong.of(0L))));
  }

  @Test
  void hundredCompanyFixtureIsDeterministicAndFullyAccounted() {
    List<EconomySectorClassificationV1> results = new ArrayList<EconomySectorClassificationV1>();
    for (int index = 0; index < 100; index++) {
      String sector = "sector-" + index;
      results.add(
          classified(
              "faction-" + index,
              sector,
              EconomySectorRoleV1.MANUFACTURING,
              "market-" + index + "-a",
              "industry-" + index + "-a",
              EconomyIndustryKindV1.INDUSTRY,
              OptionalLong.of(index),
              OptionalLong.of(1L),
              OptionalLong.of(0L)));
      results.add(
          classified(
              "faction-" + index,
              sector,
              EconomySectorRoleV1.MANUFACTURING,
              "market-" + index + "-b",
              "industry-" + index + "-b",
              EconomyIndustryKindV1.INDUSTRY,
              OptionalLong.of(index + 1000L),
              OptionalLong.of(2L),
              OptionalLong.of(0L)));
    }

    EconomyCompanyProjectionBatchV1 batch =
        service.project(new EconomySectorClassificationBatchV1(results), 30L);

    assertEquals(100, batch.companyCount());
    assertEquals(0, batch.exclusionCount());
    assertEquals(200, batch.inputClassificationCount());
    for (EconomyCompanyProjectionV1 company : batch.companies()) {
      assertEquals(2, company.income().sourceCount());
      assertTrue(company.income().complete());
    }
    assertEquals(
        batch.projectionBatchHash(),
        service
            .project(new EconomySectorClassificationBatchV1(reverse(results)), 30L)
            .projectionBatchHash());
  }

  private EconomyCompanyProjectionBatchV1 project(
      EconomySectorClassificationV1... classifications) {
    return service.project(
        new EconomySectorClassificationBatchV1(Arrays.asList(classifications)), 12L);
  }

  private static EconomySectorClassificationV1 classified(
      String faction,
      String sector,
      EconomySectorRoleV1 role,
      String market,
      String industry,
      EconomyIndustryKindV1 kind,
      OptionalLong income,
      OptionalLong upkeep,
      OptionalLong disruption) {
    return classifiedWithEvidence(
        faction,
        sector,
        role,
        market,
        industry,
        kind,
        EconomyIndustryOperationalEvidenceV1.npcOperating(),
        income,
        upkeep,
        disruption);
  }

  private static EconomySectorClassificationV1 classifiedWithEvidence(
      String faction,
      String sector,
      EconomySectorRoleV1 role,
      String market,
      String industry,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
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
            kind,
            operationalEvidence,
            income,
            upkeep,
            disruption,
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.classified(
        observation,
        new EconomySectorDefinitionV1(sector, role),
        "rule-" + sector,
        Collections.singletonList("rule-" + sector),
        EconomyAggregationKeyV1.forFactionSector(faction, sector));
  }

  private static EconomySectorClassificationV1 unclassified(
      String faction, String market, String industry) {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            market,
            faction,
            industry,
            Optional.of(industry),
            OptionalLong.empty(),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.unclassified(
        observation, EconomyAggregationKeyV1.forUnclassifiedIndustry(faction, industry));
  }

  private static EconomySectorClassificationV1 classificationConflict(
      String faction, String market, String industry) {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            market,
            faction,
            industry,
            Optional.of(industry),
            OptionalLong.empty(),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.conflict(
        observation,
        Arrays.asList("rule-a", "rule-b"),
        EconomyAggregationKeyV1.forUnclassifiedIndustry(faction, industry));
  }

  private static boolean hasReason(
      EconomyCompanyProjectionBatchV1 batch, EconomyCompanyExclusionReasonV1 reason) {
    return countReason(batch, reason) > 0;
  }

  private static int countReason(
      EconomyCompanyProjectionBatchV1 batch, EconomyCompanyExclusionReasonV1 reason) {
    int count = 0;
    for (EconomyCompanyExclusionV1 exclusion : batch.exclusions()) {
      if (exclusion.reason() == reason) {
        count++;
      }
    }
    return count;
  }

  private static List<EconomySectorClassificationV1> reverse(
      List<EconomySectorClassificationV1> values) {
    List<EconomySectorClassificationV1> copied =
        new ArrayList<EconomySectorClassificationV1>(values);
    Collections.reverse(copied);
    return copied;
  }

  private static CompanyCatalogEntryV1 catalogEntry(
      String sourceMod, String faction, String category) {
    String profile = "company." + faction + "." + category + "_group";
    return new CompanyCatalogEntryV1(
        CompanyPortableIdV1.derive(sourceMod, faction, category, profile),
        profile,
        sourceMod,
        faction,
        category,
        "测试公司",
        "Test Company",
        "TST",
        "MANUAL",
        "PUBLIC");
  }
}
