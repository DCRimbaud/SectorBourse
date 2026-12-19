/*
 * 职责：把市场 tick 价格转移输入转发给无状态 Rust ABI103，并严格解析 clean mark、bid 与 ask。
 * 边界：只序列化原始整数、校验闭合协议和映射正价格，不执行哈希、缩放或价差计算。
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
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.Price;

/** 市场 tick 价格转移的 Starsector Rust 端口。 */
public final class StarsectorMarketPriceTransitionPortV1
    implements FillStagedMarketStatePort.PriceTransitionPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "cleanMarkRaw",
                  "bidRaw",
                  "askRaw",
                  "diagnosticCode")));

  /** 生产原生化实例。 */
  public static final StarsectorMarketPriceTransitionPortV1 INSTANCE =
      new StarsectorMarketPriceTransitionPortV1(SectorBourseNativeBridge::transitionMarketPrice);

  private final UnaryOperator<String> nativeCall;

  /**
   * 使用显式原生调用函数创建端口，供不加载 DLL 的协议测试使用。
   *
   * @param nativeCall 只接收严格请求 JSON 的无状态原生调用
   */
  StarsectorMarketPriceTransitionPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public FillStagedMarketStatePort.PriceTransitionV1 transition(
      String instrumentId,
      String generationId,
      long dayId,
      long nextTick,
      long currentCleanMarkRaw,
      long tickBudgetUnits,
      long spreadBps,
      long effectiveSpreadBps) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    String request =
        "{\"instrumentId\":"
            + LiveRuntimeJsonWriteV1.write(instrumentId)
            + ",\"generationId\":"
            + LiveRuntimeJsonWriteV1.write(generationId)
            + ",\"dayId\":"
            + dayId
            + ",\"nextTick\":"
            + nextTick
            + ",\"currentCleanMarkRaw\":"
            + currentCleanMarkRaw
            + ",\"tickBudgetUnits\":"
            + tickBudgetUnits
            + ",\"spreadBps\":"
            + spreadBps
            + ",\"effectiveSpreadBps\":"
            + effectiveSpreadBps
            + "}";
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("market price transition native call failed", failure);
    }
    return parseResponse(response);
  }

  static FillStagedMarketStatePort.PriceTransitionV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market price transition response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "market price transition response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market price transition response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market price transition response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("cleanMarkRaw") != null
          || root.get("bidRaw") != null
          || root.get("askRaw") != null) {
        throw new IllegalStateException("market price transition failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"TRANSITIONED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("market price transition success payload is inconsistent");
    }
    long cleanMarkRaw = requiredLong(root, "cleanMarkRaw");
    long bidRaw = requiredLong(root, "bidRaw");
    long askRaw = requiredLong(root, "askRaw");
    try {
      Price cleanMark = Price.ofRaw(cleanMarkRaw);
      Price bid = Price.ofRaw(bidRaw);
      Price ask = Price.ofRaw(askRaw);
      if (bid.compareTo(cleanMark) > 0 || cleanMark.compareTo(ask) > 0) {
        throw new IllegalStateException(
            "market price transition returned inconsistent quote ordering");
      }
      return new FillStagedMarketStatePort.PriceTransitionV1(cleanMark.raw(), bid.raw(), ask.raw());
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("market price transition returned invalid prices", failure);
    }
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("market price transition field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }
}
