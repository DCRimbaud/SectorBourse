/*
 * 测试职责：验证右轴 ABI135 typed 请求、f32 ratioBits 精确重建、非法输入映射和严格响应拒绝。
 * 边界：1/2/5 步长与 32 tick 上限的数值算法由 Rust 冻结向量验证。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOp135CalculatePriceChartResultV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;

class PriceChartAxisScaleV1Test {
  @Test
  void serializesAxisRequestsAndReconstructsExactFloatRatioBits() {
    AtomicReference<SxbOp135CalculatePriceChartRequestV1T> stepRequest =
        new AtomicReference<SxbOp135CalculatePriceChartRequestV1T>();
    long step =
        PriceChartCalculationNativeAdapterV1.niceStep(
            550_000L,
            1_260_000L,
            5,
            request -> {
              stepRequest.set(request);
              return PriceChartTestSupportV1.axisStep(200_000L);
            });
    assertEquals(200_000L, step);
    assertEquals(SxbPriceChartCalculationsRequestV1KindV1.AxisNiceStep, stepRequest.get().getTag());
    assertEquals(550_000L, stepRequest.get().getMinimumRaw());
    assertEquals(1_260_000L, stepRequest.get().getMaximumRaw());
    assertEquals(5, stepRequest.get().getMaximumTicks());

    List<PriceChartAxisScaleV1.TickV1> ticks =
        PriceChartCalculationNativeAdapterV1.ticks(
            550_000L,
            1_260_000L,
            5,
            request ->
                PriceChartTestSupportV1.axisTicks(
                    new long[] {600_000L, 800_000L, 1_000_000L, 1_200_000L},
                    new long[] {1_032_862_129L, 1_052_002_333L, 1_059_209_447L, 1_063_935_423L}));
    assertEquals(4, ticks.size());
    assertEquals(600_000L, ticks.get(0).priceRaw());
    assertEquals(1_032_862_129, Float.floatToRawIntBits(ticks.get(0).ratio()));
    assertEquals(1_063_935_423, Float.floatToRawIntBits(ticks.get(3).ratio()));
    assertThrows(UnsupportedOperationException.class, () -> ticks.add(ticks.get(0)));
    SxbOp135CalculatePriceChartRequestV1T axis =
        PriceChartCalculationNativeAdapterV1.axisRequest("AXIS_TICKS", 0L, 10L, 7);
    assertEquals(SxbPriceChartCalculationsRequestV1KindV1.AxisTicks, axis.getTag());
    assertEquals(0L, axis.getMinimumRaw());
    assertEquals(10L, axis.getMaximumRaw());
    assertEquals(7, axis.getMaximumTicks());
  }

  @Test
  void mapsAxisDiagnosticsAndFailsClosedOnMalformedBitsAndObjects() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.niceStep(
                0L,
                10L,
                5,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_NICE_STEP", "SXB-PRICE-CHART-AXIS-RANGE")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.ticks(
                1L,
                2L,
                0,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_TICKS", "SXB-PRICE-CHART-AXIS-MAX-TICKS")));

    ResponseEnvelopeV1T negativeRatio =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {-1L});
    ResponseEnvelopeV1T oversizedRatio =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {1_065_353_217L});
    ResponseEnvelopeV1T missingTicks = PriceChartTestSupportV1.axisTicks(new long[0], new long[0]);
    resultView(missingTicks).setAxisTicksTicks(null);
    ResponseEnvelopeV1T nullTick =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {0L});
    resultView(nullTick).getAxisTicksTicks()[0] = null;
    ResponseEnvelopeV1T wrongKind =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {0L});
    resultView(wrongKind).setKind(SxbPriceChartCalculationsResultViewV1KindV1.AxisNiceStep);
    ResponseEnvelopeV1T wrongPayloadOperation =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {0L});
    payload(wrongPayloadOperation).setOperation("AXIS_MODEL");
    ResponseEnvelopeV1T wrongStatus =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {0L});
    wrongStatus.setStatus(LiveStatus.ERROR);
    ResponseEnvelopeV1T missingDiagnostic = PriceChartTestSupportV1.invalid(null, "");
    ResponseEnvelopeV1T unknownDiagnostic =
        PriceChartTestSupportV1.invalid(null, "SXB-UNKNOWN-CHART-DIAGNOSTIC");
    ResponseEnvelopeV1T[] malformed = {
      negativeRatio,
      oversizedRatio,
      missingTicks,
      nullTick,
      wrongKind,
      wrongPayloadOperation,
      wrongStatus,
      missingDiagnostic,
      unknownDiagnostic
    };
    for (ResponseEnvelopeV1T response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () -> PriceChartCalculationNativeAdapterV1.ticks(1L, 2L, 5, request -> response));
    }
    ResponseEnvelopeV1T wrongEnvelopeOperation =
        PriceChartTestSupportV1.axisTicks(new long[] {1L}, new long[] {0L});
    wrongEnvelopeOperation.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.ticks(
                1L, 2L, 5, request -> wrongEnvelopeOperation));
    IllegalStateException nativeFailure =
        assertThrows(
            IllegalStateException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.ticks(
                    1L,
                    2L,
                    5,
                    request -> {
                      throw new LinkageError("native unavailable");
                    }));
    assertTrue(nativeFailure.getCause() instanceof LinkageError);
  }

  private static SxbOp135CalculatePriceChartResultV1T payload(ResponseEnvelopeV1T response) {
    return (SxbOp135CalculatePriceChartResultV1T) response.getHighResult().getValue();
  }

  private static sxb.protocol.SxbPriceChartCalculationsResultViewV1T resultView(
      ResponseEnvelopeV1T response) {
    return payload(response).getResult();
  }
}
