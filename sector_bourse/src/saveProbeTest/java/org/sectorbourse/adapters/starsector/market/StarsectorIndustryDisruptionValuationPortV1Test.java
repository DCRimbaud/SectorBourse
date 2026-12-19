/*
 * 职责：验证 ABI106 请求映射、闭合响应解析、失败传播和操作编号。
 * 边界：只在离线测试中使用假原生响应，不加载 DLL 或游戏。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;

class StarsectorIndustryDisruptionValuationPortV1Test {
  private static final String PROJECTION_RESPONSE =
      "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"projection\":{"
          + "\"policyVersion\":\"industry-disruption-cashflow-v1\","
          + "\"facilities\":[{"
          + "\"facilityId\":\"market-a:industry-a\","
          + "\"monthlyIncomeMinorUnits\":30000,"
          + "\"effectiveRemainingDisruptedDaysMilli\":60000,"
          + "\"currentRemainingLostIncomeMinorUnits\":60000,"
          + "\"oneDayIncomeLossMinorUnits\":1000,"
          + "\"sixtyDayIncomeLossMinorUnits\":60000,"
          + "\"oneHundredTwentyDayIncomeLossMinorUnits\":120000,"
          + "\"permanentDamageMinorUnits\":0,"
          + "\"restartCostMinorUnits\":0,"
          + "\"reasons\":[]}],"
          + "\"knownCurrentRemainingLossMinorUnits\":60000,"
          + "\"knownOneDayIncomeLossMinorUnits\":1000,"
          + "\"knownSixtyDayIncomeLossMinorUnits\":60000,"
          + "\"knownOneHundredTwentyDayIncomeLossMinorUnits\":120000,"
          + "\"knownPermanentDamageMinorUnits\":0,"
          + "\"knownRestartCostMinorUnits\":0,"
          + "\"knownTotalExposureMinorUnits\":60000,"
          + "\"completeFacilityCount\":1,"
          + "\"allCurrentRemainingLossKnown\":true,"
          + "\"allScenariosKnown\":true,"
          + "\"allPermanentDamageKnown\":true,"
          + "\"allRestartCostKnown\":true,"
          + "\"fullyComplete\":true},"
          + "\"revaluation\":null,\"projections\":null,\"diagnosticCode\":null}";

  @Test
  void exposesAbi106AndMapsEvidenceIntoStrictProjectionRequest() {
    assertEquals(
        106, SectorBourseNativeBridge.LIVE_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION);
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorIndustryDisruptionValuationPortV1 port =
        new StarsectorIndustryDisruptionValuationPortV1(
            request -> {
              captured.set(request);
              return PROJECTION_RESPONSE;
            });

    IndustryDisruptionProjectionV1 projection =
        port.project(
            Collections.singletonList(
                IndustryDisruptionFacilityEvidenceV1.of(
                    "market-a:industry-a",
                    OptionalLong.of(30_000L),
                    OptionalLong.of(60_000L),
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    false,
                    true)));

    assertEquals(1, projection.facilityCount());
    assertEquals(OptionalLong.of(60_000L), projection.knownTotalExposureMinorUnits());
    assertTrue(projection.fullyComplete());
    var request = StrictJson.parseObject(captured.get());
    assertEquals("PROJECT", request.get("operation"));
    Object evidence = request.get("evidence");
    assertTrue(evidence instanceof java.util.List);
    @SuppressWarnings("unchecked")
    var first = (java.util.Map<String, Object>) ((java.util.List<?>) evidence).get(0);
    assertEquals("market-a:industry-a", first.get("facilityId"));
    assertEquals(Boolean.FALSE, first.get("functional"));
    assertTrue(first.containsKey("permanentDamageMinorUnits"));
    assertEquals(null, first.get("permanentDamageMinorUnits"));
  }

  @Test
  void propagatesStableNativeRejectionWithoutFallback() {
    StarsectorIndustryDisruptionValuationPortV1 port =
        new StarsectorIndustryDisruptionValuationPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"projection\":null,"
                    + "\"revaluation\":null,\"projections\":null,"
                    + "\"diagnosticCode\":\"SXB-DISRUPTION-NEGATIVE\"}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                port.project(
                    Collections.singletonList(
                        IndustryDisruptionFacilityEvidenceV1.of(
                            "facility",
                            OptionalLong.empty(),
                            OptionalLong.empty(),
                            OptionalLong.empty(),
                            OptionalLong.empty(),
                            false,
                            true))));
    assertEquals("SXB-DISRUPTION-NEGATIVE", failure.getMessage());
  }

  @Test
  void rejectsNonCanonicalCompanyProjectionPayload() {
    String invalid =
        "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"projection\":null,"
            + "\"revaluation\":null,\"projections\":[{\"instrumentId\":\"equity:a\","
            + "\"projection\":{},\"extra\":1}],\"diagnosticCode\":null}";
    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () -> StarsectorIndustryDisruptionValuationPortV1.parseCompaniesResponse(invalid));
    assertFalse(failure.getMessage().isEmpty());
  }
}
