/*
 * 测试职责：验证轴模型 ABI135 typed 请求、null 蜡烛编码、不可变锚点重建、失败映射和响应拒绝。
 * 边界：锚点舍入与重复索引跳过算法由 Rust 冻结向量验证。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOp135CalculatePriceChartResultV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;

class PriceChartAxisModelV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void serializesNullableCandlesAndRebuildsImmutableAxisTicks() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(3);
    List<PriceChartProjectedSeriesV1.CandleV1> withNull =
        new ArrayList<PriceChartProjectedSeriesV1.CandleV1>();
    withNull.add(null);
    withNull.add(candles.get(0));
    AtomicReference<SxbOp135CalculatePriceChartRequestV1T> captured =
        new AtomicReference<SxbOp135CalculatePriceChartRequestV1T>();

    List<PriceChartAxisModelV1.AxisTickV1> ticks =
        PriceChartCalculationNativeAdapterV1.projectAxisModel(
            withNull,
            1,
            2,
            1,
            request -> {
              captured.set(request);
              return PriceChartTestSupportV1.axisModel(
                  new int[] {1}, new long[] {10L}, new long[] {0L});
            });

    SxbOp135CalculatePriceChartRequestV1T request = captured.get();
    assertEquals(SxbPriceChartCalculationsRequestV1KindV1.AxisModel, request.getTag());
    assertEquals(2, request.getCandles().length);
    assertFalse(request.getCandles()[0].getHasValue());
    assertTrue(request.getCandles()[1].getHasValue());
    assertEquals(10L, request.getCandles()[1].getValue().getDayId());
    assertEquals(0L, request.getCandles()[1].getValue().getTick());
    assertEquals(1, request.getStartIndex());
    assertEquals(2, request.getEndExclusive());
    assertEquals(1, request.getMaximumTicks());
    assertEquals(1, ticks.size());
    assertEquals(1, ticks.get(0).candleIndex());
    assertEquals(10L, ticks.get(0).dayId());
    assertEquals(0L, ticks.get(0).tick());
    assertThrows(UnsupportedOperationException.class, () -> ticks.add(ticks.get(0)));
  }

  @Test
  void mapsWindowAndCandleFailuresAndRejectsMalformedResponses() {
    List<PriceChartProjectedSeriesV1.CandleV1> candles = candles(3);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(
                candles,
                0,
                4,
                3,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-WINDOW")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(
                candles,
                0,
                3,
                0,
                request ->
                    PriceChartTestSupportV1.invalid(
                        "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS")));
    NullPointerException missingCandle =
        assertThrows(
            NullPointerException.class,
            () ->
                PriceChartCalculationNativeAdapterV1.projectAxisModel(
                    candles,
                    0,
                    3,
                    2,
                    request ->
                        PriceChartTestSupportV1.invalid(
                            "AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-CANDLE")));
    assertEquals("candle", missingCandle.getMessage());

    ResponseEnvelopeV1T missingTicks =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    resultView(missingTicks).setAxisModelTicks(null);
    ResponseEnvelopeV1T nullTick =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    resultView(nullTick).getAxisModelTicks()[0] = null;
    ResponseEnvelopeV1T wrongKind =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    resultView(wrongKind).setKind(SxbPriceChartCalculationsResultViewV1KindV1.AxisTicks);
    ResponseEnvelopeV1T wrongOperation =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    payload(wrongOperation).setOperation("MACD");
    ResponseEnvelopeV1T wrongStatus =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    wrongStatus.setStatus(LiveStatus.ERROR);
    ResponseEnvelopeV1T missingDiagnostic = PriceChartTestSupportV1.invalid("AXIS_MODEL", "");
    ResponseEnvelopeV1T unknownDiagnostic =
        PriceChartTestSupportV1.invalid("AXIS_MODEL", "SXB-UNKNOWN");
    ResponseEnvelopeV1T[] malformed = {
      missingTicks,
      nullTick,
      wrongKind,
      wrongOperation,
      wrongStatus,
      missingDiagnostic,
      unknownDiagnostic
    };
    for (ResponseEnvelopeV1T response : malformed) {
      assertThrows(
          IllegalStateException.class,
          () ->
              PriceChartCalculationNativeAdapterV1.projectAxisModel(
                  candles, 0, 3, 1, request -> response));
    }
    ResponseEnvelopeV1T wrongEnvelopeOperation =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    wrongEnvelopeOperation.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    assertThrows(
        IllegalStateException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(
                candles, 0, 3, 1, request -> wrongEnvelopeOperation));

    SxbOp135CalculatePriceChartRequestV1T encoded =
        PriceChartCalculationNativeAdapterV1.axisModelRequest(candles, 0, 3, 3);
    assertEquals(10L, encoded.getCandles()[0].getValue().getDayId());
    ResponseEnvelopeV1T valid =
        PriceChartTestSupportV1.axisModel(new int[] {0}, new long[] {10L}, new long[] {0L});
    assertThrows(
        NullPointerException.class,
        () ->
            PriceChartCalculationNativeAdapterV1.projectAxisModel(null, 0, 1, 1, request -> valid));
  }

  private static SxbOp135CalculatePriceChartResultV1T payload(ResponseEnvelopeV1T response) {
    return (SxbOp135CalculatePriceChartResultV1T) response.getHighResult().getValue();
  }

  private static sxb.protocol.SxbPriceChartCalculationsResultViewV1T resultView(
      ResponseEnvelopeV1T response) {
    return payload(response).getResult();
  }

  private static List<PriceChartProjectedSeriesV1.CandleV1> candles(int count) {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (int index = 0; index < count; index++) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(10L + index, 0L, 10_000L + index * Price.SCALE));
    }
    return PriceChartProjectedSeriesV1.project(samples, PriceChartPeriodV1.DAY, count);
  }
}
