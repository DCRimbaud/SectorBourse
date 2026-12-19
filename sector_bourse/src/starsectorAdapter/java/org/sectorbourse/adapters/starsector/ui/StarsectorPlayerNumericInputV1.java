/*
 * 职责：把玩家数值文本转发给无状态 Rust ABI71，并严格解析整数或规范定点结果。
 * 边界：只分类输入、序列化文本和映射结果，不用 Java 正则或 BigDecimal 做数值解析。
 * 失败语义：Rust 拒绝或畸形协议均以 IllegalArgumentException/IllegalStateException fail-closed。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.Price;

/** 玩家数值输入解析的 Starsector Rust 端口。 */
final class StarsectorPlayerNumericInputV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "longValue", "diagnosticCode")));

  static final StarsectorPlayerNumericInputV1 INSTANCE =
      new StarsectorPlayerNumericInputV1(SectorBourseNativeBridge::parsePlayerNumericInput);

  private final UnaryOperator<String> nativeCall;

  StarsectorPlayerNumericInputV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  long parseCredits(String text) {
    return parse("CREDITS", Objects.requireNonNull(text, "credits"));
  }

  long parseQuantity(String text) {
    return parse("QUANTITY", Objects.requireNonNull(text, "order quantity"));
  }

  Price parsePrice(String text) {
    long raw = parse("PRICE", Objects.requireNonNull(text, "price"));
    try {
      return Price.ofRaw(raw);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("numeric price response is outside price range", failure);
    }
  }

  int parsePercentBps(String text) {
    long bps = parse("PERCENT_BPS", Objects.requireNonNull(text, "percent"));
    try {
      return Math.toIntExact(bps);
    } catch (ArithmeticException failure) {
      throw new IllegalStateException("numeric percent response exceeds int range", failure);
    }
  }

  private long parse(String kind, String text) {
    return parseResponse(nativeCall.apply(requestJson(kind, text)));
  }

  static String requestJson(String kind, String text) {
    return "{\"kind\":" + quoted(kind) + ",\"text\":" + quoted(text) + "}";
  }

  static long parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("numeric input response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("numeric input response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("numeric input response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("numeric input response schema is unsupported");
    }
    Object status = root.get("status");
    Object value = root.get("longValue");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || value != null) {
        throw new IllegalStateException("numeric input failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PARSED".equals(status) || !(value instanceof Long) || diagnostic != null) {
      throw new IllegalStateException("numeric input parsed payload is inconsistent");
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
