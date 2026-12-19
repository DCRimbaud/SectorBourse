/*
 * 职责：把市场开日参考价与基点价差转发给无状态 Rust ABI104，并严格解析 bid/ask。
 * 边界：只构造数值请求、校验闭合协议和映射正价格，不计算半价差或报价公式。
 * 失败语义：畸形协议、非法价格或 Rust 拒绝全部 fail closed，禁止回退到 Java 公式。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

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

/** 市场开日双边报价的 Starsector Rust 端口。 */
public final class StarsectorMarketDayOpenQuotePortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion", "status", "bidPriceRaw", "askPriceRaw", "diagnosticCode")));

  /** 生产原生化实例。 */
  public static final StarsectorMarketDayOpenQuotePortV1 INSTANCE =
      new StarsectorMarketDayOpenQuotePortV1(SectorBourseNativeBridge::calculateMarketDayOpenQuote);

  private final UnaryOperator<String> nativeCall;

  /**
   * 使用显式原生调用函数创建端口，供不加载 DLL 的协议测试使用。
   *
   * @param nativeCall 只接收严格请求 JSON 的无状态原生调用
   */
  StarsectorMarketDayOpenQuotePortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /**
   * 计算给定参考价和基点价差的双边报价。
   *
   * @param referencePrice 规范正参考价
   * @param spreadBps 市场价差基点
   * @return bid/ask 规范正价格
   */
  public Quote quote(Price referencePrice, long spreadBps) {
    Objects.requireNonNull(referencePrice, "referencePrice");
    String request =
        "{\"referencePriceRaw\":" + referencePrice.raw() + ",\"spreadBps\":" + spreadBps + "}";
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market day-open quote native call failed", failure);
    }
    return parseResponse(response);
  }

  static Quote parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market day-open quote response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market day-open quote response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market day-open quote response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market day-open quote response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("bidPriceRaw") != null
          || root.get("askPriceRaw") != null) {
        throw new IllegalStateException("market day-open quote failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"CALCULATED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market day-open quote success payload is inconsistent");
    }
    try {
      Price bid = Price.ofRaw(requiredLong(root, "bidPriceRaw"));
      Price ask = Price.ofRaw(requiredLong(root, "askPriceRaw"));
      if (bid.compareTo(ask) > 0) {
        throw new IllegalStateException("market day-open quote returned bid above ask");
      }
      return new Quote(bid, ask);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("market day-open quote returned invalid prices", failure);
    }
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("market day-open quote field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  /** 市场开日双边报价的只读视图。 */
  public static final class Quote {
    private final Price bid;
    private final Price ask;

    private Quote(Price bid, Price ask) {
      this.bid = bid;
      this.ask = ask;
    }

    /** 返回 bid 价格。 */
    public Price bid() {
      return bid;
    }

    /** 返回 ask 价格。 */
    public Price ask() {
      return ask;
    }
  }
}
