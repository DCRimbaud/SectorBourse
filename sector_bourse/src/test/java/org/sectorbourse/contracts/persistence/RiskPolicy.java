// 嵌入规范根信封的不可变风险策略封印：策略标识、默认最大杠杆与实验性二十倍杠杆开关。
// policyId 须为非空可见 ASCII，defaultMaxLeverage 限制在 1 到 20 之间，越界即抛出 IllegalArgumentException。
// experimental20xEnabled 是显式开关，启用二十倍杠杆必须单独置位，不随默认杠杆推断。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/** 嵌入在规范根信封中的不可变风险策略标识。 */
public final class RiskPolicy {
  /** 稳定的策略标识。 */
  private final String policyId;

  /** 默认最大杠杆。 */
  private final int defaultMaxLeverage;

  /** 是否启用显式的实验性二十倍杠杆。 */
  private final boolean experimental20xEnabled;

  /**
   * 创建一个经过校验的风险策略封印。
   *
   * @param policyId 可见 ASCII 策略标识
   * @param defaultMaxLeverage 杠杆，取值从一到二十
   * @param experimental20xEnabled 显式的实验性杠杆开关
   * @throws NullPointerException 如果 {@code policyId} 为 {@code null}
   * @throws IllegalArgumentException 如果策略标识或杠杆无效
   */
  public RiskPolicy(String policyId, int defaultMaxLeverage, boolean experimental20xEnabled) {
    this.policyId = PersistenceContractText.requireIdentifier(policyId, "policyId");
    if (defaultMaxLeverage < 1 || defaultMaxLeverage > 20) {
      throw new IllegalArgumentException("defaultMaxLeverage must be between one and twenty");
    }
    this.defaultMaxLeverage = defaultMaxLeverage;
    this.experimental20xEnabled = experimental20xEnabled;
  }

  /**
   * 返回策略标识。
   *
   * @return 可见 ASCII 策略 id
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回默认最大杠杆。
   *
   * @return 杠杆，取值从一到二十
   */
  public int defaultMaxLeverage() {
    return defaultMaxLeverage;
  }

  /**
   * 返回是否启用了实验性二十倍杠杆。
   *
   * @return 显式的实验性标志
   */
  public boolean experimental20xEnabled() {
    return experimental20xEnabled;
  }

  /**
   * 比较所有策略字段。
   *
   * @param other 候选对象
   * @return 当所有字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RiskPolicy)) {
      return false;
    }
    RiskPolicy that = (RiskPolicy) other;
    return defaultMaxLeverage == that.defaultMaxLeverage
        && experimental20xEnabled == that.experimental20xEnabled
        && policyId.equals(that.policyId);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(policyId, defaultMaxLeverage, experimental20xEnabled);
  }
}
