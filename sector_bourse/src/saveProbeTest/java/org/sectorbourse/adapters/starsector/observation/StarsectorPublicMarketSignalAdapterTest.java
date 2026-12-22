/*
 * 测试职责：验证公开市场信号适配器的 ABI131/ABI139 请求序列化、来源降级、严格解析和失败关闭。
 * 边界：使用纯值夹具和假原生调用，不启动 DLL、游戏或存档；不在 Java 测试中重算任何信号业务规则。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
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
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

/** 公开市场信号 ABI131/ABI139 适配器协议测试。 */
class StarsectorPublicMarketSignalAdapterTest {
  private static final String FACTION = "hegemony";
  private static final long DAY = 10L;

  @Test
  void productionEventHashesMatchFrozenRustCanonicalVectors() {
    GamePriceUpdateObservation update =
        new GamePriceUpdateObservation(
                "market-a",
                "food",
                GamePriceUpdateObservation.StateV1.EXPENSIVE,
                OptionalLong.of(100L),
                OptionalLong.empty(),
                OptionalLong.of(50L),
                OptionalLong.of(10L),
                44L)
            .withProjectedSourceHash(
                "0c7f09eabaf57cba771a9f51257545259365e5988080dac5d3bf39a8900c428c");
    assertEquals(
        "0c7f09eabaf57cba771a9f51257545259365e5988080dac5d3bf39a8900c428c", update.sourceHash());
    GamePublicEventObservation priced =
        new GamePublicEventObservation(
            "listener.player_battle_finished",
            "event-battle",
            "signal_attention",
            "",
            "pirates",
            Collections.<String>emptyList(),
            Collections.singletonList(update));
    assertEquals(
        "7d065760f276c51403d07cb178f67b950c046f7c913412144c4c93f15ecc7f68", priced.sourceHash());
    GamePublicEventObservation event =
        new GamePublicEventObservation(
            "listener.player_market_transaction",
            "event-a",
            "signal_attention",
            "market-a",
            "hegemony",
            Collections.singletonList("food"));
    assertEquals(
        "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6", event.sourceHash());
  }

  @Test
  void productionRequestSerializesSeparateRawSourcesWithoutJavaMerge() {
    Fixture fixture = fixture();
    String request =
        StarsectorPublicMarketSignalAdapter.productionRequestJson(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(fixture.event),
            Collections.singletonList(fixture.event));
    Map<String, Object> root = strictObject(request);
    assertEquals(
        fields(
            "currentDay",
            "markets",
            "classifications",
            "companies",
            "managedEvents",
            "persistedEvents"),
        root.keySet());
    assertEquals(Long.valueOf(DAY), root.get("currentDay"));
    assertEquals(1, asList(root.get("managedEvents")).size());
    assertEquals(1, asList(root.get("persistedEvents")).size());

    Map<String, Object> event = asMap(asList(root.get("managedEvents")).get(0));
    assertEquals(
        fields(
            "eventType",
            "eventId",
            "stage",
            "marketId",
            "factionId",
            "sourceHash",
            "relatedCommodityIds",
            "priceUpdates"),
        event.keySet());
    assertEquals(fixture.event.stage(), event.get("stage"));
    assertEquals(fixture.event.sourceHash(), event.get("sourceHash"));
    Map<String, Object> update = asMap(asList(event.get("priceUpdates")).get(0));
    assertEquals(
        fields(
            "sourceHash",
            "marketId",
            "commodityId",
            "state",
            "supplyPriceRaw",
            "demandPriceRaw",
            "demandRaw",
            "availableRaw",
            "timestamp"),
        update.keySet());
    assertEquals(fixture.event.priceUpdates().get(0).sourceHash(), update.get("sourceHash"));
    assertEquals("EXPENSIVE", update.get("state"));
    assertEquals(Long.valueOf(100_000L), update.get("supplyPriceRaw"));
    assertEquals(Long.valueOf(120_000L), update.get("demandPriceRaw"));
    assertEquals(Long.valueOf(1_000L), update.get("demandRaw"));
    assertEquals(Long.valueOf(500L), update.get("availableRaw"));
    assertEquals(Long.valueOf(DAY), update.get("timestamp"));
    assertTrue(root.containsKey("persistedEvents"));

    String unavailable =
        StarsectorPublicMarketSignalAdapter.productionRequestJson(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(fixture.event),
            null);
    assertTrue(strictObject(unavailable).containsKey("persistedEvents"));
    assertNull(strictObject(unavailable).get("persistedEvents"));
    assertEquals(
        139, SectorBourseNativeBridge.LIVE_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS);
  }

  @Test
  void productionCaptureDegradesPersistedReadAndRequiresMatchingRustStatus() {
    Fixture fixture = fixture();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPublicMarketSignalAdapter degradedAdapter =
        new StarsectorPublicMarketSignalAdapter(
            request -> emptyResponse(),
            request -> {
              captured.set(request);
              return degradedResponse(Collections.singletonList(batchA()));
            });
    Map<String, PublicMarketSignalBatchV1> degraded =
        degradedAdapter.observeCaptured(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(fixture.event),
            gameDay -> {
              throw new IllegalStateException("journal unavailable");
            });
    assertEquals(Collections.singleton("equity:a"), degraded.keySet());
    assertEquals(batchA().batchHash(), degraded.get("equity:a").batchHash());
    Map<String, Object> degradedRequest = strictObject(captured.get());
    assertEquals(1, asList(degradedRequest.get("managedEvents")).size());
    assertTrue(degradedRequest.containsKey("persistedEvents"));
    assertNull(degradedRequest.get("persistedEvents"));

    StarsectorPublicMarketSignalAdapter completeAdapter =
        new StarsectorPublicMarketSignalAdapter(
            request -> emptyResponse(),
            request -> {
              captured.set(request);
              return adaptedResponse(Collections.singletonList(batchA()));
            });
    Map<String, PublicMarketSignalBatchV1> complete =
        completeAdapter.observeCaptured(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(fixture.event),
            gameDay -> Collections.singletonList(fixture.event));
    assertEquals(batchA().batchHash(), complete.get("equity:a").batchHash());
    assertEquals(1, asList(strictObject(captured.get()).get("persistedEvents")).size());

    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalAdapter.parseProductionResponse(
                adaptedResponse(Collections.singletonList(batchA())), false));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalAdapter.parseProductionResponse(
                degradedResponse(Collections.singletonList(batchA())), true));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalAdapter.parseProductionResponse(
                responseWithDiagnostic(
                    "ADAPTED_DEGRADED", "X", encodeBatches(Collections.singletonList(batchA()))),
                false));
  }

  @Test
  void serializesEveryRawInputFieldWithoutApplyingSignalRules() {
    Fixture fixture = fixture();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPublicMarketSignalAdapter adapter =
        new StarsectorPublicMarketSignalAdapter(
            request -> {
              captured.set(request);
              return emptyResponse();
            });

    Map<String, PublicMarketSignalBatchV1> result =
        adapter.adapt(
            fixture.snapshot, fixture.projections, DAY, Collections.singletonList(fixture.event));

    assertTrue(result.isEmpty());
    Map<String, Object> root = strictObject(captured.get());
    assertEquals(
        fields("currentDay", "markets", "classifications", "companies", "events"), root.keySet());
    assertEquals(Long.valueOf(DAY), root.get("currentDay"));

    Map<String, Object> market = onlyMap(root, "markets");
    assertEquals(
        fields(
            "marketId",
            "factionId",
            "stabilityMilli",
            "netIncomeMinorUnits",
            "industries",
            "commodities",
            "conditions"),
        market.keySet());
    assertEquals("market-a", market.get("marketId"));
    assertEquals(FACTION, market.get("factionId"));
    assertEquals(Long.valueOf(8_000L), market.get("stabilityMilli"));
    assertEquals(Long.valueOf(1_000L), market.get("netIncomeMinorUnits"));

    Map<String, Object> industry = onlyMap(market, "industries");
    assertEquals(
        fields(
            "id",
            "functional",
            "disrupted",
            "building",
            "upgrading",
            "disruptedDaysMilli",
            "supplyCommodityIds",
            "demandCommodityIds"),
        industry.keySet());
    assertEquals("heavy-industry", industry.get("id"));
    assertEquals(Boolean.TRUE, industry.get("functional"));
    assertEquals(Boolean.FALSE, industry.get("disrupted"));
    assertEquals(Long.valueOf(0L), industry.get("disruptedDaysMilli"));
    assertEquals(Collections.singletonList("ore"), industry.get("supplyCommodityIds"));
    assertEquals(Collections.emptyList(), industry.get("demandCommodityIds"));

    Map<String, Object> commodity = onlyMap(market, "commodities");
    assertEquals(fields("id", "sourceModId", "deficitUnits", "excessUnits"), commodity.keySet());
    assertEquals("ore", commodity.get("id"));
    assertEquals("mod-a", commodity.get("sourceModId"));
    assertEquals(Long.valueOf(2L), commodity.get("deficitUnits"));
    assertEquals(Long.valueOf(0L), commodity.get("excessUnits"));

    Map<String, Object> condition = onlyMap(market, "conditions");
    assertEquals(
        fields("conditionId", "instanceId", "sourceHash", "relatedCommodityIds"),
        condition.keySet());
    assertEquals("recent_unrest", condition.get("conditionId"));
    assertEquals("unrest-a", condition.get("instanceId"));
    assertEquals(
        fixture.snapshot.markets().get(0).conditions().get(0).sourceHash(),
        condition.get("sourceHash"));
    assertEquals(Collections.singletonList("ore"), condition.get("relatedCommodityIds"));

    Map<String, Object> classification = onlyMap(root, "classifications");
    assertEquals(fields("classificationHash", "marketId", "industryId"), classification.keySet());
    assertEquals(
        fixture.snapshot.classification().results().get(0).classificationHash(),
        classification.get("classificationHash"));
    assertEquals("market-a", classification.get("marketId"));
    assertEquals("heavy-industry", classification.get("industryId"));

    Map<String, Object> company = onlyMap(root, "companies");
    assertEquals(
        fields(
            "companyId",
            "factionId",
            "instrumentId",
            "role",
            "incomeKnownSumMinorUnits",
            "incomeSourceCount",
            "incomePresentSourceCount",
            "sources"),
        company.keySet());
    assertEquals(
        fixture.projections.companies().get(0).company().companyId(), company.get("companyId"));
    assertEquals(FACTION, company.get("factionId"));
    assertEquals(
        fixture.projections.companies().get(0).instrument().instrumentSpec().instrumentId(),
        company.get("instrumentId"));
    assertEquals("MANUFACTURING", company.get("role"));
    assertEquals(Long.valueOf(100L), company.get("incomeKnownSumMinorUnits"));
    assertEquals(Long.valueOf(1L), company.get("incomeSourceCount"));
    assertEquals(Long.valueOf(1L), company.get("incomePresentSourceCount"));
    Map<String, Object> source = onlyMap(company, "sources");
    assertEquals(fields("marketId", "classificationHash"), source.keySet());
    assertEquals("market-a", source.get("marketId"));
    assertEquals(classification.get("classificationHash"), source.get("classificationHash"));

    Map<String, Object> event = onlyMap(root, "events");
    assertEquals(
        fields(
            "eventType",
            "eventId",
            "sourceHash",
            "marketId",
            "factionId",
            "relatedCommodityIds",
            "priceUpdates"),
        event.keySet());
    assertEquals("catastrophic_failure", event.get("eventType"));
    assertEquals("event-price", event.get("eventId"));
    assertEquals(fixture.event.sourceHash(), event.get("sourceHash"));
    assertEquals("market-a", event.get("marketId"));
    assertEquals(FACTION, event.get("factionId"));
    assertEquals(Collections.singletonList("ore"), event.get("relatedCommodityIds"));
    Map<String, Object> priceUpdate = onlyMap(event, "priceUpdates");
    assertEquals(fields("commodityId", "state"), priceUpdate.keySet());
    assertEquals("ore", priceUpdate.get("commodityId"));
    assertEquals("EXPENSIVE", priceUpdate.get("state"));
  }

  @Test
  void serializesExplicitNullOptionalFieldsInsteadOfOmittingThem() {
    EconomySectorClassificationV1 classification = classification("market-a");
    EconomySectorClassificationBatchV1 classificationBatch =
        new EconomySectorClassificationBatchV1(Collections.singletonList(classification));
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService().project(classificationBatch, DAY);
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
            OptionalLong.empty(),
            Collections.singletonList("ore"),
            Collections.emptyList());
    GameCommodityObservation commodity =
        new GameCommodityObservation(
            "ore",
            "ore",
            "mod-a",
            Collections.emptyList(),
            10,
            10,
            0,
            0L,
            100_000L,
            120_000L,
            80_000L,
            0,
            0,
            2,
            0,
            false,
            true,
            false);
    GameMarketObservation market =
        new GameMarketObservation(
            "market-a",
            "market-a",
            FACTION,
            FACTION,
            5,
            false,
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.of(10_000L),
            OptionalLong.of(2_000L),
            OptionalLong.of(1_500L),
            OptionalLong.of(500L),
            Collections.emptyList(),
            Collections.singletonList("Heavy Industry"),
            Collections.singletonList("heavy-industry"),
            1,
            Collections.singletonList(industry),
            Collections.singletonList(commodity),
            Collections.emptyList());
    GameEconomySnapshot nullableSnapshot =
        new GameEconomySnapshot(
            identity(),
            1,
            1,
            0,
            0,
            0,
            0,
            0,
            Collections.singletonList("vanilla"),
            1,
            1,
            1,
            Collections.singletonList("heavy-industry"),
            Collections.singletonList(market),
            classificationBatch);
    String request =
        StarsectorPublicMarketSignalAdapter.requestJson(
            nullableSnapshot, projections, DAY, Collections.emptyList());
    Map<String, Object> root = strictObject(request);
    Map<String, Object> encodedMarket = onlyMap(root, "markets");
    assertTrue(encodedMarket.containsKey("stabilityMilli"));
    assertTrue(encodedMarket.containsKey("netIncomeMinorUnits"));
    assertNull(encodedMarket.get("stabilityMilli"));
    assertNull(encodedMarket.get("netIncomeMinorUnits"));
    Map<String, Object> encodedIndustry = onlyMap(encodedMarket, "industries");
    assertTrue(encodedIndustry.containsKey("disruptedDaysMilli"));
    assertNull(encodedIndustry.get("disruptedDaysMilli"));
  }

  @Test
  void mapOverloadProducesSameRequestAndRejectsInvalidInputs() {
    Fixture fixture = fixture();
    LinkedHashMap<String, GamePublicEventObservation> events =
        new LinkedHashMap<String, GamePublicEventObservation>();
    events.put(fixture.event.sourceHash(), fixture.event);
    String collectionRequest =
        StarsectorPublicMarketSignalAdapter.requestJson(
            fixture.snapshot, fixture.projections, DAY, Collections.singletonList(fixture.event));
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPublicMarketSignalAdapter adapter =
        new StarsectorPublicMarketSignalAdapter(
            request -> {
              captured.set(request);
              return emptyResponse();
            });

    assertTrue(adapter.adapt(fixture.snapshot, fixture.projections, DAY, events).isEmpty());
    assertEquals(collectionRequest, captured.get());
    assertEquals(131, SectorBourseNativeBridge.LIVE_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES);

    assertThrows(
        IllegalArgumentException.class,
        () -> adapter.adapt(fixture.snapshot, fixture.projections, -1L, events));
    assertThrows(
        NullPointerException.class,
        () ->
            adapter.adapt(
                fixture.snapshot,
                fixture.projections,
                DAY,
                (Map<String, GamePublicEventObservation>) null));
    List<GamePublicEventObservation> nullEvent = new ArrayList<GamePublicEventObservation>();
    nullEvent.add(null);
    assertThrows(
        NullPointerException.class,
        () -> adapter.adapt(fixture.snapshot, fixture.projections, DAY, nullEvent));
  }

  @Test
  void parsesCanonicalResponseRebuildsDtosAndSortsByInstrument() {
    PublicMarketSignalBatchV1 batchA = batchA();
    PublicMarketSignalBatchV1 batchB = batchB();
    StarsectorPublicMarketSignalAdapter adapter =
        new StarsectorPublicMarketSignalAdapter(
            request -> adaptedResponse(Arrays.asList(batchB, batchA)));

    Map<String, PublicMarketSignalBatchV1> result =
        adapter.adapt(fixture().snapshot, fixture().projections, DAY, Collections.emptyList());

    assertEquals(Arrays.asList("equity:a", "equity:b"), new ArrayList<String>(result.keySet()));
    PublicMarketSignalBatchV1 parsedA = result.get("equity:a");
    assertEquals(batchA.batchHash(), parsedA.batchHash());
    assertEquals(2, parsedA.signals().size());
    boolean foundRelated = false;
    boolean foundUnrelated = false;
    for (int index = 0; index < parsedA.signals().size(); index++) {
      PublicMarketSignalV1 parsed = parsedA.signals().get(index);
      assertEquals(batchA.signals().get(index).sourceHash(), parsed.sourceHash());
      if (parsed.marketId().equals("market-a")) {
        assertEquals(Optional.of("mod-a:ore"), parsed.relatedCommodityId());
        foundRelated = true;
      }
      if (parsed.marketId().equals("market-b")) {
        assertEquals(Optional.empty(), parsed.relatedCommodityId());
        foundUnrelated = true;
      }
    }
    assertTrue(foundRelated);
    assertTrue(foundUnrelated);
    assertEquals(batchB.batchHash(), result.get("equity:b").batchHash());
    assertThrows(UnsupportedOperationException.class, () -> result.put("equity:c", batchA));
  }

  @Test
  void rejectsRustRejectionInconsistentPayloadsAndMalformedJson() {
    IllegalArgumentException rejected =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorPublicMarketSignalAdapter.parseResponse(
                    invalidResponse("SXB-PUBLIC-SIGNAL-SOURCE-DAY")));
    assertEquals("SXB-PUBLIC-SIGNAL-SOURCE-DAY", rejected.getMessage());

    for (String response :
        Arrays.asList(
            null,
            "",
            "{",
            "{\"schemaVersion\":1,\"status\":\"ADAPTED\",\"diagnosticCode\":null,\"batches\":[]} trailing",
            "{\"schemaVersion\":1,\"schemaVersion\":1,\"status\":\"ADAPTED\",\"diagnosticCode\":null,\"batches\":[]}",
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"X\",\"batches\":[]}",
            "{\"schemaVersion\":2,\"status\":\"ADAPTED\",\"diagnosticCode\":null,\"batches\":[]}",
            "{\"schemaVersion\":1,\"status\":\"ADAPTED\",\"diagnosticCode\":\"X\",\"batches\":[]}",
            "{\"schemaVersion\":1,\"status\":\"ADAPTED\",\"diagnosticCode\":null,\"batches\":[],\"extra\":true}")) {
      assertThrows(
          IllegalStateException.class,
          () -> StarsectorPublicMarketSignalAdapter.parseResponse(response));
    }
  }

  @Test
  void rejectsUnknownMissingDuplicateAndInvalidNestedFields() {
    Map<String, Object> root = strictObject(adaptedResponse(Arrays.asList(batchA(), batchB())));
    Map<String, Object> batch = asMap(asList(root.get("batches")).get(0));
    Map<String, Object> signal = asMap(asList(batch.get("signals")).get(0));

    Map<String, Object> unknownTop = strictObject(LiveRuntimeJsonWriteV1.write(root));
    unknownTop.put("extra", Boolean.TRUE);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(unknownTop));

    Map<String, Object> missingBatchField = strictObject(LiveRuntimeJsonWriteV1.write(root));
    asMap(asList(missingBatchField.get("batches")).get(0)).remove("batchHash");
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(missingBatchField));

    Map<String, Object> unknownSignalField = strictObject(LiveRuntimeJsonWriteV1.write(root));
    asMap(asList(asMap(asList(unknownSignalField.get("batches")).get(0)).get("signals")).get(0))
        .put("extra", Boolean.TRUE);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(unknownSignalField));

    Map<String, Object> missingNullable = strictObject(LiveRuntimeJsonWriteV1.write(root));
    asMap(asList(asMap(asList(missingNullable.get("batches")).get(0)).get("signals")).get(0))
        .remove("capacityLossPpm");
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(missingNullable));

    assertStrictFailure(
        adaptedResponse(Arrays.asList(batchA(), batchB()))
            .replaceFirst(
                "\"instrumentId\":\"equity:a\"",
                "\"instrumentId\":\"equity:a\",\"instrumentId\":\"equity:a\""));

    String sourceHash = (String) signal.get("sourceHash");
    assertTrue(sourceHash.matches("[0-9a-f]{64}"));
    String badSourceHash = sourceHash.substring(0, 63) + (sourceHash.endsWith("0") ? "1" : "0");
    signal.put("sourceHash", badSourceHash);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(root));
  }

  @Test
  void rejectsEmptySignalsDuplicateBatchesBadEnumsRangesAndHashes() {
    PublicMarketSignalBatchV1 batchA = batchA();
    PublicMarketSignalBatchV1 batchB = batchB();

    Map<String, Object> emptySignals =
        strictObject(adaptedResponse(Collections.singletonList(batchA)));
    asMap(asList(emptySignals.get("batches")).get(0)).put("signals", Collections.emptyList());
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(emptySignals));

    assertStrictFailure(adaptedResponse(Arrays.asList(batchA, batchA)));

    Map<String, Object> badKind = strictObject(adaptedResponse(Collections.singletonList(batchA)));
    asMap(signalAt(badKind, 0)).put("kind", "UNKNOWN_KIND");
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(badKind));

    Map<String, Object> badRange = strictObject(adaptedResponse(Collections.singletonList(batchA)));
    asMap(signalAt(badRange, 0)).put("attentionDeltaPpm", 100_000_001L);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(badRange));

    Map<String, Object> nonNullOptional =
        strictObject(adaptedResponse(Collections.singletonList(batchA)));
    asMap(signalAt(nonNullOptional, 0)).put("capacityLossPpm", 1L);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(nonNullOptional));

    Map<String, Object> badSchema =
        strictObject(adaptedResponse(Collections.singletonList(batchA)));
    asMap(signalAt(badSchema, 0)).put("canonicalEncodingVersion", 2L);
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(badSchema));

    Map<String, Object> badBatchHash =
        strictObject(adaptedResponse(Collections.singletonList(batchA)));
    Map<String, Object> badBatch = asMap(asList(badBatchHash.get("batches")).get(0));
    String batchHash = (String) badBatch.get("batchHash");
    badBatch.put("batchHash", batchHash.substring(0, 63) + (batchHash.endsWith("0") ? "1" : "0"));
    assertStrictFailure(LiveRuntimeJsonWriteV1.write(badBatchHash));
  }

  @Test
  void wrapsNativeRuntimeAndLinkageFailuresWithoutFallback() {
    Fixture fixture = fixture();
    StarsectorPublicMarketSignalAdapter runtimeFailure =
        new StarsectorPublicMarketSignalAdapter(
            request -> {
              throw new IllegalStateException("native failure");
            });
    IllegalStateException runtime =
        assertThrows(
            IllegalStateException.class,
            () ->
                runtimeFailure.adapt(
                    fixture.snapshot, fixture.projections, DAY, Collections.emptyList()));
    assertEquals("public market signal source native call failed", runtime.getMessage());

    StarsectorPublicMarketSignalAdapter linkageFailure =
        new StarsectorPublicMarketSignalAdapter(
            request -> {
              throw new LinkageError("missing symbol");
            });
    IllegalStateException linkage =
        assertThrows(
            IllegalStateException.class,
            () ->
                linkageFailure.adapt(
                    fixture.snapshot, fixture.projections, DAY, Collections.emptyList()));
    assertEquals("public market signal source native call failed", linkage.getMessage());
    assertTrue(linkage.getCause() instanceof LinkageError);
  }

  private static String adaptedResponse(List<PublicMarketSignalBatchV1> batches) {
    return response(encodeBatches(batches));
  }

  private static List<Object> encodeBatches(List<PublicMarketSignalBatchV1> batches) {
    List<Object> encodedBatches = new ArrayList<Object>();
    for (PublicMarketSignalBatchV1 batch : batches) {
      Map<String, Object> item = new LinkedHashMap<String, Object>();
      item.put("instrumentId", batch.instrumentId());
      item.put("batchHash", batch.batchHash());
      List<Object> signals = new ArrayList<Object>();
      for (PublicMarketSignalV1 signal : batch.signals()) {
        Map<String, Object> encoded = new LinkedHashMap<String, Object>();
        encoded.put("schemaVersion", Long.valueOf(signal.schemaVersion()));
        encoded.put("canonicalEncodingVersion", Long.valueOf(signal.canonicalEncodingVersion()));
        encoded.put("kind", signal.kind().name());
        encoded.put("sourceId", signal.sourceId());
        encoded.put("sourceDay", Long.valueOf(signal.sourceDay()));
        encoded.put("marketId", signal.marketId());
        encoded.put("factionId", signal.factionId());
        encoded.put(
            "relatedCommodityId",
            signal.relatedCommodityId().isPresent() ? signal.relatedCommodityId().get() : null);
        encoded.put("attentionDeltaPpm", Long.valueOf(signal.attentionDeltaPpm().ppm()));
        encoded.put("pressureDeltaBps", Long.valueOf(signal.pressureDeltaBps().minorUnits()));
        encoded.put("factionActivationPpm", Long.valueOf(signal.factionActivationPpm().ppm()));
        encoded.put("liquidityReductionPpm", Long.valueOf(signal.liquidityReductionPpm().ppm()));
        encoded.put("sourceWeightPpm", Long.valueOf(signal.sourceWeightPpm().ppm()));
        encoded.put("capacityLossPpm", null);
        encoded.put("outputLossPpm", null);
        encoded.put("routeDisruptionPpm", null);
        encoded.put("marketAccessLossPpm", null);
        encoded.put("expectedDamageBps", null);
        encoded.put("warIntensityPpm", null);
        encoded.put("expiresAfterDays", Long.valueOf(signal.expiresAfterDays()));
        encoded.put("sourceHash", signal.sourceHash());
        signals.add(encoded);
      }
      item.put("signals", signals);
      encodedBatches.add(item);
    }
    return encodedBatches;
  }

  private static String emptyResponse() {
    return response(Collections.emptyList());
  }

  private static String invalidResponse(String diagnosticCode) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "INVALID_INPUT");
    root.put("diagnosticCode", diagnosticCode);
    root.put("batches", null);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static String degradedResponse(List<PublicMarketSignalBatchV1> batches) {
    return responseWithDiagnostic(
        "ADAPTED_DEGRADED",
        "SXB-PUBLIC-SIGNAL-SOURCE-PERSISTED-EVENTS-UNAVAILABLE",
        encodeBatches(batches));
  }

  private static String responseWithDiagnostic(
      String status, String diagnosticCode, List<Object> batches) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", status);
    root.put("diagnosticCode", diagnosticCode);
    root.put("batches", batches);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static String response(List<Object> batches) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "ADAPTED");
    root.put("diagnosticCode", null);
    root.put("batches", batches);
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static PublicMarketSignalBatchV1 batchA() {
    return new PublicMarketSignalBatchV1(
        "equity:a",
        Arrays.asList(
            signal(
                "source-a-1",
                "market-a",
                Optional.of("mod-a:ore"),
                PublicMarketSignalKindV1.COMMODITY_DEFICIT),
            signal(
                "source-a-2",
                "market-b",
                Optional.empty(),
                PublicMarketSignalKindV1.CAMPAIGN_EVENT)));
  }

  private static PublicMarketSignalBatchV1 batchB() {
    return new PublicMarketSignalBatchV1(
        "equity:b",
        Collections.singletonList(
            signal(
                "source-b",
                "market-c",
                Optional.empty(),
                PublicMarketSignalKindV1.FACTION_HOSTILITY)));
  }

  private static PublicMarketSignalV1 signal(
      String sourceId,
      String marketId,
      Optional<String> relatedCommodityId,
      PublicMarketSignalKindV1 kind) {
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        kind,
        sourceId,
        DAY,
        marketId,
        "hegemony",
        relatedCommodityId,
        RatePpm.ofPpm(-5_000L),
        RateBps.ofMinorUnits(-20_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(800_000L),
        5);
  }

  private static Map<String, Object> signalAt(Map<String, Object> root, int index) {
    return asMap(asList(asMap(asList(root.get("batches")).get(0)).get("signals")).get(index));
  }

  private static void assertStrictFailure(String response) {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPublicMarketSignalAdapter.parseResponse(response));
  }

  private static Fixture fixture() {
    MarketFixture marketFixture =
        new MarketFixture(
            "market-a",
            Collections.singletonList(commodity("ore", "mod-a", 2, 0)),
            Collections.singletonList(
                new GameMarketConditionObservation(
                        "recent_unrest",
                        "unrest-a",
                        "vanilla",
                        Collections.singletonList("ore"),
                        Collections.emptyList())
                    .withProjectedSourceHash(projectedHash('c'))));
    Fixture fixture = fixture(Collections.singletonList(marketFixture), false);
    GamePriceUpdateObservation update =
        new GamePriceUpdateObservation(
                "market-a",
                "ore",
                GamePriceUpdateObservation.StateV1.EXPENSIVE,
                OptionalLong.of(100_000L),
                OptionalLong.of(120_000L),
                OptionalLong.of(1_000L),
                OptionalLong.of(500L),
                DAY)
            .withProjectedSourceHash(projectedHash('d'));
    return new Fixture(
        fixture.snapshot,
        fixture.projections,
        new GamePublicEventObservation(
            "catastrophic_failure",
            "event-price",
            "",
            "market-a",
            FACTION,
            Collections.singletonList("ore"),
            Collections.singletonList(update)));
  }

  private static Fixture fixture(List<MarketFixture> markets, boolean disrupted) {
    List<EconomySectorClassificationV1> classifications =
        new ArrayList<EconomySectorClassificationV1>();
    List<GameMarketObservation> observations = new ArrayList<GameMarketObservation>();
    for (MarketFixture market : markets) {
      classifications.add(classification(market.marketId));
      observations.add(observation(market, disrupted));
    }
    EconomySectorClassificationBatchV1 classificationBatch =
        new EconomySectorClassificationBatchV1(classifications);
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService().project(classificationBatch, DAY);
    GameEconomySnapshot snapshot =
        new GameEconomySnapshot(
            identity(),
            1,
            observations.size(),
            0,
            0,
            0,
            0,
            0,
            Collections.singletonList("vanilla"),
            observations.size(),
            1,
            observations.size(),
            Collections.singletonList("heavy-industry"),
            observations,
            classificationBatch);
    return new Fixture(
        snapshot,
        projections,
        new GamePublicEventObservation(
            "unknown_event", "event-empty", "", "", "", Collections.emptyList()));
  }

  private static EconomySectorClassificationV1 classification(String marketId) {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            marketId,
            FACTION,
            "heavy-industry",
            Optional.of("Heavy Industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            OptionalLong.of(0L),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList());
    return EconomySectorClassificationV1.classified(
        observation,
        new EconomySectorDefinitionV1("manufacturing", EconomySectorRoleV1.MANUFACTURING),
        "rule-manufacturing",
        Collections.singletonList("rule-manufacturing"),
        EconomyAggregationKeyV1.forFactionSector(FACTION, "manufacturing"));
  }

  private static GameMarketObservation observation(MarketFixture market, boolean disrupted) {
    GameIndustryObservation industry =
        new GameIndustryObservation(
            "heavy-industry",
            "Heavy Industry",
            "vanilla",
            Collections.emptyList(),
            true,
            false,
            false,
            !disrupted,
            disrupted,
            false,
            false,
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            disrupted ? OptionalLong.of(1_000L) : OptionalLong.of(0L),
            Collections.singletonList("ore"),
            Collections.emptyList());
    List<GameCommodityObservation> commodities = new ArrayList<GameCommodityObservation>();
    for (CommodityFixture commodity : market.commodities) {
      commodities.add(
          new GameCommodityObservation(
              commodity.id,
              commodity.id,
              commodity.sourceModId,
              Collections.emptyList(),
              commodity.deficit,
              10,
              0,
              0L,
              100_000L,
              120_000L,
              80_000L,
              0,
              0,
              commodity.deficit,
              commodity.excess,
              false,
              true,
              false));
    }
    return new GameMarketObservation(
        market.marketId,
        market.marketId,
        FACTION,
        FACTION,
        5,
        false,
        OptionalLong.of(8_000L),
        OptionalLong.of(1_000L),
        OptionalLong.of(10_000L),
        OptionalLong.of(2_000L),
        OptionalLong.of(1_500L),
        OptionalLong.of(500L),
        Collections.emptyList(),
        Collections.singletonList("Heavy Industry"),
        Collections.singletonList("heavy-industry"),
        commodities.size(),
        Collections.singletonList(industry),
        commodities,
        market.conditions);
  }

  private static GameRuntimeIdentity identity() {
    return new GameRuntimeIdentity(
        "0.98a-RC8", "Cycle 1", "player", "player", "seed", "normal", false);
  }

  private static CommodityFixture commodity(
      String id, String sourceModId, int deficit, int excess) {
    return new CommodityFixture(id, sourceModId, deficit, excess);
  }

  private static Map<String, Object> strictObject(String source) {
    return StrictJson.parseObject(source);
  }

  private static Map<String, Object> onlyMap(Map<String, Object> parent, String field) {
    return asMap(asList(parent.get(field)).get(0));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> asList(Object value) {
    return (List<Object>) value;
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private static String projectedHash(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static final class Fixture {
    private final GameEconomySnapshot snapshot;
    private final EconomyCompanyProjectionBatchV1 projections;
    private final GamePublicEventObservation event;

    private Fixture(
        GameEconomySnapshot snapshot,
        EconomyCompanyProjectionBatchV1 projections,
        GamePublicEventObservation event) {
      this.snapshot = snapshot;
      this.projections = projections;
      this.event = event;
    }
  }

  private static final class MarketFixture {
    private final String marketId;
    private final List<CommodityFixture> commodities;
    private final List<GameMarketConditionObservation> conditions;

    private MarketFixture(
        String marketId,
        List<CommodityFixture> commodities,
        List<GameMarketConditionObservation> conditions) {
      this.marketId = marketId;
      this.commodities = commodities;
      this.conditions = conditions;
    }
  }

  private static final class CommodityFixture {
    private final String id;
    private final String sourceModId;
    private final int deficit;
    private final int excess;

    private CommodityFixture(String id, String sourceModId, int deficit, int excess) {
      this.id = id;
      this.sourceModId = sourceModId;
      this.deficit = deficit;
      this.excess = excess;
    }
  }
}
