/*
 * 职责：验证 ABI90 公司生命周期请求编码、ABI24 替换体还原和畸形响应拒绝。
 * 边界：只使用纯值公司状态与假原生响应，不加载 native DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;

class StarsectorProductIndexDefinitionProjectionV1Test {
  @Test
  void serializesPolicyAndRawCompanyLifecycleFacts() {
    ProductIndexDefinitionPolicyV1 policy =
        new ProductIndexDefinitionPolicyV1(false, true, false, 3, 7, 0);
    CompanyLifecycleStateV1 company = company();
    String request =
        StarsectorProductIndexDefinitionProjectionV1.requestJson(
            Collections.singletonList(company), policy);

    assertTrue(request.contains("\"compositeEnabled\":false"));
    assertTrue(request.contains("\"industryEnabled\":true"));
    assertTrue(request.contains("\"minimumGroupComponents\":3"));
    assertTrue(request.contains("\"maximumIndustryIndices\":7"));
    assertTrue(request.contains("\"companyId\":\"" + company.identity().companyId() + "\""));
    assertTrue(request.contains("\"normalizedSector\":\"REFINING\""));
    assertTrue(request.contains("\"factionId\":\"hegemony\""));
    assertTrue(request.contains("\"listed\":true"));
    assertTrue(request.contains("\"marketExistence\":\"PRESENT\""));
    assertTrue(request.contains("\"instrumentLifecycle\":\"ACTIVE\""));
    assertTrue(request.contains("\"observationQuality\":\"VALID\""));
    assertTrue(request.contains("\"hasBlockers\":false"));
    assertTrue(request.contains("\"economicFlowProxy\":100"));
  }

  @Test
  void parsesCanonicalReplacementBodyAndRejectsMalformedPayloads() {
    assertEquals(
        "{\"indices\":[]}",
        StarsectorProductIndexDefinitionProjectionV1.parseResponse(
            "{\"schemaVersion\":1,\"status\":\"PLANNED\",\"diagnosticCode\":null,"
                + "\"bodyJson\":\"{\\\"indices\\\":[]}\"}"));
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorProductIndexDefinitionProjectionV1.parseResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-PRODUCT-INDEX-INPUT\","
                        + "\"bodyJson\":null}"));
    assertEquals("SXB-PRODUCT-INDEX-INPUT", diagnostic.getMessage());
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorProductIndexDefinitionProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PLANNED\",\"diagnosticCode\":null,"
                    + "\"bodyJson\":\"{\\\"indices\\\":[{\\\"indexId\\\":\\\"x\\\","
                    + "\\\"displayNameKey\\\":\\\"x\\\",\\\"kind\\\":\\\"COMPOSITE\\\","
                    + "\\\"components\\\":[{\\\"instrumentId\\\":\\\"eq.x\\\","
                    + "\\\"weightPpm\\\":0}]}]}\",\"extra\":true}"));
    assertEquals(90, SectorBourseNativeBridge.LIVE_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS);
  }

  private static CompanyLifecycleStateV1 company() {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "REFINING",
            Optional.of("jangala"),
            0L,
            "company.jangala");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "jangala",
            "jangala:1",
            sha('a'),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "REFINING",
            true,
            RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
            100L,
            100L,
            true,
            true,
            0L,
            false);
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.COLD_START,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        true,
        1L,
        1,
        1,
        0,
        0,
        1,
        0,
        1L,
        Optional.of(sha('b')),
        sha('c'),
        sha('d'),
        RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
        100L,
        100L,
        Collections.singletonList("jangala"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        sha('e'));
  }

  private static String sha(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
