/*
 * 职责：验证 ABI106 生成 typed 请求映射、闭合结果解析、失败传播和操作编号。
 * 边界：只在离线测试中使用假 typed 原生响应，不加载 DLL 或游戏。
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
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbIndustryDisruptionValuationCompanyProjectionViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationFacilityValuationViewV1T;
import sxb.protocol.SxbIndustryDisruptionValuationProjectionViewV1T;
import sxb.protocol.SxbOp106EvaluateIndustryDisruptionValuationRequestV1T;
import sxb.protocol.SxbOp106EvaluateIndustryDisruptionValuationResultV1T;

class StarsectorIndustryDisruptionValuationPortV1Test {
  @Test
  void exposesAbi106AndMapsEvidenceIntoGeneratedProjectionRequest() {
    assertEquals(106, LiveOperation.EVALUATE_INDUSTRY_DISRUPTION_VALUATION);
    AtomicReference<SxbOp106EvaluateIndustryDisruptionValuationRequestV1T> captured =
        new AtomicReference<SxbOp106EvaluateIndustryDisruptionValuationRequestV1T>();
    StarsectorIndustryDisruptionValuationPortV1 port =
        new StarsectorIndustryDisruptionValuationPortV1(
            request -> {
              captured.set(request);
              return projectionResponse();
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
    SxbOp106EvaluateIndustryDisruptionValuationRequestV1T request = captured.get();
    assertEquals(
        sxb.protocol.SxbIndustryDisruptionValuationRequestV1KindV1.Project, request.getTag());
    assertEquals(1, request.getEvidence().length);
    assertEquals("market-a:industry-a", request.getEvidence()[0].getFacilityId());
    assertFalse(request.getEvidence()[0].getFunctional());
    assertTrue(request.getEvidence()[0].getHasPermanentDamageMinorUnits());
    assertTrue(request.getEvidence()[0].getPermanentDamageMinorUnitsIsNull());
  }

  @Test
  void propagatesStableTypedRejectionWithoutFallback() {
    StarsectorIndustryDisruptionValuationPortV1 port =
        new StarsectorIndustryDisruptionValuationPortV1(
            request -> {
              ResponseEnvelopeV1T response =
                  GeneratedLiveOperationBindingsV1.response(
                      LiveOperation.EVALUATE_INDUSTRY_DISRUPTION_VALUATION,
                      LiveStatus.INVALID_INPUT,
                      null,
                      new SxbOp106EvaluateIndustryDisruptionValuationResultV1T());
              response.setDiagnosticCode("SXB-DISRUPTION-NEGATIVE");
              return response;
            });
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
    SxbIndustryDisruptionValuationCompanyProjectionViewV1T company =
        new SxbIndustryDisruptionValuationCompanyProjectionViewV1T();
    company.setInstrumentId("equity:a");
    company.setProjection(null);
    SxbOp106EvaluateIndustryDisruptionValuationResultV1T result =
        new SxbOp106EvaluateIndustryDisruptionValuationResultV1T();
    result.setProjections(new SxbIndustryDisruptionValuationCompanyProjectionViewV1T[] {company});
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.EVALUATE_INDUSTRY_DISRUPTION_VALUATION,
            LiveStatus.PROJECTED,
            null,
            result);
    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () -> StarsectorIndustryDisruptionValuationPortV1.companiesResponse(response));
    assertFalse(failure.getMessage().isEmpty());
  }

  private static ResponseEnvelopeV1T projectionResponse() {
    SxbIndustryDisruptionValuationFacilityValuationViewV1T facility =
        new SxbIndustryDisruptionValuationFacilityValuationViewV1T();
    facility.setFacilityId("market-a:industry-a");
    setPresent(
        facility::setHasMonthlyIncomeMinorUnits, facility::setMonthlyIncomeMinorUnits, 30_000L);
    setPresent(
        facility::setHasEffectiveRemainingDisruptedDaysMilli,
        facility::setEffectiveRemainingDisruptedDaysMilli,
        60_000L);
    setPresent(
        facility::setHasCurrentRemainingLostIncomeMinorUnits,
        facility::setCurrentRemainingLostIncomeMinorUnits,
        60_000L);
    setPresent(
        facility::setHasOneDayIncomeLossMinorUnits,
        facility::setOneDayIncomeLossMinorUnits,
        1_000L);
    setPresent(
        facility::setHasSixtyDayIncomeLossMinorUnits,
        facility::setSixtyDayIncomeLossMinorUnits,
        60_000L);
    setPresent(
        facility::setHasOneHundredTwentyDayIncomeLossMinorUnits,
        facility::setOneHundredTwentyDayIncomeLossMinorUnits,
        120_000L);
    setPresent(
        facility::setHasPermanentDamageMinorUnits, facility::setPermanentDamageMinorUnits, 0L);
    setPresent(facility::setHasRestartCostMinorUnits, facility::setRestartCostMinorUnits, 0L);
    facility.setReasons(new String[0]);

    SxbIndustryDisruptionValuationProjectionViewV1T projection =
        new SxbIndustryDisruptionValuationProjectionViewV1T();
    projection.setPolicyVersion("industry-disruption-cashflow-v1");
    projection.setFacilities(
        new SxbIndustryDisruptionValuationFacilityValuationViewV1T[] {facility});
    setPresent(
        projection::setHasKnownCurrentRemainingLossMinorUnits,
        projection::setKnownCurrentRemainingLossMinorUnits,
        60_000L);
    setPresent(
        projection::setHasKnownOneDayIncomeLossMinorUnits,
        projection::setKnownOneDayIncomeLossMinorUnits,
        1_000L);
    setPresent(
        projection::setHasKnownSixtyDayIncomeLossMinorUnits,
        projection::setKnownSixtyDayIncomeLossMinorUnits,
        60_000L);
    setPresent(
        projection::setHasKnownOneHundredTwentyDayIncomeLossMinorUnits,
        projection::setKnownOneHundredTwentyDayIncomeLossMinorUnits,
        120_000L);
    setPresent(
        projection::setHasKnownPermanentDamageMinorUnits,
        projection::setKnownPermanentDamageMinorUnits,
        0L);
    setPresent(
        projection::setHasKnownRestartCostMinorUnits,
        projection::setKnownRestartCostMinorUnits,
        0L);
    setPresent(
        projection::setHasKnownTotalExposureMinorUnits,
        projection::setKnownTotalExposureMinorUnits,
        60_000L);
    projection.setCompleteFacilityCount(1L);
    projection.setAllCurrentRemainingLossKnown(true);
    projection.setAllScenariosKnown(true);
    projection.setAllPermanentDamageKnown(true);
    projection.setAllRestartCostKnown(true);
    projection.setFullyComplete(true);

    SxbOp106EvaluateIndustryDisruptionValuationResultV1T result =
        new SxbOp106EvaluateIndustryDisruptionValuationResultV1T();
    result.setProjection(projection);
    result.setProjections(new SxbIndustryDisruptionValuationCompanyProjectionViewV1T[0]);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.EVALUATE_INDUSTRY_DISRUPTION_VALUATION, LiveStatus.PROJECTED, null, result);
  }

  private static void setPresent(
      java.util.function.Consumer<Boolean> presence,
      java.util.function.LongConsumer setter,
      long value) {
    presence.accept(Boolean.TRUE);
    setter.accept(value);
  }
}
