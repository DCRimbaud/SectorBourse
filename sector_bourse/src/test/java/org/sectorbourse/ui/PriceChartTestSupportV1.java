/*
 * 测试职责：为图表协议测试绑定 ABI135/136 typed 桩并构造生成响应 DTO。
 * 边界：夹具只存在于测试源码；不解析 JSON、不接触生产传输或预览实现。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.OperationResultHigh;
import sxb.protocol.OperationResultHighUnion;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOp135CalculatePriceChartResultV1T;
import sxb.protocol.SxbOptionalLongV1T;
import sxb.protocol.SxbOptionalPriceChartCalculationsAxisCandleRequestV1T;
import sxb.protocol.SxbPriceChartCalculationsAxisModelTickViewV1T;
import sxb.protocol.SxbPriceChartCalculationsAxisTickViewV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1T;

/** 价格图表协议测试使用的 ABI135/136 typed 桩与响应夹具。 */
public final class PriceChartTestSupportV1 {
  private PriceChartTestSupportV1() {}

  public static void installRenderSeriesStub() {
    PriceChartCalculationTransportV1.bind(PriceChartTestSupportV1::respond);
    PriceChartProjectionPreviewTransportV1.bind();
  }

  public static ResponseEnvelopeV1T respond(SxbOp135CalculatePriceChartRequestV1T request) {
    Objects.requireNonNull(request, "request");
    switch (request.getTag()) {
      case SxbPriceChartCalculationsRequestV1KindV1.MovingAverage:
        return respondMovingAverage(request);
      case SxbPriceChartCalculationsRequestV1KindV1.Macd:
        return macd(
            nullArray(request.getCloses().length),
            nullArray(request.getCloses().length),
            nullArray(request.getCloses().length));
      case SxbPriceChartCalculationsRequestV1KindV1.Kdj:
        return kdj(
            nullArray(request.getCloses().length),
            nullArray(request.getCloses().length),
            nullArray(request.getCloses().length));
      case SxbPriceChartCalculationsRequestV1KindV1.AxisNiceStep:
        return axisStep(Math.max(1L, (request.getMaximumRaw() - request.getMinimumRaw()) / 5L));
      case SxbPriceChartCalculationsRequestV1KindV1.AxisTicks:
        return respondAxisTicks(request);
      case SxbPriceChartCalculationsRequestV1KindV1.AxisModel:
        return respondAxisModel(request);
      default:
        return invalid(null, "SXB-PRICE-CHART-REQUEST");
    }
  }

  public static ResponseEnvelopeV1T movingAverage(Long... values) {
    return calculation(
        "MOVING_AVERAGE",
        SxbPriceChartCalculationsResultViewV1KindV1.MovingAverage,
        view -> view.setValues(optionalLongs(values)));
  }

  public static ResponseEnvelopeV1T macd(Long[] dif, Long[] dea, Long[] histogram) {
    return calculation(
        "MACD",
        SxbPriceChartCalculationsResultViewV1KindV1.Macd,
        view -> {
          view.setDif(optionalLongs(dif));
          view.setDea(optionalLongs(dea));
          view.setHistogram(optionalLongs(histogram));
        });
  }

  public static ResponseEnvelopeV1T kdj(Long[] k, Long[] d, Long[] j) {
    return calculation(
        "KDJ",
        SxbPriceChartCalculationsResultViewV1KindV1.Kdj,
        view -> {
          view.setK(optionalLongs(k));
          view.setD(optionalLongs(d));
          view.setJ(optionalLongs(j));
        });
  }

  public static ResponseEnvelopeV1T axisStep(long stepRaw) {
    return calculation(
        "AXIS_NICE_STEP",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisNiceStep,
        view -> view.setStepRaw(stepRaw));
  }

  public static ResponseEnvelopeV1T axisTicks(long[] priceRaw, long[] ratioBits) {
    if (priceRaw.length != ratioBits.length) {
      throw new IllegalArgumentException("axis tick arrays differ in length");
    }
    return calculation(
        "AXIS_TICKS",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisTicks,
        view -> {
          SxbPriceChartCalculationsAxisTickViewV1T[] ticks =
              new SxbPriceChartCalculationsAxisTickViewV1T[priceRaw.length];
          for (int index = 0; index < ticks.length; index++) {
            SxbPriceChartCalculationsAxisTickViewV1T tick =
                new SxbPriceChartCalculationsAxisTickViewV1T();
            tick.setPriceRaw(priceRaw[index]);
            tick.setRatioBits(ratioBits[index]);
            ticks[index] = tick;
          }
          view.setAxisTicksTicks(ticks);
        });
  }

  public static ResponseEnvelopeV1T axisModel(int[] candleIndexes, long[] dayIds, long[] ticks) {
    if (candleIndexes.length != dayIds.length || dayIds.length != ticks.length) {
      throw new IllegalArgumentException("axis model arrays differ in length");
    }
    return calculation(
        "AXIS_MODEL",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisModel,
        view -> {
          SxbPriceChartCalculationsAxisModelTickViewV1T[] output =
              new SxbPriceChartCalculationsAxisModelTickViewV1T[candleIndexes.length];
          for (int index = 0; index < output.length; index++) {
            SxbPriceChartCalculationsAxisModelTickViewV1T tick =
                new SxbPriceChartCalculationsAxisModelTickViewV1T();
            tick.setCandleIndex(candleIndexes[index]);
            tick.setDayId(dayIds[index]);
            tick.setTick(ticks[index]);
            output[index] = tick;
          }
          view.setAxisModelTicks(output);
        });
  }

  public static ResponseEnvelopeV1T invalid(String operation, String diagnosticCode) {
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART);
    response.setStatus(LiveStatus.INVALID_INPUT);
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }

  public static ResponseEnvelopeV1T projectionInvalid(String diagnosticCode) {
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    response.setStatus(LiveStatus.INVALID_INPUT);
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }

  private static ResponseEnvelopeV1T respondMovingAverage(
      SxbOp135CalculatePriceChartRequestV1T request) {
    SxbOptionalLongV1T[] values = request.getValues();
    Long[] output = new Long[values == null ? 0 : values.length];
    for (int index = 0; index < output.length; index++) {
      SxbOptionalLongV1T value = values[index];
      if (index + 1 >= request.getPeriod() && value != null && value.getHasValue()) {
        output[index] = Long.valueOf(value.getValue());
      }
    }
    return movingAverage(output);
  }

  private static ResponseEnvelopeV1T respondAxisTicks(
      SxbOp135CalculatePriceChartRequestV1T request) {
    long minimum = request.getMinimumRaw();
    long maximum = request.getMaximumRaw();
    long span = Math.max(1L, maximum - minimum);
    long[] prices = new long[5];
    long[] ratios = new long[5];
    for (int index = 0; index < 5; index++) {
      prices[index] = minimum + span * index / 4L;
      ratios[index] = Float.floatToRawIntBits(index / 4f);
    }
    return axisTicks(prices, ratios);
  }

  private static ResponseEnvelopeV1T respondAxisModel(
      SxbOp135CalculatePriceChartRequestV1T request) {
    SxbOptionalPriceChartCalculationsAxisCandleRequestV1T[] candles = request.getCandles();
    int start = request.getStartIndex();
    int end = request.getEndExclusive();
    int tickCount = Math.min(request.getMaximumTicks(), end - start);
    List<Integer> indexes = new ArrayList<Integer>(Math.max(0, tickCount));
    List<Long> days = new ArrayList<Long>(Math.max(0, tickCount));
    List<Long> ticks = new ArrayList<Long>(Math.max(0, tickCount));
    for (int index = 0; index < tickCount; index++) {
      int candleIndex =
          start
              + (tickCount == 1
                  ? 0
                  : (int) (((long) index * (end - start - 1L)) / (tickCount - 1L)));
      SxbOptionalPriceChartCalculationsAxisCandleRequestV1T wrapper = candles[candleIndex];
      if (wrapper == null || !wrapper.getHasValue() || wrapper.getValue() == null) {
        return invalid("AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-CANDLE");
      }
      indexes.add(Integer.valueOf(candleIndex));
      days.add(Long.valueOf(wrapper.getValue().getDayId()));
      ticks.add(Long.valueOf(wrapper.getValue().getTick()));
    }
    int[] indexArray = new int[indexes.size()];
    long[] dayArray = new long[days.size()];
    long[] tickArray = new long[ticks.size()];
    for (int index = 0; index < indexArray.length; index++) {
      indexArray[index] = indexes.get(index).intValue();
      dayArray[index] = days.get(index).longValue();
      tickArray[index] = ticks.get(index).longValue();
    }
    return axisModel(indexArray, dayArray, tickArray);
  }

  private static ResponseEnvelopeV1T calculation(
      String operation,
      int kind,
      java.util.function.Consumer<SxbPriceChartCalculationsResultViewV1T> configurer) {
    SxbPriceChartCalculationsResultViewV1T view = new SxbPriceChartCalculationsResultViewV1T();
    view.setKind(kind);
    configurer.accept(view);
    SxbOp135CalculatePriceChartResultV1T payload = new SxbOp135CalculatePriceChartResultV1T();
    payload.setOperation(operation);
    payload.setResult(view);
    OperationResultHighUnion union = new OperationResultHighUnion();
    union.setType(OperationResultHigh.SxbOp135CalculatePriceChartResultV1);
    union.setValue(payload);
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART);
    response.setStatus(LiveStatus.CALCULATED);
    response.setHighResult(union);
    return response;
  }

  private static SxbOptionalLongV1T[] optionalLongs(Long[] values) {
    SxbOptionalLongV1T[] output = new SxbOptionalLongV1T[values.length];
    for (int index = 0; index < values.length; index++) {
      SxbOptionalLongV1T wrapper = new SxbOptionalLongV1T();
      if (values[index] != null) {
        wrapper.setHasValue(true);
        wrapper.setValue(values[index].longValue());
      }
      output[index] = wrapper;
    }
    return output;
  }

  private static Long[] nullArray(int count) {
    return new Long[count];
  }
}
