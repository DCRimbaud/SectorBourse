/*
 * 职责：把行情观察周期枚举名转发给无状态 Rust ABI142，并严格解析回看窗口与历史样本预算。
 * 边界：只编码枚举名、校验协议和映射整数，不执行周/月/季/半年/年窗口或预算公式。
 * 失败语义：畸形协议或未知周期 fail-closed，禁止回退到 Java 预算计算。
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
import org.sectorbourse.ui.MarketPerformancePeriodV1;

/** 行情周期历史样本预算的 Starsector Rust 端口。 */
final class StarsectorMarketPerformancePeriodProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "lookbackDays",
                  "historySampleLimit",
                  "diagnosticCode")));

  static final StarsectorMarketPerformancePeriodProjectionV1 INSTANCE =
      new StarsectorMarketPerformancePeriodProjectionV1(
          SectorBourseNativeBridge::projectMarketPerformancePeriodProfile);

  private final UnaryOperator<String> nativeCall;

  StarsectorMarketPerformancePeriodProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ProfileV1 profile(MarketPerformancePeriodV1 period) {
    Objects.requireNonNull(period, "period");
    return parseResponse(nativeCall.apply(requestJson(period.name())));
  }

  static String requestJson(String periodName) {
    return "{\"period\":\"" + Objects.requireNonNull(periodName, "periodName") + "\"}";
  }

  static ProfileV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market period response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market period response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market period response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market period response schema is unsupported");
    }
    Object status = root.get("status");
    Object lookback = root.get("lookbackDays");
    Object limit = root.get("historySampleLimit");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || lookback != null
          || limit != null) {
        throw new IllegalStateException("market period failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status)
        || diagnostic != null
        || !(lookback instanceof Long)
        || ((Long) lookback).longValue() <= 0L
        || ((Long) lookback).longValue() > Integer.MAX_VALUE
        || !(limit instanceof Long)
        || ((Long) limit).longValue() <= 0L
        || ((Long) limit).longValue() > Integer.MAX_VALUE
        || ((Long) lookback).longValue() >= ((Long) limit).longValue()) {
      throw new IllegalStateException("market period projected payload is inconsistent");
    }
    return new ProfileV1(((Long) lookback).intValue(), ((Long) limit).intValue());
  }

  /** Rust 投影出的周期回看天数与历史样本预算。 */
  static final class ProfileV1 {
    private final int lookbackDays;
    private final int historySampleLimit;

    private ProfileV1(int lookbackDays, int historySampleLimit) {
      if (lookbackDays <= 0 || historySampleLimit <= lookbackDays) {
        throw new IllegalArgumentException("market period profile must preserve window ordering");
      }
      this.lookbackDays = lookbackDays;
      this.historySampleLimit = historySampleLimit;
    }

    int lookbackDays() {
      return lookbackDays;
    }

    int historySampleLimit() {
      return historySampleLimit;
    }
  }
}
