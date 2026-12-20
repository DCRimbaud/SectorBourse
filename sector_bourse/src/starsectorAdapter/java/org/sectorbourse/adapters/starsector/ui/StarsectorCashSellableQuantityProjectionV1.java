/*
 * 职责：把已提交持仓批次转发给无状态 Rust ABI67，并严格解析整仓可卖多头数量。
 * 边界：只序列化批次原始字段、校验协议和映射 OptionalLong，不筛选或汇总数量。
 * 失败语义：负批次、数量溢出或畸形响应 fail-closed，不回退到 Java 汇总公式。
 */
package org.sectorbourse.adapters.starsector.ui;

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
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;

/** 现金多头整仓可卖数量的 Starsector Rust 端口。 */
final class StarsectorCashSellableQuantityProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "sellableLongUnits", "diagnosticCode")));

  static final StarsectorCashSellableQuantityProjectionV1 INSTANCE =
      new StarsectorCashSellableQuantityProjectionV1(
          SectorBourseNativeBridge::projectCashSellableQuantity);

  private final UnaryOperator<String> nativeCall;

  StarsectorCashSellableQuantityProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  OptionalLong sellableLongUnits(
      List<CashTradingAccountReadViewV1.LotV1> positions, String instrumentId) {
    Objects.requireNonNull(positions, "positions");
    return parseResponse(nativeCall.apply(requestJson(positions, instrumentId)));
  }

  static String requestJson(
      List<CashTradingAccountReadViewV1.LotV1> positions, String instrumentId) {
    Objects.requireNonNull(positions, "positions");
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"instrumentId\":")
            .append(instrumentId == null ? "null" : quoted(instrumentId))
            .append(",\"positions\":[");
    for (int index = 0; index < positions.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      CashTradingAccountReadViewV1.LotV1 lot =
          Objects.requireNonNull(positions.get(index), "positionLot");
      request
          .append("{\"instrumentId\":")
          .append(quoted(lot.instrumentId()))
          .append(",\"signedQuantity\":")
          .append(lot.signedQuantityUnits())
          .append('}');
    }
    return request.append("]}").toString();
  }

  static OptionalLong parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("cash sellable quantity response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "cash sellable quantity response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("cash sellable quantity fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("cash sellable quantity schema is unsupported");
    }
    Object status = root.get("status");
    Object quantity = root.get("sellableLongUnits");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || quantity != null) {
        throw new IllegalStateException("cash sellable quantity failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if ("EMPTY".equals(status)) {
      if (quantity != null || diagnostic != null) {
        throw new IllegalStateException("cash sellable quantity empty payload is inconsistent");
      }
      return OptionalLong.empty();
    }
    if (!"AVAILABLE".equals(status)
        || diagnostic != null
        || !(quantity instanceof Long)
        || ((Long) quantity).longValue() <= 0L) {
      throw new IllegalStateException("cash sellable quantity available payload is inconsistent");
    }
    return OptionalLong.of(((Long) quantity).longValue());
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
