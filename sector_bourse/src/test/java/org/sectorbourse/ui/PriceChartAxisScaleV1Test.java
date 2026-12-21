/*
 * 测试职责：验证右轴 ABI135 请求、f32 ratioBits 精确重建、非法输入映射和严格响应拒绝。
 * 边界：1/2/5 步长与 32 tick 上限的数值算法由 Rust 冻结向量验证。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PriceChartAxisScaleV1Test {
  @Test
  void serializesAxisRequestsAndReconstructsExactFloatRatioBits() {
    AtomicReference<String> stepRequest = new AtomicReference<String>();
    long step =
        PriceChartCalculationNativeAdapterV1.niceStep(
            550_000L,
            1_260_000L,
            5,
            request -> {
              stepRequest.set(request);
              return PriceChartTestSupportV1.success(
                  "AXIS_NICE_STEP", "{\"kind\":\"AXIS_NICE_STEP\",\"stepRaw\":200000}");
            });
    assertEquals(200_000L, step);
    assertEquals(
        "{\"operation\":\"AXIS_NICE_STEP\",\"minimumRaw\":550000,"
            + "\"maximumRaw\":1260000,\"maximumTicks\":5}",
        stepRequest.get());

    List<PriceChartAxisScaleV1.TickV1> ticks =
        PriceChartCalculationNativeAdapterV1.ticks(
            550_000L,
            1_260_000L,
            5,
            request ->
                PriceChartTestSupportV1.success(
                    "AXIS_TICKS",
                    "{\"kind\":\"AXIS_TICKS\",\"ticks\":["
                        + "{\"priceRaw\":600000,\"ratioBits\":1032862129},"
                        + "{\"priceRaw\":800000,\"ratioBits\":1052002333},"
                        + "{\"priceRaw\":1000000,\"ratioBits\":1059209447},"
                        + "{\"priceRaw\":1200000,\"ratioBits\":1063935423}]}"));
    assertEquals(4, ticks.size());
    assertEquals(600_000L, ticks.get(0).priceRaw());
    assertEquals(1_032_862_129, Float.floatToRawIntBits(ticks.get(0).ratio()));
    assertEquals(1_063_935_423, Float.floatToRawIntBits(ticks.get(3).ratio()));
    assertThrows(UnsupportedOperationException.class, () -> ticks.add(ticks.get(0)));
    assertEquals(
        "{\"operation\":\"AXIS_TICKS\",\"minimumRaw\":0," + "\"maximumRaw\":10,\"maximumTicks\":7}",
        PriceChartCalculationNativeAdapterV1.axisRequest("AXIS_TICKS", 0L, 10L, 7));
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

    String valid =
        PriceChartTestSupportV1.success(
            "AXIS_TICKS", "{\"kind\":\"AXIS_TICKS\",\"ticks\":[{\"priceRaw\":1,\"ratioBits\":0}]}");
    String[] malformed = {
      valid.replace("\"ratioBits\":0", "\"ratioBits\":-1"),
      valid.replace("\"ratioBits\":0", "\"ratioBits\":1065353217"),
      valid.replace("\"priceRaw\":1", "\"priceRaw\":1,\"priceRaw\":1"),
      valid.replace("\"priceRaw\":1", "\"priceRaw\":1,\"extra\":0"),
      valid.replace("\"ratioBits\":0", "\"ratioBits\":1.5"),
      valid.replace("\"ticks\":[", "\"ticks\":[null,"),
      valid.replace("\"status\":\"CALCULATED\"", "\"status\":\"INVALID_INPUT\""),
      valid.replace(",\"result\":", ",\"extra\":0,\"result\":"),
    };
    for (String response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () -> PriceChartCalculationNativeAdapterV1.ticks(1L, 2L, 5, request -> response),
          response);
    }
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
}
