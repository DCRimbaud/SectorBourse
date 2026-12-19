/*
 * 职责：把逐笔成交字段转发给无状态 Rust ABI82，并严格解析 FIFO 往返摘要。
 * 边界：只序列化、严格解析和映射 DTO，不筛选、不排序、不配对、不加权价格或计算成本。
 * 失败语义：非法输入或畸形响应 fail-closed，禁止回退到 Java 往返交易算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;

/** K 线交易悬浮卡往返摘要的 Starsector Rust 端口。 */
final class StarsectorPriceChartTradeSummaryProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "summaries", "diagnosticCode")));
  private static final Set<String> SUMMARY_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId",
                  "closeFillId",
                  "firstOpenFillId",
                  "shortPosition",
                  "quantityUnits",
                  "openPriceRaw",
                  "closePriceRaw",
                  "openDayId",
                  "openTick",
                  "closeDayId",
                  "closeTick",
                  "realizedPnlMinorUnits",
                  "costMinorUnits")));

  static final StarsectorPriceChartTradeSummaryProjectionV1 INSTANCE =
      new StarsectorPriceChartTradeSummaryProjectionV1(
          SectorBourseNativeBridge::projectPriceChartTradeSummary);

  private final UnaryOperator<String> nativeCall;

  StarsectorPriceChartTradeSummaryProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  List<PriceChartTradeSummaryV1.SummaryV1> project(
      String instrumentId, List<PriceChartTradeSummaryV1.InputV1> inputs) {
    Objects.requireNonNull(inputs, "inputs");
    String response;
    try {
      response = nativeCall.apply(requestJson(instrumentId, inputs));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart trade summary native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(String instrumentId, List<PriceChartTradeSummaryV1.InputV1> inputs) {
    Objects.requireNonNull(inputs, "inputs");
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"instrumentId\":")
            .append(instrumentId == null ? "null" : quoted(instrumentId))
            .append(",\"inputs\":[");
    for (int index = 0; index < inputs.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      PriceChartTradeSummaryV1.InputV1 input =
          Objects.requireNonNull(inputs.get(index), "tradeSummaryInput");
      request
          .append("{\"fillId\":")
          .append(quoted(input.fillId()))
          .append(",\"instrumentId\":")
          .append(quoted(input.instrumentId()))
          .append(",\"side\":")
          .append(quoted(input.side().name()))
          .append(",\"gameDay\":")
          .append(input.gameDay())
          .append(",\"transactionTick\":")
          .append(input.transactionTick())
          .append(",\"quantityUnits\":")
          .append(input.quantityUnits())
          .append(",\"fillPriceRaw\":")
          .append(input.fillPriceRaw())
          .append(",\"realizedPnlMinorUnits\":");
      OptionalLong realized = input.realizedPnlMinorUnits();
      if (realized.isPresent()) {
        request.append(realized.getAsLong());
      } else {
        request.append("null");
      }
      request.append(",\"effect\":").append(quoted(input.effect().name())).append('}');
    }
    return request.append("]}").toString();
  }

  static List<PriceChartTradeSummaryV1.SummaryV1> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("price chart trade summary response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "price chart trade summary response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("price chart trade summary fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("price chart trade summary schema is unsupported");
    }
    Object status = root.get("status");
    Object summaries = root.get("summaries");
    Object diagnostic = root.get("diagnosticCode");
    if (!(summaries instanceof List)) {
      throw new IllegalStateException("price chart trade summary list is invalid");
    }
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || !((List<?>) summaries).isEmpty()) {
        throw new IllegalStateException(
            "price chart trade summary failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("price chart trade summary success payload is inconsistent");
    }
    List<PriceChartTradeSummaryV1.SummaryV1> parsed =
        new ArrayList<PriceChartTradeSummaryV1.SummaryV1>();
    for (Object value : (List<?>) summaries) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("price chart trade summary entry is not an object");
      }
      Map<?, ?> summary = (Map<?, ?>) value;
      if (!summary.keySet().equals(SUMMARY_FIELDS)) {
        throw new IllegalStateException("price chart trade summary entry fields are not canonical");
      }
      String instrumentId = requireText(summary.get("instrumentId"), "instrumentId");
      String closeFillId = requireText(summary.get("closeFillId"), "closeFillId");
      String firstOpenFillId = requireText(summary.get("firstOpenFillId"), "firstOpenFillId");
      Object shortPosition = summary.get("shortPosition");
      if (!(shortPosition instanceof Boolean)) {
        throw new IllegalStateException("price chart trade summary short flag is invalid");
      }
      long quantityUnits = requireLong(summary.get("quantityUnits"), "quantityUnits", 1L);
      long openPriceRaw = requireLong(summary.get("openPriceRaw"), "openPriceRaw", 1L);
      long closePriceRaw = requireLong(summary.get("closePriceRaw"), "closePriceRaw", 1L);
      long openDayId = requireLong(summary.get("openDayId"), "openDayId", 0L);
      long openTick = requireLong(summary.get("openTick"), "openTick", 0L);
      long closeDayId = requireLong(summary.get("closeDayId"), "closeDayId", 0L);
      long closeTick = requireLong(summary.get("closeTick"), "closeTick", 0L);
      Object realized = summary.get("realizedPnlMinorUnits");
      if (!(realized instanceof Long)) {
        throw new IllegalStateException("price chart trade summary realized PnL is invalid");
      }
      Object cost = summary.get("costMinorUnits");
      OptionalLong costMinorUnits;
      if (cost == null) {
        costMinorUnits = OptionalLong.empty();
      } else if (cost instanceof Long && ((Long) cost).longValue() > 0L) {
        costMinorUnits = OptionalLong.of(((Long) cost).longValue());
      } else {
        throw new IllegalStateException("price chart trade summary cost is invalid");
      }
      parsed.add(
          new PriceChartTradeSummaryV1.SummaryV1(
              instrumentId,
              closeFillId,
              firstOpenFillId,
              ((Boolean) shortPosition).booleanValue(),
              quantityUnits,
              openPriceRaw,
              closePriceRaw,
              openDayId,
              openTick,
              closeDayId,
              closeTick,
              ((Long) realized).longValue(),
              costMinorUnits));
    }
    return Collections.unmodifiableList(parsed);
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("price chart trade summary " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label, long minimum) {
    if (!(value instanceof Long) || ((Long) value).longValue() < minimum) {
      throw new IllegalStateException("price chart trade summary " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
