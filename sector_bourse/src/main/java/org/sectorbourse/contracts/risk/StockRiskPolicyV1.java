/*
 * 职责：承载 Rust ABI154 已校验并计算规范哈希的股票风险策略 DTO。
 * 边界：Java 只编码策略字段并映射 Rust 结果，不重复阈值顺序校验或 SHA-256 计算。
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.market.MarketOrderRiskTransportV1;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.SxbMarketOrderRiskStockRiskPolicyProjectionV1T;
import sxb.protocol.SxbMarketOrderRiskStockRiskPolicyResultV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskRequestV1T;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

/**
 * 股票保证金风险的不可变阈值策略。
 *
 * <p>所有比率为单位区间内的 ppm 值。构造器强制生命周期顺序 {@code initial > warning > maintenance >
 * liquidation}，并要求强平目标在不超出原始初始保证金要求的前提下， 将账户恢复到警戒线之上。
 */
public final class StockRiskPolicyV1 {
  /** 当前模式版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 以行情 tick 计的当前默认标记价龄。 */
  public static final long DEFAULT_MAX_MARK_AGE_TICKS = 2L;

  private final String policyId;
  private final RatePpm initialMarginRate;
  private final RatePpm maintenanceMarginRate;
  private final RatePpm warningMarginRate;
  private final RatePpm liquidationMarginRate;
  private final RatePpm liquidationTargetMarginRate;
  private final long maximumMarkAgeTicks;
  private final String policyHash;

  private StockRiskPolicyV1(
      String policyId,
      RatePpm initialMarginRate,
      RatePpm maintenanceMarginRate,
      RatePpm warningMarginRate,
      RatePpm liquidationMarginRate,
      RatePpm liquidationTargetMarginRate,
      long maximumMarkAgeTicks,
      String policyHash) {
    this.policyId = Objects.requireNonNull(policyId, "policyId");
    this.initialMarginRate = Objects.requireNonNull(initialMarginRate, "initialMarginRate");
    this.maintenanceMarginRate =
        Objects.requireNonNull(maintenanceMarginRate, "maintenanceMarginRate");
    this.warningMarginRate = Objects.requireNonNull(warningMarginRate, "warningMarginRate");
    this.liquidationMarginRate =
        Objects.requireNonNull(liquidationMarginRate, "liquidationMarginRate");
    this.liquidationTargetMarginRate =
        Objects.requireNonNull(liquidationTargetMarginRate, "liquidationTargetMarginRate");
    this.maximumMarkAgeTicks = maximumMarkAgeTicks;
    this.policyHash = Objects.requireNonNull(policyHash, "policyHash");
  }

  /**
   * 创建一个经过校验的股票风险策略。
   *
   * @param policyId 稳定的可见 ASCII 策略标识
   * @param initialMarginRate 初始保证金率
   * @param maintenanceMarginRate 维持保证金率
   * @param warningMarginRate 高于维持线的警戒阈值
   * @param liquidationMarginRate 硬性强平阈值
   * @param liquidationTargetMarginRate 强平后的目标缓冲
   * @param maximumMarkAgeTicks 以 tick 计的最大可接受标记价龄
   * @throws IllegalArgumentException 如果阈值顺序或标记价龄无效
   */
  public StockRiskPolicyV1(
      String policyId,
      RatePpm initialMarginRate,
      RatePpm maintenanceMarginRate,
      RatePpm warningMarginRate,
      RatePpm liquidationMarginRate,
      RatePpm liquidationTargetMarginRate,
      long maximumMarkAgeTicks) {
    SxbOp154ProjectMarketOrderRiskRequestV1T request =
        MarketOrderRiskTransportV1.request("PROJECT_STOCK_RISK_POLICY");
    SxbMarketOrderRiskStockRiskPolicyProjectionV1T input =
        new SxbMarketOrderRiskStockRiskPolicyProjectionV1T();
    input.setPolicyId(Objects.requireNonNull(policyId, "policyId"));
    input.setInitialMarginRatePpm(
        Objects.requireNonNull(initialMarginRate, "initialMarginRate").ppm());
    input.setMaintenanceMarginRatePpm(
        Objects.requireNonNull(maintenanceMarginRate, "maintenanceMarginRate").ppm());
    input.setWarningMarginRatePpm(
        Objects.requireNonNull(warningMarginRate, "warningMarginRate").ppm());
    input.setLiquidationMarginRatePpm(
        Objects.requireNonNull(liquidationMarginRate, "liquidationMarginRate").ppm());
    input.setLiquidationTargetMarginRatePpm(
        Objects.requireNonNull(liquidationTargetMarginRate, "liquidationTargetMarginRate").ppm());
    input.setMaximumMarkAgeTicks(maximumMarkAgeTicks);
    request.setStockRiskPolicy(input);
    SxbOp154ProjectMarketOrderRiskResultV1T result = MarketOrderRiskTransportV1.project(request);
    this.policyId = Objects.requireNonNull(policyId, "policyId");
    this.initialMarginRate = Objects.requireNonNull(initialMarginRate, "initialMarginRate");
    this.maintenanceMarginRate =
        Objects.requireNonNull(maintenanceMarginRate, "maintenanceMarginRate");
    this.warningMarginRate = Objects.requireNonNull(warningMarginRate, "warningMarginRate");
    this.liquidationMarginRate =
        Objects.requireNonNull(liquidationMarginRate, "liquidationMarginRate");
    this.liquidationTargetMarginRate =
        Objects.requireNonNull(liquidationTargetMarginRate, "liquidationTargetMarginRate");
    this.maximumMarkAgeTicks = maximumMarkAgeTicks;
    this.policyHash = Objects.requireNonNull(result.getProjectedHash(), "policyHash");
  }

  /**
   * 返回当前的零售 2 倍杠杆策略。
   *
   * @return 当前默认策略
   */
  public static StockRiskPolicyV1 currentRetailDefault() {
    SxbOp154ProjectMarketOrderRiskResultV1T result =
        MarketOrderRiskTransportV1.project(
            MarketOrderRiskTransportV1.request("STOCK_RISK_POLICY_DEFAULT"));
    SxbMarketOrderRiskStockRiskPolicyResultV1T policy = result.getPolicyResult();
    if (policy == null) {
      throw new IllegalStateException("stock risk default policy projection is incomplete");
    }
    return new StockRiskPolicyV1(
        policy.getPolicyId(),
        RatePpm.ofUnitInterval(policy.getInitialMarginRatePpm()),
        RatePpm.ofUnitInterval(policy.getMaintenanceMarginRatePpm()),
        RatePpm.ofUnitInterval(policy.getWarningMarginRatePpm()),
        RatePpm.ofUnitInterval(policy.getLiquidationMarginRatePpm()),
        RatePpm.ofUnitInterval(policy.getLiquidationTargetMarginRatePpm()),
        policy.getMaximumMarkAgeTicks(),
        policy.getPolicyHash());
  }

  /** 映射 Rust 已校验并携带策略哈希的字段。 */
  public static StockRiskPolicyV1 fromAuthoritativeFields(
      String policyId,
      RatePpm initialMarginRate,
      RatePpm maintenanceMarginRate,
      RatePpm warningMarginRate,
      RatePpm liquidationMarginRate,
      RatePpm liquidationTargetMarginRate,
      long maximumMarkAgeTicks,
      String policyHash) {
    return new StockRiskPolicyV1(
        policyId,
        initialMarginRate,
        maintenanceMarginRate,
        warningMarginRate,
        liquidationMarginRate,
        liquidationTargetMarginRate,
        maximumMarkAgeTicks,
        policyHash);
  }

  /**
   * 返回策略标识。
   *
   * @return 稳定的策略 id
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回初始保证金率。
   *
   * @return 初始保证金率
   */
  public RatePpm initialMarginRate() {
    return initialMarginRate;
  }

  /**
   * 返回维持保证金率。
   *
   * @return 维持保证金率
   */
  public RatePpm maintenanceMarginRate() {
    return maintenanceMarginRate;
  }

  /**
   * 返回警戒阈值。
   *
   * @return 警戒保证金率
   */
  public RatePpm warningMarginRate() {
    return warningMarginRate;
  }

  /**
   * 返回硬性强平阈值。
   *
   * @return 硬性强平保证金率
   */
  public RatePpm liquidationMarginRate() {
    return liquidationMarginRate;
  }

  /**
   * 返回强平后目标。
   *
   * @return 强平目标保证金率
   */
  public RatePpm liquidationTargetMarginRate() {
    return liquidationTargetMarginRate;
  }

  /**
   * 返回最大可接受标记价龄。
   *
   * @return 以 tick 计的最大标记价龄
   */
  public long maximumMarkAgeTicks() {
    return maximumMarkAgeTicks;
  }

  /**
   * 返回冻结全部阈值字段的规范 SHA-256。
   *
   * @return 小写 SHA-256 策略哈希
   */
  public String policyHash() {
    return policyHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof StockRiskPolicyV1)) {
      return false;
    }
    StockRiskPolicyV1 that = (StockRiskPolicyV1) other;
    return maximumMarkAgeTicks == that.maximumMarkAgeTicks
        && policyId.equals(that.policyId)
        && initialMarginRate.equals(that.initialMarginRate)
        && maintenanceMarginRate.equals(that.maintenanceMarginRate)
        && warningMarginRate.equals(that.warningMarginRate)
        && liquidationMarginRate.equals(that.liquidationMarginRate)
        && liquidationTargetMarginRate.equals(that.liquidationTargetMarginRate)
        && policyHash.equals(that.policyHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        policyId,
        initialMarginRate,
        maintenanceMarginRate,
        warningMarginRate,
        liquidationMarginRate,
        liquidationTargetMarginRate,
        Long.valueOf(maximumMarkAgeTicks),
        policyHash);
  }
}
