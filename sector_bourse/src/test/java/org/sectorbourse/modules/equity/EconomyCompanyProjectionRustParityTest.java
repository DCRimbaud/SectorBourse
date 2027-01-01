/*
 * 测试职责：校验经济公司投影冻结跨语言向量、顺序无关、目录策略和溢出拒绝。
 * 边界：使用测试源码集独立 oracle，不访问游戏、正式存档或生产 JAR。
 */
package org.sectorbourse.modules.equity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionReasonV1;
import org.sectorbourse.contracts.equity.EconomyCompanyExclusionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityCanonicalHash;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;

class EconomyCompanyProjectionRustParityTest {
  private static final String FIXTURE =
      "rust/fixtures/equity/economy-company-projection-v1.properties";

  @Test
  void aggregateMissingMetricOrderAndLinkMatchFrozenFixture() throws IOException {
    Properties fixture = fixture();
    EconomyCompanyProjectionService service = new EconomyCompanyProjectionService();
    List<EconomySectorClassificationV1> results =
        new ArrayList<EconomySectorClassificationV1>(
            Arrays.asList(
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
                unclassified("Hegemony", "market-d", "unknown-workshop")));
    EconomyCompanyProjectionBatchV1 batch =
        service.project(new EconomySectorClassificationBatchV1(results), 12L);

    assertEquals(fixture.getProperty("Aggregate.InputHash"), batch.inputClassificationHash());
    assertEquals(fixture.getProperty("Aggregate.BatchHash"), batch.projectionBatchHash());
    assertEquals(1, batch.companyCount());
    assertEquals(2, batch.exclusionCount());
    EconomyCompanyProjectionV1 company = batch.companies().get(0);
    assertEquals(fixture.getProperty("Aggregate.CompanyId"), company.company().companyId());
    assertEquals(
        fixture.getProperty("Aggregate.InstrumentId"),
        company.instrument().instrumentSpec().instrumentId());
    assertEquals(
        fixture.getProperty("Aggregate.Code"), company.instrument().instrumentSpec().code());
    assertEquals(
        fixture.getProperty("Aggregate.SpecHash"),
        company.instrument().instrumentSpec().instrumentSpecHash());
    assertEquals(fixture.getProperty("Aggregate.LinkHash"), company.instrument().linkHash());
    assertEquals(fixture.getProperty("Aggregate.IncomeHash"), company.income().aggregateHash());
    assertEquals(fixture.getProperty("Aggregate.UpkeepHash"), company.upkeep().aggregateHash());
    assertEquals(
        fixture.getProperty("Aggregate.DisruptionHash"), company.disruption().aggregateHash());
    assertEquals(fixture.getProperty("Aggregate.ProjectionHash"), company.projectionHash());
    assertEquals(
        Long.parseLong(fixture.getProperty("Aggregate.IncomeSum")),
        company.income().knownSumMinorUnits());
    assertEquals(
        Integer.parseInt(fixture.getProperty("Aggregate.IncomePresent")),
        company.income().presentSourceCount());
    assertEquals(
        Long.parseLong(fixture.getProperty("Aggregate.UpkeepSum")),
        company.upkeep().knownSumMinorUnits());
    assertEquals(
        Integer.parseInt(fixture.getProperty("Aggregate.UpkeepPresent")),
        company.upkeep().presentSourceCount());
    assertEquals(
        Long.parseLong(fixture.getProperty("Aggregate.DisruptionSum")),
        company.disruption().knownSumMinorUnits());
    assertEquals(
        Integer.parseInt(fixture.getProperty("Aggregate.DisruptionPresent")),
        company.disruption().presentSourceCount());
    assertEquals(
        fixture.getProperty("Aggregate.Exclusion0"), exclusionText(batch.exclusions().get(0)));
    assertEquals(
        fixture.getProperty("Aggregate.Exclusion1"), exclusionText(batch.exclusions().get(1)));
    assertEquals(
        EquityInstrumentIdentityV1.forCompanyId(company.company().companyId()),
        company.instrument().instrumentSpec().instrumentId());

    List<EconomySectorClassificationV1> reversed =
        new ArrayList<EconomySectorClassificationV1>(results);
    Collections.reverse(reversed);
    EconomyCompanyProjectionBatchV1 reverseBatch =
        service.project(new EconomySectorClassificationBatchV1(reversed), 12L);
    assertEquals(batch.projectionBatchHash(), reverseBatch.projectionBatchHash());
    assertEquals(company.projectionHash(), reverseBatch.companies().get(0).projectionHash());
  }

  @Test
  void eligibilityAndRoleConflictMatchFrozenFixture() throws IOException {
    Properties fixture = fixture();
    EconomyCompanyProjectionService service = new EconomyCompanyProjectionService();
    EconomyCompanyProjectionBatchV1 exclusions =
        service.project(
            new EconomySectorClassificationBatchV1(
                Arrays.asList(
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
                        "refining",
                        EconomySectorRoleV1.PROCESSING,
                        "market-b",
                        "refinery-structure",
                        EconomyIndustryKindV1.STRUCTURE,
                        OptionalLong.of(10L),
                        OptionalLong.of(5L),
                        OptionalLong.of(0L)),
                    conflict("hegemony", "market-c", "ambiguous-industry"))),
            12L);
    assertEquals(fixture.getProperty("Exclusions.InputHash"), exclusions.inputClassificationHash());
    assertEquals(fixture.getProperty("Exclusions.BatchHash"), exclusions.projectionBatchHash());
    assertEquals(
        fixture.getProperty("Exclusions.Reason0"), exclusionText(exclusions.exclusions().get(0)));
    assertEquals(
        fixture.getProperty("Exclusions.Reason1"), exclusionText(exclusions.exclusions().get(1)));
    assertEquals(
        fixture.getProperty("Exclusions.Reason2"), exclusionText(exclusions.exclusions().get(2)));

    EconomyCompanyProjectionBatchV1 conflict =
        service.project(
            new EconomySectorClassificationBatchV1(
                Arrays.asList(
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
                        OptionalLong.of(0L)))),
            12L);
    assertEquals(fixture.getProperty("RoleConflict.InputHash"), conflict.inputClassificationHash());
    assertEquals(fixture.getProperty("RoleConflict.BatchHash"), conflict.projectionBatchHash());
    assertEquals(
        fixture.getProperty("RoleConflict.Exclusion0"),
        exclusionText(conflict.exclusions().get(0)));
    assertEquals(
        fixture.getProperty("RoleConflict.Exclusion1"),
        exclusionText(conflict.exclusions().get(1)));
  }

  @Test
  void playerOwnedPoliciesMatchFrozenFixture() throws IOException {
    Properties fixture = fixture();
    EconomyCompanyProjectionService service = new EconomyCompanyProjectionService();
    EconomyIndustryOperationalEvidenceV1 playerOwned =
        new EconomyIndustryOperationalEvidenceV1(true, true, false, false, false);
    EconomySectorClassificationV1 player =
        classified(
            "hegemony",
            "manufacturing",
            EconomySectorRoleV1.MANUFACTURING,
            "player-market",
            "player-industry",
            EconomyIndustryKindV1.INDUSTRY,
            playerOwned,
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            OptionalLong.of(0L));
    EconomyCompanyProjectionBatchV1 defaults =
        service.project(
            new EconomySectorClassificationBatchV1(
                Arrays.asList(
                    player,
                    classified(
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
                    classified(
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
                    classified(
                        "hegemony",
                        "manufacturing",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-d",
                        "upgrading-industry",
                        EconomyIndustryKindV1.INDUSTRY,
                        new EconomyIndustryOperationalEvidenceV1(false, true, false, false, true),
                        OptionalLong.of(100L),
                        OptionalLong.of(20L),
                        OptionalLong.of(0L)))),
            12L);
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.InputHash"), defaults.inputClassificationHash());
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.BatchHash"), defaults.projectionBatchHash());
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.ProjectionHash"),
        defaults.companies().get(0).projectionHash());
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.Exclusion0"),
        exclusionText(defaults.exclusions().get(0)));
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.Exclusion1"),
        exclusionText(defaults.exclusions().get(1)));
    assertEquals(
        fixture.getProperty("PlayerOwnedDefault.Exclusion2"),
        exclusionText(defaults.exclusions().get(2)));

    EconomyCompanyProjectionPolicyV1 deniedPolicy =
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
    EconomyCompanyProjectionBatchV1 denied =
        service.project(
            new EconomySectorClassificationBatchV1(Collections.singletonList(player)),
            deniedPolicy,
            12L);
    assertEquals(fixture.getProperty("PlayerOwnedDenied.PolicyHash"), denied.policy().policyHash());
    assertEquals(
        fixture.getProperty("PlayerOwnedDenied.InputHash"), denied.inputClassificationHash());
    assertEquals(fixture.getProperty("PlayerOwnedDenied.BatchHash"), denied.projectionBatchHash());
    assertEquals(
        fixture.getProperty("PlayerOwnedDenied.Exclusion0"),
        exclusionText(denied.exclusions().get(0)));
  }

  @Test
  void catalogPreferenceTieDuplicateAndMissingEntryMatchFrozenFixture() throws IOException {
    Properties fixture = fixture();
    CompanyCatalogEntryV1 entry = catalogEntry(fixture.getProperty("Catalog.CompanyId"));
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    EconomyCompanyProjectionService service = new EconomyCompanyProjectionService(catalog);
    EconomyCompanyProjectionBatchV1 preference =
        service.project(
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
            12L);
    assertEquals(fixture.getProperty("Catalog.InputHash"), preference.inputClassificationHash());
    assertEquals(fixture.getProperty("Catalog.BatchHash"), preference.projectionBatchHash());
    EconomyCompanyProjectionV1 company = preference.companies().get(0);
    assertEquals(
        CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY, company.company().aggregationKind());
    assertEquals(fixture.getProperty("Catalog.CompanyId"), company.company().companyId());
    assertEquals("defense", company.company().normalizedSector());
    assertEquals(
        fixture.getProperty("Catalog.InstrumentId"),
        company.instrument().instrumentSpec().instrumentId());
    assertEquals(fixture.getProperty("Catalog.Code"), company.instrument().instrumentSpec().code());
    assertEquals(
        fixture.getProperty("Catalog.SpecHash"),
        company.instrument().instrumentSpec().instrumentSpecHash());
    assertEquals(fixture.getProperty("Catalog.LinkHash"), company.instrument().linkHash());
    assertEquals(fixture.getProperty("Catalog.ProjectionHash"), company.projectionHash());
    assertEquals(
        fixture.getProperty("Catalog.DuplicateExclusion"),
        exclusionText(preference.exclusions().get(0)));

    EconomyCompanyProjectionBatchV1 tie =
        service.project(
            new EconomySectorClassificationBatchV1(
                Arrays.asList(
                    classified(
                        "hegemony",
                        "heavy_industry",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-a",
                        "heavy-industry",
                        EconomyIndustryKindV1.INDUSTRY,
                        OptionalLong.of(420_000L),
                        OptionalLong.of(120_000L),
                        OptionalLong.of(0L)),
                    classified(
                        "hegemony",
                        "defense",
                        EconomySectorRoleV1.MANUFACTURING,
                        "market-b",
                        "patrol-hq",
                        EconomyIndustryKindV1.INDUSTRY,
                        OptionalLong.of(420_000L),
                        OptionalLong.of(160_000L),
                        OptionalLong.of(0L)))),
            12L);
    assertEquals(fixture.getProperty("CatalogTie.InputHash"), tie.inputClassificationHash());
    assertEquals(fixture.getProperty("CatalogTie.BatchHash"), tie.projectionBatchHash());
    assertEquals("defense", tie.companies().get(0).company().normalizedSector());
    assertEquals(
        fixture.getProperty("CatalogTie.ProjectionHash"), tie.companies().get(0).projectionHash());
    assertEquals(
        fixture.getProperty("CatalogTie.DuplicateExclusion"),
        exclusionText(tie.exclusions().get(0)));

    CompanyCatalogEntryV1 missingEntry =
        new CompanyCatalogEntryV1(
            "company.v1.441a8788b647d6c023660cc4c3ec4b0c685a935d19fed2b876b513950bd15b77",
            "company.persean.civil_group",
            "vanilla",
            "persean",
            "civil",
            "测试公司",
            "Test Company",
            "TST",
            "MANUAL",
            "PUBLIC");
    EconomyCompanyProjectionBatchV1 missing =
        new EconomyCompanyProjectionService(
                CompanyCatalogV1.of(Collections.singletonList(missingEntry)))
            .project(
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
    assertEquals(
        fixture.getProperty("CatalogMissing.InputHash"), missing.inputClassificationHash());
    assertEquals(fixture.getProperty("CatalogMissing.BatchHash"), missing.projectionBatchHash());
    assertEquals(
        fixture.getProperty("CatalogMissing.Exclusion0"),
        exclusionText(missing.exclusions().get(0)));
    assertTrue(
        missing.exclusions().get(0).reason()
            == EconomyCompanyExclusionReasonV1.CATALOG_ENTRY_MISSING);
  }

  @Test
  void fixedPointOverflowFailsClosed() {
    EconomyCompanyProjectionService service = new EconomyCompanyProjectionService();
    assertThrows(
        ArithmeticException.class,
        () ->
            service.project(
                new EconomySectorClassificationBatchV1(
                    Arrays.asList(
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
                            OptionalLong.of(0L)))),
                12L));
  }

  @Test
  void exclusionReasonEnumMatchesRustPersistedNamesInOrder() throws IOException {
    String rust =
        new String(
            Files.readAllBytes(
                Paths.get("rust/crates/sxb-application/src/economy_company_projection.rs")),
            StandardCharsets.UTF_8);
    int start = rust.indexOf("impl EconomyCompanyExclusionReasonV1 {");
    int end = rust.indexOf("/// 投影资格政策的原始输入。", start);
    assertTrue(start >= 0 && end > start, "Rust exclusion-reason impl block was not found");
    List<String> rustNames = new ArrayList<String>();
    Matcher matcher = Pattern.compile("=>\\s*\"([A-Z_]+)\"").matcher(rust.substring(start, end));
    while (matcher.find()) {
      rustNames.add(matcher.group(1));
    }
    List<String> javaNames = new ArrayList<String>();
    for (EconomyCompanyExclusionReasonV1 reason : EconomyCompanyExclusionReasonV1.values()) {
      javaNames.add(reason.name());
    }
    assertEquals(rustNames, javaNames);
  }

  private static String exclusionText(EconomyCompanyExclusionV1 exclusion) {
    return exclusion.reason().name() + "|" + exclusion.marketId() + "|" + exclusion.exclusionHash();
  }

  private static CompanyCatalogEntryV1 catalogEntry(String companyId) {
    return new CompanyCatalogEntryV1(
        companyId,
        "company.hegemony.industry_group",
        "vanilla",
        "hegemony",
        "industry",
        "测试公司",
        "Test Company",
        "TST",
        "MANUAL",
        "PUBLIC");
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
    return classified(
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

  private static EconomySectorClassificationV1 classified(
      String faction,
      String sector,
      EconomySectorRoleV1 role,
      String market,
      String industry,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 evidence,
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
            evidence,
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

  private static EconomySectorClassificationV1 conflict(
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

  private static Properties fixture() throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(FIXTURE))) {
      properties.load(input);
    }
    return properties;
  }
}
