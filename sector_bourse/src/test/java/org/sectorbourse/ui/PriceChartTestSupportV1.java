/*
 * 测试职责：为图表协议测试绑定 ABI135 基础桩与 ABI136 完整投影预览夹具。
 * 边界：夹具只来自测试或 tools/ui_preview；生产源码不依赖测试或预览实现。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;

final class PriceChartTestSupportV1 {
  private PriceChartTestSupportV1() {}

  static String success(String operation, String resultJson) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
        + operation
        + "\",\"diagnosticCode\":null,\"result\":"
        + resultJson
        + "}";
  }

  static String invalid(String operationOrNull, String diagnosticCode) {
    String operation = operationOrNull == null ? "null" : "\"" + operationOrNull + "\"";
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":"
        + operation
        + ",\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"result\":null}";
  }

  static void installRenderSeriesStub() {
    PriceChartCalculationTransportV1.bind(PriceChartTestSupportV1::respond);
    PriceChartProjectionPreviewTransportV1.bind();
  }

  private static String respond(String request) {
    Map<String, Object> root = StrictJson.parseObject(request);
    String operation = (String) root.get("operation");
    if ("MOVING_AVERAGE".equals(operation)) {
      List<?> values = (List<?>) root.get("values");
      int period = ((Long) root.get("period")).intValue();
      StringBuilder result = new StringBuilder("{\"kind\":\"MOVING_AVERAGE\",\"values\":[");
      for (int index = 0; index < values.size(); index++) {
        if (index > 0) {
          result.append(',');
        }
        Object value = values.get(index);
        if (index + 1 < period || value == null) {
          result.append("null");
        } else {
          result.append(value);
        }
      }
      result.append("]}");
      return success(operation, result.toString());
    }
    if ("MACD".equals(operation) || "KDJ".equals(operation)) {
      List<?> closes = (List<?>) root.get("closes");
      String nullArray = nullArray(closes.size());
      if ("MACD".equals(operation)) {
        return success(
            operation,
            "{\"kind\":\"MACD\",\"dif\":"
                + nullArray
                + ",\"dea\":"
                + nullArray
                + ",\"histogram\":"
                + nullArray
                + "}");
      }
      return success(
          operation,
          "{\"kind\":\"KDJ\",\"k\":"
              + nullArray
              + ",\"d\":"
              + nullArray
              + ",\"j\":"
              + nullArray
              + "}");
    }
    if ("AXIS_NICE_STEP".equals(operation)) {
      long minimum = ((Long) root.get("minimumRaw")).longValue();
      long maximum = ((Long) root.get("maximumRaw")).longValue();
      long step = Math.max(1L, (maximum - minimum) / 5L);
      return success(operation, "{\"kind\":\"AXIS_NICE_STEP\",\"stepRaw\":" + step + "}");
    }
    if ("AXIS_TICKS".equals(operation)) {
      long minimum = ((Long) root.get("minimumRaw")).longValue();
      long maximum = ((Long) root.get("maximumRaw")).longValue();
      long span = Math.max(1L, maximum - minimum);
      int count = 5;
      StringBuilder ticks = new StringBuilder();
      for (int index = 0; index < count; index++) {
        if (index > 0) {
          ticks.append(',');
        }
        long raw = minimum + span * index / (count - 1L);
        float ratio = index / (float) (count - 1);
        ticks
            .append("{\"priceRaw\":")
            .append(raw)
            .append(",\"ratioBits\":")
            .append(Float.floatToRawIntBits(ratio))
            .append('}');
      }
      return success(operation, "{\"kind\":\"AXIS_TICKS\",\"ticks\":[" + ticks + "]}");
    }
    if ("AXIS_MODEL".equals(operation)) {
      List<?> candles = (List<?>) root.get("candles");
      int start = ((Long) root.get("startIndex")).intValue();
      int end = ((Long) root.get("endExclusive")).intValue();
      int maximumTicks = ((Long) root.get("maximumTicks")).intValue();
      int tickCount = Math.min(maximumTicks, end - start);
      List<String> ticks = new ArrayList<String>();
      for (int index = 0; index < tickCount; index++) {
        int candleIndex =
            start
                + (tickCount == 1
                    ? 0
                    : (int) (((long) index * (end - start - 1L)) / (tickCount - 1L)));
        Map<?, ?> candle = (Map<?, ?>) candles.get(candleIndex);
        ticks.add(
            "{\"candleIndex\":"
                + candleIndex
                + ",\"dayId\":"
                + candle.get("dayId")
                + ",\"tick\":"
                + candle.get("tick")
                + "}");
      }
      return success(operation, "{\"kind\":\"AXIS_MODEL\",\"ticks\":[" + join(ticks) + "]}");
    }
    return invalid(null, "SXB-PRICE-CHART-REQUEST");
  }

  private static String nullArray(int count) {
    return "[" + String.join(",", Collections.nCopies(count, "null")) + "]";
  }

  private static String join(List<String> values) {
    return String.join(",", values);
  }
}
