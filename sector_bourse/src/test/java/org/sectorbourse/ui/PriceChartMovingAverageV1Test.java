/*
 * 测试职责：验证移动平均 ABI135 typed 请求、响应 DTO 重建、领域拒绝映射和失败关闭。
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
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1T;

class PriceChartMovingAverageV1Test {
  @Test
  void serializesCanonicalRequestAndRebuildsImmutableOptionalSequence() {
    AtomicReference<SxbOp135CalculatePriceChartRequestV1T> captured =
        new AtomicReference<SxbOp135CalculatePriceChartRequestV1T>();
    AtomicInteger calls = new AtomicInteger();
    List<OptionalLong> result =
        PriceChartCalculationNativeAdapterV1.movingAverage(
            Arrays.asList(10L, null, 30L),
            2,
            request -> {
              calls.incrementAndGet();
              captured.set(request);
              return PriceChartTestSupportV1.movingAverage(null, 20L, 25L);
            });

    SxbOp135CalculatePriceChartRequestV1T request = captured.get();
    assertEquals(SxbPriceChartCalculationsRequestV1KindV1.MovingAverage, request.getTag());
    assertEquals(2, request.getPeriod());
    assertEquals(3, request.getValues().length);
    assertTrue(request.getValues()[0].getHasValue());
    assertEquals(10L, request.getValues()[0].getValue());
    assertFalse(request.getValues()[1].getHasValue());
    assertEquals(30L, request.getValues()[2].getValue());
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

    ResponseEnvelopeV1T schemaMismatch = PriceChartTestSupportV1.movingAverage(null, 2L);
    schemaMismatch.setSchemaVersion(2L);
    ResponseEnvelopeV1T wrongStatus = PriceChartTestSupportV1.movingAverage(null, 2L);
    wrongStatus.setStatus(LiveStatus.ERROR);
    ResponseEnvelopeV1T wrongOperation = PriceChartTestSupportV1.movingAverage(null, 2L);
    wrongOperation.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    ResponseEnvelopeV1T wrongPayloadOperation = PriceChartTestSupportV1.movingAverage(null, 2L);
    ((sxb.protocol.SxbOp135CalculatePriceChartResultV1T)
            wrongPayloadOperation.getHighResult().getValue())
        .setOperation("MACD");
    ResponseEnvelopeV1T wrongKind = PriceChartTestSupportV1.movingAverage(null, 2L);
    ((sxb.protocol.SxbOp135CalculatePriceChartResultV1T) wrongKind.getHighResult().getValue())
        .getResult()
        .setKind(SxbPriceChartCalculationsResultViewV1KindV1.Macd);
    SxbPriceChartCalculationsResultViewV1T missingValuesView =
        new SxbPriceChartCalculationsResultViewV1T();
    missingValuesView.setKind(SxbPriceChartCalculationsResultViewV1KindV1.MovingAverage);
    ResponseEnvelopeV1T missingValues = PriceChartTestSupportV1.movingAverage(null, 2L);
    ((sxb.protocol.SxbOp135CalculatePriceChartResultV1T) missingValues.getHighResult().getValue())
        .setResult(missingValuesView);
    ResponseEnvelopeV1T unknownDiagnostic =
        PriceChartTestSupportV1.invalid(null, "SXB-UNKNOWN-CHART-DIAGNOSTIC");
    ResponseEnvelopeV1T missingDiagnostic = PriceChartTestSupportV1.invalid(null, "");

    ResponseEnvelopeV1T[] malformed = {
      schemaMismatch,
      wrongStatus,
      wrongPayloadOperation,
      wrongKind,
      missingValues,
      unknownDiagnostic,
      missingDiagnostic,
      null
    };
    for (ResponseEnvelopeV1T response : malformed) {
      assertThrows(
          RuntimeException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.movingAverage(
                  Arrays.asList(1L, 2L), 2, request -> response));
    }
    assertThrows(
        RuntimeException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.movingAverage(
                Arrays.asList(1L, 2L), 2, request -> wrongOperation));
    ResponseEnvelopeV1T valid = PriceChartTestSupportV1.movingAverage(null, 2L);
    assertThrows(
        NullPointerException.class,
        () -> PriceChartCalculationNativeAdapterV1.movingAverage(null, 2, request -> valid));
  }
}
