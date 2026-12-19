/*
 * 职责：把持仓平均成本换算请求转发给无状态 Rust ABI68，并严格解析稳定显示文本。
 * 边界：只编码两个定点整数、校验响应和返回文本，不执行除法、舍入或小数格式化。
 * 失败语义：畸形协议 fail-closed，禁止回退到 Java BigDecimal 公式。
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

/** 持仓平均成本显示文本的 Starsector Rust 端口。 */
final class StarsectorHoldingPriceDisplayProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "text", "diagnosticCode")));

  static final StarsectorHoldingPriceDisplayProjectionV1 INSTANCE =
      new StarsectorHoldingPriceDisplayProjectionV1(
          SectorBourseNativeBridge::formatHoldingAverageCost);

  private final UnaryOperator<String> nativeCall;

  StarsectorHoldingPriceDisplayProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  String averageCostPriceText(long signedCostMinor, long signedUnits) {
    return parseResponse(nativeCall.apply(requestJson(signedCostMinor, signedUnits)));
  }

  static String requestJson(long signedCostMinor, long signedUnits) {
    return "{\"signedCostMinor\":" + signedCostMinor + ",\"signedUnits\":" + signedUnits + "}";
  }

  static String parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("holding price response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("holding price response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("holding price response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("holding price response schema is unsupported");
    }
    Object status = root.get("status");
    Object text = root.get("text");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || text != null) {
        throw new IllegalStateException("holding price failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"FORMATTED".equals(status)
        || !(text instanceof String)
        || ((String) text).isEmpty()
        || diagnostic != null) {
      throw new IllegalStateException("holding price formatted payload is inconsistent");
    }
    return (String) text;
  }
}
