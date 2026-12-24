/*
 * 测试职责：验证 MACD/KDJ ABI135 typed 请求、DTO 重建、slice 边界及畸形响应拒绝。
 * 边界：指标公式与极端整数回绕只由 Rust 冻结向量验证。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOp135CalculatePriceChartResultV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;

class PriceChartTechnicalIndicatorsV1Test {
  @Test
  void reconstructsMacdKdjAndPreservesSliceContracts() {
    PriceChartTechnicalIndicatorsV1.MacdSeries macd =
        PriceChartCalculationNativeAdapterV1.macd(
            Arrays.asList(10L, 20L, 30L),
            request ->
                PriceChartTestSupportV1.macd(
                    new Long[] {null, 1L, 2L},
                    new Long[] {null, 3L, 4L},
                    new Long[] {null, 5L, 6L}));
    assertEquals(OptionalLong.of(1L), macd.dif().get(1));
    assertEquals(OptionalLong.of(4L), macd.dea().get(2));
    assertEquals(OptionalLong.of(6L), macd.histogram().get(2));
    assertFalse(macd.dif().get(0).isPresent());
    assertThrows(UnsupportedOperationException.class, () -> macd.dif().add(OptionalLong.of(1L)));
    PriceChartTechnicalIndicatorsV1.MacdSeries sliced = macd.slice(1, 3);
    assertEquals(Arrays.asList(OptionalLong.of(1L), OptionalLong.of(2L)), sliced.dif());
    assertEquals(3, macd.dif().size());
    assertThrows(IndexOutOfBoundsException.class, () -> assertNotNull(macd.slice(-1, 2)));
    assertThrows(IndexOutOfBoundsException.class, () -> assertNotNull(macd.slice(0, 4)));
    assertThrows(IllegalArgumentException.class, () -> assertNotNull(macd.slice(2, 1)));

    PriceChartTechnicalIndicatorsV1.KdjSeries kdj =
        PriceChartCalculationNativeAdapterV1.kdj(
            Arrays.asList(10L, 20L, 30L),
            request ->
                PriceChartTestSupportV1.kdj(
                    new Long[] {null, 5000L, 6000L},
                    new Long[] {null, 5000L, 5500L},
                    new Long[] {null, 5000L, 7000L}));
    assertEquals(OptionalLong.of(6000L), kdj.k().get(2));
    assertEquals(OptionalLong.of(5500L), kdj.d().get(2));
    assertEquals(OptionalLong.of(7000L), kdj.j().get(2));
    assertThrows(UnsupportedOperationException.class, () -> kdj.k().add(OptionalLong.of(1L)));
    assertEquals(
        Arrays.asList(OptionalLong.of(5000L), OptionalLong.of(6000L)), kdj.slice(1, 3).k());
    assertEquals(
        Arrays.asList(OptionalLong.of(5000L), OptionalLong.of(5500L)), kdj.slice(1, 3).d());
    assertEquals(
        Arrays.asList(OptionalLong.of(5000L), OptionalLong.of(7000L)), kdj.slice(1, 3).j());
    assertThrows(IndexOutOfBoundsException.class, () -> assertNotNull(kdj.slice(0, 4)));
    assertThrows(IllegalArgumentException.class, () -> assertNotNull(kdj.slice(2, 1)));
  }

  @Test
  void serializesNullableClosesAndMapsInputAndNativeFailures() {
    AtomicReference<SxbOp135CalculatePriceChartRequestV1T> captured =
        new AtomicReference<SxbOp135CalculatePriceChartRequestV1T>();
    PriceChartCalculationNativeAdapterV1.macd(
        Arrays.asList(10L, null, -1L),
        request -> {
          captured.set(request);
          return PriceChartTestSupportV1.macd(
              new Long[] {null, null, null},
              new Long[] {null, null, null},
              new Long[] {null, null, null});
        });
    assertEquals(SxbPriceChartCalculationsRequestV1KindV1.Macd, captured.get().getTag());
    assertEquals(3, captured.get().getCloses().length);
    assertEquals(10L, captured.get().getCloses()[0].getValue());
    assertFalse(captured.get().getCloses()[1].getHasValue());
    assertEquals(-1L, captured.get().getCloses()[2].getValue());

    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.kdj(
                Arrays.asList(10L, null),
                request -> PriceChartTestSupportV1.invalid("KDJ", "SXB-PRICE-CHART-CLOSE-NULL")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.macd(
                Arrays.asList(10L, 0L),
                request -> PriceChartTestSupportV1.invalid("MACD", "SXB-PRICE-CHART-CLOSE-RANGE")));
    assertThrows(
        ArithmeticException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.macd(
                Arrays.asList(10L, 20L),
                request ->
                    PriceChartTestSupportV1.invalid(
                        "MACD", "SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW")));

    IllegalStateException linkage =
        assertThrows(
            IllegalStateException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.kdj(
                    Arrays.asList(10L),
                    request -> {
                      throw new LinkageError("native unavailable");
                    }));
    assertTrue(linkage.getCause() instanceof LinkageError);
  }

  @Test
  void rejectsMalformedUnknownAndInconsistentTypedResponses() {
    ResponseEnvelopeV1T missingK =
        PriceChartTestSupportV1.kdj(
            new Long[] {null, 1L}, new Long[] {null, 2L}, new Long[] {null, 3L});
    resultView(missingK).setK(null);
    ResponseEnvelopeV1T wrongKind =
        PriceChartTestSupportV1.kdj(
            new Long[] {null, 1L}, new Long[] {null, 2L}, new Long[] {null, 3L});
    resultView(wrongKind).setKind(SxbPriceChartCalculationsResultViewV1KindV1.Macd);
    ResponseEnvelopeV1T wrongOperation =
        PriceChartTestSupportV1.kdj(
            new Long[] {null, 1L}, new Long[] {null, 2L}, new Long[] {null, 3L});
    payload(wrongOperation).setOperation("MACD");
    ResponseEnvelopeV1T wrongStatus =
        PriceChartTestSupportV1.kdj(
            new Long[] {null, 1L}, new Long[] {null, 2L}, new Long[] {null, 3L});
    wrongStatus.setStatus(LiveStatus.ERROR);
    ResponseEnvelopeV1T missingDiagnostic = PriceChartTestSupportV1.invalid("KDJ", "");
    ResponseEnvelopeV1T unknownDiagnostic = PriceChartTestSupportV1.invalid("KDJ", "SXB-UNKNOWN");
    ResponseEnvelopeV1T[] malformed = {
      missingK, wrongKind, wrongOperation, wrongStatus, missingDiagnostic, unknownDiagnostic
    };
    for (ResponseEnvelopeV1T response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.kdj(
                  Arrays.asList(10L, 20L), request -> response));
    }
    ResponseEnvelopeV1T wrongEnvelopeOperation =
        PriceChartTestSupportV1.kdj(
            new Long[] {null, 1L}, new Long[] {null, 2L}, new Long[] {null, 3L});
    wrongEnvelopeOperation.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.kdj(
                Arrays.asList(10L, 20L), request -> wrongEnvelopeOperation));
  }

  private static SxbOp135CalculatePriceChartResultV1T payload(ResponseEnvelopeV1T response) {
    return (SxbOp135CalculatePriceChartResultV1T) response.getHighResult().getValue();
  }

  private static sxb.protocol.SxbPriceChartCalculationsResultViewV1T resultView(
      ResponseEnvelopeV1T response) {
    return payload(response).getResult();
  }
}
