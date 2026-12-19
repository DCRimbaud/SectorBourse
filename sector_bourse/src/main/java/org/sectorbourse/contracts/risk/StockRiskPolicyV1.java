/*
 * SXB-FILE-HEADER:BEGIN
 * 文件：StockRiskPolicyV1.java
 * 模块：org.sectorbourse.contracts.risk
 * 主要类型：StockRiskPolicyV1
 *
 * 职责：
 *   冻结股票保证金的初始、维持、预警、强平和目标阈值，并计算覆盖全部字段的跨语言共享规范
 *   SHA-256。该哈希用于阻止同一 policyId 下不同阈值复用既有风险结论或保证金预占。
 *
 * 边界与不变量：
 *   阈值必须严格有序且位于单位区间；策略对象不可变，哈希只由当前 schema、policyId、全部 ppm
 *   阈值和 mark 时效决定，不读取账户、市场、配置或运行时状态。
 *
 * 已知风险：
 *   字段顺序或领域标签变化会使所有已持久化风险证据失配；旧策略只能新增迁移规则，不能重算旧哈希。
 *
 * 最近修改：2026-12-19 15:26:51 +08:00
 * SXB-FILE-HEADER:END
 */
package org.sectorbourse.contracts.risk;

import java.util.Objects;
import org.sectorbourse.contracts.market.RatePpm;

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
    this.policyId = StockRiskContractText.requireIdentifier(policyId, "policyId", 96);
    this.initialMarginRate = nonNullUnitInterval(initialMarginRate, "initialMarginRate");
    this.maintenanceMarginRate =
        nonNullUnitInterval(maintenanceMarginRate, "maintenanceMarginRate");
    this.warningMarginRate = nonNullUnitInterval(warningMarginRate, "warningMarginRate");
    this.liquidationMarginRate =
        nonNullUnitInterval(liquidationMarginRate, "liquidationMarginRate");
    this.liquidationTargetMarginRate =
        nonNullUnitInterval(liquidationTargetMarginRate, "liquidationTargetMarginRate");
    // 该顺序是一条可执行的不变量：状态评估有意将相等视为
    // 更严格的状态。无效策略会使快照校验产生歧义。
    if (liquidationMarginRate.compareTo(maintenanceMarginRate) >= 0
        || maintenanceMarginRate.compareTo(warningMarginRate) >= 0
        || warningMarginRate.compareTo(initialMarginRate) >= 0
        || liquidationTargetMarginRate.compareTo(warningMarginRate) <= 0
        || liquidationTargetMarginRate.compareTo(initialMarginRate) > 0) {
      throw new IllegalArgumentException("stock-risk thresholds have invalid ordering");
    }
    if (maximumMarkAgeTicks < 0L) {
      throw new IllegalArgumentException("maximumMarkAgeTicks must be non-negative");
    }
    this.maximumMarkAgeTicks = maximumMarkAgeTicks;
    this.policyHash =
        StockRiskPolicyHash.compute(
            this.policyId,
            this.initialMarginRate.ppm(),
            this.maintenanceMarginRate.ppm(),
            this.warningMarginRate.ppm(),
            this.liquidationMarginRate.ppm(),
            this.liquidationTargetMarginRate.ppm(),
            this.maximumMarkAgeTicks);
  }

  /**
   * 返回当前的零售 2 倍杠杆策略。
   *
   * @return 当前默认策略
   */
  public static StockRiskPolicyV1 currentRetailDefault() {
    return new StockRiskPolicyV1(
        "stock-risk-retail-2x-v1",
        // 50% 的初始要求将普通股票敞口上限限制为账户权益的 2 倍。
        RatePpm.ofUnitInterval(500_000L),
        // 维持保证金低于警戒线，因此用户会先收到追加保证金通知。
        RatePpm.ofUnitInterval(300_000L),
        // 35% 的比率触发暂停与警戒流程。
        RatePpm.ofUnitInterval(350_000L),
        // 23% 的比率是硬风险边界；运行时确认是另一个独立关注点。
        RatePpm.ofUnitInterval(230_000L),
        // 强平目标为 40%，在维持线和警戒阈值之上留有缓冲。
        RatePpm.ofUnitInterval(400_000L),
        DEFAULT_MAX_MARK_AGE_TICKS);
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

  private static RatePpm nonNullUnitInterval(RatePpm value, String label) {
    Objects.requireNonNull(value, label);
    if (value.ppm() < 0L || value.ppm() > RatePpm.UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException(label + " must be a unit-interval rate");
    }
    return value;
  }
}
