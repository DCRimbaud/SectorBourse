/*
 * 职责：把已提交库存压力转发给无状态 Rust ABI69，并严格解析原始与整基点开盘变化。
 * 边界：只序列化原始压力、校验协议和返回数值，不执行基点除法或符号截断。
 * 失败语义：畸形协议 fail-closed，禁止在本地重新计算冲击投影。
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
import org.sectorbourse.contracts.market.ImpactState;

/** 玩家库存压力开盘变化投影的 Starsector Rust 端口。 */
public final class StarsectorPlayerMarketImpactProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "openPriceMoveRawBps",
                  "openPriceMoveBps",
                  "diagnosticCode")));

  /** 生产原生化实例。 */
  public static final StarsectorPlayerMarketImpactProjectionV1 INSTANCE =
      new StarsectorPlayerMarketImpactProjectionV1(
          SectorBourseNativeBridge::projectPlayerMarketImpact);

  private final UnaryOperator<String> nativeCall;

  StarsectorPlayerMarketImpactProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** 返回向零截断后的有符号整基点开盘变化。 */
  public long openPriceMoveBps(ImpactState impactState) {
    return project(impactState).openPriceMoveBps;
  }

  /** 返回不丢失亚基点精度的规范原始冲击单位。 */
  public long openPriceMoveRawBps(ImpactState impactState) {
    return project(impactState).openPriceMoveRawBps;
  }

  private View project(ImpactState impactState) {
    Objects.requireNonNull(impactState, "impactState");
    return parseResponse(
        nativeCall.apply(requestJson(impactState.inventoryPressureBps().minorUnits())));
  }

  static String requestJson(long inventoryPressureBpsMinorUnits) {
    return "{\"inventoryPressureBpsMinorUnits\":" + inventoryPressureBpsMinorUnits + "}";
  }

  static View parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("market impact response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("market impact response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("market impact response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("market impact response schema is unsupported");
    }
    Object status = root.get("status");
    Object raw = root.get("openPriceMoveRawBps");
    Object whole = root.get("openPriceMoveBps");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || raw != null
          || whole != null) {
        throw new IllegalStateException("market impact failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status)
        || diagnostic != null
        || !(raw instanceof Long)
        || !(whole instanceof Long)) {
      throw new IllegalStateException("market impact projected payload is inconsistent");
    }
    return new View(((Long) raw).longValue(), ((Long) whole).longValue());
  }

  static final class View {
    private final long openPriceMoveRawBps;
    private final long openPriceMoveBps;

    private View(long openPriceMoveRawBps, long openPriceMoveBps) {
      this.openPriceMoveRawBps = openPriceMoveRawBps;
      this.openPriceMoveBps = openPriceMoveBps;
    }

    long openPriceMoveRawBps() {
      return openPriceMoveRawBps;
    }

    long openPriceMoveBps() {
      return openPriceMoveBps;
    }
  }
}
