/*
 * 职责：验证 ABI88 经济分类请求编码、逐观察决策还原、批次映射和畸形响应拒绝。
 * 边界：只使用纯值观察与假原生响应，不加载 native DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyRuleCriteriaV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.economy.EconomySectorRuleProvider;
import org.sectorbourse.contracts.economy.EconomySectorRuleV1;

class StarsectorEconomyClassificationProjectionV1Test {
  @Test
  void mapsClassifiedConflictAndUnclassifiedDecisionsToExistingContracts() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorEconomyClassificationProjectionV1 projection =
        new StarsectorEconomyClassificationProjectionV1(
            request -> {
              captured.set(request);
              return response();
            });
    List<EconomyIndustryObservationV1> observations =
        Arrays.asList(
            observation(
                "market-a",
                "Faction-A",
                "farming",
                Collections.singletonList("Agricultural"),
                Collections.singletonList(commodity("Grain"))),
            observation(
                "market-b",
                "faction-a",
                "special",
                Collections.emptyList(),
                Collections.emptyList()),
            observation(
                "market-c",
                "faction-b",
                "mystery",
                Collections.emptyList(),
                Collections.emptyList()));

    EconomySectorClassificationBatchV1 batch =
        projection.classify(observations, Collections.emptyList(), true);

    assertTrue(captured.get().contains("\"includeVanillaDefaults\":true"));
    assertTrue(captured.get().contains("\"providers\":[]"));
    assertTrue(captured.get().contains("\"normalizedFactionId\":\"faction-a\""));
    assertTrue(captured.get().contains("\"normalizedCommodityId\":\"grain\""));
    assertEquals(1, batch.classifiedCount());
    assertEquals(1, batch.conflictCount());
    assertEquals(1, batch.unclassifiedCount());
    assertEquals(EconomyClassificationStatusV1.CLASSIFIED, byMarket(batch, "market-a").status());
    assertEquals("agriculture", byMarket(batch, "market-a").sectorId().get());
    assertEquals(EconomySectorRoleV1.PRODUCTIVE, byMarket(batch, "market-a").role());
    assertEquals(
        EconomyAggregationKindV1.FACTION_SECTOR,
        byMarket(batch, "market-a").aggregationKey().kind());
    assertEquals(
        Arrays.asList("alpha:x", "bravo:x"), byMarket(batch, "market-b").candidateRuleKeys());
    assertEquals(
        EconomyAggregationKindV1.FACTION_UNCLASSIFIED_INDUSTRY,
        byMarket(batch, "market-b").aggregationKey().kind());
    assertEquals(88, SectorBourseNativeBridge.LIVE_OPERATION_CLASSIFY_ECONOMY_SECTORS);
  }

  @Test
  void serializesExplicitCustomProviderRulesWithoutMatchingInJava() {
    EconomySectorRuleProvider provider = new CustomProvider();
    String request =
        StarsectorEconomyClassificationProjectionV1.requestJson(
            Collections.singletonList(observation("market-a", "faction-a", "custom_academy")),
            Collections.singletonList(provider),
            false);

    assertTrue(request.contains("\"includeVanillaDefaults\":false"));
    assertTrue(request.contains("\"providerId\":\"Custom-Provider\""));
    assertTrue(request.contains("\"industryIds\":[\"custom_academy\"]"));
    assertTrue(request.contains("\"sectorId\":\"education_services\""));
    assertTrue(request.contains("\"role\":\"SERVICES\""));
  }

  @Test
  void rejectsDiagnosticsMalformedPayloadsAndDecisionCountMismatch() {
    StarsectorEconomyClassificationProjectionV1 invalid =
        new StarsectorEconomyClassificationProjectionV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-ECONOMY-CLASSIFIER-DUPLICATE-RULE\","
                    + "\"decisions\":null}");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                invalid.classify(
                    Collections.singletonList(observation("m", "f", "i")),
                    Collections.emptyList(),
                    true));
    assertEquals("SXB-ECONOMY-CLASSIFIER-DUPLICATE-RULE", diagnostic.getMessage());
    StarsectorEconomyClassificationProjectionV1 mismatch =
        new StarsectorEconomyClassificationProjectionV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"diagnosticCode\":null,\"decisions\":[]}");
    assertThrows(
        IllegalStateException.class,
        () ->
            mismatch.classify(
                Collections.singletonList(observation("m", "f", "i")),
                Collections.emptyList(),
                true));
    StarsectorEconomyClassificationProjectionV1 extra =
        new StarsectorEconomyClassificationProjectionV1(
            request -> response().replace("\"decisions\":", "\"extra\":true,\"decisions\":"));
    assertThrows(
        IllegalStateException.class,
        () ->
            extra.classify(
                Arrays.asList(
                    observation("market-a", "faction-a", "farming"),
                    observation("market-b", "faction-a", "special"),
                    observation("market-c", "faction-b", "mystery")),
                Collections.emptyList(),
                true));
  }

  private static EconomySectorClassificationV1 byMarket(
      EconomySectorClassificationBatchV1 batch, String marketId) {
    for (EconomySectorClassificationV1 result : batch.results()) {
      if (result.observation().marketId().equals(marketId)) {
        return result;
      }
    }
    throw new AssertionError("missing market " + marketId);
  }

  private static EconomyIndustryObservationV1 observation(
      String market, String faction, String industry) {
    return observation(market, faction, industry, Collections.emptyList(), Collections.emptyList());
  }

  private static EconomyIndustryObservationV1 observation(
      String market,
      String faction,
      String industry,
      List<String> tags,
      List<EconomyCommodityObservationV1> commodities) {
    return new EconomyIndustryObservationV1(
        market,
        faction,
        industry,
        Optional.empty(),
        OptionalLong.empty(),
        tags,
        Collections.emptyList(),
        commodities);
  }

  private static EconomyCommodityObservationV1 commodity(String name) {
    return new EconomyCommodityObservationV1(
        name,
        Optional.of(name),
        OptionalLong.of(1L),
        Collections.emptyList(),
        Collections.emptyList());
  }

  private static String response() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"decisions\":[{\"status\":\"CLASSIFIED\",\"sector\":{\"sectorId\":\"agriculture\","
        + "\"role\":\"PRODUCTIVE\"},\"selectedRuleKey\":\"vanilla:farming\","
        + "\"candidateRuleKeys\":[\"vanilla:farming\"],\"aggregationKind\":\"FACTION_SECTOR\","
        + "\"aggregationIdentity\":\"agriculture\"},"
        + "{\"status\":\"CONFLICT\",\"sector\":null,\"selectedRuleKey\":null,"
        + "\"candidateRuleKeys\":[\"alpha:x\",\"bravo:x\"],"
        + "\"aggregationKind\":\"FACTION_UNCLASSIFIED_INDUSTRY\","
        + "\"aggregationIdentity\":\"special\"},"
        + "{\"status\":\"UNCLASSIFIED\",\"sector\":null,\"selectedRuleKey\":null,"
        + "\"candidateRuleKeys\":[],\"aggregationKind\":\"FACTION_UNCLASSIFIED_INDUSTRY\","
        + "\"aggregationIdentity\":\"mystery\"}]}";
  }

  private static final class CustomProvider implements EconomySectorRuleProvider {
    @Override
    public String providerId() {
      return "Custom-Provider";
    }

    @Override
    public List<EconomySectorRuleV1> rules() {
      return Collections.singletonList(
          new EconomySectorRuleV1(
              "academy",
              600,
              new EconomyRuleCriteriaV1(
                  Collections.singletonList("Custom_Academy"),
                  Collections.emptyList(),
                  Collections.emptyList(),
                  Collections.emptyList(),
                  Collections.emptyList(),
                  Collections.emptyList()),
              new EconomySectorDefinitionV1("education_services", EconomySectorRoleV1.SERVICES)));
    }
  }
}
