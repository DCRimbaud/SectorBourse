/*
 * 测试职责：验证 ABI126 请求编码、闭合计划/fallback/策略响应解析和畸形协议拒绝。
 * 边界：只使用确定性值对象与注入的原生调用替身，不加载 DLL、不启动游戏或访问存档。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;

class StarsectorNpcEquityBootstrapClientV1Test {
  private static final String HASH_A =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String HASH_B =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
  private static final String HASH_C =
      "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
  private static final String HASH_D =
      "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";

  @Test
  void planEncodesRawFactsAndParsesRustOwnedSelectionEvidence() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              captured.set(request);
              return planResponse();
            });

    NpcEquityBootstrapValuationPolicyV1 valuationPolicy =
        new NpcEquityBootstrapValuationPolicyV1(
            "npc-equity-market-cap-anchor-v4",
            6_300_000_000L,
            20_000_000_000L,
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1");
    StarsectorNpcEquityBootstrapClientV1.PlanResultV1 result =
        client.plan(
            classificationBatch(),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            CompanyCatalogV1.empty(),
            12L,
            valuationPolicy,
            Price.ofRaw(10_000L),
            campaignConfiguration(valuationPolicy));

    assertEquals(126, SectorBourseNativeBridge.LIVE_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP);
    assertTrue(captured.get().contains("\"operation\":\"PLAN\""));
    assertTrue(captured.get().contains("\"permanentDamageMinorUnits\":400"));
    assertTrue(captured.get().contains("\"restartCostMinorUnits\":500"));
    assertTrue(captured.get().contains("\"minimumMarketCapCredits\":6300000000"));
    assertTrue(captured.get().contains("\"fallbackPriceRaw\":10000"));
    assertTrue(captured.get().contains("\"multiInstrumentEnabled\":true"));
    assertTrue(captured.get().contains("\"maximumInstrumentCount\":4"));
    assertTrue(captured.get().contains("\"lotSizeUnits\":100"));
    assertFalse(captured.get().contains("\"policyHash\""));

    assertEquals("equity-bootstrap-v1", result.lifecyclePolicy().policyVersion());
    assertEquals("npc-equity-market-cap-anchor-v4", result.valuationPolicy().policyVersion());
    assertEquals(1, result.plan().selections().size());
    assertEquals(1, result.bootstrapMarkets().size());
    assertEquals(
        100L,
        result.bootstrapMarkets().get(0).instrument().instrumentSpec().lotSizeUnits().units());
    assertTrue(result.plan().primary().fundamentalPriceAvailable());
    assertEquals(6_300_000L, result.plan().primary().referencePrice().raw());
    assertEquals(
        "eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410",
        result.plan().primary().instrumentId());
    assertEquals(HASH_C, result.plan().primary().selectionHash());
    assertEquals(HASH_D, result.plan().planHash());
  }

  @Test
  void fallbackEncodesHostFactsAndReturnsRustSelectedSource() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              captured.set(request);
              return fallbackResponse();
            });
    GameEconomySnapshot economy =
        new GameEconomySnapshot(
            new GameRuntimeIdentity(
                "0.98a", "cycle 1", "player", "hegemony", "seed-a", "normal", false),
            1,
            1,
            0,
            0,
            0,
            0,
            0,
            Collections.emptyList(),
            1,
            1,
            0,
            Collections.singletonList("heavy_industry"),
            Collections.singletonList(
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
                        Collections.emptyList(),
                        Collections.singletonList("heavy_industry"),
                        0,
                        Collections.emptyList(),
                        Collections.emptyList())
                    .withProjectedSources(
                        Collections.emptyList(),
                        Collections.emptyList(),
                        Collections.emptyList(),
                        HASH_A)),
            new EconomySectorClassificationBatchV1(Collections.emptyList()));

    StarsectorNpcEquityBootstrapClientV1.FallbackResultV1 result =
        client.fallback(
            economy, CompanyCatalogV1.empty(), 12L, Price.ofRaw(10_000L), 10_000_000L, 100L);

    assertTrue(captured.get().contains("\"operation\":\"FALLBACK\""));
    assertTrue(captured.get().contains("\"lotSizeUnits\":100"));
    assertTrue(captured.get().contains("\"declaredIndustryIds\":[\"heavy_industry\"]"));
    assertTrue(captured.get().contains("\"playerOwned\":false"));
    assertEquals("market-a", result.source().marketId());
    assertEquals(HASH_A, result.source().sourceEvidenceHash());
    assertFalse(result.plan().primary().fundamentalPriceAvailable());
    assertEquals(10_000L, result.plan().primary().referencePrice().raw());
    assertEquals("equity-bootstrap-v1", result.lifecyclePolicy().policyVersion());
    assertEquals(1, result.bootstrapMarkets().size());
    assertEquals(
        100L,
        result.bootstrapMarkets().get(0).instrument().instrumentSpec().lotSizeUnits().units());
  }

  @Test
  void policyRequestsParseOnlyTheirClosedPayload() {
    StarsectorNpcEquityBootstrapClientV1 valuationClient =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              assertTrue(request.contains("\"operation\":\"VALUATION_POLICY\""));
              return valuationPolicyResponse();
            });
    org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1 valuation =
        valuationClient.valuationPolicy(6_300_000_000L, 20_000_000_000L);
    assertEquals("npc-equity-market-cap-anchor-v4", valuation.policyVersion());
    assertEquals(
        "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1", valuation.policyHash());

    StarsectorNpcEquityBootstrapClientV1 lifecycleClient =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              assertEquals("{\"operation\":\"LIFECYCLE_POLICY\"}", request);
              return lifecyclePolicyResponse();
            });
    org.sectorbourse.contracts.runtime.NpcEquityBootstrapLifecyclePolicyV1 lifecycle =
        lifecycleClient.lifecyclePolicy();
    assertEquals("equity-bootstrap-v1", lifecycle.policyVersion());
    assertEquals(365, lifecycle.staleAfterGameDays());
    assertEquals(HASH_D, lifecycle.policyHash());
  }

  @Test
  void rejectsUnknownFieldsMalformedTypesDiagnosticsAndNativeFailure() {
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapClientV1.parsePlanResponse(
                planResponse()
                    .replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"extra\":true")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapClientV1.parsePlanResponse(
                planResponse().replace("\"selections\":[", "\"selections\":{}," + "\"unused\":[")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapClientV1.parsePlanResponse(
                planResponse().replace(HASH_C, "bad")));
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorNpcEquityBootstrapClientV1.parsePlanResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-NPC-BOOTSTRAP-INPUT\","
                        + "\"lifecyclePolicy\":null,\"valuationPolicy\":null,"
                        + "\"fallbackSource\":null,\"bootstrapMarkets\":null,\"plan\":null}"));
    assertEquals("SXB-NPC-BOOTSTRAP-INPUT", diagnostic.getMessage());

    StarsectorNpcEquityBootstrapClientV1 missing =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              throw new LinkageError("missing native");
            });
    assertThrows(IllegalStateException.class, () -> missing.lifecyclePolicy());
  }

  private static EconomySectorClassificationBatchV1 classificationBatch() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "hegemony",
            "heavy_industry",
            Optional.of("heavy_industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(3_600_000_000L),
            OptionalLong.of(1_200_000_000L),
            OptionalLong.of(60_000L),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            OptionalLong.of(400L),
            OptionalLong.of(500L));
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("heavy_industry", EconomySectorRoleV1.MANUFACTURING),
            "rule-heavy_industry",
            Collections.singletonList("rule-heavy_industry"),
            EconomyAggregationKeyV1.forFactionSector("hegemony", "heavy_industry"));
    return new EconomySectorClassificationBatchV1(Collections.singletonList(classification));
  }

  private static CampaignStartConfigurationV1 campaignConfiguration(
      NpcEquityBootstrapValuationPolicyV1 valuationPolicy) {
    return CampaignStartConfigurationV1.fromRustValidated(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(10_000L),
        true,
        4,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        valuationPolicy.policyVersion(),
        valuationPolicy.minimumMarketCapCredits(),
        valuationPolicy.maximumMarketCapCredits(),
        valuationPolicy.policyHash(),
        HASH_D,
        "{\"fixture\":\"rust-validated-campaign-start\"}");
  }

  private static String planResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PLANNED\",\"diagnosticCode\":null,"
        + "\"lifecyclePolicy\":"
        + lifecyclePolicy()
        + ","
        + "\"valuationPolicy\":"
        + valuationPolicy()
        + ","
        + "\"fallbackSource\":null,\"bootstrapMarkets\":["
        + selectionJson(100L)
        + "],\"plan\":{\"selections\":["
        + selectionJson(1L)
        + "],\"planHash\":\""
        + HASH_D
        + "\"}}";
  }

  private static String fallbackResponse() {
    return "{\"schemaVersion\":1,\"status\":\"FALLBACK_PLANNED\",\"diagnosticCode\":null,"
        + "\"lifecyclePolicy\":"
        + lifecyclePolicy()
        + ",\"valuationPolicy\":null,"
        + "\"fallbackSource\":{\"marketId\":\"market-a\",\"sourceEvidenceHash\":\""
        + HASH_A
        + "\",\"playerOwned\":false},\"bootstrapMarkets\":["
        + fallbackSelectionJson()
        + "],\"plan\":{\"selections\":["
        + fallbackSelectionJson()
        + "],\"planHash\":\""
        + HASH_D
        + "\"}}";
  }

  private static String valuationPolicyResponse() {
    return "{\"schemaVersion\":1,\"status\":\"VALUATION_POLICY_READY\",\"diagnosticCode\":null,"
        + "\"lifecyclePolicy\":null,\"valuationPolicy\":"
        + valuationPolicy()
        + ","
        + "\"fallbackSource\":null,\"bootstrapMarkets\":null,\"plan\":null}";
  }

  private static String lifecyclePolicyResponse() {
    return "{\"schemaVersion\":1,\"status\":\"LIFECYCLE_POLICY_READY\",\"diagnosticCode\":null,"
        + "\"lifecyclePolicy\":"
        + lifecyclePolicy()
        + ",\"valuationPolicy\":null,"
        + "\"fallbackSource\":null,\"bootstrapMarkets\":null,\"plan\":null}";
  }

  private static String valuationPolicy() {
    return "{\"policyVersion\":\"npc-equity-market-cap-anchor-v4\","
        + "\"minimumMarketCapCredits\":6300000000,\"maximumMarketCapCredits\":20000000000,"
        + "\"policyHash\":\"3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1\"}";
  }

  private static String lifecyclePolicy() {
    return "{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
        + "\"policyVersion\":\"equity-bootstrap-v1\","
        + "\"companyListingMinCompleteScans\":1,"
        + "\"companyListingMinEconomicFlowProxy\":0,\"companyListingMinAssetProxy\":0,"
        + "\"companyListingMinSectorCoveragePpm\":1000000,"
        + "\"independentMarketSplitEnabled\":false,"
        + "\"independentMarketSplitMinMarketCount\":2,"
        + "\"independentMarketSplitMinCoveragePpm\":1000000,"
        + "\"independentMarketSplitMinEconomicFlowProxy\":0,"
        + "\"independentMarketSplitMinAssetProxy\":0,"
        + "\"tombstoneConsecutiveCompleteMissingScans\":2,"
        + "\"ownershipResolutionStableScans\":1,\"rebirthConsecutiveCompleteScans\":2,"
        + "\"partialHistoryMinValidScans\":1,\"matureHistoryMinValidScans\":2,"
        + "\"staleAfterGameDays\":365,\"suspensionCoverageThresholdPpm\":500000,"
        + "\"delistReviewCoverageThresholdPpm\":200000,"
        + "\"delistReviewConsecutiveCompleteScans\":2,\"policyHash\":\""
        + HASH_D
        + "\"}";
  }

  private static String fallbackSelectionJson() {
    return selectionJson(100L)
        .replace("\"referencePriceRaw\":6300000", "\"referencePriceRaw\":10000")
        .replace("\"fundamentalPriceAvailable\":true", "\"fundamentalPriceAvailable\":false");
  }

  private static String selectionJson(long lotSizeUnits) {
    return "{\"instrument\":{"
        + "\"company\":{\"companyId\":\"5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f\","
        + "\"aggregationKind\":\"FACTION_SECTOR_CONSORTIUM\",\"factionId\":\"hegemony\","
        + "\"normalizedSector\":\"manufacturing\",\"independentMarketId\":null,"
        + "\"generation\":0,\"displayNameKey\":\"sxb.company.equity.fallback\","
        + "\"catalogOrigin\":null},"
        + "\"instrumentSpec\":{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
        + "\"instrumentId\":\"eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410\","
        + "\"kind\":\"STOCK\",\"code\":\"HEG\",\"lotSizeUnits\":"
        + lotSizeUnits
        + ",\"tickSize\":100,"
        + "\"expiryDay\":null,\"settlementMode\":\"NONE\","
        + "\"marginPolicyId\":\"cash-equity-v1\","
        + "\"liquidityPolicyId\":\"npc-equity-depth-v1\","
        + "\"displayNameKey\":\"sxb.company.equity.c582e87b11ef28961cda0c815\","
        + "\"status\":\"ACTIVE\",\"terminationPolicyId\":null,"
        + "\"instrumentSpecHash\":\""
        + HASH_B
        + "\"},"
        + "\"listingGameDay\":12,\"linkHash\":\""
        + HASH_A
        + "\"},"
        + "\"referencePriceRaw\":6300000,\"sharesOutstandingUnits\":10000000,"
        + "\"liquidityPolicy\":{\"dailyLiquidityRatePpm\":10000,"
        + "\"totalSpreadRatePpm\":10000,\"maximumDailyVolumeUnits\":1000000000},"
        + "\"fundamentalPriceAvailable\":true,"
        + "\"companyEvidenceHash\":\""
        + HASH_A
        + "\","
        + "\"valuationEvidenceHash\":\""
        + HASH_B
        + "\","
        + "\"selectionHash\":\""
        + HASH_C
        + "\"}";
  }
}
