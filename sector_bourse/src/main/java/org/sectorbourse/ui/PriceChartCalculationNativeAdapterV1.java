/*
 * 文件职责：序列化图表核心计算请求、调用无状态 ABI135、严格解析响应并重建既有不可变 DTO。
 * 边界与不变量：移动平均、MACD、KDJ、整档轴刻度与轴模型选择全部由 Rust 计算；本类不包含公式、
 * 回退算法或 BigDecimal 运算，只维护固定 JSON 字段和集合形状。响应必须拒绝重复、未知、缺失字段、
 * 浮点文本、错误操作名和不一致状态；所有成功集合均返回不可变副本。
 * 失败语义：原生不可用、连接错误或畸形响应抛出 IllegalStateException；Rust 领域拒绝映射为
 * IllegalArgumentException、NullPointerException 或 ArithmeticException，绝不返回部分结果。
 * 线程与生命周期：每次调用局部构造请求与解析树，不保存游戏对象、状态或缓存。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;

/** 图表纯计算的严格 ABI135 协议适配器。 */
final class PriceChartCalculationNativeAdapterV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final int MAX_JSON_DEPTH = 64;
  private static final Set<String> RESPONSE_FIELDS =
      fields("schemaVersion", "status", "operation", "diagnosticCode", "result");
  private static final Set<String> MOVING_AVERAGE_FIELDS = fields("kind", "values");
  private static final Set<String> MACD_FIELDS = fields("kind", "dif", "dea", "histogram");
  private static final Set<String> KDJ_FIELDS = fields("kind", "k", "d", "j");
  private static final Set<String> AXIS_STEP_FIELDS = fields("kind", "stepRaw");
  private static final Set<String> AXIS_TICKS_FIELDS = fields("kind", "ticks");
  private static final Set<String> AXIS_TICK_FIELDS = fields("priceRaw", "ratioBits");
  private static final Set<String> AXIS_MODEL_FIELDS = fields("kind", "ticks");
  private static final Set<String> AXIS_MODEL_TICK_FIELDS = fields("candleIndex", "dayId", "tick");
  private static final int MAX_RATIO_BITS = Float.floatToRawIntBits(1f);

  private PriceChartCalculationNativeAdapterV1() {}

  static List<OptionalLong> movingAverage(List<Long> values, int period) {
    return movingAverage(values, period, PriceChartCalculationTransportV1.requiredCall());
  }

  static List<OptionalLong> movingAverage(
      List<Long> values, int period, UnaryOperator<String> nativeCall) {
    String request = movingAverageRequest(values, period);
    return execute(
        request,
        "MOVING_AVERAGE",
        "MOVING_AVERAGE",
        nativeCall,
        result -> {
          requireExactFields(result, MOVING_AVERAGE_FIELDS, "moving-average result");
          return optionalLongList(result.get("values"), "moving-average values");
        });
  }

  static PriceChartTechnicalIndicatorsV1.MacdSeries macd(List<Long> closes) {
    return macd(closes, PriceChartCalculationTransportV1.requiredCall());
  }

  static PriceChartTechnicalIndicatorsV1.MacdSeries macd(
      List<Long> closes, UnaryOperator<String> nativeCall) {
    String request = technicalRequest("MACD", closes);
    return execute(
        request,
        "MACD",
        "MACD",
        nativeCall,
        result -> {
          requireExactFields(result, MACD_FIELDS, "MACD result");
          return new PriceChartTechnicalIndicatorsV1.MacdSeries(
              optionalLongList(result.get("dif"), "MACD dif"),
              optionalLongList(result.get("dea"), "MACD dea"),
              optionalLongList(result.get("histogram"), "MACD histogram"));
        });
  }

  static PriceChartTechnicalIndicatorsV1.KdjSeries kdj(List<Long> closes) {
    return kdj(closes, PriceChartCalculationTransportV1.requiredCall());
  }

  static PriceChartTechnicalIndicatorsV1.KdjSeries kdj(
      List<Long> closes, UnaryOperator<String> nativeCall) {
    String request = technicalRequest("KDJ", closes);
    return execute(
        request,
        "KDJ",
        "KDJ",
        nativeCall,
        result -> {
          requireExactFields(result, KDJ_FIELDS, "KDJ result");
          return new PriceChartTechnicalIndicatorsV1.KdjSeries(
              optionalLongList(result.get("k"), "KDJ k"),
              optionalLongList(result.get("d"), "KDJ d"),
              optionalLongList(result.get("j"), "KDJ j"));
        });
  }

  static long niceStep(long minimumRaw, long maximumRaw, int maximumTicks) {
    return niceStep(
        minimumRaw, maximumRaw, maximumTicks, PriceChartCalculationTransportV1.requiredCall());
  }

  static long niceStep(
      long minimumRaw, long maximumRaw, int maximumTicks, UnaryOperator<String> nativeCall) {
    String request = axisRequest("AXIS_NICE_STEP", minimumRaw, maximumRaw, maximumTicks);
    return execute(
        request,
        "AXIS_NICE_STEP",
        "AXIS_NICE_STEP",
        nativeCall,
        result -> {
          requireExactFields(result, AXIS_STEP_FIELDS, "axis step result");
          return requireLong(result.get("stepRaw"), "stepRaw");
        });
  }

  static List<PriceChartAxisScaleV1.TickV1> ticks(
      long minimumRaw, long maximumRaw, int maximumTicks) {
    return ticks(
        minimumRaw, maximumRaw, maximumTicks, PriceChartCalculationTransportV1.requiredCall());
  }

  static List<PriceChartAxisScaleV1.TickV1> ticks(
      long minimumRaw, long maximumRaw, int maximumTicks, UnaryOperator<String> nativeCall) {
    String request = axisRequest("AXIS_TICKS", minimumRaw, maximumRaw, maximumTicks);
    return execute(
        request,
        "AXIS_TICKS",
        "AXIS_TICKS",
        nativeCall,
        result -> {
          requireExactFields(result, AXIS_TICKS_FIELDS, "axis ticks result");
          Object rawTicks = result.get("ticks");
          requireList(rawTicks, "axis ticks");
          List<PriceChartAxisScaleV1.TickV1> ticks =
              new ArrayList<PriceChartAxisScaleV1.TickV1>(((List<?>) rawTicks).size());
          for (Object rawTick : (List<?>) rawTicks) {
            Map<String, Object> tick = requireMap(rawTick, "axis tick");
            requireExactFields(tick, AXIS_TICK_FIELDS, "axis tick");
            long priceRaw = requireLong(tick.get("priceRaw"), "priceRaw");
            int ratioBits = requireInt(tick.get("ratioBits"), "ratioBits");
            if (ratioBits < 0 || ratioBits > MAX_RATIO_BITS) {
              throw new IllegalStateException("axis tick ratioBits is outside [0, 1]");
            }
            ticks.add(new PriceChartAxisScaleV1.TickV1(priceRaw, Float.intBitsToFloat(ratioBits)));
          }
          return unmodifiableList(ticks);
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
      UnaryOperator<String> nativeCall) {
    String request = axisModelRequest(candles, startIndex, endExclusive, maximumTicks);
    return execute(
        request,
        "AXIS_MODEL",
        "AXIS_MODEL",
        nativeCall,
        result -> {
          requireExactFields(result, AXIS_MODEL_FIELDS, "axis model result");
          Object rawTicks = result.get("ticks");
          requireList(rawTicks, "axis model ticks");
          List<PriceChartAxisModelV1.AxisTickV1> ticks =
              new ArrayList<PriceChartAxisModelV1.AxisTickV1>(((List<?>) rawTicks).size());
          for (Object rawTick : (List<?>) rawTicks) {
            Map<String, Object> tick = requireMap(rawTick, "axis model tick");
            requireExactFields(tick, AXIS_MODEL_TICK_FIELDS, "axis model tick");
            ticks.add(
                new PriceChartAxisModelV1.AxisTickV1(
                    requireInt(tick.get("candleIndex"), "candleIndex"),
                    requireLong(tick.get("dayId"), "dayId"),
                    requireLong(tick.get("tick"), "tick")));
          }
          return unmodifiableList(ticks);
        });
  }

  static String movingAverageRequest(List<Long> values, int period) {
    Objects.requireNonNull(values, "values");
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"MOVING_AVERAGE\",\"values\":");
    appendNullableLongList(request, values);
    request.append(",\"period\":").append(period).append('}');
    return request.toString();
  }

  static String technicalRequest(String operation, List<Long> closes) {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(closes, "closes");
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"").append(operation).append("\",\"closes\":");
    appendNullableLongList(request, closes);
    request.append('}');
    return request.toString();
  }

  static String axisRequest(String operation, long minimumRaw, long maximumRaw, int maximumTicks) {
    Objects.requireNonNull(operation, "operation");
    return "{\"operation\":\""
        + operation
        + "\",\"minimumRaw\":"
        + minimumRaw
        + ",\"maximumRaw\":"
        + maximumRaw
        + ",\"maximumTicks\":"
        + maximumTicks
        + '}';
  }

  static String axisModelRequest(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startIndex,
      int endExclusive,
      int maximumTicks) {
    Objects.requireNonNull(candles, "candles");
    StringBuilder request = new StringBuilder();
    request.append("{\"operation\":\"AXIS_MODEL\",\"candles\":[");
    for (int index = 0; index < candles.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      if (candle == null) {
        request.append("null");
      } else {
        request
            .append("{\"dayId\":")
            .append(candle.endDayId())
            .append(",\"tick\":")
            .append(candle.endTick())
            .append('}');
      }
    }
    request
        .append("],\"startIndex\":")
        .append(startIndex)
        .append(",\"endExclusive\":")
        .append(endExclusive)
        .append(",\"maximumTicks\":")
        .append(maximumTicks)
        .append('}');
    return request.toString();
  }

  private static void appendNullableLongList(StringBuilder output, List<Long> values) {
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      Long value = values.get(index);
      if (value == null) {
        output.append("null");
      } else {
        output.append(value.longValue());
      }
    }
    output.append(']');
  }

  private static <T> T execute(
      String request,
      String expectedOperation,
      String expectedKind,
      UnaryOperator<String> nativeCall,
      ResultDecoder<T> decoder) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart calculation native call failed", failure);
    }
    if (response == null) {
      throw new IllegalStateException("price chart calculation response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJsonParser.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "price chart calculation response is not strict JSON", failure);
    }
    requireExactFields(root, RESPONSE_FIELDS, "price chart calculation response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("price chart calculation schema is unsupported");
    }
    Object status = root.get("status");
    Object operation = root.get("operation");
    Object diagnostic = root.get("diagnosticCode");
    Object result = root.get("result");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("price chart calculation failure payload is inconsistent");
      }
      if (operation != null && !expectedOperation.equals(operation)) {
        throw new IllegalStateException(
            "price chart calculation failure operation is inconsistent");
      }
      if (result != null) {
        throw new IllegalStateException(
            "price chart calculation failure response contains a result");
      }
      throw domainFailure((String) diagnostic);
    }
    if (!"CALCULATED".equals(status)
        || diagnostic != null
        || !expectedOperation.equals(operation)
        || !(result instanceof Map)) {
      throw new IllegalStateException("price chart calculation success payload is inconsistent");
    }
    Map<String, Object> resultMap = requireMap(result, "price chart calculation result");
    Object kind = resultMap.get("kind");
    if (!expectedKind.equals(kind)) {
      throw new IllegalStateException("price chart calculation result kind is inconsistent");
    }
    return decoder.decode(resultMap);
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

  private static List<OptionalLong> optionalLongList(Object value, String label) {
    requireList(value, label);
    List<?> raw = (List<?>) value;
    List<OptionalLong> result = new ArrayList<OptionalLong>(raw.size());
    for (Object element : raw) {
      if (element == null) {
        result.add(OptionalLong.empty());
      } else if (element instanceof Long) {
        result.add(OptionalLong.of(((Long) element).longValue()));
      } else {
        throw new IllegalStateException(label + " contains a non-integer element");
      }
    }
    return unmodifiableList(result);
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException(label + " must be an object");
    }
    Map<?, ?> raw = (Map<?, ?>) value;
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : raw.entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException(label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static void requireList(Object value, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException(label + " must be an array");
    }
  }

  private static void requireExactFields(
      Map<String, Object> values, Set<String> expected, String label) {
    if (!values.keySet().equals(expected)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException(label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static int requireInt(Object value, String label) {
    long parsed = requireLong(value, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw new IllegalStateException(label + " is outside int range");
    }
    return (int) parsed;
  }

  private static <T> List<T> unmodifiableList(List<T> values) {
    return Collections.unmodifiableList(new ArrayList<T>(values));
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private interface ResultDecoder<T> {
    T decode(Map<String, Object> result);
  }

  /** 仅解析响应对象树的严格 JSON 递归下降 parser；拒绝重复字段浮点数和非法转义。 */
  private static final class StrictJsonParser {
    private final String source;
    private int index;
    private int depth;

    private StrictJsonParser(String source) {
      this.source = source;
    }

    static Map<String, Object> parseObject(String source) {
      if (source == null) {
        throw new NullPointerException("source");
      }
      StrictJsonParser parser = new StrictJsonParser(source);
      Object value = parser.parseValue();
      parser.skipWhitespace();
      if (!parser.atEnd()) {
        throw parser.failure("trailing content");
      }
      if (!(value instanceof Map)) {
        throw parser.failure("document must be a JSON object");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> object = (Map<String, Object>) value;
      return object;
    }

    private Object parseValue() {
      skipWhitespace();
      if (atEnd()) {
        throw failure("expected value");
      }
      char current = source.charAt(index);
      if (current == '{') {
        return parseObjectValue();
      }
      if (current == '[') {
        return parseArrayValue();
      }
      if (current == '"') {
        return parseStringValue();
      }
      if (current == 't') {
        parseLiteral("true");
        return Boolean.TRUE;
      }
      if (current == 'f') {
        parseLiteral("false");
        return Boolean.FALSE;
      }
      if (current == 'n') {
        parseLiteral("null");
        return null;
      }
      if (current == '-' || (current >= '0' && current <= '9')) {
        return Long.valueOf(parseInteger());
      }
      throw failure("unsupported value");
    }

    private Map<String, Object> parseObjectValue() {
      enterDepth();
      expect('{');
      LinkedHashMap<String, Object> result = new LinkedHashMap<String, Object>();
      skipWhitespace();
      if (consume('}')) {
        depth--;
        return result;
      }
      while (true) {
        skipWhitespace();
        if (atEnd() || source.charAt(index) != '"') {
          throw failure("expected object key");
        }
        String key = parseStringValue();
        if (result.containsKey(key)) {
          throw failure("duplicate object key: " + key);
        }
        skipWhitespace();
        expect(':');
        result.put(key, parseValue());
        skipWhitespace();
        if (consume('}')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    private List<Object> parseArrayValue() {
      enterDepth();
      expect('[');
      List<Object> result = new ArrayList<Object>();
      skipWhitespace();
      if (consume(']')) {
        depth--;
        return result;
      }
      while (true) {
        result.add(parseValue());
        skipWhitespace();
        if (consume(']')) {
          depth--;
          return result;
        }
        expect(',');
      }
    }

    private void enterDepth() {
      depth++;
      if (depth > MAX_JSON_DEPTH) {
        throw failure("maximum JSON nesting depth exceeded");
      }
    }

    private String parseStringValue() {
      expect('"');
      StringBuilder result = new StringBuilder();
      while (!atEnd()) {
        char current = source.charAt(index++);
        if (current == '"') {
          return result.toString();
        }
        if (current == '\\') {
          result.append(parseEscapeValue());
        } else {
          if (current < 0x20) {
            throw failure("unescaped control character in string");
          }
          if (Character.isHighSurrogate(current)) {
            if (atEnd() || !Character.isLowSurrogate(source.charAt(index))) {
              throw failure("unpaired high surrogate in string");
            }
            result.append(current);
            result.append(source.charAt(index++));
            continue;
          }
          if (Character.isLowSurrogate(current)) {
            throw failure("unpaired low surrogate in string");
          }
          result.append(current);
        }
      }
      throw failure("unterminated string");
    }

    private String parseEscapeValue() {
      if (atEnd()) {
        throw failure("unterminated escape");
      }
      char escaped = source.charAt(index++);
      switch (escaped) {
        case '"':
          return "\"";
        case '\\':
          return "\\";
        case '/':
          return "/";
        case 'b':
          return "\b";
        case 'f':
          return "\f";
        case 'n':
          return "\n";
        case 'r':
          return "\r";
        case 't':
          return "\t";
        case 'u':
          return parseUnicodeEscape();
        default:
          throw failure("invalid string escape");
      }
    }

    private String parseUnicodeEscape() {
      char first = parseUnicodeCodeUnit();
      if (Character.isHighSurrogate(first)) {
        if (index + 1 >= source.length()
            || source.charAt(index) != '\\'
            || source.charAt(index + 1) != 'u') {
          throw failure("high surrogate must be followed by a unicode low surrogate");
        }
        index += 2;
        char second = parseUnicodeCodeUnit();
        if (!Character.isLowSurrogate(second)) {
          throw failure("unpaired high surrogate in unicode escape");
        }
        return new String(new char[] {first, second});
      }
      if (Character.isLowSurrogate(first)) {
        throw failure("unpaired low surrogate in unicode escape");
      }
      return String.valueOf(first);
    }

    private char parseUnicodeCodeUnit() {
      if (index + 4 > source.length()) {
        throw failure("truncated unicode escape");
      }
      int value = 0;
      for (int digit = 0; digit < 4; digit++) {
        int hex = asciiHexValue(source.charAt(index++));
        if (hex < 0) {
          throw failure("invalid unicode escape");
        }
        value = (value << 4) | hex;
      }
      return (char) value;
    }

    private static int asciiHexValue(char value) {
      if (value >= '0' && value <= '9') {
        return value - '0';
      }
      if (value >= 'a' && value <= 'f') {
        return value - 'a' + 10;
      }
      if (value >= 'A' && value <= 'F') {
        return value - 'A' + 10;
      }
      return -1;
    }

    private long parseInteger() {
      int start = index;
      if (source.charAt(index) == '-') {
        index++;
        if (atEnd()) {
          throw failure("truncated integer");
        }
      }
      if (source.charAt(index) == '0') {
        index++;
        if (!atEnd() && Character.isDigit(source.charAt(index))) {
          throw failure("leading zero in integer");
        }
      } else {
        if (source.charAt(index) < '1' || source.charAt(index) > '9') {
          throw failure("invalid integer");
        }
        while (!atEnd() && Character.isDigit(source.charAt(index))) {
          index++;
        }
      }
      if (!atEnd()
          && (source.charAt(index) == '.'
              || source.charAt(index) == 'e'
              || source.charAt(index) == 'E')) {
        throw failure("chart protocol requires integer numbers");
      }
      try {
        return Long.parseLong(source.substring(start, index));
      } catch (NumberFormatException exception) {
        throw failure("integer is outside long range");
      }
    }

    private void parseLiteral(String literal) {
      if (!source.startsWith(literal, index)) {
        throw failure("expected " + literal);
      }
      index += literal.length();
    }

    private void expect(char expected) {
      skipWhitespace();
      if (atEnd() || source.charAt(index) != expected) {
        throw failure("expected '" + expected + "'");
      }
      index++;
    }

    private boolean consume(char expected) {
      if (!atEnd() && source.charAt(index) == expected) {
        index++;
        return true;
      }
      return false;
    }

    private void skipWhitespace() {
      while (!atEnd()) {
        char current = source.charAt(index);
        if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
          return;
        }
        index++;
      }
    }

    private boolean atEnd() {
      return index >= source.length();
    }

    private IllegalArgumentException failure(String message) {
      return new IllegalArgumentException(message + " at JSON index " + index);
    }
  }
}
