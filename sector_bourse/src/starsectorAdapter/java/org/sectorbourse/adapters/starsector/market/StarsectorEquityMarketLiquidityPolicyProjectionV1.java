/*
 * 职责：把公司投影中的原始经济事实编码为 ABI89 请求，并严格还原 Rust 流动性策略。
 * 边界：只序列化、协议校验和 DTO 映射；不计算市值锚、压力、价差或数量上限。
 * 失败语义：Rust 拒绝、未知字段、策略参数不合法时 fail closed，不回退 Java 公式。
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
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyPortV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.RatePpm;

/** 公司股票每日流动性策略的 Starsector Rust ABI89 端口。 */
public final class StarsectorEquityMarketLiquidityPolicyProjectionV1
    implements MarketLiquidityPolicyPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "diagnosticCode", "policy")));
  private static final Set<String> POLICY_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "dailyLiquidityRatePpm", "totalSpreadRatePpm", "maximumDailyVolumeUnits")));

  /** 生产单例。 */
  public static final StarsectorEquityMarketLiquidityPolicyProjectionV1 INSTANCE =
      new StarsectorEquityMarketLiquidityPolicyProjectionV1(
          SectorBourseNativeBridge::projectEquityMarketLiquidityPolicy);

  private final UnaryOperator<String> nativeCall;

  StarsectorEquityMarketLiquidityPolicyProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public MarketLiquidityPolicyV1 forCompany(
      EconomyCompanyProjectionV1 projection, long marketCapCredits) {
    Objects.requireNonNull(projection, "projection");
    String request =
        "{\"marketCapCredits\":"
            + marketCapCredits
            + ",\"incomeMinorUnits\":"
            + projection.income().knownSumMinorUnits()
            + ",\"upkeepMinorUnits\":"
            + projection.upkeep().knownSumMinorUnits()
            + ",\"disruptionMinorUnits\":"
            + projection.disruption().knownSumMinorUnits()
            + ",\"marketCount\":"
            + projection.marketIds().size()
            + "}";
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("equity market liquidity native call failed", failure);
    }
    return parseResponse(response);
  }

  static MarketLiquidityPolicyV1 parseResponse(String response) {
    Map<String, Object> root = parseObject(response);
    if (!root.keySet().equals(RESPONSE_FIELDS)) {
      throw new IllegalStateException("equity market liquidity fields are not canonical");
    }
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object policyValue = root.get("policy");
    if ("INVALID_INPUT".equals(status)) {
      if (policyValue != null
          || !(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("equity market liquidity failure payload is not closed");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(policyValue instanceof Map)) {
      throw new IllegalStateException("equity market liquidity success payload is invalid");
    }
    Map<?, ?> policy = (Map<?, ?>) policyValue;
    if (!policy.keySet().equals(POLICY_FIELDS)) {
      throw new IllegalStateException("equity market liquidity policy fields are not canonical");
    }
    try {
      return new MarketLiquidityPolicyV1(
          RatePpm.ofUnitInterval(
              requireLong(policy.get("dailyLiquidityRatePpm"), "dailyLiquidityRatePpm")),
          RatePpm.ofUnitInterval(
              requireLong(policy.get("totalSpreadRatePpm"), "totalSpreadRatePpm")),
          requireLong(policy.get("maximumDailyVolumeUnits"), "maximumDailyVolumeUnits"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "equity market liquidity policy violates Java contract", failure);
    }
  }

  private static Map<String, Object> parseObject(String response) {
    if (response == null) {
      throw new IllegalStateException("equity market liquidity response is null");
    }
    try {
      return StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "equity market liquidity response is not strict JSON", failure);
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("equity market liquidity schema is unsupported");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("equity market liquidity " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }
}
