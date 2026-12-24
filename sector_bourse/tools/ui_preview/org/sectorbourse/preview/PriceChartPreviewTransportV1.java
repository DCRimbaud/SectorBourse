/*
 * 文件职责：为离线 Java2D 预览同时提供 ABI135 基础计算与 ABI136 投影传输夹具。
 * 边界：只存在于 tools/ui_preview，不进入生产 Java 或游戏运行时；请求和响应保持严格
 * camelCase 协议形状，数值与 Rust 冻结向量一致。
 * 线程与生命周期：静态绑定进程级预览入口；每次调用只读取请求并返回局部响应，不持有业务状态。
 * 失败语义：协议字段错误返回 INVALID_INPUT 与稳定诊断，领域失败不返回部分结果。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.preview;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.ui.PriceChartCalculationTransportV1;
import org.sectorbourse.ui.PriceChartProjectionTransportV1;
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

/** 离线预览专用 ABI135/136 图表计算夹具入口。 */
final class PriceChartPreviewTransportV1 {
  private static final int MAX_TICKS = 32;
  private static final Set<String> MOVING_AVERAGE_FIELDS = fields("operation", "values", "period");
  private static final Set<String> TECHNICAL_FIELDS = fields("operation", "closes");
  private static final Set<String> AXIS_FIELDS =
      fields("operation", "minimumRaw", "maximumRaw", "maximumTicks");
  private static final Set<String> AXIS_MODEL_FIELDS =
      fields("operation", "candles", "startIndex", "endExclusive", "maximumTicks");
  private static final Set<String> AXIS_CANDLE_FIELDS = fields("dayId", "tick");

  private PriceChartPreviewTransportV1() {}

  /** 把预览夹具注入主源码集的无状态传输端口。 */
  static void install() {
    PriceChartCalculationTransportV1.bind(PriceChartPreviewTransportV1::calculate);
    PriceChartProjectionTransportV1.bind(PriceChartProjectionPreviewTransportV1::calculate);
  }

  /** 将生成 typed 请求转换为冻结的离线向量执行并重建 typed 结果。 */
  static ResponseEnvelopeV1T calculate(SxbOp135CalculatePriceChartRequestV1T request) {
    return toEnvelope(calculateJson(toJson(request)));
  }

  private static String toJson(SxbOp135CalculatePriceChartRequestV1T request) {
    int tag = request.getTag();
    StringBuilder output = new StringBuilder();
    switch (tag) {
      case SxbPriceChartCalculationsRequestV1KindV1.MovingAverage:
        output.append("{\"operation\":\"MOVING_AVERAGE\",\"values\":");
        appendOptionalLongRequests(output, request.getValues());
        output.append(",\"period\":").append(request.getPeriod()).append('}');
        return output.toString();
      case SxbPriceChartCalculationsRequestV1KindV1.Macd:
        output.append("{\"operation\":\"MACD\",\"closes\":");
        appendOptionalLongRequests(output, request.getCloses());
        return output.append('}').toString();
      case SxbPriceChartCalculationsRequestV1KindV1.Kdj:
        output.append("{\"operation\":\"KDJ\",\"closes\":");
        appendOptionalLongRequests(output, request.getCloses());
        return output.append('}').toString();
      case SxbPriceChartCalculationsRequestV1KindV1.AxisNiceStep:
        return axisJson("AXIS_NICE_STEP", request);
      case SxbPriceChartCalculationsRequestV1KindV1.AxisTicks:
        return axisJson("AXIS_TICKS", request);
      case SxbPriceChartCalculationsRequestV1KindV1.AxisModel:
        output.append("{\"operation\":\"AXIS_MODEL\",\"candles\":[");
        SxbOptionalPriceChartCalculationsAxisCandleRequestV1T[] candles = request.getCandles();
        if (candles == null) {
          throw new IllegalArgumentException("axis model candles are missing");
        }
        for (int index = 0; index < candles.length; index++) {
          if (index > 0) {
            output.append(',');
          }
          SxbOptionalPriceChartCalculationsAxisCandleRequestV1T encoded = candles[index];
          if (encoded == null || !encoded.getHasValue() || encoded.getValue() == null) {
            output.append("null");
          } else {
            output
                .append("{\"dayId\":")
                .append(encoded.getValue().getDayId())
                .append(",\"tick\":")
                .append(encoded.getValue().getTick())
                .append('}');
          }
        }
        return output
            .append("],\"startIndex\":")
            .append(request.getStartIndex())
            .append(",\"endExclusive\":")
            .append(request.getEndExclusive())
            .append(",\"maximumTicks\":")
            .append(request.getMaximumTicks())
            .append('}')
            .toString();
      default:
        throw new IllegalArgumentException("unsupported price chart calculation tag: " + tag);
    }
  }

  private static String axisJson(String operation, SxbOp135CalculatePriceChartRequestV1T request) {
    return "{\"operation\":\""
        + operation
        + "\",\"minimumRaw\":"
        + request.getMinimumRaw()
        + ",\"maximumRaw\":"
        + request.getMaximumRaw()
        + ",\"maximumTicks\":"
        + request.getMaximumTicks()
        + "}";
  }

  private static void appendOptionalLongRequests(
      StringBuilder output, SxbOptionalLongV1T[] values) {
    if (values == null) {
      throw new IllegalArgumentException("optional long array is missing");
    }
    output.append('[');
    for (int index = 0; index < values.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalLongV1T value = values[index];
      if (value == null) {
        output.append("null");
      } else {
        if (!value.getHasValue()) {
          output.append("null");
        } else {
          output.append(value.getValue());
        }
      }
    }
    output.append(']');
  }

  private static ResponseEnvelopeV1T toEnvelope(String responseJson) {
    Map<String, Object> root = StrictJson.parseObject(responseJson);
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART);
    String status = (String) root.get("status");
    if ("INVALID_INPUT".equals(status)) {
      response.setStatus(LiveStatus.INVALID_INPUT);
      response.setDiagnosticCode((String) root.get("diagnosticCode"));
      return response;
    }
    if (!"CALCULATED".equals(status)) {
      throw new IllegalArgumentException("unexpected preview calculation status: " + status);
    }
    response.setStatus(LiveStatus.CALCULATED);
    SxbOp135CalculatePriceChartResultV1T payload = new SxbOp135CalculatePriceChartResultV1T();
    payload.setOperation((String) root.get("operation"));
    payload.setResult(resultView(asMap(root.get("result"))));
    OperationResultHighUnion union = new OperationResultHighUnion();
    union.setType(OperationResultHigh.SxbOp135CalculatePriceChartResultV1);
    union.setValue(payload);
    response.setHighResult(union);
    return response;
  }

  private static SxbPriceChartCalculationsResultViewV1T resultView(Map<String, Object> result) {
    String kind = (String) result.get("kind");
    SxbPriceChartCalculationsResultViewV1T view = new SxbPriceChartCalculationsResultViewV1T();
    if ("MOVING_AVERAGE".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.MovingAverage);
      view.setValues(optionalLongs(result.get("values")));
      return view;
    }
    if ("MACD".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.Macd);
      view.setDif(optionalLongs(result.get("dif")));
      view.setDea(optionalLongs(result.get("dea")));
      view.setHistogram(optionalLongs(result.get("histogram")));
      return view;
    }
    if ("KDJ".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.Kdj);
      view.setK(optionalLongs(result.get("k")));
      view.setD(optionalLongs(result.get("d")));
      view.setJ(optionalLongs(result.get("j")));
      return view;
    }
    if ("AXIS_NICE_STEP".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.AxisNiceStep);
      view.setStepRaw(asLong(result.get("stepRaw")));
      return view;
    }
    if ("AXIS_TICKS".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.AxisTicks);
      List<Object> ticks = asList(result.get("ticks"));
      SxbPriceChartCalculationsAxisTickViewV1T[] encoded =
          new SxbPriceChartCalculationsAxisTickViewV1T[ticks.size()];
      for (int index = 0; index < ticks.size(); index++) {
        Map<String, Object> tick = asMap(ticks.get(index));
        encoded[index] = new SxbPriceChartCalculationsAxisTickViewV1T();
        encoded[index].setPriceRaw(asLong(tick.get("priceRaw")));
        encoded[index].setRatioBits(asLong(tick.get("ratioBits")));
      }
      view.setAxisTicksTicks(encoded);
      return view;
    }
    if ("AXIS_MODEL".equals(kind)) {
      view.setKind(SxbPriceChartCalculationsResultViewV1KindV1.AxisModel);
      List<Object> ticks = asList(result.get("ticks"));
      SxbPriceChartCalculationsAxisModelTickViewV1T[] encoded =
          new SxbPriceChartCalculationsAxisModelTickViewV1T[ticks.size()];
      for (int index = 0; index < ticks.size(); index++) {
        Map<String, Object> tick = asMap(ticks.get(index));
        encoded[index] = new SxbPriceChartCalculationsAxisModelTickViewV1T();
        encoded[index].setCandleIndex(asLong(tick.get("candleIndex")).intValue());
        encoded[index].setDayId(asLong(tick.get("dayId")));
        encoded[index].setTick(asLong(tick.get("tick")));
      }
      view.setAxisModelTicks(encoded);
      return view;
    }
    throw new IllegalArgumentException("unsupported preview calculation kind: " + kind);
  }

  private static SxbOptionalLongV1T[] optionalLongs(Object raw) {
    List<Object> values = asList(raw);
    SxbOptionalLongV1T[] output = new SxbOptionalLongV1T[values.size()];
    for (int index = 0; index < values.size(); index++) {
      SxbOptionalLongV1T encoded = new SxbOptionalLongV1T();
      Object value = values.get(index);
      if (value != null) {
        encoded.setHasValue(true);
        encoded.setValue(asLong(value));
      }
      output[index] = encoded;
    }
    return output;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException("expected object");
    }
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> asList(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException("expected array");
    }
    return (List<Object>) value;
  }

  private static Long asLong(Object value) {
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException("expected integer");
    }
    return (Long) value;
  }

  /** 按 ABI135 协议计算一次预览请求。 */
  static String calculateJson(String requestJson) {
    Map<String, Object> request;
    try {
      request = StrictJson.parseObject(Objects.requireNonNull(requestJson, "requestJson"));
    } catch (RuntimeException failure) {
      return invalid(null, "SXB-PRICE-CHART-REQUEST");
    }
    Object rawOperation = request.get("operation");
    if (!(rawOperation instanceof String)) {
      return invalid(null, "SXB-PRICE-CHART-REQUEST");
    }
    String operation = (String) rawOperation;
    try {
      switch (operation) {
        case "MOVING_AVERAGE":
          requireExactFields(request, MOVING_AVERAGE_FIELDS);
          return calculateMovingAverage(
              nullableLongList(request.get("values")), requireInt(request.get("period")));
        case "MACD":
          requireExactFields(request, TECHNICAL_FIELDS);
          return calculateMacd(nullableLongList(request.get("closes")));
        case "KDJ":
          requireExactFields(request, TECHNICAL_FIELDS);
          return calculateKdj(nullableLongList(request.get("closes")));
        case "AXIS_NICE_STEP":
          requireExactFields(request, AXIS_FIELDS);
          return calculateAxisStep(
              requireLong(request.get("minimumRaw")),
              requireLong(request.get("maximumRaw")),
              requireInt(request.get("maximumTicks")));
        case "AXIS_TICKS":
          requireExactFields(request, AXIS_FIELDS);
          return calculateAxisTicks(
              requireLong(request.get("minimumRaw")),
              requireLong(request.get("maximumRaw")),
              requireInt(request.get("maximumTicks")));
        case "AXIS_MODEL":
          requireExactFields(request, AXIS_MODEL_FIELDS);
          return calculateAxisModel(
              candleList(request.get("candles")),
              requireInt(request.get("startIndex")),
              requireInt(request.get("endExclusive")),
              requireInt(request.get("maximumTicks")));
        default:
          return invalid(null, "SXB-PRICE-CHART-REQUEST");
      }
    } catch (InvalidRequest failure) {
      return invalid(null, "SXB-PRICE-CHART-REQUEST");
    }
  }

  private static String calculateMovingAverage(List<Long> values, int period) {
    if (period <= 0) {
      return invalid("MOVING_AVERAGE", "SXB-PRICE-CHART-MA-PERIOD");
    }
    List<Long> result = new ArrayList<Long>(values.size());
    long sum = 0L;
    for (int index = 0; index < values.size(); index++) {
      Long value = values.get(index);
      if (value == null) {
        return invalid("MOVING_AVERAGE", "SXB-PRICE-CHART-MA-VALUE-NULL");
      }
      if (value.longValue() < 0L) {
        return invalid("MOVING_AVERAGE", "SXB-PRICE-CHART-MA-VALUE");
      }
      try {
        sum = Math.addExact(sum, value.longValue());
      } catch (ArithmeticException overflow) {
        return invalid("MOVING_AVERAGE", "SXB-PRICE-CHART-MA-OVERFLOW");
      }
      if (index >= period) {
        sum -= values.get(index - period).longValue();
      }
      result.add(index + 1 >= period ? Long.valueOf(sum / period) : null);
    }
    StringBuilder resultJson = new StringBuilder("{\"kind\":\"MOVING_AVERAGE\",\"values\":");
    appendNullableLongs(resultJson, result);
    resultJson.append('}');
    return success("MOVING_AVERAGE", resultJson.toString());
  }

  private static String calculateMacd(List<Long> closes) {
    String failure = validateCloses(closes);
    if (failure != null) {
      return invalid("MACD", failure);
    }
    List<Long> ema12 = ema(closes, 12);
    List<Long> ema26 = ema(closes, 26);
    List<Long> dif = new ArrayList<Long>(closes.size());
    for (int index = 0; index < closes.size(); index++) {
      dif.add(Long.valueOf(ema12.get(index).longValue() - ema26.get(index).longValue()));
    }
    List<Long> dea = ema(dif, 9);
    List<Long> difResult = new ArrayList<Long>(closes.size());
    List<Long> deaResult = new ArrayList<Long>(closes.size());
    List<Long> histogram = new ArrayList<Long>(closes.size());
    for (int index = 0; index < closes.size(); index++) {
      if (index < 25) {
        difResult.add(null);
        deaResult.add(null);
        histogram.add(null);
        continue;
      }
      long checkedDif = dif.get(index).longValue();
      long checkedDea = dea.get(index).longValue();
      try {
        histogram.add(Long.valueOf(Math.multiplyExact(2L, checkedDif - checkedDea)));
      } catch (ArithmeticException overflow) {
        return invalid("MACD", "SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW");
      }
      difResult.add(Long.valueOf(checkedDif));
      deaResult.add(Long.valueOf(checkedDea));
    }
    StringBuilder resultJson = new StringBuilder("{\"kind\":\"MACD\",\"dif\":");
    appendNullableLongs(resultJson, difResult);
    resultJson.append(",\"dea\":");
    appendNullableLongs(resultJson, deaResult);
    resultJson.append(",\"histogram\":");
    appendNullableLongs(resultJson, histogram);
    resultJson.append('}');
    return success("MACD", resultJson.toString());
  }

  private static String calculateKdj(List<Long> closes) {
    String failure = validateCloses(closes);
    if (failure != null) {
      return invalid("KDJ", failure);
    }
    List<Long> kValues = new ArrayList<Long>(closes.size());
    List<Long> dValues = new ArrayList<Long>(closes.size());
    List<Long> jValues = new ArrayList<Long>(closes.size());
    long previousK = 5_000L;
    long previousD = 5_000L;
    for (int index = 0; index < closes.size(); index++) {
      if (index < 8) {
        kValues.add(null);
        dValues.add(null);
        jValues.add(null);
        continue;
      }
      long highest = closes.get(index).longValue();
      long lowest = closes.get(index).longValue();
      for (int window = index - 8; window <= index; window++) {
        long value = closes.get(window).longValue();
        highest = Math.max(highest, value);
        lowest = Math.min(lowest, value);
      }
      long spread = highest - lowest;
      long rsv =
          spread == 0L
              ? 5_000L
              : ((closes.get(index).longValue() - lowest) * 10_000L + spread / 2L) / spread;
      long k = (previousK * 2L + rsv) / 3L;
      long d = (previousD * 2L + k) / 3L;
      long j = 3L * k - 2L * d;
      kValues.add(Long.valueOf(k));
      dValues.add(Long.valueOf(d));
      jValues.add(Long.valueOf(j));
      previousK = k;
      previousD = d;
    }
    StringBuilder resultJson = new StringBuilder("{\"kind\":\"KDJ\",\"k\":");
    appendNullableLongs(resultJson, kValues);
    resultJson.append(",\"d\":");
    appendNullableLongs(resultJson, dValues);
    resultJson.append(",\"j\":");
    appendNullableLongs(resultJson, jValues);
    resultJson.append('}');
    return success("KDJ", resultJson.toString());
  }

  private static String calculateAxisStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    String rangeFailure = validateAxisRange(minimumRaw, maximumRaw, maximumTicks);
    if (rangeFailure != null) {
      return invalid("AXIS_NICE_STEP", rangeFailure);
    }
    return success(
        "AXIS_NICE_STEP",
        "{\"kind\":\"AXIS_NICE_STEP\",\"stepRaw\":"
            + niceStep(minimumRaw, maximumRaw, maximumTicks)
            + "}");
  }

  private static String calculateAxisTicks(long minimumRaw, long maximumRaw, int maximumTicks) {
    String rangeFailure = validateAxisRange(minimumRaw, maximumRaw, maximumTicks);
    if (rangeFailure != null) {
      return invalid("AXIS_TICKS", rangeFailure);
    }
    long step = niceStep(minimumRaw, maximumRaw, maximumTicks);
    long firstMultiple = minimumRaw / step + (minimumRaw % step == 0L ? 0L : 1L);
    long lastMultiple = maximumRaw / step;
    if (lastMultiple < firstMultiple) {
      return success("AXIS_TICKS", "{\"kind\":\"AXIS_TICKS\",\"ticks\":[]}");
    }
    long count = lastMultiple - firstMultiple + 1L;
    if (count > MAX_TICKS) {
      return success("AXIS_TICKS", "{\"kind\":\"AXIS_TICKS\",\"ticks\":[]}");
    }
    double span = Math.max(1d, maximumRaw - (double) minimumRaw);
    StringBuilder ticks = new StringBuilder();
    long multiple = firstMultiple;
    while (multiple <= lastMultiple) {
      if (multiple > Long.MAX_VALUE / step) {
        break;
      }
      long raw = multiple * step;
      double ratio = (raw - (double) minimumRaw) / span;
      float ratioFloat = (float) Math.max(0d, Math.min(1d, ratio));
      if (ticks.length() > 0) {
        ticks.append(',');
      }
      ticks
          .append("{\"priceRaw\":")
          .append(raw)
          .append(",\"ratioBits\":")
          .append(Float.floatToRawIntBits(ratioFloat))
          .append('}');
      if (multiple == lastMultiple) {
        break;
      }
      multiple++;
    }
    return success("AXIS_TICKS", "{\"kind\":\"AXIS_TICKS\",\"ticks\":[" + ticks + "]}");
  }

  private static String calculateAxisModel(
      List<CandleTime> candles, int startIndex, int endExclusive, int maximumTicks) {
    if (maximumTicks <= 0) {
      return invalid("AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS");
    }
    if (startIndex < 0
        || endExclusive < 0
        || endExclusive > candles.size()
        || startIndex >= endExclusive) {
      return invalid("AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-WINDOW");
    }
    int visibleCount = endExclusive - startIndex;
    int tickCount = Math.min(maximumTicks, visibleCount);
    List<Long> tickIndices = new ArrayList<Long>(tickCount);
    if (tickCount == 1) {
      tickIndices.add(Long.valueOf(startIndex));
    } else {
      long previousIndex = -1L;
      for (int tick = 0; tick < tickCount; tick++) {
        long numerator = (long) tick * (visibleCount - 1L);
        long candleIndex = startIndex + (numerator + (tickCount - 1L) / 2L) / (tickCount - 1L);
        if (candleIndex != previousIndex) {
          tickIndices.add(Long.valueOf(candleIndex));
          previousIndex = candleIndex;
        }
      }
    }
    StringBuilder ticks = new StringBuilder();
    for (Long rawIndex : tickIndices) {
      int candleIndex = rawIndex.intValue();
      CandleTime candle = candles.get(candleIndex);
      if (candle == null) {
        return invalid("AXIS_MODEL", "SXB-PRICE-CHART-AXIS-MODEL-CANDLE");
      }
      if (ticks.length() > 0) {
        ticks.append(',');
      }
      ticks
          .append("{\"candleIndex\":")
          .append(candleIndex)
          .append(",\"dayId\":")
          .append(candle.dayId)
          .append(",\"tick\":")
          .append(candle.tick)
          .append('}');
    }
    return success("AXIS_MODEL", "{\"kind\":\"AXIS_MODEL\",\"ticks\":[" + ticks + "]}");
  }

  private static List<Long> ema(List<Long> values, int period) {
    if (values.isEmpty()) {
      return Collections.emptyList();
    }
    List<Long> result = new ArrayList<Long>(values.size());
    long current = values.get(0).longValue();
    result.add(Long.valueOf(current));
    for (int index = 1; index < values.size(); index++) {
      current = (values.get(index).longValue() * 2L + current * (period - 1L)) / (period + 1L);
      result.add(Long.valueOf(current));
    }
    return result;
  }

  private static String validateCloses(List<Long> closes) {
    for (Long close : closes) {
      if (close == null) {
        return "SXB-PRICE-CHART-CLOSE-NULL";
      }
      if (close.longValue() <= 0L) {
        return "SXB-PRICE-CHART-CLOSE-RANGE";
      }
    }
    return null;
  }

  private static String validateAxisRange(long minimumRaw, long maximumRaw, int maximumTicks) {
    if (minimumRaw <= 0L || maximumRaw <= minimumRaw) {
      return "SXB-PRICE-CHART-AXIS-RANGE";
    }
    if (maximumTicks <= 0) {
      return "SXB-PRICE-CHART-AXIS-MAX-TICKS";
    }
    return null;
  }

  private static long niceStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    long best = 1L;
    long fallback = 1L;
    for (long candidate : candidateSteps()) {
      long count = tickCount(minimumRaw, maximumRaw, candidate);
      if (count >= 1L) {
        fallback = candidate;
      }
      if (count >= 2L && count <= maximumTicks) {
        return candidate;
      }
      best = candidate;
    }
    return best <= maximumRaw ? best : fallback;
  }

  private static List<Long> candidateSteps() {
    List<Long> result = new ArrayList<Long>(64);
    long power = 1L;
    while (power <= Long.MAX_VALUE / 5L) {
      for (long factor : new long[] {1L, 2L, 5L}) {
        long candidate = power * factor;
        if (candidate > 0L) {
          result.add(Long.valueOf(candidate));
        }
      }
      if (power > Long.MAX_VALUE / 10L) {
        break;
      }
      power *= 10L;
    }
    return result;
  }

  private static long tickCount(long minimumRaw, long maximumRaw, long step) {
    long first = minimumRaw / step + (minimumRaw % step == 0L ? 0L : 1L);
    long last = maximumRaw / step;
    return last < first ? 0L : last - first + 1L;
  }

  private static List<Long> nullableLongList(Object raw) {
    if (!(raw instanceof List)) {
      throw new InvalidRequest();
    }
    List<?> source = (List<?>) raw;
    List<Long> result = new ArrayList<Long>(source.size());
    for (Object value : source) {
      if (value == null) {
        result.add(null);
      } else if (value instanceof Long) {
        result.add((Long) value);
      } else {
        throw new InvalidRequest();
      }
    }
    return result;
  }

  private static List<CandleTime> candleList(Object raw) {
    if (!(raw instanceof List)) {
      throw new InvalidRequest();
    }
    List<?> source = (List<?>) raw;
    List<CandleTime> result = new ArrayList<CandleTime>(source.size());
    for (Object value : source) {
      if (value == null) {
        result.add(null);
      } else if (value instanceof Map) {
        @SuppressWarnings("unchecked")
        Map<String, Object> candle = (Map<String, Object>) value;
        requireExactFields(candle, AXIS_CANDLE_FIELDS);
        result.add(
            new CandleTime(requireLong(candle.get("dayId")), requireLong(candle.get("tick"))));
      } else {
        throw new InvalidRequest();
      }
    }
    return result;
  }

  private static void requireExactFields(Map<String, Object> values, Set<String> expected) {
    if (!values.keySet().equals(expected)) {
      throw new InvalidRequest();
    }
  }

  private static long requireLong(Object value) {
    if (!(value instanceof Long)) {
      throw new InvalidRequest();
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value) {
    long parsed = requireLong(value);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new InvalidRequest();
    }
    return (int) parsed;
  }

  private static void appendNullableLongs(StringBuilder output, List<Long> values) {
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      Long value = values.get(index);
      if (value != null) {
        output.append(value.longValue());
      } else {
        output.append("null");
      }
    }
    output.append(']');
  }

  private static String success(String operation, String resultJson) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
        + operation
        + "\",\"diagnosticCode\":null,\"result\":"
        + resultJson
        + "}";
  }

  private static String invalid(String operationOrNull, String diagnosticCode) {
    String operationText = operationOrNull == null ? "null" : "\"" + operationOrNull + "\"";
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":"
        + operationText
        + ",\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"result\":null}";
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(List.of(names)));
  }

  private static final class CandleTime {
    private final long dayId;
    private final long tick;

    private CandleTime(long dayId, long tick) {
      this.dayId = dayId;
      this.tick = tick;
    }
  }

  private static final class InvalidRequest extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private InvalidRequest() {
      super(null, null, false, false);
    }
  }
}
