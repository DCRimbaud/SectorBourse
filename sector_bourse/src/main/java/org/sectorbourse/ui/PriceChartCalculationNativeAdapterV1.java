/*
 * 文件职责：把图表核心计算输入映射为生成 ABI135 typed DTO，并重建既有不可变结果。
 * 边界与不变量：移动平均、MACD、KDJ、整档刻度与轴模型全部由 Rust 计算，本类不包含公式。
 * 失败语义：原生失败或畸形响应 fail closed；Rust 领域拒绝映射为 IllegalArgumentException/NullPointerException/ArithmeticException。
 * 线程与生命周期：每次调用局部构造请求，不保存游戏对象、状态或缓存。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOptionalLongV1T;
import sxb.protocol.SxbOptionalPriceChartCalculationsAxisCandleRequestV1T;
import sxb.protocol.SxbPriceChartCalculationsAxisCandleRequestV1T;
import sxb.protocol.SxbPriceChartCalculationsAxisModelTickViewV1T;
import sxb.protocol.SxbPriceChartCalculationsAxisTickViewV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartCalculationsResultViewV1T;

/** 图表纯计算的严格 ABI135 协议适配器。 */
final class PriceChartCalculationNativeAdapterV1 {
  private static final int MAX_RATIO_BITS = Float.floatToRawIntBits(1f);

  private PriceChartCalculationNativeAdapterV1() {}

  static List<OptionalLong> movingAverage(List<Long> values, int period) {
    return movingAverage(values, period, PriceChartCalculationTransportV1.requiredCall());
  }

  static List<OptionalLong> movingAverage(
      List<Long> values, int period, PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        movingAverageRequest(values, period),
        "MOVING_AVERAGE",
        SxbPriceChartCalculationsResultViewV1KindV1.MovingAverage,
        nativeCall,
        result -> numberList(result.getValues(), "moving-average values"));
  }

  static PriceChartTechnicalIndicatorsV1.MacdSeries macd(List<Long> closes) {
    return macd(closes, PriceChartCalculationTransportV1.requiredCall());
  }

  static PriceChartTechnicalIndicatorsV1.MacdSeries macd(
      List<Long> closes, PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        technicalRequest("MACD", closes),
        "MACD",
        SxbPriceChartCalculationsResultViewV1KindV1.Macd,
        nativeCall,
        result ->
            new PriceChartTechnicalIndicatorsV1.MacdSeries(
                numberList(result.getDif(), "MACD dif"),
                numberList(result.getDea(), "MACD dea"),
                numberList(result.getHistogram(), "MACD histogram")));
  }

  static PriceChartTechnicalIndicatorsV1.KdjSeries kdj(List<Long> closes) {
    return kdj(closes, PriceChartCalculationTransportV1.requiredCall());
  }

  static PriceChartTechnicalIndicatorsV1.KdjSeries kdj(
      List<Long> closes, PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        technicalRequest("KDJ", closes),
        "KDJ",
        SxbPriceChartCalculationsResultViewV1KindV1.Kdj,
        nativeCall,
        result ->
            new PriceChartTechnicalIndicatorsV1.KdjSeries(
                numberList(result.getK(), "KDJ k"),
                numberList(result.getD(), "KDJ d"),
                numberList(result.getJ(), "KDJ j")));
  }

  static long niceStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    return niceStep(
        minimumRaw, maximumRaw, maximumTicks, PriceChartCalculationTransportV1.requiredCall());
  }

  static long niceStep(
      long minimumRaw,
      long maximumRaw,
      int maximumTicks,
      PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        axisRequest("AXIS_NICE_STEP", minimumRaw, maximumRaw, maximumTicks),
        "AXIS_NICE_STEP",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisNiceStep,
        nativeCall,
        SxbPriceChartCalculationsResultViewV1T::getStepRaw);
  }

  static List<PriceChartAxisScaleV1.TickV1> ticks(
      long minimumRaw, long maximumRaw, int maximumTicks) {
    return ticks(
        minimumRaw, maximumRaw, maximumTicks, PriceChartCalculationTransportV1.requiredCall());
  }

  static List<PriceChartAxisScaleV1.TickV1> ticks(
      long minimumRaw,
      long maximumRaw,
      int maximumTicks,
      PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        axisRequest("AXIS_TICKS", minimumRaw, maximumRaw, maximumTicks),
        "AXIS_TICKS",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisTicks,
        nativeCall,
        result -> {
          SxbPriceChartCalculationsAxisTickViewV1T[] ticks = result.getAxisTicksTicks();
          if (ticks == null) {
            throw new IllegalStateException("axis ticks are missing");
          }
          List<PriceChartAxisScaleV1.TickV1> output =
              new ArrayList<PriceChartAxisScaleV1.TickV1>(ticks.length);
          for (SxbPriceChartCalculationsAxisTickViewV1T tick : ticks) {
            if (tick == null || tick.getRatioBits() < 0L || tick.getRatioBits() > MAX_RATIO_BITS) {
              throw new IllegalStateException("axis tick ratioBits is outside [0, 1]");
            }
            output.add(
                new PriceChartAxisScaleV1.TickV1(
                    tick.getPriceRaw(), Float.intBitsToFloat((int) tick.getRatioBits())));
          }
          return unmodifiableList(output);
        });
  }

  static List<PriceChartAxisModelV1.AxisTickV1> projectAxisModel(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startIndex,
      int endExclusive,
      int maximumTicks) {
    return projectAxisModel(
        candles,
        startIndex,
        endExclusive,
        maximumTicks,
        PriceChartCalculationTransportV1.requiredCall());
  }

  static List<PriceChartAxisModelV1.AxisTickV1> projectAxisModel(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startIndex,
      int endExclusive,
      int maximumTicks,
      PriceChartCalculationTransportV1.Call nativeCall) {
    return execute(
        axisModelRequest(candles, startIndex, endExclusive, maximumTicks),
        "AXIS_MODEL",
        SxbPriceChartCalculationsResultViewV1KindV1.AxisModel,
        nativeCall,
        result -> {
          SxbPriceChartCalculationsAxisModelTickViewV1T[] ticks = result.getAxisModelTicks();
          if (ticks == null) {
            throw new IllegalStateException("axis model ticks are missing");
          }
          List<PriceChartAxisModelV1.AxisTickV1> output =
              new ArrayList<PriceChartAxisModelV1.AxisTickV1>(ticks.length);
          for (SxbPriceChartCalculationsAxisModelTickViewV1T tick : ticks) {
            if (tick == null) {
              throw new IllegalStateException("axis model tick is missing");
            }
            output.add(
                new PriceChartAxisModelV1.AxisTickV1(
                    tick.getCandleIndex(), tick.getDayId(), tick.getTick()));
          }
          return unmodifiableList(output);
        });
  }

  static SxbOp135CalculatePriceChartRequestV1T movingAverageRequest(List<Long> values, int period) {
    Objects.requireNonNull(values, "values");
    SxbOp135CalculatePriceChartRequestV1T request = new SxbOp135CalculatePriceChartRequestV1T();
    request.setTag(SxbPriceChartCalculationsRequestV1KindV1.MovingAverage);
    request.setValues(optionalLongArray(values));
    request.setPeriod(period);
    return request;
  }

  static SxbOp135CalculatePriceChartRequestV1T technicalRequest(
      String operation, List<Long> closes) {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(closes, "closes");
    SxbOp135CalculatePriceChartRequestV1T request = new SxbOp135CalculatePriceChartRequestV1T();
    request.setTag(
        "MACD".equals(operation)
            ? SxbPriceChartCalculationsRequestV1KindV1.Macd
            : "KDJ".equals(operation)
                ? SxbPriceChartCalculationsRequestV1KindV1.Kdj
                : throwUnsupportedOperation(operation));
    request.setCloses(optionalLongArray(closes));
    return request;
  }

  static SxbOp135CalculatePriceChartRequestV1T axisRequest(
      String operation, long minimumRaw, long maximumRaw, int maximumTicks) {
    Objects.requireNonNull(operation, "operation");
    SxbOp135CalculatePriceChartRequestV1T request = new SxbOp135CalculatePriceChartRequestV1T();
    switch (operation) {
      case "AXIS_NICE_STEP":
        request.setTag(SxbPriceChartCalculationsRequestV1KindV1.AxisNiceStep);
        break;
      case "AXIS_TICKS":
        request.setTag(SxbPriceChartCalculationsRequestV1KindV1.AxisTicks);
        break;
      default:
        throw new IllegalArgumentException("unsupported price chart axis operation");
    }
    request.setMinimumRaw(minimumRaw);
    request.setMaximumRaw(maximumRaw);
    request.setMaximumTicks(maximumTicks);
    return request;
  }

  static SxbOp135CalculatePriceChartRequestV1T axisModelRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startIndex,
      int endExclusive,
      int maximumTicks) {
    Objects.requireNonNull(candles, "candles");
    SxbOp135CalculatePriceChartRequestV1T request = new SxbOp135CalculatePriceChartRequestV1T();
    request.setTag(SxbPriceChartCalculationsRequestV1KindV1.AxisModel);
    SxbOptionalPriceChartCalculationsAxisCandleRequestV1T[] encoded =
        new SxbOptionalPriceChartCalculationsAxisCandleRequestV1T[candles.size()];
    for (int index = 0; index < encoded.length; index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      SxbOptionalPriceChartCalculationsAxisCandleRequestV1T wrapper =
          new SxbOptionalPriceChartCalculationsAxisCandleRequestV1T();
      if (candle != null) {
        wrapper.setHasValue(true);
        SxbPriceChartCalculationsAxisCandleRequestV1T value =
            new SxbPriceChartCalculationsAxisCandleRequestV1T();
        value.setDayId(candle.endDayId());
        value.setTick(candle.endTick());
        wrapper.setValue(value);
      } else {
        wrapper.setHasValue(false);
      }
      encoded[index] = wrapper;
    }
    request.setCandles(encoded);
    request.setStartIndex(startIndex);
    request.setEndExclusive(endExclusive);
    request.setMaximumTicks(maximumTicks);
    return request;
  }

  private static <T> T execute(
      SxbOp135CalculatePriceChartRequestV1T request,
      String expectedOperation,
      int expectedKind,
      PriceChartCalculationTransportV1.Call nativeCall,
      ResultDecoder<T> decoder) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    final ResponseEnvelopeV1T response;
    try {
      response =
          Objects.requireNonNull(nativeCall.invoke(request), "price chart calculation response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart calculation native call failed", failure);
    }
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("price chart calculation failure payload is inconsistent");
      }
      throw domainFailure(diagnostic);
    }
    if (response.getStatus() != LiveStatus.CALCULATED) {
      throw new IllegalStateException("price chart calculation success payload is inconsistent");
    }
    if (response.getSchemaVersion() != 1L) {
      throw new IllegalStateException("price chart calculation schemaVersion is unsupported");
    }
    final sxb.protocol.SxbOp135CalculatePriceChartResultV1T payload;
    try {
      payload = GeneratedLiveOperationBindingsV1.requireResultOp135(response);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("price chart calculation result is invalid", failure);
    }
    if (!expectedOperation.equals(payload.getOperation())) {
      throw new IllegalStateException("price chart calculation operation is inconsistent");
    }
    SxbPriceChartCalculationsResultViewV1T result = payload.getResult();
    if (result == null || result.getKind() != expectedKind) {
      throw new IllegalStateException("price chart calculation result kind is inconsistent");
    }
    return decoder.decode(result);
  }

  private static RuntimeException domainFailure(String diagnosticCode) {
    switch (diagnosticCode) {
      case "SXB-PRICE-CHART-MA-PERIOD":
        return new IllegalArgumentException("period must be positive");
      case "SXB-PRICE-CHART-MA-VALUE-NULL":
        return new NullPointerException("value");
      case "SXB-PRICE-CHART-MA-VALUE":
        return new IllegalArgumentException("values must be non-negative");
      case "SXB-PRICE-CHART-MA-OVERFLOW":
      case "SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW":
        return new ArithmeticException("long overflow");
      case "SXB-PRICE-CHART-CLOSE-NULL":
        return new NullPointerException("close");
      case "SXB-PRICE-CHART-CLOSE-RANGE":
        return new IllegalArgumentException("closes must be positive");
      case "SXB-PRICE-CHART-AXIS-RANGE":
        return new IllegalArgumentException("price range must be positive and increasing");
      case "SXB-PRICE-CHART-AXIS-MAX-TICKS":
      case "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS":
        return new IllegalArgumentException("maximumTicks must be positive");
      case "SXB-PRICE-CHART-AXIS-MODEL-WINDOW":
        return new IllegalArgumentException("chart axis window is outside the candle list");
      case "SXB-PRICE-CHART-AXIS-MODEL-CANDLE":
        return new NullPointerException("candle");
      case "SXB-PRICE-CHART-REQUEST":
      case "SXB-PRICE-CHART-CAPACITY":
      case "SXB-PRICE-CHART-SERIALIZE":
        return new IllegalStateException(
            "price chart calculation protocol failure: " + diagnosticCode);
      default:
        return new IllegalStateException(
            "price chart calculation rejected with unknown diagnostic: " + diagnosticCode);
    }
  }

  private static List<OptionalLong> numberList(SxbOptionalLongV1T[] values, String label) {
    if (values == null) {
      throw new IllegalStateException(label + " are missing");
    }
    List<OptionalLong> result = new ArrayList<OptionalLong>(values.length);
    for (SxbOptionalLongV1T value : values) {
      if (value == null) {
        throw new IllegalStateException(label + " contains a null element");
      }
      result.add(value.getHasValue() ? OptionalLong.of(value.getValue()) : OptionalLong.empty());
    }
    return unmodifiableList(result);
  }

  private static SxbOptionalLongV1T[] optionalLongArray(List<Long> values) {
    SxbOptionalLongV1T[] output = new SxbOptionalLongV1T[values.size()];
    for (int index = 0; index < output.length; index++) {
      Long value = values.get(index);
      SxbOptionalLongV1T encoded = new SxbOptionalLongV1T();
      encoded.setHasValue(value != null);
      if (value != null) {
        encoded.setValue(value.longValue());
      }
      output[index] = encoded;
    }
    return output;
  }

  private static int throwUnsupportedOperation(String operation) {
    throw new IllegalArgumentException("unsupported price chart technical operation: " + operation);
  }

  private static <T> List<T> unmodifiableList(List<T> values) {
    return Collections.unmodifiableList(new ArrayList<T>(values));
  }

  private interface ResultDecoder<T> {
    T decode(SxbPriceChartCalculationsResultViewV1T result);
  }
}
