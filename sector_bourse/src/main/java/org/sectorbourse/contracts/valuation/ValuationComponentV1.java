// 单一估值方法组件的不可变证据：方法类型、配置与归一化权重、已应用乘数及每股价值区间。
// 不变量：配置权重、归一化权重与已应用乘数必须为正，价值区间由 FairValueRangeV1 保证有序。
// 构造时计算规范化组件哈希，供候选哈希按序聚合，保证审计可复现。

package org.sectorbourse.contracts.valuation;

import java.util.Objects;
import org.sectorbourse.contracts.market.RatePpm;

/** 候选中包含的单一估值方法的不可变证据。 */
public final class ValuationComponentV1 {
  private final ValuationMethodKindV1 kind;
  private final RatePpm configuredWeight;
  private final RatePpm normalizedWeight;
  private final RatePpm appliedMultiple;
  private final FairValueRangeV1 valueRange;
  private final String componentHash;

  /**
   * 创建一个被包含的估值方法组件。
   *
   * @param kind 独立估值方法
   * @param configuredWeight 可用方法归一化之前的策略权重
   * @param normalizedWeight 聚合候选所使用的归一化权重
   * @param appliedMultiple 定点资本化或折价乘数
   * @param valueRange 包含边界的每股价值范围
   * @throws IllegalArgumentException 如果权重或乘数不为正
   */
  public ValuationComponentV1(
      ValuationMethodKindV1 kind,
      RatePpm configuredWeight,
      RatePpm normalizedWeight,
      RatePpm appliedMultiple,
      FairValueRangeV1 valueRange) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.configuredWeight = Objects.requireNonNull(configuredWeight, "configuredWeight");
    this.normalizedWeight = Objects.requireNonNull(normalizedWeight, "normalizedWeight");
    this.appliedMultiple = Objects.requireNonNull(appliedMultiple, "appliedMultiple");
    this.valueRange = Objects.requireNonNull(valueRange, "valueRange");
    if (configuredWeight.ppm() <= 0L || normalizedWeight.ppm() <= 0L) {
      throw new IllegalArgumentException("valuation component weights must be positive");
    }
    if (appliedMultiple.ppm() <= 0L) {
      throw new IllegalArgumentException("valuation component multiple must be positive");
    }
    this.componentHash = ValuationCanonicalHash.component(this);
  }

  /**
   * 返回独立估值方法。
   *
   * @return 估值方法类型
   */
  public ValuationMethodKindV1 kind() {
    return kind;
  }

  /**
   * 返回配置的方法权重。
   *
   * @return 策略权重
   */
  public RatePpm configuredWeight() {
    return configuredWeight;
  }

  /**
   * 返回聚合候选所使用的归一化权重。
   *
   * @return 归一化权重
   */
  public RatePpm normalizedWeight() {
    return normalizedWeight;
  }

  /**
   * 返回实际应用的资本化、相对调整或折价乘数。
   *
   * @return 为正的已应用乘数
   */
  public RatePpm appliedMultiple() {
    return appliedMultiple;
  }

  /**
   * 返回每股组件公允价值范围。
   *
   * @return 包含边界的正数范围
   */
  public FairValueRangeV1 valueRange() {
    return valueRange;
  }

  /**
   * 返回规范化的组件哈希。
   *
   * @return 小写 SHA-256 组件哈希
   */
  public String componentHash() {
    return componentHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ValuationComponentV1)) {
      return false;
    }
    ValuationComponentV1 that = (ValuationComponentV1) other;
    return kind == that.kind
        && configuredWeight.equals(that.configuredWeight)
        && normalizedWeight.equals(that.normalizedWeight)
        && appliedMultiple.equals(that.appliedMultiple)
        && valueRange.equals(that.valueRange);
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, configuredWeight, normalizedWeight, appliedMultiple, valueRange);
  }
}
