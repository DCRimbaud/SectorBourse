/*
 * 职责：把玩家涨跌配色配置转发给无状态 Rust ABI62 并严格解析规范化结果。
 * 边界：只编码配置值和校验响应，不实现别名归一化或默认区域规则。
 * 失败语义：畸形协议 fail-closed；已知 INVALID_INPUT 映射为 IllegalStateException。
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
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 涨跌配色配置的 Starsector Rust 端口。 */
final class StarsectorPriceDirectionColorConventionPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "convention", "diagnosticCode")));

  static final StarsectorPriceDirectionColorConventionPortV1 INSTANCE =
      new StarsectorPriceDirectionColorConventionPortV1(
          SectorBourseNativeBridge::parsePriceDirectionColorConvention);

  private final UnaryOperator<String> nativeCall;

  StarsectorPriceDirectionColorConventionPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  PriceDirectionColorConvention parse(String configured) {
    String request =
        configured == null ? "{\"value\":null}" : "{\"value\":\"" + jsonEscape(configured) + "\"}";
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price direction color native call failed", failure);
    }
    return parseResponse(response);
  }

  static PriceDirectionColorConvention parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("price direction color response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("price direction color response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("price direction color response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("price direction color response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object convention = root.get("convention");
    if (!"PARSED".equals(status)) {
      throw new IllegalStateException(
          "price direction color parse failed: "
              + (diagnostic instanceof String ? diagnostic : "malformed response"));
    }
    if (diagnostic != null || !(convention instanceof String)) {
      throw new IllegalStateException("parsed price direction color payload is inconsistent");
    }
    try {
      return PriceDirectionColorConvention.valueOf((String) convention);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("price direction color convention is unknown", failure);
    }
  }

  private static String jsonEscape(String value) {
    StringBuilder output = new StringBuilder(value.length());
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
    return output.toString();
  }
}
