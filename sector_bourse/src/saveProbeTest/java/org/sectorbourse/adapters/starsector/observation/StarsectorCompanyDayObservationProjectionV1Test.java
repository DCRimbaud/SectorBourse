/*
 * 测试职责：验证 ABI138 公司日观察请求编码、严格响应闭合、wire 字段和失败映射。
 * 边界：只使用不可变观察与假原生响应，不启动游戏、不加载 DLL 或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.RatePpm;

class StarsectorCompanyDayObservationProjectionV1Test {
  @Test
  void encodesRawObservationCoverageAndReturnsClosedWireObject() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(
            request -> {
              captured.set(request);
              return assembledResponse(12L, true);
            });

    String output =
        projection.project(
            capture(),
            Collections.singletonList(lifecycleState()),
            CompanyCatalogV1.empty(),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            12L,
            Optional.empty());

    assertTrue(captured.get().contains("\"operation\":\"ASSEMBLE_COMPANY_DAY_OBSERVATION\""));
    assertTrue(captured.get().contains("\"visibleMarketCount\":1"));
    assertTrue(captured.get().contains("\"failedCommodityCount\":0"));
    assertTrue(captured.get().contains("\"coveredMarketIds\":[\"market-b\",\"market-a\"]"));
    assertTrue(captured.get().contains("\"missingMarketIds\":[\"market-a\"]"));
    assertTrue(captured.get().contains("\"shutdownLedgerLastGameDay\":null"));
    assertTrue(captured.get().contains("\"projectionPolicy\":"));
    assertTrue(captured.get().contains("\"incomeMinorUnits\":30000"));
    assertFalse(captured.get().contains("\"marketTotal\""));

    Map<String, Object> observation = StrictJson.parseObject(output);
    assertEquals(
        Arrays.asList("gameDay", "catalogJson", "batch", "policy", "shutdownEvidence"),
        new ArrayList<String>(observation.keySet()));
    assertEquals(Long.valueOf(12L), observation.get("gameDay"));
    assertEquals(
        "market-a:heavyindustry",
        ((Map<?, ?>) ((List<?>) observation.get("shutdownEvidence")).get(0)).get("facilityId"));
  }

  @Test
  void acceptsAbsentOptionalShutdownEvidenceAndRejectsMalformedPayloads() {
    String absent = assembledResponse(12L, false);
    Map<String, Object> output =
        StrictJson.parseObject(
            StarsectorCompanyDayObservationProjectionV1.parseResponse(absent, 12L));
    assertFalse(output.containsKey("shutdownEvidence"));

    String extra =
        assembledResponse(12L, true)
            .replace("\"companyDayObservation\":", "\"extra\":true,\"companyDayObservation\":");
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCompanyDayObservationProjectionV1.parseResponse(extra, 12L));

    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyDayObservationProjectionV1.parseResponse(
                assembledResponse(12L, true), 13L));

    String overflow =
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
            + "\"diagnosticCode\":\"SXB-EQUITY-PROJECTION-OVERFLOW\","
            + "\"classification\":null,\"companyDayObservation\":null}";
    ArithmeticException overflowFailure =
        assertThrows(
            ArithmeticException.class,
            () -> StarsectorCompanyDayObservationProjectionV1.parseResponse(overflow, 12L));
    assertEquals("SXB-EQUITY-PROJECTION-OVERFLOW", overflowFailure.getMessage());

    String invalid =
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
            + "\"diagnosticCode\":\"SXB-ECONOMY-OBSERVATION-INPUT\","
            + "\"classification\":null,\"companyDayObservation\":null}";
    IllegalArgumentException invalidFailure =
        assertThrows(
            IllegalArgumentException.class,
            () -> StarsectorCompanyDayObservationProjectionV1.parseResponse(invalid, 12L));
    assertEquals("SXB-ECONOMY-OBSERVATION-INPUT", invalidFailure.getMessage());

    String initializationExtra =
        initializedResponse(12L)
            .replace("\"classification\":", "\"extra\":true,\"classification\":");
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyDayObservationProjectionV1.parseInitializationResponse(
                initializationExtra, 12L));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyDayObservationProjectionV1.parseInitializationResponse(
                initializedResponse(12L), 13L));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyDayObservationProjectionV1.parseInitializationResponse(
                initializedResponse(12L)
                    .replace("\"classification\":null", "\"classification\":{}"),
                12L));

    Map<String, Object> missingEvidenceRoot = new LinkedHashMap<String, Object>();
    missingEvidenceRoot.put("schemaVersion", Long.valueOf(1L));
    missingEvidenceRoot.put("status", "INITIALIZED");
    missingEvidenceRoot.put("diagnosticCode", null);
    missingEvidenceRoot.put("classification", null);
    missingEvidenceRoot.put("companyDayObservation", observation(12L, false));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyDayObservationProjectionV1.parseInitializationResponse(
                LiveRuntimeJsonWriteV1.write(missingEvidenceRoot), 12L));

    Map<String, Object> emptyEvidenceObservation = observation(12L, true);
    emptyEvidenceObservation.put("shutdownEvidence", Collections.emptyList());
    Map<String, Object> emptyEvidenceRoot = new LinkedHashMap<String, Object>();
    emptyEvidenceRoot.put("schemaVersion", Long.valueOf(1L));
    emptyEvidenceRoot.put("status", "INITIALIZED");
    emptyEvidenceRoot.put("diagnosticCode", null);
    emptyEvidenceRoot.put("classification", null);
    emptyEvidenceRoot.put("companyDayObservation", emptyEvidenceObservation);
    Map<String, Object> emptyEvidence =
        StrictJson.parseObject(
            StarsectorCompanyDayObservationProjectionV1.parseInitializationResponse(
                LiveRuntimeJsonWriteV1.write(emptyEvidenceRoot), 12L));
    assertEquals(Collections.emptyList(), emptyEvidence.get("shutdownEvidence"));
  }

  @Test
  void initializationEncodesClassifiedBatchAndReturnsWireObject() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(
            request -> {
              captured.set(request);
              return initializedResponse(12L);
            });

    GameEconomySnapshot economy =
        capture().withClassification(StarsectorEconomyClassifierAdapterTest.expectedBatch());
    String result =
        projection.assembleInitialization(
            economy,
            CompanyCatalogV1.empty(),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            12L,
            Optional.empty());

    assertTrue(captured.get().contains("\"operation\":\"ASSEMBLE_COMPANY_DAY_INITIALIZATION\""));
    assertTrue(captured.get().contains("\"observation\":{"));
    assertTrue(captured.get().contains("\"classification\":{"));
    assertTrue(captured.get().contains("\"classificationHash\":"));
    assertTrue(captured.get().contains("\"catalog\":[]"));
    assertTrue(captured.get().contains("\"projectionPolicy\":"));
    assertTrue(captured.get().contains("\"bootstrapFallback\":null"));
    assertFalse(captured.get().contains("\"markets\":"));
    assertFalse(captured.get().contains("\"companyStates\""));
    assertFalse(captured.get().contains("\"shutdownLedgerLastGameDay\""));
    Map<String, Object> observation = StrictJson.parseObject(result);
    assertEquals(Long.valueOf(12L), observation.get("gameDay"));
    assertEquals(
        "market-a:heavyindustry",
        ((Map<?, ?>) ((List<?>) observation.get("shutdownEvidence")).get(0)).get("facilityId"));
  }

  @Test
  void initializationEncodesFallbackSelectionWithoutLocalBatchAssembly() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(
            request -> {
              captured.set(request);
              return initializedResponse(12L);
            });
    CompanyIdentityV1 company =
        CompanyIdentityV1.fromCanonicalFields(
            repeat('f', 64),
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.fallback",
            Optional.empty());
    StarsectorCompanyDayObservationProjectionV1.BootstrapFallbackV1 fallback =
        new StarsectorCompanyDayObservationProjectionV1.BootstrapFallbackV1(
            company, "market-a", repeat('a', 64), false);
    GameEconomySnapshot economy =
        capture().withClassification(StarsectorEconomyClassifierAdapterTest.expectedBatch());

    String output =
        projection.assembleInitialization(
            economy,
            CompanyCatalogV1.empty(),
            EconomyCompanyProjectionPolicyV1.defaultPolicy(),
            12L,
            Optional.of(fallback));

    assertTrue(captured.get().contains("\"bootstrapFallback\":{"));
    assertTrue(captured.get().contains("\"aggregationKind\":\"FACTION_SECTOR_CONSORTIUM\""));
    assertTrue(captured.get().contains("\"factionId\":\"hegemony\""));
    assertTrue(captured.get().contains("\"normalizedSector\":\"heavy_industry\""));
    assertTrue(captured.get().contains("\"independentMarketId\":null"));
    assertTrue(captured.get().contains("\"marketId\":\"market-a\""));
    assertTrue(captured.get().contains("\"sourceEvidenceHash\":\"" + repeat('a', 64) + "\""));
    assertTrue(captured.get().contains("\"playerOwned\":false"));
    assertEquals(
        "market-a:heavyindustry",
        ((Map<?, ?>) ((List<?>) StrictJson.parseObject(output).get("shutdownEvidence")).get(0))
            .get("facilityId"));
  }

  private static StarsectorEconomyObserver.CaptureV1 capture() {
    GameMarketObservation market =
        new GameMarketObservation(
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
            0,
            Collections.singletonList(
                new GameIndustryObservation(
                    "heavyindustry",
                    "Heavy Industry",
                    "core",
                    Collections.<String>emptyList(),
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
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList(),
                    OptionalLong.of(500L),
                    OptionalLong.of(300L))),
            Collections.<GameCommodityObservation>emptyList());
    return new StarsectorEconomyObserver.CaptureV1(
        new GameRuntimeIdentity("0.98a", "cycle 1", "Player", "Player", "seed", "normal", false),
        2,
        1,
        0,
        0,
        0,
        0,
        0,
        Collections.singletonList("core"),
        1,
        1,
        0,
        Collections.singletonList("heavyindustry"),
        Collections.singletonList(market));
  }

  private static CompanyLifecycleStateV1 lifecycleState() {
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            repeat('f', 64),
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.c123456789012345678901234",
            Optional.empty());
    return CompanyLifecycleStateV1.fromAuthoritativeFields(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.PARTIAL_HISTORY,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        false,
        1L,
        1,
        1,
        0,
        0,
        0,
        0,
        10L,
        Optional.<String>empty(),
        repeat('a', 64),
        repeat('b', 64),
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        100L,
        Arrays.asList("market-b", "market-a"),
        Collections.<org.sectorbourse.contracts.company.CompanyMarketObservationV1>emptyList(),
        Collections.singleton("market-a"),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        repeat('c', 64),
        repeat('d', 64));
  }

  private static String assembledResponse(long gameDay, boolean includeShutdownEvidence) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "ASSEMBLED");
    root.put("diagnosticCode", null);
    root.put("classification", null);
    root.put("companyDayObservation", observation(gameDay, includeShutdownEvidence));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static String initializedResponse(long gameDay) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("schemaVersion", Long.valueOf(1L));
    root.put("status", "INITIALIZED");
    root.put("diagnosticCode", null);
    root.put("classification", null);
    root.put("companyDayObservation", observation(gameDay, true));
    return LiveRuntimeJsonWriteV1.write(root);
  }

  private static Map<String, Object> observation(long gameDay, boolean includeShutdownEvidence) {
    Map<String, Object> observation = new LinkedHashMap<String, Object>();
    observation.put("gameDay", Long.valueOf(gameDay));
    observation.put("catalogJson", "{\"entries\":[]}");
    observation.put("batch", batch());
    observation.put("policy", policy());
    if (includeShutdownEvidence) {
      Map<String, Object> evidence = new LinkedHashMap<String, Object>();
      evidence.put("facilityId", "market-a:heavyindustry");
      evidence.put("monthlyIncomeMinorUnits", Long.valueOf(30_000L));
      evidence.put("remainingDisruptedDaysMilli", Long.valueOf(60_000L));
      evidence.put("permanentDamageMinorUnits", Long.valueOf(500L));
      evidence.put("restartCostMinorUnits", Long.valueOf(300L));
      evidence.put("functional", Boolean.TRUE);
      evidence.put("disrupted", Boolean.FALSE);
      observation.put("shutdownEvidence", Collections.singletonList(evidence));
    }
    return observation;
  }

  private static Map<String, Object> batch() {
    Map<String, Object> batch = new LinkedHashMap<String, Object>();
    batch.put("scanId", "company-scan-12-abcdef0123456789abcdef01");
    batch.put("idempotencyKey", "company-scan-12-0-true-abcdef0123456789abcdef01");
    batch.put("captureSequence", Long.valueOf(0L));
    batch.put("gameDay", Long.valueOf(12L));
    batch.put("scanStatus", "COMPLETE");
    batch.put("adapterEnabled", Boolean.TRUE);
    batch.put("baselineReady", Boolean.TRUE);
    batch.put("environmentGeneration", Long.valueOf(1L));
    batch.put("sourceObservationHash", repeat('e', 64));
    batch.put("observations", Collections.<Object>emptyList());
    batch.put("deletionEvidenceMarketIds", Collections.singletonList("market-c"));
    return batch;
  }

  private static Map<String, Object> policy() {
    Map<String, Object> policy = new LinkedHashMap<String, Object>();
    policy.put("schemaVersion", Long.valueOf(1L));
    policy.put("canonicalEncodingVersion", Long.valueOf(1L));
    policy.put("policyVersion", "company-day-abi-v1");
    policy.put("companyListingMinCompleteScans", Long.valueOf(2L));
    policy.put("companyListingMinEconomicFlowProxy", Long.valueOf(100L));
    policy.put("companyListingMinAssetProxy", Long.valueOf(200L));
    policy.put("companyListingMinSectorCoveragePpm", Long.valueOf(500_000L));
    policy.put("independentMarketSplitEnabled", Boolean.TRUE);
    policy.put("independentMarketSplitMinMarketCount", Long.valueOf(1L));
    policy.put("independentMarketSplitMinCoveragePpm", Long.valueOf(600_000L));
    policy.put("independentMarketSplitMinEconomicFlowProxy", Long.valueOf(200L));
    policy.put("independentMarketSplitMinAssetProxy", Long.valueOf(300L));
    policy.put("tombstoneConsecutiveCompleteMissingScans", Long.valueOf(2L));
    policy.put("ownershipResolutionStableScans", Long.valueOf(2L));
    policy.put("rebirthConsecutiveCompleteScans", Long.valueOf(2L));
    policy.put("partialHistoryMinValidScans", Long.valueOf(1L));
    policy.put("matureHistoryMinValidScans", Long.valueOf(2L));
    policy.put("staleAfterGameDays", Long.valueOf(3L));
    policy.put("suspensionCoverageThresholdPpm", Long.valueOf(400_000L));
    policy.put("delistReviewCoverageThresholdPpm", Long.valueOf(250_000L));
    policy.put("delistReviewConsecutiveCompleteScans", Long.valueOf(2L));
    return policy;
  }

  private static String repeat(char value, int count) {
    return new String(new char[count]).replace('\0', value);
  }
}
