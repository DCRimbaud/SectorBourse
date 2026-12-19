/*
 * 职责：把公开市场信号批次转发给无状态 Rust ABI83，并严格解析参与者事件。
 * 边界：只序列化原始字段、校验协议和构造合同 DTO，不缩放、不聚合、不派生分配 ID。
 * 失败语义：Rust 拒绝或畸形响应 fail-closed，禁止回退到 Java 解释器。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalInterpreterPortV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公开市场信号解释的 Starsector Rust 端口。 */
public final class StarsectorPublicMarketSignalInterpreterPortV1
    implements PublicMarketSignalInterpreterPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "event", "diagnosticCode")));
  private static final Set<String> EVENT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "eventId",
                  "instrumentId",
                  "dayId",
                  "tick",
                  "attentionDeltaPpm",
                  "pressureDeltaBps",
                  "factionActivationPpm",
                  "liquidityReductionPpm")));

  /** 生产单例；无状态且线程安全。 */
  public static final StarsectorPublicMarketSignalInterpreterPortV1 INSTANCE =
      new StarsectorPublicMarketSignalInterpreterPortV1(
          SectorBourseNativeBridge::interpretPublicMarketSignal);

  private final UnaryOperator<String> nativeCall;

  /**
   * 使用显式原生调用函数创建协议测试端口。
   *
   * @param nativeCall 接收严格请求 JSON 的假或真实原生调用
   */
  StarsectorPublicMarketSignalInterpreterPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public Optional<ParticipantEventInputV1> interpret(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch) {
    Objects.requireNonNull(batch, "batch");
    String response;
    try {
      response = nativeCall.apply(requestJson(instrumentId, dayId, tick, batch));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("public market signal native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch) {
    Objects.requireNonNull(batch, "batch");
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"instrumentId\":")
            .append(instrumentId == null ? "null" : quoted(instrumentId))
            .append(",\"dayId\":")
            .append(dayId)
            .append(",\"tick\":")
            .append(tick)
            .append(",\"batch\":{\"instrumentId\":")
            .append(quoted(batch.instrumentId()))
            .append(",\"batchHash\":")
            .append(quoted(batch.batchHash()))
            .append(",\"signals\":[");
    int index = 0;
    for (PublicMarketSignalV1 signal : batch.signals()) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"sourceDay\":")
          .append(signal.sourceDay())
          .append(",\"expiresAfterDays\":")
          .append(signal.expiresAfterDays())
          .append(",\"attentionDeltaPpm\":")
          .append(signal.attentionDeltaPpm().ppm())
          .append(",\"pressureDeltaBps\":")
          .append(signal.pressureDeltaBps().minorUnits())
          .append(",\"factionActivationPpm\":")
          .append(signal.factionActivationPpm().ppm())
          .append(",\"liquidityReductionPpm\":")
          .append(signal.liquidityReductionPpm().ppm())
          .append(",\"sourceWeightPpm\":")
          .append(signal.sourceWeightPpm().ppm())
          .append('}');
    }
    return request.append("]}}").toString();
  }

  static Optional<ParticipantEventInputV1> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("public market signal response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("public market signal response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("public market signal response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("public market signal schema is unsupported");
    }
    Object status = root.get("status");
    Object event = root.get("event");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || event != null) {
        throw new IllegalStateException("public market signal failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if ("EMPTY".equals(status)) {
      if (event != null || diagnostic != null) {
        throw new IllegalStateException("public market signal empty payload is inconsistent");
      }
      return Optional.empty();
    }
    if (!"INTERPRETED".equals(status) || diagnostic != null || !(event instanceof Map)) {
      throw new IllegalStateException("public market signal success payload is inconsistent");
    }
    Map<?, ?> fields = (Map<?, ?>) event;
    if (!fields.keySet().equals(EVENT_FIELDS)) {
      throw new IllegalStateException("public market signal event fields are not canonical");
    }
    String eventId = requireText(fields.get("eventId"), "eventId");
    String instrumentId = requireText(fields.get("instrumentId"), "instrumentId");
    long dayId = requireLong(fields.get("dayId"), "dayId", 0L);
    long tick = requireLong(fields.get("tick"), "tick", 0L);
    long attention =
        requireSignedLong(fields.get("attentionDeltaPpm"), "attentionDeltaPpm", 100_000_000L);
    long pressure =
        requireSignedLong(fields.get("pressureDeltaBps"), "pressureDeltaBps", 100_000_000L);
    long faction = requireLong(fields.get("factionActivationPpm"), "factionActivationPpm", 0L);
    if (faction > 1_000_000L) {
      throw new IllegalStateException("public market signal faction activation is out of range");
    }
    long liquidity = requireLong(fields.get("liquidityReductionPpm"), "liquidityReductionPpm", 0L);
    if (liquidity > 1_000_000L) {
      throw new IllegalStateException("public market signal liquidity reduction is out of range");
    }
    return Optional.of(
        ParticipantEventInputV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            eventId,
            instrumentId,
            dayId,
            tick,
            RatePpm.ofPpm(attention),
            RateBps.ofMinorUnits(pressure),
            RatePpm.ofUnitInterval(faction),
            RatePpm.ofUnitInterval(liquidity)));
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return (String) value;
  }

  private static long requireLong(Object value, String label, long minimum) {
    if (!(value instanceof Long) || ((Long) value).longValue() < minimum) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }

  private static long requireSignedLong(Object value, String label, long absoluteLimit) {
    if (!(value instanceof Long)
        || ((Long) value).longValue() < -absoluteLimit
        || ((Long) value).longValue() > absoluteLimit) {
      throw new IllegalStateException("public market signal " + label + " is invalid");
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
