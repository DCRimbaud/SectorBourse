/*
 * 职责：把开盘流动性输入转发给无状态 Rust ABI70，并严格解析预算与双边报价。
 * 边界：只序列化原始字段、校验协议和映射 Price/Result，不执行定点乘除或价差计算。
 * 失败语义：畸形协议 fail-closed，禁止回退到 Java 流动性数学。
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
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;

/** 开盘日流动性引导数学的 Starsector Rust 端口。 */
final class StarsectorMarketLiquidityBootstrapProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "baseVolumeUnits",
                  "tickBudgetUnits",
                  "playerBudgetUnits",
                  "bidPriceRaw",
                  "askPriceRaw",
                  "diagnosticCode")));

  static final StarsectorMarketLiquidityBootstrapProjectionV1 INSTANCE =
      new StarsectorMarketLiquidityBootstrapProjectionV1(
          SectorBourseNativeBridge::calculateMarketLiquidityBootstrap);

  private final UnaryOperator<String> nativeCall;

  StarsectorMarketLiquidityBootstrapProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ResultV1 calculate(
      long sharesOutstandingUnits,
      int ticksPerDay,
      Price referencePrice,
      MarketLiquidityPolicyV1 policy) {
    Objects.requireNonNull(referencePrice, "referencePrice");
    Objects.requireNonNull(policy, "policy");
    return parseResponse(
        nativeCall.apply(requestJson(sharesOutstandingUnits, ticksPerDay, referencePrice, policy)));
  }

  static String requestJson(
      long sharesOutstandingUnits,
      int ticksPerDay,
      Price referencePrice,
      MarketLiquidityPolicyV1 policy) {
    Objects.requireNonNull(referencePrice, "referencePrice");
    Objects.requireNonNull(policy, "policy");
    return "{\"sharesOutstandingUnits\":"
        + sharesOutstandingUnits
        + ",\"ticksPerDay\":"
        + ticksPerDay
        + ",\"referencePriceRaw\":"
        + referencePrice.raw()
        + ",\"dailyLiquidityRatePpm\":"
        + policy.dailyLiquidityRate().ppm()
        + ",\"totalSpreadRatePpm\":"
        + policy.totalSpreadRate().ppm()
        + ",\"maximumDailyVolumeUnits\":"
        + policy.maximumDailyVolumeUnits()
        + "}";
  }

  static ResultV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("liquidity bootstrap response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("liquidity bootstrap response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("liquidity bootstrap response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("liquidity bootstrap response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || anyValuePresent(root)) {
        throw new IllegalStateException("liquidity bootstrap failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"CALCULATED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("liquidity bootstrap success payload is inconsistent");
    }
    long baseVolume = requiredLong(root, "baseVolumeUnits");
    long tickBudget = requiredLong(root, "tickBudgetUnits");
    long playerBudget = requiredLong(root, "playerBudgetUnits");
    long bidRaw = requiredLong(root, "bidPriceRaw");
    long askRaw = requiredLong(root, "askPriceRaw");
    try {
      return new ResultV1(
          baseVolume, tickBudget, playerBudget, Price.ofRaw(bidRaw), Price.ofRaw(askRaw));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("liquidity bootstrap returned invalid prices", failure);
    }
  }

  private static boolean anyValuePresent(Map<String, Object> root) {
    for (String field :
        Arrays.asList(
            "baseVolumeUnits",
            "tickBudgetUnits",
            "playerBudgetUnits",
            "bidPriceRaw",
            "askPriceRaw")) {
      if (root.get(field) != null) {
        return true;
      }
    }
    return false;
  }

  private static long requiredLong(Map<String, Object> root, String field) {
    Object value = root.get(field);
    if (!(value instanceof Long)) {
      throw new IllegalStateException("liquidity bootstrap field is not a long: " + field);
    }
    return ((Long) value).longValue();
  }

  /** 开盘日流动性预算与双边报价的只读视图。 */
  static final class ResultV1 {
    private final long baseVolumeUnits;
    private final long tickBudgetUnits;
    private final long playerBudgetUnits;
    private final Price bid;
    private final Price ask;

    private ResultV1(
        long baseVolumeUnits, long tickBudgetUnits, long playerBudgetUnits, Price bid, Price ask) {
      this.baseVolumeUnits = baseVolumeUnits;
      this.tickBudgetUnits = tickBudgetUnits;
      this.playerBudgetUnits = playerBudgetUnits;
      this.bid = bid;
      this.ask = ask;
    }

    long baseVolumeUnits() {
      return baseVolumeUnits;
    }

    long tickBudgetUnits() {
      return tickBudgetUnits;
    }

    long playerBudgetUnits() {
      return playerBudgetUnits;
    }

    Price bid() {
      return bid;
    }

    Price ask() {
      return ask;
    }
  }
}
