/*
 * 职责：把封闭股票风险快照转发给无状态 Rust ABI66，并严格解析强平价格估计结果。
 * 边界：只序列化已提交快照字段、校验协议和映射 Optional<Price>，不计算阈值交点。
 * 失败语义：缺失可用标记、原生失败或畸形响应直接拒绝，禁止在本地估算。
 */
package org.sectorbourse.adapters.starsector.ui;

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
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;

/** 股票强平价格估计的 Starsector Rust 端口。 */
final class StarsectorStockRiskLiquidationPriceProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;

  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion", "status", "estimatedLiquidationPriceRaw", "diagnosticCode")));

  static final StarsectorStockRiskLiquidationPriceProjectionV1 INSTANCE =
      new StarsectorStockRiskLiquidationPriceProjectionV1(
          SectorBourseNativeBridge::estimateStockLiquidationPrice);

  private final UnaryOperator<String> nativeCall;

  StarsectorStockRiskLiquidationPriceProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  Optional<Price> estimate(StockRiskSnapshotV1 snapshot, String instrumentId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(instrumentId, "instrumentId");
    return parseResponse(nativeCall.apply(requestJson(snapshot, instrumentId)));
  }

  static String requestJson(StockRiskSnapshotV1 snapshot, String instrumentId) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(instrumentId, "instrumentId");
    StringBuilder request =
        new StringBuilder(512)
            .append("{\"instrumentId\":")
            .append(quoted(instrumentId))
            .append(",\"marginEquityMinorUnits\":")
            .append(snapshot.marginEquity().minorUnits())
            .append(",\"liquidationMarginMinorUnits\":")
            .append(snapshot.liquidationMargin().minorUnits())
            .append(",\"requiresLiquidation\":")
            .append(snapshot.requiresLiquidation())
            .append(",\"positions\":[");
    for (int index = 0; index < snapshot.positions().size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      appendPosition(request, snapshot.positions().get(index));
    }
    return request.append("]}").toString();
  }

  private static void appendPosition(StringBuilder request, StockRiskPositionValuationV1 position) {
    Price markPrice =
        position
            .mark()
            .riskExitPrice()
            .orElseThrow(() -> new IllegalArgumentException("available mark lacks price"));
    request
        .append("{\"instrumentId\":")
        .append(quoted(position.instrumentId()))
        .append(",\"isLong\":")
        .append(position.isLong())
        .append(",\"markPriceRaw\":")
        .append(markPrice.raw())
        .append(",\"riskNotionalMinorUnits\":")
        .append(position.riskNotional().minorUnits())
        .append(",\"liquidationMarginMinorUnits\":")
        .append(position.liquidationMargin().minorUnits())
        .append('}');
  }

  static Optional<Price> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("liquidation price response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("liquidation price response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("liquidation price response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("liquidation price response schema is unsupported");
    }
    Object status = root.get("status");
    Object raw = root.get("estimatedLiquidationPriceRaw");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || raw != null) {
        throw new IllegalStateException("liquidation price failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if ("UNAVAILABLE".equals(status)) {
      if (raw != null || diagnostic != null) {
        throw new IllegalStateException("liquidation price unavailable payload is inconsistent");
      }
      return Optional.empty();
    }
    if (!"ESTIMATED".equals(status)
        || diagnostic != null
        || !(raw instanceof Long)
        || ((Long) raw).longValue() <= 0L) {
      throw new IllegalStateException("liquidation price estimated payload is inconsistent");
    }
    try {
      return Optional.of(Price.ofRaw(((Long) raw).longValue()));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("liquidation price response is outside price range", failure);
    }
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
