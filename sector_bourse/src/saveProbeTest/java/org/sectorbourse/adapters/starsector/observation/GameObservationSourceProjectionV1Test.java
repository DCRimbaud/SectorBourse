/*
 * 测试职责：验证 ABI138 批量来源投影请求、跨语言冻结向量映射、证据结果和严格失败语义。
 * 边界：使用共享冻结向量和假原生调用，不加载 DLL、不启动游戏或访问存档。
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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;

class GameObservationSourceProjectionV1Test {
  private static final String FIXTURE =
      "rust/fixtures/market/game-observation-sources-v1.properties";

  @Test
  void frozenCrossLanguageVectorsProjectAllFiveObservationsAndEvidence() throws IOException {
    Properties fixture = fixture();
    FixtureInputs inputs = inputs(fixture);
    AtomicReference<String> captured = new AtomicReference<String>();
    GameObservationSourceProjectionV1 projector =
        new GameObservationSourceProjectionV1(
            request -> {
              captured.set(request);
              return projectionResponse(fixture, false);
            });

    List<GameObservationSourceProjectionV1.MarketProjectionV1> projections =
        projector.projectMarkets(Collections.singletonList(inputs.market), inputs.evidenceSources);

    Map<String, Object> request = StrictJson.parseObject(captured.get());
    assertEquals("PROJECT_OBSERVATION_SOURCES", request.get("operation"));
    assertEquals(2, ((List<?>) request.get("industries")).size());
    assertEquals(2, ((List<?>) request.get("commodities")).size());
    assertEquals(2, ((List<?>) request.get("conditions")).size());
    assertTrue(((List<?>) request.get("priceUpdates")).isEmpty());
    assertEquals(1, ((List<?>) request.get("markets")).size());
    assertTrue(captured.get().contains("\"tags\":[\"Industrial\",\"Manufacturing\"]"));
    assertTrue(captured.get().contains("\"industryRefs\":[0,1]"));
    assertTrue(captured.get().contains("\"status\":\"VALUE\""));

    assertEquals(1, projections.size());
    GameObservationSourceProjectionV1.MarketProjectionV1 marketProjection = projections.get(0);
    assertEquals(fixture.getProperty("Market1.SourceHash"), marketProjection.sourceHash());
    assertEquals(
        fixture.getProperty("Industry1.SourceHash"),
        marketProjection.industries().get(0).sourceHash());
    assertEquals(
        OptionalLong.of(Long.parseLong(fixture.getProperty("Industry1.PermanentDamageMinorUnits"))),
        marketProjection.industries().get(0).evidence().permanentDamageMinorUnits());
    assertEquals(
        OptionalLong.of(Long.parseLong(fixture.getProperty("Industry1.RestartCostMinorUnits"))),
        marketProjection.industries().get(0).evidence().restartCostMinorUnits());
    assertEquals(
        fixture.getProperty("Industry2.SourceHash"),
        marketProjection.industries().get(1).sourceHash());
    assertEquals(
        OptionalLong.of(Long.parseLong(fixture.getProperty("Industry2.PermanentDamageMinorUnits"))),
        marketProjection.industries().get(1).evidence().permanentDamageMinorUnits());
    assertEquals(
        fixture.getProperty("Commodity1.SourceHash"), marketProjection.commodities().get(0));
    assertEquals(
        fixture.getProperty("Commodity2.SourceHash"), marketProjection.commodities().get(1));
    assertEquals(
        fixture.getProperty("Condition1.SourceHash"), marketProjection.conditions().get(0));
    assertEquals(
        fixture.getProperty("Condition2.SourceHash"), marketProjection.conditions().get(1));

    GameMarketObservation resolvedMarket = resolve(inputs.market, marketProjection);
    assertEquals(fixture.getProperty("Market1.SourceHash"), resolvedMarket.sourceHash());
  }

  @Test
  void projectsPriceUpdatesWithRustHashAndKeepsUnresolvedAccessFailClosed() throws IOException {
    Properties fixture = fixture();
    GamePriceUpdateObservation unresolved = priceUpdate(fixture);
    assertThrows(IllegalStateException.class, unresolved::sourceHash);
    GameObservationSourceProjectionV1 projector =
        new GameObservationSourceProjectionV1(
            request -> {
              assertTrue(request.contains("\"operation\":\"PROJECT_OBSERVATION_SOURCES\""));
              assertTrue(request.contains("\"priceUpdates\":[{"));
              return projectionResponse(fixture, true);
            });

    List<String> hashes = projector.projectPriceUpdates(Collections.singletonList(unresolved));

    assertEquals(Collections.singletonList(fixture.getProperty("PriceUpdate1.SourceHash")), hashes);
    GamePriceUpdateObservation resolved = unresolved.withProjectedSourceHash(hashes.get(0));
    assertEquals(fixture.getProperty("PriceUpdate1.SourceHash"), resolved.sourceHash());
  }

  @Test
  void standaloneCommodityAndConditionBatchesMapOnlyRequestedHashes() throws IOException {
    Properties fixture = fixture();
    FixtureInputs inputs = inputs(fixture);
    GameObservationSourceProjectionV1 commodityProjector =
        new GameObservationSourceProjectionV1(
            request -> {
              Map<String, Object> parsed = StrictJson.parseObject(request);
              assertEquals(1, ((List<?>) parsed.get("commodities")).size());
              assertTrue(((List<?>) parsed.get("industries")).isEmpty());
              return standaloneResponse(
                  "commodities", fixture.getProperty("Commodity1.SourceHash"));
            });
    assertEquals(
        Collections.singletonList(fixture.getProperty("Commodity1.SourceHash")),
        commodityProjector.projectCommodities(
            Collections.singletonList(inputs.market.commodities().get(0))));

    GameObservationSourceProjectionV1 conditionProjector =
        new GameObservationSourceProjectionV1(
            request -> {
              Map<String, Object> parsed = StrictJson.parseObject(request);
              assertEquals(1, ((List<?>) parsed.get("conditions")).size());
              return standaloneResponse("conditions", fixture.getProperty("Condition1.SourceHash"));
            });
    assertEquals(
        Collections.singletonList(fixture.getProperty("Condition1.SourceHash")),
        conditionProjector.projectConditions(
            Collections.singletonList(inputs.market.conditions().get(0))));
  }

  @Test
  void serializesUnavailableEvidenceAndMapsEmptyMergedEvidence() {
    GameIndustryObservation industry =
        new GameIndustryObservation(
            "heavy-industry",
            "Heavy Industry",
            "vanilla",
            Collections.emptyList(),
            true,
            false,
            false,
            true,
            false,
            false,
            false,
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            OptionalLong.of(0L),
            Collections.emptyList(),
            Collections.emptyList());
    GameMarketObservation market =
        new GameMarketObservation(
            "market-a",
            "Market A",
            "hegemony",
            "Hegemony",
            3,
            false,
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            Collections.emptyList(),
            Collections.singletonList("Heavy Industry"),
            Collections.singletonList("heavy-industry"),
            0,
            Collections.singletonList(industry),
            Collections.emptyList(),
            Collections.emptyList());
    Map<
            GameIndustryObservation,
            List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
        evidenceSources =
            new IdentityHashMap<
                GameIndustryObservation,
                List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>();
    evidenceSources.put(
        industry,
        Arrays.asList(
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.value(
                "provider.a",
                StarsectorIndustryDisruptionEvidenceV1.of(
                    OptionalLong.of(100L), OptionalLong.of(200L))),
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.unavailable(
                "provider.b")));
    AtomicReference<String> captured = new AtomicReference<String>();
    GameObservationSourceProjectionV1 projector =
        new GameObservationSourceProjectionV1(
            request -> {
              captured.set(request);
              return projectionResponseWithEvidence(null, null);
            });

    GameObservationSourceProjectionV1.MarketProjectionV1 projection =
        projector.projectMarkets(Collections.singletonList(market), evidenceSources).get(0);

    assertTrue(captured.get().contains("\"status\":\"UNAVAILABLE\""));
    assertFalse(projection.industries().get(0).evidence().permanentDamageMinorUnits().isPresent());
    assertFalse(projection.industries().get(0).evidence().restartCostMinorUnits().isPresent());
  }

  @Test
  void rejectsMalformedDriftedAndCountMismatchedProjectionResponses() throws IOException {
    FixtureInputs inputs = inputs(fixture());
    String valid = projectionResponse(fixture(), false);

    GameObservationSourceProjectionV1 extraField =
        projectorReturning(
            valid.replace("\"sourceProjection\":{", "\"sourceProjection\":{\"extra\":1,"));
    assertThrows(
        IllegalStateException.class,
        () ->
            extraField.projectMarkets(
                Collections.singletonList(inputs.market), inputs.evidenceSources));

    GameObservationSourceProjectionV1 badHash =
        projectorReturning(
            valid.replaceFirst("\"sourceHash\":\"[0-9a-f]+\",", "\"sourceHash\":\"A\","));
    assertThrows(
        IllegalStateException.class,
        () ->
            badHash.projectMarkets(
                Collections.singletonList(inputs.market), inputs.evidenceSources));

    GameObservationSourceProjectionV1 shortCount =
        projectorReturning(valid.replaceFirst("\"industries\":\\[[^]]*\\],", "\"industries\":[],"));
    assertThrows(
        IllegalStateException.class,
        () ->
            shortCount.projectMarkets(
                Collections.singletonList(inputs.market), inputs.evidenceSources));

    GameObservationSourceProjectionV1 rejected =
        projectorReturning(
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                + "\"diagnosticCode\":\"SXB-ECONOMY-OBSERVATION-INPUT\","
                + "\"classification\":null,\"companyDayObservation\":null}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                rejected.projectMarkets(
                    Collections.singletonList(inputs.market), inputs.evidenceSources));
    assertEquals("SXB-ECONOMY-OBSERVATION-INPUT", failure.getMessage());
  }

  private static GameMarketObservation resolve(
      GameMarketObservation market,
      GameObservationSourceProjectionV1.MarketProjectionV1 projection) {
    return StarsectorEconomyObserver.applyProjection(
            Collections.singletonList(market), Collections.singletonList(projection))
        .get(0);
  }

  private static GameObservationSourceProjectionV1 projectorReturning(String response) {
    return new GameObservationSourceProjectionV1(request -> response);
  }

  private static String projectionResponse(Properties fixture, boolean priceOnly) {
    Map<String, Object> projection = new LinkedHashMap<String, Object>();
    projection.put(
        "industries",
        priceOnly
            ? Collections.emptyList()
            : Arrays.asList(
                industryProjection(
                    fixture.getProperty("Industry1.SourceHash"),
                    optionalLong(fixture, "Industry1.PermanentDamageMinorUnits"),
                    optionalLong(fixture, "Industry1.RestartCostMinorUnits")),
                industryProjection(
                    fixture.getProperty("Industry2.SourceHash"),
                    optionalLong(fixture, "Industry2.PermanentDamageMinorUnits"),
                    optionalLong(fixture, "Industry2.RestartCostMinorUnits"))));
    projection.put(
        "commodities",
        priceOnly
            ? Collections.emptyList()
            : Arrays.asList(
                hashProjection(fixture.getProperty("Commodity1.SourceHash")),
                hashProjection(fixture.getProperty("Commodity2.SourceHash"))));
    projection.put(
        "conditions",
        priceOnly
            ? Collections.emptyList()
            : Arrays.asList(
                hashProjection(fixture.getProperty("Condition1.SourceHash")),
                hashProjection(fixture.getProperty("Condition2.SourceHash"))));
    projection.put(
        "priceUpdates",
        priceOnly
            ? Collections.singletonList(
                hashProjection(fixture.getProperty("PriceUpdate1.SourceHash")))
            : Collections.emptyList());
    projection.put(
        "markets",
        priceOnly
            ? Collections.emptyList()
            : Collections.singletonList(hashProjection(fixture.getProperty("Market1.SourceHash"))));
    return envelope(projection);
  }

  private static String projectionResponseWithEvidence(Long permanentDamage, Long restartCost) {
    Map<String, Object> projection = new LinkedHashMap<String, Object>();
    projection.put(
        "industries",
        Collections.singletonList(
            industryProjection(
                "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
                permanentDamage == null ? OptionalLong.empty() : OptionalLong.of(permanentDamage),
                restartCost == null ? OptionalLong.empty() : OptionalLong.of(restartCost))));
    projection.put("commodities", Collections.emptyList());
    projection.put("conditions", Collections.emptyList());
    projection.put("priceUpdates", Collections.emptyList());
    projection.put(
        "markets",
        Collections.singletonList(
            hashProjection("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")));
    return envelope(projection);
  }

  private static String standaloneResponse(String field, String sourceHash) {
    Map<String, Object> projection = new LinkedHashMap<String, Object>();
    projection.put("industries", Collections.emptyList());
    projection.put(
        "commodities",
        "commodities".equals(field)
            ? Collections.singletonList(hashProjection(sourceHash))
            : Collections.emptyList());
    projection.put(
        "conditions",
        "conditions".equals(field)
            ? Collections.singletonList(hashProjection(sourceHash))
            : Collections.emptyList());
    projection.put("priceUpdates", Collections.emptyList());
    projection.put("markets", Collections.emptyList());
    return envelope(projection);
  }

  private static String envelope(Map<String, Object> projection) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "PROJECTED");
    root.put("diagnosticCode", null);
    root.put("classification", null);
    root.put("companyDayObservation", null);
    root.put("sourceProjection", projection);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static Map<String, Object> industryProjection(
      String sourceHash, OptionalLong permanent, OptionalLong restart) {
    Map<String, Object> item = hashProjection(sourceHash);
    item.put("permanentDamageMinorUnits", nullableLong(permanent));
    item.put("restartCostMinorUnits", nullableLong(restart));
    return item;
  }

  private static Map<String, Object> hashProjection(String sourceHash) {
    Map<String, Object> item = new LinkedHashMap<String, Object>();
    item.put("sourceHash", sourceHash);
    return item;
  }

  private static FixtureInputs inputs(Properties fixture) throws IOException {
    GameIndustryObservation industry1 =
        new GameIndustryObservation(
            fixture.getProperty("Industry1.Id"),
            "Heavy Industry",
            fixture.getProperty("Industry1.SourceModId"),
            tokenList(fixture, "Industry1.Tags"),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Industry")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Structure")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Other")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Functional")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Disrupted")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Building")),
            Boolean.parseBoolean(fixture.getProperty("Industry1.Upgrading")),
            optionalLong(fixture, "Industry1.IncomeMinorUnits"),
            optionalLong(fixture, "Industry1.UpkeepMinorUnits"),
            optionalLong(fixture, "Industry1.DisruptedDaysMilli"),
            tokenList(fixture, "Industry1.SupplyCommodityIds"),
            tokenList(fixture, "Industry1.DemandCommodityIds"),
            OptionalLong.empty(),
            OptionalLong.empty());
    GameIndustryObservation industry2 =
        new GameIndustryObservation(
            fixture.getProperty("Industry2.Id"),
            "Orbital Works",
            fixture.getProperty("Industry2.SourceModId"),
            tokenList(fixture, "Industry2.Tags"),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Industry")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Structure")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Other")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Functional")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Disrupted")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Building")),
            Boolean.parseBoolean(fixture.getProperty("Industry2.Upgrading")),
            optionalLong(fixture, "Industry2.IncomeMinorUnits"),
            optionalLong(fixture, "Industry2.UpkeepMinorUnits"),
            optionalLong(fixture, "Industry2.DisruptedDaysMilli"),
            tokenList(fixture, "Industry2.SupplyCommodityIds"),
            tokenList(fixture, "Industry2.DemandCommodityIds"),
            OptionalLong.empty(),
            OptionalLong.empty());
    GameCommodityObservation commodity1 = commodity(fixture, "Commodity1");
    GameCommodityObservation commodity2 = commodity(fixture, "Commodity2");
    GameMarketConditionObservation condition1 = condition(fixture, "Condition1");
    GameMarketConditionObservation condition2 = condition(fixture, "Condition2");
    GameMarketObservation market =
        new GameMarketObservation(
            fixture.getProperty("Market1.MarketId"),
            "Market A",
            fixture.getProperty("Market1.FactionId"),
            "Hegemony",
            Integer.parseInt(fixture.getProperty("Market1.Size")),
            Boolean.parseBoolean(fixture.getProperty("Market1.PlayerOwned")),
            optionalLong(fixture, "Market1.StabilityMilli"),
            optionalLong(fixture, "Market1.NetIncomeMinorUnits"),
            optionalLong(fixture, "Market1.GrossIncomeMinorUnits"),
            optionalLong(fixture, "Market1.ExportIncomeMinorUnits"),
            optionalLong(fixture, "Market1.IndustryIncomeMinorUnits"),
            optionalLong(fixture, "Market1.IndustryUpkeepMinorUnits"),
            tokenList(fixture, "Market1.Tags"),
            Arrays.asList("Heavy Industry", "Orbital Works"),
            tokenList(fixture, "Market1.IndustryIds"),
            Arrays.asList(commodity1, commodity2).size(),
            Arrays.asList(industry1, industry2),
            Arrays.asList(commodity1, commodity2),
            Arrays.asList(condition1, condition2));
    Map<
            GameIndustryObservation,
            List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
        evidenceSources =
            new IdentityHashMap<
                GameIndustryObservation,
                List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>();
    evidenceSources.put(
        industry1,
        Arrays.asList(
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.value(
                "provider.a",
                StarsectorIndustryDisruptionEvidenceV1.of(
                    optionalLong(fixture, "Industry1.PermanentDamageMinorUnits"),
                    optionalLong(fixture, "Industry1.RestartCostMinorUnits"))),
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.value(
                "provider.b",
                StarsectorIndustryDisruptionEvidenceV1.of(
                    optionalLong(fixture, "Industry1.PermanentDamageMinorUnits"),
                    optionalLong(fixture, "Industry1.RestartCostMinorUnits")))));
    evidenceSources.put(
        industry2,
        Arrays.asList(
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.value(
                "provider.a", StarsectorIndustryDisruptionEvidenceV1.empty()),
            StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1.value(
                "provider.b",
                StarsectorIndustryDisruptionEvidenceV1.of(
                    optionalLong(fixture, "Industry2.PermanentDamageMinorUnits"),
                    optionalLong(fixture, "Industry2.RestartCostMinorUnits")))));
    return new FixtureInputs(market, evidenceSources);
  }

  private static GameCommodityObservation commodity(Properties fixture, String prefix) {
    return new GameCommodityObservation(
        fixture.getProperty(prefix + ".Id"),
        prefix,
        fixture.getProperty(prefix + ".SourceModId"),
        tokenList(fixture, prefix + ".Tags"),
        Integer.parseInt(fixture.getProperty(prefix + ".AvailableUnits")),
        Integer.parseInt(fixture.getProperty(prefix + ".MaxSupplyUnits")),
        Integer.parseInt(fixture.getProperty(prefix + ".MaxDemandUnits")),
        Long.parseLong(fixture.getProperty(prefix + ".StockpileUnits")),
        Long.parseLong(fixture.getProperty(prefix + ".BasePriceRaw")),
        Long.parseLong(fixture.getProperty(prefix + ".SupplyPriceRaw")),
        Long.parseLong(fixture.getProperty(prefix + ".DemandPriceRaw")),
        Integer.parseInt(fixture.getProperty(prefix + ".ExportIncome")),
        Integer.parseInt(fixture.getProperty(prefix + ".DemandValue")),
        Integer.parseInt(fixture.getProperty(prefix + ".DeficitUnits")),
        Integer.parseInt(fixture.getProperty(prefix + ".ExcessUnits")),
        Boolean.parseBoolean(fixture.getProperty(prefix + ".Illegal")),
        Boolean.parseBoolean(fixture.getProperty(prefix + ".SupplyLegal")),
        Boolean.parseBoolean(fixture.getProperty(prefix + ".DemandLegal")),
        optionalLong(fixture, prefix + ".ExportMarketSharePpm"),
        optionalLong(fixture, prefix + ".MarketValueSharePpm"),
        optionalLong(fixture, prefix + ".MaxExportGlobal"),
        optionalLong(fixture, prefix + ".MaxExportForFaction"),
        optionalLong(fixture, prefix + ".MarketValueRaw"),
        optionalLong(fixture, prefix + ".MarketValueOutsideFactionRaw"));
  }

  private static GameMarketConditionObservation condition(Properties fixture, String prefix) {
    return new GameMarketConditionObservation(
        fixture.getProperty(prefix + ".ConditionId"),
        fixture.getProperty(prefix + ".InstanceId"),
        fixture.getProperty(prefix + ".SourceModId"),
        prefix,
        tokenList(fixture, prefix + ".RelatedCommodityIds"),
        tokenList(fixture, prefix + ".Tags"));
  }

  private static GamePriceUpdateObservation priceUpdate(Properties fixture) {
    return new GamePriceUpdateObservation(
        fixture.getProperty("PriceUpdate1.MarketId"),
        fixture.getProperty("PriceUpdate1.CommodityId"),
        GamePriceUpdateObservation.StateV1.valueOf(fixture.getProperty("PriceUpdate1.State")),
        optionalLong(fixture, "PriceUpdate1.SupplyPriceRaw"),
        optionalLong(fixture, "PriceUpdate1.DemandPriceRaw"),
        optionalLong(fixture, "PriceUpdate1.DemandRaw"),
        optionalLong(fixture, "PriceUpdate1.AvailableRaw"),
        Long.parseLong(fixture.getProperty("PriceUpdate1.Timestamp")));
  }

  private static OptionalLong optionalLong(Properties fixture, String key) {
    String value = fixture.getProperty(key);
    return "none".equals(value) || value == null
        ? OptionalLong.empty()
        : OptionalLong.of(Long.parseLong(value));
  }

  private static List<String> tokenList(Properties fixture, String key) {
    String value = fixture.getProperty(key);
    if (value == null || value.isEmpty() || "none".equals(value)) {
      return Collections.emptyList();
    }
    return Arrays.asList(value.split(","));
  }

  private static Long nullableLong(OptionalLong value) {
    return value.isPresent() ? Long.valueOf(value.getAsLong()) : null;
  }

  private static Properties fixture() throws IOException {
    Properties properties = new Properties();
    try (InputStream input = Files.newInputStream(Paths.get(FIXTURE))) {
      properties.load(input);
    }
    return properties;
  }

  private static final class FixtureInputs {
    private final GameMarketObservation market;
    private final Map<
            GameIndustryObservation,
            List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
        evidenceSources;

    private FixtureInputs(
        GameMarketObservation market,
        Map<
                GameIndustryObservation,
                List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>>
            evidenceSources) {
      this.market = market;
      this.evidenceSources = evidenceSources;
    }
  }
}
