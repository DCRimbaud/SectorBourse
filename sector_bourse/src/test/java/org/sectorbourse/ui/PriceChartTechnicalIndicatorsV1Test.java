/*
 * 测试职责：验证 MACD/KDJ ABI135 请求形状、DTO 重建、不可变副本、slice 边界及畸形响应拒绝。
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

class PriceChartTechnicalIndicatorsV1Test {
  @Test
  void reconstructsMacdKdjAndPreservesSliceContracts() {
    PriceChartTechnicalIndicatorsV1.MacdSeries macd =
        PriceChartCalculationNativeAdapterV1.macd(
            Arrays.asList(10L, 20L, 30L),
            request ->
                PriceChartTestSupportV1.success(
                    "MACD",
                    "{\"kind\":\"MACD\",\"dif\":[null,1,2],"
                        + "\"dea\":[null,3,4],\"histogram\":[null,5,6]}"));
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
                PriceChartTestSupportV1.success(
                    "KDJ",
                    "{\"kind\":\"KDJ\",\"k\":[null,5000,6000],"
                        + "\"d\":[null,5000,5500],\"j\":[null,5000,7000]}"));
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
    AtomicReference<String> captured = new AtomicReference<String>();
    PriceChartCalculationNativeAdapterV1.macd(
        Arrays.asList(10L, null, -1L),
        request -> {
          captured.set(request);
          return PriceChartTestSupportV1.success(
              "MACD",
              "{\"kind\":\"MACD\",\"dif\":[null,null,null],"
                  + "\"dea\":[null,null,null],\"histogram\":[null,null,null]}");
        });
    assertEquals("{\"operation\":\"MACD\",\"closes\":[10,null,-1]}", captured.get());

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
  void rejectsMalformedDuplicateUnknownAndInconsistentResponses() {
    String valid =
        PriceChartTestSupportV1.success(
            "KDJ", "{\"kind\":\"KDJ\",\"k\":[null,1],\"d\":[null,2],\"j\":[null,3]}");
    String[] malformed = {
      valid.replace("\"k\":[null,1]", "\"k\":[null,1],\"k\":[null,1]"),
      valid.replace("\"kind\":\"KDJ\"", "\"kind\":\"KDJ\",\"extra\":0"),
      valid.replace("\"j\":[null,3]", "\"j\":[null,3],\"unexpected\":null"),
      valid.replace("[null,1]", "[null,\"1\"]"),
      valid.replace("\"status\":\"CALCULATED\"", "\"status\":\"INVALID_INPUT\""),
      valid.replace("\"diagnosticCode\":null", "\"diagnosticCode\":\"X\""),
      "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\"KDJ\","
          + "\"diagnosticCode\":null,\"result\":[]}",
    };
    for (String response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.kdj(
                  Arrays.asList(10L, 20L), request -> response),
          response);
    }
  }
}
