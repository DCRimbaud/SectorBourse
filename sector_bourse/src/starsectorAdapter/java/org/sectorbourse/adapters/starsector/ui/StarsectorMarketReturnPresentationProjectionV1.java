/*
 * 职责：把行情周期收益展示状态和价格转发给无状态 Rust ABI74，并缓存返回的 changePpm。
 * 边界：只编码三个原始字段、严格解析协议和暴露不可变 ViewV1，不执行任何收益公式。
 * 失败语义：畸形协议、未知状态或非法字段组合 fail-closed，禁止回退到 Java 或零涨跌。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

/** 行情周期收益展示投影的 Starsector Rust 端口。 */
final class StarsectorMarketReturnPresentationProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "presentationStatus",
                  "displayPriceRaw",
                  "referencePriceRaw",
                  "changePpm",
                  "diagnosticCode")));

  static final StarsectorMarketReturnPresentationProjectionV1 INSTANCE =
      new StarsectorMarketReturnPresentationProjectionV1(
          SectorBourseNativeBridge::projectMarketReturnPresentation);

  private final UnaryOperator<String> nativeCall;

  StarsectorMarketReturnPresentationProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ViewV1 available(long displayPriceRaw, long referencePriceRaw) {
    return project(displayPriceRaw, OptionalLong.of(referencePriceRaw), StatusV1.AVAILABLE);
  }

  ViewV1 insufficientHistory(long displayPriceRaw) {
    return project(displayPriceRaw, OptionalLong.empty(), StatusV1.INSUFFICIENT_HISTORY);
  }

  ViewV1 historyUnavailable(long displayPriceRaw) {
    return project(displayPriceRaw, OptionalLong.empty(), StatusV1.HISTORY_UNAVAILABLE);
  }

  private ViewV1 project(
      long displayPriceRaw, OptionalLong referencePriceRaw, StatusV1 presentationStatus) {
    String response;
    try {
      response =
          nativeCall.apply(
              requestJson(displayPriceRaw, referencePriceRaw, presentationStatus.name()));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market return presentation native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      long displayPriceRaw, OptionalLong referencePriceRaw, String presentationStatus) {
    Objects.requireNonNull(referencePriceRaw, "referencePriceRaw");
    Objects.requireNonNull(presentationStatus, "presentationStatus");
    return "{\"displayPriceRaw\":"
        + displayPriceRaw
        + ",\"referencePriceRaw\":"
        + (referencePriceRaw.isPresent() ? Long.toString(referencePriceRaw.getAsLong()) : "null")
        + ",\"presentationStatus\":\""
        + presentationStatus
        + "\"}";
  }

  static ViewV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market return presentation response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "market return presentation response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException(
          "market return presentation response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market return presentation schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      requireFailureNull(root);
      if (!(diagnostic instanceof String) || ((String) diagnostic).isEmpty()) {
        throw new IllegalStateException(
            "market return presentation failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market return presentation response status is unknown");
    }
    Object presentationStatus = root.get("presentationStatus");
    StatusV1 parsedStatus;
    try {
      parsedStatus = StatusV1.valueOf((String) presentationStatus);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market return presentation status is invalid", failure);
    }
    Object displayPrice = root.get("displayPriceRaw");
    if (!(displayPrice instanceof Long) || ((Long) displayPrice).longValue() <= 0L) {
      throw new IllegalStateException("market return presentation display price is invalid");
    }
    Object referencePrice = root.get("referencePriceRaw");
    Object changePpm = root.get("changePpm");
    if (parsedStatus == StatusV1.AVAILABLE) {
      if (!(referencePrice instanceof Long)
          || ((Long) referencePrice).longValue() <= 0L
          || !(changePpm instanceof Long)) {
        throw new IllegalStateException(
            "available market return presentation payload is inconsistent");
      }
      return ViewV1.available(
          ((Long) displayPrice).longValue(),
          ((Long) referencePrice).longValue(),
          ((Long) changePpm).longValue());
    }
    if (referencePrice != null || changePpm != null) {
      throw new IllegalStateException(
          "unavailable market return presentation carries a numeric result");
    }
    return ViewV1.unavailable(((Long) displayPrice).longValue(), parsedStatus);
  }

  private static void requireFailureNull(Map<String, Object> root) {
    if (root.get("presentationStatus") != null
        || root.get("displayPriceRaw") != null
        || root.get("referencePriceRaw") != null
        || root.get("changePpm") != null) {
      throw new IllegalStateException("market return presentation failure payload is inconsistent");
    }
  }

  /** 收益证据状态；值名与 Rust 投影保持一致。 */
  enum StatusV1 {
    AVAILABLE,
    INSUFFICIENT_HISTORY,
    HISTORY_UNAVAILABLE
  }

  /** Rust 已经计算完成的不可变周期收益展示投影。 */
  static final class ViewV1 {
    private final long displayPriceRaw;
    private final long referencePriceRaw;
    private final StatusV1 status;
    private final long changePpm;

    private ViewV1(long displayPriceRaw, long referencePriceRaw, StatusV1 status, long changePpm) {
      if (displayPriceRaw <= 0L) {
        throw new IllegalStateException("displayPriceRaw must be positive");
      }
      this.displayPriceRaw = displayPriceRaw;
      this.referencePriceRaw = referencePriceRaw;
      this.status = Objects.requireNonNull(status, "status");
      this.changePpm = changePpm;
      if (status == StatusV1.AVAILABLE && referencePriceRaw <= 0L) {
        throw new IllegalStateException("available return requires a positive reference");
      }
    }

    static ViewV1 available(long displayPriceRaw, long referencePriceRaw, long changePpm) {
      return new ViewV1(displayPriceRaw, referencePriceRaw, StatusV1.AVAILABLE, changePpm);
    }

    static ViewV1 unavailable(long displayPriceRaw, StatusV1 status) {
      if (status == StatusV1.AVAILABLE) {
        throw new IllegalStateException("available return requires numeric evidence");
      }
      return new ViewV1(displayPriceRaw, Long.MIN_VALUE, status, Long.MIN_VALUE);
    }

    long displayPriceRaw() {
      return displayPriceRaw;
    }

    long referencePriceRaw() {
      return referencePriceRaw;
    }

    StatusV1 status() {
      return status;
    }

    boolean available() {
      return status == StatusV1.AVAILABLE;
    }

    /** 返回 Rust 已计算并随响应缓存的整数 ppm，缺失证据时拒绝读取。 */
    long changePpm() {
      if (!available()) {
        throw new IllegalStateException("period return evidence is unavailable");
      }
      return changePpm;
    }
  }
}
