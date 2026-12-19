/*
 * 测试职责：验证 ABI102 请求字段、严格响应还原、冻结向量、溢出诊断和端口映射。
 * 边界：只使用确定性纯值投影与假原生响应，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.equity.EquityInstrumentLinkV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

class StarsectorEconomyCompanyProjectionAdapterV1Test {
  private static final String FIXTURE =
      "rust/fixtures/equity/economy-company-projection-v1.properties";

  @Test
  void canonicalPolicyEncodesOnlyRawFieldsAndRestoresFrozenHash() throws IOException {
    Properties fixture = fixture();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              captured.set(request);
              return policyResponse(fixture);
            });
    EconomyCompanyProjectionPolicyV1 defaults = EconomyCompanyProjectionPolicyV1.defaultPolicy();

    EconomyCompanyProjectionPolicyV1 policy =
        adapter.canonicalPolicy(
            defaults.policyVersion(),
            defaults.eligibleRoles(),
            defaults.eligibleKinds(),
            defaults.allowPlayerOwned(),
            defaults.allowNonFunctional(),
            defaults.allowBuilding(),
            defaults.allowUpgrading());

    assertTrue(captured.get().contains("\"operation\":\"POLICY\""));
    assertFalse(captured.get().contains("\"policyHash\""));
    assertEquals(fixture.getProperty("DefaultPolicyHash"), policy.policyHash());
    assertEquals(102, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_ECONOMY_COMPANY);
  }

  @Test
  void projectsAggregateVectorThroughStrictResponseMapping() throws IOException {
    Properties fixture = fixture();
    EconomyCompanyProjectionPolicyV1 policy = EconomyCompanyProjectionPolicyV1.defaultPolicy();
    EconomySectorClassificationBatchV1 classifications = aggregateClassifications();
    AtomicReference<String> request = new AtomicReference<String>();
    StarsectorEconomyCompanyProjectionAdapterV1 adapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            encoded -> {
              request.set(encoded);
              return projectedAggregateResponse(fixture);
            });

    EconomyCompanyProjectionBatchV1 batch =
        adapter.project(
            classifications,
            policy,
            org.sectorbourse.contracts.company.CompanyCatalogV1.empty(),
            12L);

    assertTrue(request.get().contains("\"operation\":\"PROJECT\""));
    assertTrue(request.get().contains("\"listingGameDay\":12"));
    assertTrue(request.get().contains("\"lotSizeUnits\":1"));
    assertFalse(request.get().contains("\"policyHash\""));
    assertEquals(fixture.getProperty("Aggregate.BatchHash"), batch.projectionBatchHash());
    assertEquals(1, batch.companies().size());
    EconomyCompanyProjectionV1 company = batch.companies().get(0);
    assertEquals(fixture.getProperty("Aggregate.CompanyId"), company.company().companyId());
    assertEquals(fixture.getProperty("Aggregate.ProjectionHash"), company.projectionHash());
    assertEquals(fixture.getProperty("Aggregate.LinkHash"), company.instrument().linkHash());
    assertEquals(350L, company.income().knownSumMinorUnits());
    assertEquals(1, company.upkeep().presentSourceCount());
    assertEquals(2, batch.exclusions().size());
  }

  @Test
  void linkAndCatalogSelectionPathsUseRustPayloadOnly() throws IOException {
    Properties fixture = fixture();
    AtomicReference<String> linkRequest = new AtomicReference<String>();
    StarsectorEconomyCompanyProjectionAdapterV1 linkAdapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              linkRequest.set(request);
              return linkedAggregateResponse(fixture);
            });
    EquityInstrumentLinkV1 link =
        linkAdapter.createInstrumentLink(
            aggregateProjection().company(),
            org.sectorbourse.contracts.company.CompanyCatalogV1.empty(),
            12L,
            1L);
    assertTrue(linkRequest.get().contains("\"operation\":\"LINK\""));
    assertTrue(linkRequest.get().contains("\"lotSizeUnits\":1"));
    assertEquals(fixture.getProperty("Aggregate.LinkHash"), link.linkHash());

    AtomicReference<String> selectionRequest = new AtomicReference<String>();
    StarsectorEconomyCompanyProjectionAdapterV1 selectionAdapter =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request -> {
              selectionRequest.set(request);
              return selectionResponse(fixture, 1);
            });
    EconomyCompanyProjectionV1 projection = aggregateProjection();
    List<EconomyCompanyProjectionV1> selected =
        selectionAdapter.selectUniqueCatalogCompanies(
            Arrays.asList(projection, projection),
            org.sectorbourse.contracts.company.CompanyCatalogV1.empty());
    assertTrue(selectionRequest.get().contains("\"operation\":\"SELECT_CATALOG\""));
    assertEquals(1, selected.size());
    assertEquals(projection.projectionHash(), selected.get(0).projectionHash());
  }

  @Test
  void overflowAndMalformedPayloadsFailClosed() throws IOException {
    Properties fixture = fixture();
    EconomyCompanyProjectionPolicyV1 policy = EconomyCompanyProjectionPolicyV1.defaultPolicy();
    StarsectorEconomyCompanyProjectionAdapterV1 overflow =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\""
                    + fixture.getProperty("OverflowDiagnostic")
                    + "\",\"policy\":null,\"batch\":null,\"instrumentLink\":null,"
                    + "\"selectedIndices\":null}");
    assertThrows(
        ArithmeticException.class,
        () ->
            overflow.project(
                aggregateClassifications(),
                policy,
                org.sectorbourse.contracts.company.CompanyCatalogV1.empty(),
                12L));
    StarsectorEconomyCompanyProjectionAdapterV1 malformed =
        new StarsectorEconomyCompanyProjectionAdapterV1(
            request ->
                projectedAggregateResponse(fixture)
                    .replace("\"batch\":", "\"extra\":true,\"batch\":"));
    assertThrows(
        IllegalStateException.class,
        () ->
            malformed.project(
                aggregateClassifications(),
                policy,
                org.sectorbourse.contracts.company.CompanyCatalogV1.empty(),
                12L));
  }

  private static EconomyCompanyProjectionV1 aggregateProjection() {
    return new EconomyCompanyProjectionService()
        .project(aggregateClassifications(), 12L)
        .companies()
        .get(0);
  }

  private static EconomySectorClassificationBatchV1 aggregateClassifications() {
    return new EconomySectorClassificationBatchV1(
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
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            market,
            faction,
            industry,
            Optional.of(industry),
            OptionalLong.empty(),
            kind,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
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

  private static Properties fixture() throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(FIXTURE))) {
      properties.load(input);
    }
    return properties;
  }

  private static String policyResponse(Properties fixture) {
    return "{\"schemaVersion\":1,\"status\":\"POLICY_READY\",\"diagnosticCode\":null,"
        + "\"policy\":"
        + policyJson("npc-equity-operating-company-v2", fixture.getProperty("DefaultPolicyHash"))
        + ",\"batch\":null,\"instrumentLink\":null,\"selectedIndices\":null}";
  }

  private static String policyJson(String version, String hash) {
    return "{\"policyVersion\":\""
        + version
        + "\",\"eligibleRoles\":[\"PRODUCTIVE\",\"PROCESSING\",\"MANUFACTURING\","
        + "\"LOGISTICS\",\"SERVICES\",\"RESEARCH\",\"FINANCE\"],"
        + "\"eligibleKinds\":[\"INDUSTRY\"],\"allowPlayerOwned\":true,"
        + "\"allowNonFunctional\":false,\"allowBuilding\":false,\"allowUpgrading\":false,"
        + "\"policyHash\":\""
        + hash
        + "\"}";
  }

  private static String projectedAggregateResponse(Properties fixture) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,\"policy\":null,"
        + "\"batch\":{"
        + "\"inputClassificationHash\":\""
        + fixture.getProperty("Aggregate.InputHash")
        + "\",\"inputClassificationCount\":4,\"policy\":"
        + policyJson("npc-equity-operating-company-v2", fixture.getProperty("DefaultPolicyHash"))
        + ",\"companies\":["
        + projectionJson(fixture)
        + "],\"exclusions\":["
        + exclusionJson(
            "NON_OPERATING_INDUSTRY_KIND",
            "market-c",
            "station-structure",
            "83a9a8e535ffd11068d9fb17d7e7fe08e83c523b05be37577d83eb76396a5c48",
            "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
            "7a40ab3e49a07e328125e6feafed0b556d5b78104b7dc0245e4cd1f5fe6a0160")
        + ","
        + exclusionJson(
            "UNCLASSIFIED",
            "market-d",
            "unknown-workshop",
            "30b8d2ce3eb50c60f0d01542347b5d5486298c954eb7f12e0f177bbc67bc3949",
            "139df5eb498fb2048c718eb059ad15eea1eb64b5b63d11e3535c5a8f5f2bdf03",
            "9bb4bc2c92f607490ee6e5fdef5fb46be5135176c7c359289238d2cf8aa37ad7")
        + "],\"projectionBatchHash\":\""
        + fixture.getProperty("Aggregate.BatchHash")
        + "\"},\"instrumentLink\":null,\"selectedIndices\":null}";
  }

  private static String linkedAggregateResponse(Properties fixture) {
    return "{\"schemaVersion\":1,\"status\":\"LINKED\",\"diagnosticCode\":null,"
        + "\"policy\":null,\"batch\":null,\"instrumentLink\":{"
        + "\"company\":"
        + companyJson(fixture)
        + ",\"instrumentSpec\":"
        + instrumentSpecJson(fixture)
        + ",\"listingGameDay\":12,\"linkHash\":\""
        + fixture.getProperty("Aggregate.LinkHash")
        + "\"},\"selectedIndices\":null}";
  }

  private static String selectionResponse(Properties fixture, int index) {
    return "{\"schemaVersion\":1,\"status\":\"SELECTED\",\"diagnosticCode\":null,"
        + "\"policy\":null,\"batch\":null,\"instrumentLink\":null,"
        + "\"selectedIndices\":["
        + index
        + "]}";
  }

  private static String projectionJson(Properties fixture) {
    return "{"
        + "\"company\":"
        + companyJson(fixture)
        + ",\"instrument\":{\"instrumentSpec\":"
        + instrumentSpecJson(fixture)
        + ",\"listingGameDay\":12,\"linkHash\":\""
        + fixture.getProperty("Aggregate.LinkHash")
        + "\"},\"aggregationKey\":{\"kind\":\"FACTION_SECTOR\",\"factionId\":\"Hegemony\","
        + "\"normalizedFactionId\":\"hegemony\",\"aggregationIdentity\":\"manufacturing\","
        + "\"keyHash\":\"582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a\"},"
        + "\"role\":\"MANUFACTURING\","
        + "\"income\":{\"knownSumMinorUnits\":350,\"sourceCount\":2,\"presentSourceCount\":2,"
        + "\"aggregateHash\":\""
        + fixture.getProperty("Aggregate.IncomeHash")
        + "\"},"
        + "\"upkeep\":{\"knownSumMinorUnits\":20,\"sourceCount\":2,\"presentSourceCount\":1,"
        + "\"aggregateHash\":\""
        + fixture.getProperty("Aggregate.UpkeepHash")
        + "\"},"
        + "\"disruption\":{\"knownSumMinorUnits\":500,\"sourceCount\":2,\"presentSourceCount\":2,"
        + "\"aggregateHash\":\""
        + fixture.getProperty("Aggregate.DisruptionHash")
        + "\"},"
        + "\"sources\":["
        + sourceJson("market-a", "db5e7177032cc7c5b0e558c3fca328f7a62a7cddaf2e3687b0ab6937661ef80c")
        + ","
        + sourceJson("market-b", "fe0c92648083c5d8a32dfca080995c3a772139ef39b6071a2493c7839202481e")
        + "],\"projectionHash\":\""
        + fixture.getProperty("Aggregate.ProjectionHash")
        + "\"}";
  }

  private static String companyJson(Properties fixture) {
    return "{\"companyId\":\""
        + fixture.getProperty("Aggregate.CompanyId")
        + "\",\"aggregationKind\":\"FACTION_SECTOR_CONSORTIUM\","
        + "\"factionId\":\"hegemony\",\"normalizedSector\":\"manufacturing\","
        + "\"independentMarketId\":null,\"generation\":0,"
        + "\"displayNameKey\":\"sxb.company.equity.c582e87b11ef28961cda0c815\","
        + "\"catalogOrigin\":null}";
  }

  private static String instrumentSpecJson(Properties fixture) {
    return "{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,\"instrumentId\":\""
        + fixture.getProperty("Aggregate.InstrumentId")
        + "\",\"kind\":\"STOCK\",\"code\":\""
        + fixture.getProperty("Aggregate.Code")
        + "\",\"lotSizeUnits\":1,\"tickSize\":100,\"expiryDay\":null,"
        + "\"settlementMode\":\"NONE\",\"marginPolicyId\":\"cash-equity-v1\","
        + "\"liquidityPolicyId\":\"npc-equity-depth-v1\","
        + "\"displayNameKey\":\"sxb.company.equity.c5d392c257f43da8bb5e33ea\","
        + "\"status\":\"ACTIVE\",\"terminationPolicyId\":null,"
        + "\"instrumentSpecHash\":\""
        + fixture.getProperty("Aggregate.SpecHash")
        + "\"}";
  }

  private static String sourceJson(String marketId, String classificationHash) {
    return "{\"marketId\":\""
        + marketId
        + "\",\"classificationHash\":\""
        + classificationHash
        + "\",\"kind\":\"INDUSTRY\",\"playerOwned\":false,\"functional\":true,"
        + "\"disrupted\":false,\"building\":false,\"upgrading\":false}";
  }

  private static String exclusionJson(
      String reason,
      String marketId,
      String industryId,
      String classificationHash,
      String aggregationKeyHash,
      String exclusionHash) {
    return "{\"reason\":\""
        + reason
        + "\",\"marketId\":\""
        + marketId
        + "\",\"industryId\":\""
        + industryId
        + "\",\"classificationHash\":\""
        + classificationHash
        + "\",\"aggregationKeyHash\":\""
        + aggregationKeyHash
        + "\",\"exclusionHash\":\""
        + exclusionHash
        + "\"}";
  }
}
