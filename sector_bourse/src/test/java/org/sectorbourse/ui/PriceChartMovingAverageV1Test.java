/*
 * 测试职责：验证移动平均 ABI135 请求形状、响应 DTO 重建、领域拒绝映射和原生/畸形响应失败关闭。
 * 边界：不在 Java 测试中重算公式；数值算法由 Rust 冻结向量覆盖。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PriceChartMovingAverageV1Test {
  @Test
  void serializesCanonicalRequestAndRebuildsImmutableOptionalSequence() {
    AtomicReference<String> captured = new AtomicReference<String>();
    AtomicInteger calls = new AtomicInteger();
    List<OptionalLong> result =
        PriceChartCalculationNativeAdapterV1.movingAverage(
            Arrays.asList(10L, null, 30L),
            2,
            request -> {
              calls.incrementAndGet();
              captured.set(request);
              return PriceChartTestSupportV1.success(
                  "MOVING_AVERAGE", "{\"kind\":\"MOVING_AVERAGE\",\"values\":[null,20,25]}");
            });

    assertEquals(
        "{\"operation\":\"MOVING_AVERAGE\",\"values\":[10,null,30],\"period\":2}", captured.get());
    assertEquals(1, calls.get());
    assertFalse(result.get(0).isPresent());
    assertEquals(OptionalLong.of(20L), result.get(1));
    assertEquals(OptionalLong.of(25L), result.get(2));
    assertThrows(UnsupportedOperationException.class, () -> result.add(OptionalLong.of(1L)));
  }

  @Test
  void mapsStableRustDiagnosticsToExistingRuntimeFailureTypes() {
    IllegalArgumentException period =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.movingAverage(
                    Arrays.asList(1L),
                    0,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "MOVING_AVERAGE", "SXB-PRICE-CHART-MA-PERIOD")));
    assertEquals("period must be positive", period.getMessage());

    NullPointerException nullValue =
        assertThrows(
            NullPointerException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.movingAverage(
                    Arrays.asList(1L, null),
                    2,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "MOVING_AVERAGE", "SXB-PRICE-CHART-MA-VALUE-NULL")));
    assertEquals("value", nullValue.getMessage());

    IllegalArgumentException negative =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.movingAverage(
                    Arrays.asList(1L, -1L),
                    2,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "MOVING_AVERAGE", "SXB-PRICE-CHART-MA-VALUE")));
    assertEquals("values must be non-negative", negative.getMessage());

    ArithmeticException overflow =
        assertThrows(
            ArithmeticException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.movingAverage(
                    Arrays.asList(Long.MAX_VALUE, 1L, 0L),
                    2,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "MOVING_AVERAGE", "SXB-PRICE-CHART-MA-OVERFLOW")));
    assertEquals("long overflow", overflow.getMessage());
  }

  @Test
  void nativeFailureAndMalformedResponsesFailClosedWithoutFallback() {
    AtomicInteger calls = new AtomicInteger();
    IllegalStateException linkage =
        assertThrows(
            IllegalStateException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.movingAverage(
                    Arrays.asList(1L, 2L),
                    2,
                    request -> {
                      calls.incrementAndGet();
                      throw new LinkageError("native unavailable");
                    }));
    assertEquals(1, calls.get());
    assertTrue(linkage.getCause() instanceof LinkageError);

    String valid =
        PriceChartTestSupportV1.success(
            "MOVING_AVERAGE", "{\"kind\":\"MOVING_AVERAGE\",\"values\":[null,2]}");
    String[] malformed = {
      "{}",
      valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
      valid.replace("\"status\":\"CALCULATED\"", "\"status\":\"OK\""),
      valid.replace("\"operation\":\"MOVING_AVERAGE\"", "\"operation\":\"MACD\""),
      valid.replace(",\"result\":", ",\"extra\":null,\"result\":"),
      valid.replace(
          "\"kind\":\"MOVING_AVERAGE\"", "\"kind\":\"MOVING_AVERAGE\",\"kind\":\"MOVING_AVERAGE\""),
      valid.replace("[null,2]", "[null,2.5]"),
      valid.replace("\"result\":", "\"result\":null,\"ignored\":"),
      PriceChartTestSupportV1.invalid(null, "SXB-UNKNOWN-CHART-DIAGNOSTIC"),
      PriceChartTestSupportV1.invalid("MACD", "SXB-PRICE-CHART-MA-OVERFLOW"),
      PriceChartTestSupportV1.success("MOVING_AVERAGE", "{\"kind\":\"MACD\",\"values\":[null,2]}"),
      PriceChartTestSupportV1.success("MOVING_AVERAGE", "{\"kind\":\"MOVING_AVERAGE\"}"),
    };
    for (String response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.movingAverage(
                  Arrays.asList(1L, 2L), 2, request -> response),
          response);
    }
    assertThrows(
        NullPointerException.class,
        () -> PriceChartCalculationNativeAdapterV1.movingAverage(null, 2, request -> valid));
  }
}
