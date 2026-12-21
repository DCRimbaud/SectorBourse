/*
 * 测试职责：为共享图表 UI 测试提供确定性的 ABI135 响应，隔离真实 DLL 与数值算法。
 * 边界：只从请求输入派生长度和均匀轴刻度，不实现移动平均、MACD 或 KDJ 业务公式。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.preview.PriceChartProjectionPreviewTransportV1;
import org.sectorbourse.ui.PriceChartCalculationTransportV1;

final class PriceChartFrameworkTestTransportV1 {
  private PriceChartFrameworkTestTransportV1() {}

  static void install() {
    PriceChartCalculationTransportV1.bind(PriceChartFrameworkTestTransportV1::respond);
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
      int count = ((List<?>) root.get("closes")).size();
      String nulls = "[" + String.join(",", Collections.nCopies(count, "null")) + "]";
      if ("MACD".equals(operation)) {
        return success(
            operation,
            "{\"kind\":\"MACD\",\"dif\":"
                + nulls
                + ",\"dea\":"
                + nulls
                + ",\"histogram\":"
                + nulls
                + "}");
      }
      return success(
          operation,
          "{\"kind\":\"KDJ\",\"k\":" + nulls + ",\"d\":" + nulls + ",\"j\":" + nulls + "}");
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
      StringBuilder ticks = new StringBuilder();
      for (int index = 0; index < 5; index++) {
        if (index > 0) {
          ticks.append(',');
        }
        long raw = minimum + span * index / 4L;
        float ratio = index / 4f;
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
      StringBuilder ticks = new StringBuilder();
      for (int index = 0; index < tickCount; index++) {
        if (index > 0) {
          ticks.append(',');
        }
        int candleIndex =
            start
                + (tickCount == 1
                    ? 0
                    : (int) (((long) index * (end - start - 1L)) / (tickCount - 1L)));
        Map<?, ?> candle = (Map<?, ?>) candles.get(candleIndex);
        ticks
            .append("{\"candleIndex\":")
            .append(candleIndex)
            .append(",\"dayId\":")
            .append(candle.get("dayId"))
            .append(",\"tick\":")
            .append(candle.get("tick"))
            .append('}');
      }
      return success(operation, "{\"kind\":\"AXIS_MODEL\",\"ticks\":[" + ticks + "]}");
    }
    return invalid("SXB-PRICE-CHART-REQUEST");
  }

  private static String success(String operation, String resultJson) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
        + operation
        + "\",\"diagnosticCode\":null,\"result\":"
        + resultJson
        + "}";
  }

  private static String invalid(String diagnosticCode) {
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,"
        + "\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"result\":null}";
  }
}
