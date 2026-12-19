/*
 * 职责：把周期收益参考价查询转发给无状态 Rust ABI61 并严格解析结果。
 * 边界：只序列化已提交样本和回看参数，不计算目标窗口、排序或历史回退。
 * 失败语义：Rust 语义拒绝抛出 IllegalArgumentException；畸形协议抛出 IllegalStateException。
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
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.MarketPeriodReferencePricePortV1;

/** Starsector UI 的周期收益参考价 Rust 端口。 */
final class StarsectorMarketPeriodReturnProjectionPortV1
    implements MarketPeriodReferencePricePortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "referencePriceRaw", "diagnosticCode")));

  private final UnaryOperator<String> nativeCall;

  /** 创建使用生产 JNI 边界的端口。 */
  StarsectorMarketPeriodReturnProjectionPortV1() {
    this(SectorBourseNativeBridge::projectMarketPeriodReturnReference);
  }

  /** 使用显式原生调用函数创建端口，供离线协议测试。 */
  StarsectorMarketPeriodReturnProjectionPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public OptionalLong referencePriceRaw(
      List<CommittedPriceSampleV1> samples, long currentDayId, int lookbackDays) {
    String request = requestJson(samples, currentDayId, lookbackDays);
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market period return native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      List<CommittedPriceSampleV1> samples, long currentDayId, int lookbackDays) {
    Objects.requireNonNull(samples, "samples");
    StringBuilder request = new StringBuilder(96 + samples.size() * 56).append("{\"samples\":[");
    for (int index = 0; index < samples.size(); index++) {
      CommittedPriceSampleV1 sample = Objects.requireNonNull(samples.get(index), "sample");
      if (index > 0) {
        request.append(',');
      }
      request
          .append("{\"dayId\":")
          .append(sample.dayId())
          .append(",\"tick\":")
          .append(sample.tick())
          .append(",\"priceRaw\":")
          .append(sample.price().raw())
          .append('}');
    }
    return request
        .append("],\"currentDayId\":")
        .append(currentDayId)
        .append(",\"lookbackDays\":")
        .append(lookbackDays)
        .append('}')
        .toString();
  }

  static OptionalLong parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market period return response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market period return response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market period return response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market period return response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object price = root.get("referencePriceRaw");
    if ("AVAILABLE".equals(status)) {
      if (diagnostic != null) {
        throw new IllegalStateException("available market period return carries diagnostic");
      }
      if (price == null) {
        return OptionalLong.empty();
      }
      if (!(price instanceof Long)
          || ((Long) price).longValue() <= 0L
          || ((Long) price).longValue() > Price.MAX_RAW) {
        throw new IllegalStateException("market period return price is out of range");
      }
      return OptionalLong.of(((Long) price).longValue());
    }
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty() || price != null) {
        throw new IllegalStateException("invalid market period return payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    throw new IllegalStateException("market period return response status is unknown");
  }
}
