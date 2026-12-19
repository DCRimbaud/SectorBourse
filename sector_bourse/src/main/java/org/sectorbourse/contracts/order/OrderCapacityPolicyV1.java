// 每账户同时持有的非终态现金订单数量上限的不可变策略。
// 不变量：限额在 1 到 100 之间，policyId 为 1 到 96 字符的无空格可见 ASCII。
// defaults() 返回保留 Stage 3 遗留值的二十单默认策略；构造时校验失败抛出 IllegalArgumentException。

package org.sectorbourse.contracts.order;

import java.util.Objects;

/** 每个账户同时持有的非终态现金订单数量的不可变上限。 */
public final class OrderCapacityPolicyV1 {
  /** 每个账户默认的最大活跃订单数，保留 Stage 3 的遗留值。 */
  public static final int DEFAULT_MAXIMUM_ACTIVE_ORDERS = 20;

  /** 当前运行时支持的最大安全有界活跃订单上限。 */
  public static final int MAX_SUPPORTED_ACTIVE_ORDERS = 100;

  private final String policyId;
  private final int maximumActiveOrdersPerAccount;

  /**
   * 创建一个经过校验的活跃订单容量策略。
   *
   * @param policyId 稳定的可见 ASCII 策略标识
   * @param maximumActiveOrdersPerAccount 从一到一百的限额
   * @throws NullPointerException 如果 {@code policyId} 为 {@code null}
   * @throws IllegalArgumentException 如果标识或限额无效
   */
  public OrderCapacityPolicyV1(String policyId, int maximumActiveOrdersPerAccount) {
    this.policyId = requireIdentifier(policyId, "policyId");
    if (maximumActiveOrdersPerAccount < 1
        || maximumActiveOrdersPerAccount > MAX_SUPPORTED_ACTIVE_ORDERS) {
      throw new IllegalArgumentException(
          "maximumActiveOrdersPerAccount must be between 1 and " + MAX_SUPPORTED_ACTIVE_ORDERS);
    }
    this.maximumActiveOrdersPerAccount = maximumActiveOrdersPerAccount;
  }

  /**
   * 返回当前的默认容量策略。
   *
   * @return 不可变的二十单默认策略
   */
  public static OrderCapacityPolicyV1 defaults() {
    return new OrderCapacityPolicyV1("starsector-order-capacity-v1", DEFAULT_MAXIMUM_ACTIVE_ORDERS);
  }

  /**
   * 返回稳定的策略标识。
   *
   * @return 可见 ASCII 策略标识
   */
  public String policyId() {
    return policyId;
  }

  /**
   * 返回每个账户同时持有的非终态订单的最大数量。
   *
   * @return 从一到一百的限额
   */
  public int maximumActiveOrdersPerAccount() {
    return maximumActiveOrdersPerAccount;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderCapacityPolicyV1)) {
      return false;
    }
    OrderCapacityPolicyV1 that = (OrderCapacityPolicyV1) other;
    return maximumActiveOrdersPerAccount == that.maximumActiveOrdersPerAccount
        && policyId.equals(that.policyId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(policyId, maximumActiveOrdersPerAccount);
  }

  private static String requireIdentifier(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > 96) {
      throw new IllegalArgumentException(label + " must contain 1 to 96 characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must contain visible ASCII without spaces");
      }
    }
    return value;
  }
}
