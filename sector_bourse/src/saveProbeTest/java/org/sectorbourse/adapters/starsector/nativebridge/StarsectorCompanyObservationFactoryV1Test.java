/*
 * 职责：验证 ABI91 请求字段、观察/批次严格还原、诊断传播和畸形响应拒绝。
 * 边界：只使用确定性纯值投影与假原生响应，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

class StarsectorCompanyObservationFactoryV1Test {
  @Test
  void serializesRawProjectionAndRestoresObservation() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyObservationFactoryV1 port =
        new StarsectorCompanyObservationFactoryV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    EconomyCompanyProjectionBatchV1 projections = projections();

    java.util.List<CompanyMarketObservationV1> observations =
        port.observations(projections.companies().get(0));

    assertTrue(captured.get().contains("\"operation\":\"PROJECT\""));
    assertTrue(captured.get().contains("\"factionId\":\"hegemony\""));
    assertTrue(captured.get().contains("\"marketId\":\"market-a\""));
    assertTrue(captured.get().contains("\"classificationHash\":"));
    assertTrue(captured.get().contains("\"playerOwned\":false"));
    assertEquals(1, observations.size());
    assertEquals(
        "a3e8bb6154e7db15c231e5ed723dc6eb86e389cda1bfb195f84a49197cb98315",
        observations.get(0).marketFingerprintHash());
    assertEquals("eqm-a3e8bb6154e7db15c231e5ed", observations.get(0).marketInstanceId());
  }

  @Test
  void serializesBatchAndFallbackRequestsAndRestoresClosedBatches() {
    EconomyCompanyProjectionBatchV1 projections = projections();
    Set<String> expected = new TreeSet<String>();
    expected.add("market-a");
    expected.add("market-b");
    AtomicReference<String> batchRequest = new AtomicReference<String>();
    StarsectorCompanyObservationFactoryV1 batchPort =
        new StarsectorCompanyObservationFactoryV1(
            request -> {
              batchRequest.set(request);
              return batchResponse();
            });

    CompanyObservationBatchV1 batch = batchPort.create(projections, 12L, 0L, false, expected);

    assertTrue(batchRequest.get().contains("\"operation\":\"CREATE_BATCH\""));
    assertTrue(batchRequest.get().contains("\"expectedMarketIds\":[\"market-a\",\"market-b\"]"));
    assertEquals(CompanyScanStatus.COMPLETE, batch.scanStatus());
    assertEquals("company-scan-12-6baf60f2e17f351715d49dad", batch.scanId());
    assertEquals(Collections.singleton("market-b"), batch.deletionEvidenceMarketIds());

    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "heavy_industry",
            Optional.of("market-a"),
            0L,
            "sxb.company.observation.fallback");
    AtomicReference<String> fallbackRequest = new AtomicReference<String>();
    StarsectorCompanyObservationFactoryV1 fallbackPort =
        new StarsectorCompanyObservationFactoryV1(
            request -> {
              fallbackRequest.set(request);
              return fallbackResponse();
            });
    CompanyObservationBatchV1 fallback =
        fallbackPort.createFallback(
            identity,
            "market-a",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            false,
            12L,
            false);
    assertTrue(fallbackRequest.get().contains("\"operation\":\"CREATE_FALLBACK\""));
    assertTrue(
        fallbackRequest.get().contains("\"aggregationKind\":\"INDEPENDENT_MARKET_COMPANY\""));
    assertEquals(
        "663ba89bd91f15c53575314728b99acfea03f624dc3b43f1d6acebdf81c4e8a0",
        fallback.sourceObservationHash());
    assertEquals("fallback-scan-12-663ba89bd91f15c535753147", fallback.scanId());
  }

  @Test
  void propagatesDiagnosticsAndRejectsUnknownOrMismatchedPayloads() {
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorCompanyObservationFactoryV1.parseObservationsResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-COMPANY-OBSERVATION-INPUT\","
                        + "\"observations\":null,\"batch\":null}"));
    assertEquals("SXB-COMPANY-OBSERVATION-INPUT", diagnostic.getMessage());
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyObservationFactoryV1.parseObservationsResponse(
                projectedResponse().replace("\"batch\":null", "\"batch\":null,\"extra\":true")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyObservationFactoryV1.parseObservationsResponse(
                projectedResponse().replace("1000000", "1000001")));
    assertEquals(91, SectorBourseNativeBridge.LIVE_OPERATION_EVALUATE_COMPANY_OBSERVATION_FACTORY);
  }

  private static EconomyCompanyProjectionBatchV1 projections() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "hegemony",
            "heavy-industry",
            Optional.of("heavy-industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(100L),
            OptionalLong.of(20L),
            OptionalLong.of(0L),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList());
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("heavy_industry", EconomySectorRoleV1.MANUFACTURING),
            "rule-heavy_industry",
            Collections.singletonList("rule-heavy_industry"),
            EconomyAggregationKeyV1.forFactionSector("hegemony", "heavy_industry"));
    return new EconomyCompanyProjectionService()
        .project(
            new EconomySectorClassificationBatchV1(Collections.singletonList(classification)), 12L);
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"observations\":["
        + observationJson()
        + "],\"batch\":null}";
  }

  private static String batchResponse() {
    return "{\"schemaVersion\":1,\"status\":\"CREATED\",\"diagnosticCode\":null,"
        + "\"observations\":null,\"batch\":{\"scanId\":"
        + "\"company-scan-12-6baf60f2e17f351715d49dad\",\"idempotencyKey\":"
        + "\"company-scan-12-0-false-6baf60f2e17f351715d49dad\","
        + "\"captureSequence\":0,\"gameDay\":12,\"scanStatus\":\"COMPLETE\","
        + "\"adapterEnabled\":true,\"baselineReady\":false,\"environmentGeneration\":1,"
        + "\"sourceObservationHash\":\"6baf60f2e17f351715d49dad678b2d8818b9b754ae4bbf02a08d95cfcfdf5535\","
        + "\"observations\":["
        + observationJson()
        + "],\"deletionEvidenceMarketIds\":[\"market-b\"]}}";
  }

  private static String fallbackResponse() {
    return "{\"schemaVersion\":1,\"status\":\"CREATED\",\"diagnosticCode\":null,"
        + "\"observations\":null,\"batch\":{\"scanId\":"
        + "\"fallback-scan-12-663ba89bd91f15c535753147\",\"idempotencyKey\":"
        + "\"fallback-scan-12-false\",\"captureSequence\":0,\"gameDay\":12,"
        + "\"scanStatus\":\"COMPLETE\",\"adapterEnabled\":true,\"baselineReady\":false,"
        + "\"environmentGeneration\":1,\"sourceObservationHash\":"
        + "\"663ba89bd91f15c53575314728b99acfea03f624dc3b43f1d6acebdf81c4e8a0\","
        + "\"observations\":[{\"marketId\":\"market-a\","
        + "\"marketInstanceId\":\"eqm-aaaaaaaaaaaaaaaaaaaaaaaa\","
        + "\"marketFingerprintHash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
        + "\"ownerFactionId\":\"hegemony\",\"ownership\":\"NPC\",\"visibility\":\"VISIBLE\","
        + "\"normalizedSector\":\"heavy_industry\",\"sectorClassified\":true,"
        + "\"coveragePpm\":1000000,\"economicFlowProxy\":0,\"assetProxy\":0,"
        + "\"readable\":true,\"activeEconomy\":true,\"marketGeneration\":1,"
        + "\"replacementEvidence\":false}],\"deletionEvidenceMarketIds\":[]}}";
  }

  private static String observationJson() {
    return "{\"marketId\":\"market-a\",\"marketInstanceId\":\"eqm-a3e8bb6154e7db15c231e5ed\","
        + "\"marketFingerprintHash\":\"a3e8bb6154e7db15c231e5ed723dc6eb86e389cda1bfb195f84a49197cb98315\","
        + "\"ownerFactionId\":\"hegemony\",\"ownership\":\"NPC\",\"visibility\":\"VISIBLE\","
        + "\"normalizedSector\":\"heavy_industry\",\"sectorClassified\":true,"
        + "\"coveragePpm\":1000000,\"economicFlowProxy\":100,\"assetProxy\":100,"
        + "\"readable\":true,\"activeEconomy\":true,\"marketGeneration\":1,"
        + "\"replacementEvidence\":false}";
  }
}
