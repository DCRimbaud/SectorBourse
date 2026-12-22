/*
 * 测试职责：验证 ABI138 原始市场请求编码、Rust 分类响应严格映射、哈希闭合与失败语义。
 * 边界：使用假原生响应，不加载 DLL、不访问游戏对象或正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;

class StarsectorEconomyClassifierAdapterTest {
  @Test
  void serializesRawMarketsAndMapsRustClassificationBatch() {
    EconomySectorClassificationBatchV1 expected = expectedBatch();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorEconomyClassifierAdapter adapter =
        new StarsectorEconomyClassifierAdapter(
            request -> {
              captured.set(request);
              return classificationResponse(expected);
            });

    EconomySectorClassificationBatchV1 actual =
        adapter.classify(Collections.singletonList(sampleMarket()));

    assertTrue(captured.get().contains("\"operation\":\"CLASSIFY_MARKETS\""));
    assertTrue(captured.get().contains("\"grossIncomeMinorUnits\":null"));
    assertTrue(captured.get().contains("\"incomeMinorUnits\":30000"));
    assertTrue(captured.get().contains("\"permanentDamageMinorUnits\":500"));
    assertTrue(captured.get().contains("\"restartCostMinorUnits\":300"));
    assertTrue(!captured.get().contains("marketTotal"));
    assertTrue(!captured.get().contains("includeVanillaDefaults"));
    assertEquals(
        "28397374100efed0ea8b2108af3bd2b54f573bcc7659d0cb55d193d80741465d",
        expected.classificationHash());
    assertEquals(
        "de864a90062dce79d82c78d3c30de122e3e2dae42f7a2f9dee2830595c8ee207",
        expected.observationSetHash());
    assertEquals(
        "28397374100efed0ea8b2108af3bd2b54f573bcc7659d0cb55d193d80741465d",
        actual.classificationHash());
    assertEquals(expected.classificationHash(), actual.classificationHash());
    assertEquals(expected.observationSetHash(), actual.observationSetHash());
    assertEquals(expected.results().size(), actual.results().size());
    assertEquals(
        expected.results().get(0).classificationHash(),
        actual.results().get(0).classificationHash());
    assertEquals(
        OptionalLong.of(500L), actual.results().get(0).observation().permanentDamageMinorUnits());
    assertEquals(
        OptionalLong.of(300L), actual.results().get(0).observation().restartCostMinorUnits());
    assertEquals(
        "vanilla:heavy-industry",
        actual.results().get(0).selectedRuleKey().orElseThrow(AssertionError::new));
    assertEquals(138, SectorBourseNativeBridge.LIVE_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION);
    assertEquals(SectorBourseNativeBridge.LIVE_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION, 138);
  }

  @Test
  void rejectsMalformedUnknownHashDriftAndOverflowResponses() {
    EconomySectorClassificationBatchV1 expected = expectedBatch();
    StarsectorEconomyClassifierAdapter overflow =
        new StarsectorEconomyClassifierAdapter(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-ECONOMY-ALLOCATION-OVERFLOW\","
                    + "\"classification\":null,\"companyDayObservation\":null}");
    ArithmeticException overflowFailure =
        assertThrows(
            ArithmeticException.class,
            () -> overflow.classify(Collections.singletonList(sampleMarket())));
    assertEquals("SXB-ECONOMY-ALLOCATION-OVERFLOW", overflowFailure.getMessage());

    StarsectorEconomyClassifierAdapter extra =
        new StarsectorEconomyClassifierAdapter(
            request ->
                classificationResponse(expected)
                    .replace("\"classification\":", "\"extra\":true,\"classification\":"));
    assertThrows(
        IllegalStateException.class,
        () -> extra.classify(Collections.singletonList(sampleMarket())));

    StarsectorEconomyClassifierAdapter drifted =
        new StarsectorEconomyClassifierAdapter(
            request ->
                classificationResponse(expected)
                    .replace(
                        expected.classificationHash(),
                        "0000000000000000000000000000000000000000000000000000000000000000"));
    assertThrows(
        IllegalStateException.class,
        () -> drifted.classify(Collections.singletonList(sampleMarket())));

    StarsectorEconomyClassifierAdapter invalid =
        new StarsectorEconomyClassifierAdapter(
            request ->
                classificationResponse(expected)
                    .replace("\"status\":\"CLASSIFIED\"", "\"status\":\"OTHER\""));
    assertThrows(
        IllegalStateException.class,
        () -> invalid.classify(Collections.singletonList(sampleMarket())));
  }

  private static GameMarketObservation sampleMarket() {
    GameCommodityObservation commodity =
        new GameCommodityObservation(
            "ore",
            "Ore",
            "core",
            Collections.singletonList("Industrial"),
            10,
            20,
            5,
            0L,
            100L,
            110L,
            90L,
            3,
            2,
            0,
            0,
            false,
            true,
            true);
    GameIndustryObservation industry =
        new GameIndustryObservation(
            "heavyindustry",
            "Heavy Industry",
            "core",
            Collections.singletonList("Manufacturing"),
            true,
            false,
            false,
            true,
            false,
            false,
            false,
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.singletonList("ore"),
            Collections.<String>emptyList(),
            OptionalLong.of(500L),
            OptionalLong.of(300L));
    return new GameMarketObservation(
        "market-a",
        "Market A",
        "Hegemony",
        "Hegemony",
        5,
        false,
        OptionalLong.of(50_000L),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.of(30_000L),
        OptionalLong.of(10_000L),
        Collections.<String>emptyList(),
        Collections.singletonList("Heavy Industry"),
        Collections.singletonList("heavyindustry"),
        1,
        Collections.singletonList(industry),
        Collections.singletonList(commodity));
  }

  private static EconomySectorClassificationBatchV1 expectedBatch() {
    EconomyCommodityObservationV1 commodity =
        new EconomyCommodityObservationV1(
            "ore",
            Optional.of("Ore"),
            OptionalLong.empty(),
            Collections.singletonList("industrial"),
            Collections.<String>emptyList());
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "Hegemony",
            "heavyindustry",
            Optional.of("Heavy Industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            new EconomyIndustryOperationalEvidenceV1(false, true, false, false, false),
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.singletonList("manufacturing"),
            Collections.<String>emptyList(),
            Collections.singletonList(commodity),
            OptionalLong.of(500L),
            OptionalLong.of(300L));
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("heavy_industry", EconomySectorRoleV1.MANUFACTURING),
            "vanilla:heavy-industry",
            Collections.singletonList("vanilla:heavy-industry"),
            EconomyAggregationKeyV1.forFactionSector("Hegemony", "heavy_industry"));
    return new EconomySectorClassificationBatchV1(Collections.singletonList(classification));
  }

  private static String classificationResponse(EconomySectorClassificationBatchV1 batch) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "CLASSIFIED");
    root.put("diagnosticCode", null);
    root.put("classification", classificationMap(batch));
    root.put("companyDayObservation", null);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static Map<String, Object> classificationMap(EconomySectorClassificationBatchV1 batch) {
    List<Object> results = new ArrayList<Object>();
    for (EconomySectorClassificationV1 result : batch.results()) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("classificationHash", result.classificationHash());
      item.put("status", result.status().name());
      item.put("sector", result.sector().isPresent() ? sectorMap(result.sector().get()) : null);
      item.put(
          "selectedRuleKey",
          result.selectedRuleKey().isPresent() ? result.selectedRuleKey().get() : null);
      item.put("candidateRuleKeys", new ArrayList<String>(result.candidateRuleKeys()));
      item.put("aggregationKey", aggregationKeyMap(result.aggregationKey()));
      item.put("observation", observationMap(result.observation()));
      results.add(item);
    }
    Map<String, Object> batchMap = new LinkedHashMap<String, Object>();
    batchMap.put("observationSetHash", batch.observationSetHash());
    batchMap.put("classificationHash", batch.classificationHash());
    batchMap.put("results", results);
    return batchMap;
  }

  private static Map<String, Object> sectorMap(EconomySectorDefinitionV1 sector) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("sectorId", sector.sectorId());
    map.put("role", sector.role().name());
    return map;
  }

  private static Map<String, Object> aggregationKeyMap(EconomyAggregationKeyV1 key) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("kind", key.kind().name());
    map.put("factionId", key.factionId());
    map.put("normalizedFactionId", key.normalizedFactionId());
    map.put("aggregationIdentity", key.aggregationIdentity());
    map.put("keyHash", key.keyHash());
    return map;
  }

  private static Map<String, Object> observationMap(EconomyIndustryObservationV1 observation) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("marketId", observation.marketId());
    map.put("factionId", observation.factionId());
    map.put("normalizedFactionId", observation.normalizedFactionId());
    map.put("industryId", observation.industryId());
    map.put("normalizedIndustryId", observation.normalizedIndustryId());
    map.put(
        "industryName",
        observation.industryName().isPresent() ? observation.industryName().get() : null);
    map.put(
        "sourceQuantity",
        observation.sourceQuantity().isPresent()
            ? Long.valueOf(observation.sourceQuantity().getAsLong())
            : null);
    map.put("kind", observation.kind().name());
    map.put("playerOwned", Boolean.valueOf(observation.operationalEvidence().playerOwned()));
    map.put("functional", Boolean.valueOf(observation.operationalEvidence().functional()));
    map.put("disrupted", Boolean.valueOf(observation.operationalEvidence().disrupted()));
    map.put("building", Boolean.valueOf(observation.operationalEvidence().building()));
    map.put("upgrading", Boolean.valueOf(observation.operationalEvidence().upgrading()));
    map.put(
        "incomeMinorUnits",
        observation.incomeMinorUnits().isPresent()
            ? Long.valueOf(observation.incomeMinorUnits().getAsLong())
            : null);
    map.put(
        "upkeepMinorUnits",
        observation.upkeepMinorUnits().isPresent()
            ? Long.valueOf(observation.upkeepMinorUnits().getAsLong())
            : null);
    map.put(
        "disruptedDaysMilli",
        observation.disruptedDaysMilli().isPresent()
            ? Long.valueOf(observation.disruptedDaysMilli().getAsLong())
            : null);
    map.put(
        "permanentDamageMinorUnits",
        observation.permanentDamageMinorUnits().isPresent()
            ? Long.valueOf(observation.permanentDamageMinorUnits().getAsLong())
            : null);
    map.put(
        "restartCostMinorUnits",
        observation.restartCostMinorUnits().isPresent()
            ? Long.valueOf(observation.restartCostMinorUnits().getAsLong())
            : null);
    map.put("tags", new ArrayList<String>(observation.tags()));
    map.put("categories", new ArrayList<String>(observation.categories()));
    List<Object> commodities = new ArrayList<Object>();
    for (EconomyCommodityObservationV1 commodity : observation.commodities()) {
      commodities.add(commodityMap(commodity));
    }
    map.put("commodities", commodities);
    map.put("observationHash", observation.observationHash());
    return map;
  }

  private static Map<String, Object> commodityMap(EconomyCommodityObservationV1 commodity) {
    Map<String, Object> map = new LinkedHashMap<String, Object>();
    map.put("commodityId", commodity.commodityId());
    map.put("normalizedCommodityId", commodity.normalizedCommodityId());
    map.put(
        "displayName", commodity.displayName().isPresent() ? commodity.displayName().get() : null);
    map.put(
        "sourceQuantity",
        commodity.sourceQuantity().isPresent()
            ? Long.valueOf(commodity.sourceQuantity().getAsLong())
            : null);
    map.put("tags", new ArrayList<String>(commodity.tags()));
    map.put("categories", new ArrayList<String>(commodity.categories()));
    map.put("observationHash", commodity.observationHash());
    return map;
  }
}
