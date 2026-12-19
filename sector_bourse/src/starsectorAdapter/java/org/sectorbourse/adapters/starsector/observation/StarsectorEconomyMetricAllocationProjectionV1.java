/*
 * 职责：把市场级财务总量与行业值转发给无状态 Rust ABI72，并严格解析分摊结果。
 * 边界：只序列化可选整数、校验协议和映射 OptionalLong，不执行分摊或余数计算。
 * 失败语义：畸形协议或结果长度变化 fail-closed，禁止回退到 Java 分摊算法。
 */
package org.sectorbourse.adapters.starsector.observation;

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

/** 市场到行业财务指标分摊的 Starsector Rust 端口。 */
final class StarsectorEconomyMetricAllocationProjectionV1
    implements StarsectorEconomyClassifierAdapter.MetricAllocationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "industryValues", "diagnosticCode")));

  static final StarsectorEconomyMetricAllocationProjectionV1 INSTANCE =
      new StarsectorEconomyMetricAllocationProjectionV1(
          SectorBourseNativeBridge::allocateEconomyMetric);

  private final UnaryOperator<String> nativeCall;

  StarsectorEconomyMetricAllocationProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public List<OptionalLong> allocate(OptionalLong marketTotal, List<OptionalLong> industryValues) {
    Objects.requireNonNull(marketTotal, "marketTotal");
    Objects.requireNonNull(industryValues, "industryValues");
    List<OptionalLong> result =
        parseResponse(nativeCall.apply(requestJson(marketTotal, industryValues)));
    if (result.size() != industryValues.size()) {
      throw new IllegalStateException("economy allocation changed industry value count");
    }
    return result;
  }

  static String requestJson(OptionalLong marketTotal, List<OptionalLong> industryValues) {
    StringBuilder request =
        new StringBuilder(256)
            .append("{\"marketTotal\":")
            .append(marketTotal.isPresent() ? Long.toString(marketTotal.getAsLong()) : "null")
            .append(",\"industryValues\":[");
    for (int index = 0; index < industryValues.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      OptionalLong value = Objects.requireNonNull(industryValues.get(index), "industryValue");
      request.append(value.isPresent() ? Long.toString(value.getAsLong()) : "null");
    }
    return request.append("]}").toString();
  }

  static List<OptionalLong> parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("economy allocation response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("economy allocation response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("economy allocation response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("economy allocation response schema is unsupported");
    }
    Object status = root.get("status");
    Object rawValues = root.get("industryValues");
    Object diagnostic = root.get("diagnosticCode");
    if (!(rawValues instanceof List)) {
      throw new IllegalStateException("economy allocation values are not a list");
    }
    List<?> values = (List<?>) rawValues;
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || !values.isEmpty()) {
        throw new IllegalStateException("economy allocation failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"ALLOCATED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("economy allocation success payload is inconsistent");
    }
    List<OptionalLong> result = new ArrayList<OptionalLong>(values.size());
    for (Object value : values) {
      if (value == null) {
        result.add(OptionalLong.empty());
      } else if (value instanceof Long) {
        result.add(OptionalLong.of(((Long) value).longValue()));
      } else {
        throw new IllegalStateException("economy allocation value is not optional long");
      }
    }
    return Collections.unmodifiableList(result);
  }
}
