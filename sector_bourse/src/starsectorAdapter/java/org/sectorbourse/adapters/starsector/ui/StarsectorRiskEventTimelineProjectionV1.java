/*
 * 职责：把已提交快照的风险/市场/订单原始字段转发给无状态 Rust ABI77，并严格解析时间线 DTO。
 * 边界：只序列化字段、校验协议和构造只读视图，不筛选、不排序、不映射严重度。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java 时间线算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.EventKindV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.EventV1;
import org.sectorbourse.adapters.starsector.ui.RiskEventTimelineViewV1.SeverityV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderEventV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;

/** 风险事件时间线的 Starsector Rust 端口。 */
final class StarsectorRiskEventTimelineProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "events", "diagnosticCode")));
  private static final Set<String> EVENT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("tick", "sequence", "kind", "severity", "code", "detail")));

  static final StarsectorRiskEventTimelineProjectionV1 INSTANCE =
      new StarsectorRiskEventTimelineProjectionV1(
          SectorBourseNativeBridge::projectRiskEventTimeline);

  private final UnaryOperator<String> nativeCall;

  StarsectorRiskEventTimelineProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  RiskEventTimelineViewV1 project(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, int maximumEvents) {
    Objects.requireNonNull(snapshot, "snapshot");
    String response;
    try {
      response = nativeCall.apply(requestJson(snapshot, maximumEvents));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("risk event timeline native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot, int maximumEvents) {
    StringBuilder request =
        new StringBuilder(512)
            .append("{\"maximumEvents\":")
            .append(maximumEvents)
            .append(",\"riskResult\":");
    appendRiskResult(request, snapshot.riskResult());
    request.append(",\"markets\":[");
    int index = 0;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : snapshot.markets().entrySet()) {
      if (index++ > 0) {
        request.append(',');
      }
      FillStagedCommitMarketStateV1 market = Objects.requireNonNull(entry.getValue(), "market");
      request
          .append("{\"instrumentId\":")
          .append(quoted(Objects.requireNonNull(entry.getKey(), "instrumentId")))
          .append(",\"instrumentStatus\":")
          .append(quoted(market.instrumentStatus().name()))
          .append(",\"availability\":")
          .append(quoted(market.availability().name()))
          .append(",\"tick\":")
          .append(market.snapshot().tick())
          .append('}');
    }
    request.append("],\"orderEvents\":[");
    index = 0;
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      OrderReadViewV1 checked = Objects.requireNonNull(view, "orderView");
      for (OrderEventV1 event : checked.events()) {
        OrderEventV1 checkedEvent = Objects.requireNonNull(event, "orderEvent");
        if (index++ > 0) {
          request.append(',');
        }
        request
            .append("{\"tick\":")
            .append(checkedEvent.tick())
            .append(",\"sequence\":")
            .append(checkedEvent.eventSequence())
            .append(",\"toStatus\":")
            .append(quoted(checkedEvent.toStatus().name()))
            .append(",\"reasonCode\":")
            .append(
                checkedEvent.reasonCode().isPresent()
                    ? quoted(checkedEvent.reasonCode().get().name())
                    : "null")
            .append(",\"orderId\":")
            .append(quoted(checkedEvent.orderId()))
            .append('}');
      }
    }
    return request.append("]}").toString();
  }

  static RiskEventTimelineViewV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("risk event timeline response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("risk event timeline response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("risk event timeline fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("risk event timeline schema is unsupported");
    }
    Object status = root.get("status");
    Object eventsValue = root.get("events");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || !(eventsValue instanceof List)
          || !((List<?>) eventsValue).isEmpty()) {
        throw new IllegalStateException("risk event timeline failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(eventsValue instanceof List)) {
      throw new IllegalStateException("risk event timeline success payload is inconsistent");
    }
    List<EventV1> events = new ArrayList<EventV1>();
    for (Object value : (List<?>) eventsValue) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("risk event timeline event is not an object");
      }
      Map<?, ?> event = (Map<?, ?>) value;
      if (!event.keySet().equals(EVENT_FIELDS)) {
        throw new IllegalStateException("risk event timeline event fields are not canonical");
      }
      Object tick = event.get("tick");
      Object sequence = event.get("sequence");
      Object kind = event.get("kind");
      Object severity = event.get("severity");
      Object code = event.get("code");
      Object detail = event.get("detail");
      if (!(tick instanceof Long)
          || !(sequence instanceof Long)
          || ((Long) tick).longValue() < 0L
          || ((Long) sequence).longValue() < 0L
          || !(kind instanceof String)
          || !(severity instanceof String)
          || !(code instanceof String)
          || ((String) code).trim().isEmpty()
          || !(detail instanceof String)
          || ((String) detail).trim().isEmpty()) {
        throw new IllegalStateException("risk event timeline event payload is inconsistent");
      }
      EventKindV1 eventKind;
      SeverityV1 eventSeverity;
      try {
        eventKind = EventKindV1.valueOf((String) kind);
        eventSeverity = SeverityV1.valueOf((String) severity);
      } catch (RuntimeException failure) {
        throw new IllegalStateException("risk event timeline enum is invalid", failure);
      }
      events.add(
          new EventV1(
              ((Long) tick).longValue(),
              ((Long) sequence).longValue(),
              eventKind,
              eventSeverity,
              (String) code,
              (String) detail));
    }
    return new RiskEventTimelineViewV1(events);
  }

  private static void appendRiskResult(
      StringBuilder request, Optional<StockRiskResultV1> riskResult) {
    if (!riskResult.isPresent()) {
      request.append("null");
      return;
    }
    StockRiskResultV1 result = riskResult.get();
    if (!result.snapshot().isPresent()) {
      request
          .append("{\"available\":false,\"reasonCode\":")
          .append(
              result.reasonCode().isPresent() ? quoted(result.reasonCode().get().name()) : "null")
          .append(",\"asOfTick\":null,\"status\":null,\"marginEquityMinorUnits\":null,")
          .append("\"riskBufferMinorUnits\":null,\"requiresLiquidation\":null}");
      return;
    }
    StockRiskSnapshotV1 snapshot = result.snapshot().get();
    request
        .append("{\"available\":true,\"reasonCode\":null,\"asOfTick\":")
        .append(snapshot.asOfTick())
        .append(",\"status\":")
        .append(quoted(snapshot.status().name()))
        .append(",\"marginEquityMinorUnits\":")
        .append(snapshot.marginEquity().minorUnits())
        .append(",\"riskBufferMinorUnits\":")
        .append(snapshot.riskBuffer().minorUnits())
        .append(",\"requiresLiquidation\":")
        .append(snapshot.requiresLiquidation())
        .append('}');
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
