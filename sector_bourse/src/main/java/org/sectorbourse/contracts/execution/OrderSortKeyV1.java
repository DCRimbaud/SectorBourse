// Stage 2 执行投影共享的不可变确定性排序键，字段依次为风险优先级、对手方价格、创建 tick、账户序列、订单 id。
// 价格优先级须结合意图方向解释；平局决胜链为 createdMoment、sequenceNo、orderId，保证全序确定。
// 不变量：createdMoment 与 sequenceNo 非负，orderId 为不超过 128 字符的可见 ASCII 标识，必需参数为 null 时抛出异常。

package org.sectorbourse.contracts.execution;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/**
 * 由 Stage 2 执行投影共享的不可变确定性排序键。
 *
 * <p>风险优先级是首要的。价格优先级是当前对手方报价，并结合 所属意图的方向来解释。创建时刻、稳定的账户序列和订单标识 完成平局决胜链。
 */
public final class OrderSortKeyV1 {
  /** 风险排序类。 */
  private final OrderRiskPriority riskPriority;

  /** 当前有效对手方价格。 */
  private final Price pricePriority;

  /** 规范创建 tick。 */
  private final long createdMoment;

  /** 稳定的账户级序列。 */
  private final long sequenceNo;

  /** 用作最终平局决胜的稳定订单标识。 */
  private final String orderId;

  /**
   * 创建完整的不可变排序键。
   *
   * @param riskPriority 风险排序类
   * @param pricePriority 当前有效对手方价格
   * @param createdMoment 非负创建 tick
   * @param sequenceNo 非负账户序列
   * @param orderId 稳定的可见 ASCII 订单标识
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果 tick、序列或标识符无效
   */
  public OrderSortKeyV1(
      OrderRiskPriority riskPriority,
      Price pricePriority,
      long createdMoment,
      long sequenceNo,
      String orderId) {
    this.riskPriority = Objects.requireNonNull(riskPriority, "riskPriority");
    this.pricePriority = Objects.requireNonNull(pricePriority, "pricePriority");
    if (createdMoment < 0L) {
      throw new IllegalArgumentException("createdMoment must be non-negative");
    }
    if (sequenceNo < 0L) {
      throw new IllegalArgumentException("sequenceNo must be non-negative");
    }
    this.createdMoment = createdMoment;
    this.sequenceNo = sequenceNo;
    this.orderId = ExecutionContractText.requireIdentifier(orderId, "orderId", 128);
  }

  /**
   * 返回风险排序类。
   *
   * @return 风险优先级
   */
  public OrderRiskPriority riskPriority() {
    return riskPriority;
  }

  /**
   * 返回当前有效对手方价格。
   *
   * @return 价格优先级
   */
  public Price pricePriority() {
    return pricePriority;
  }

  /**
   * 返回规范创建 tick。
   *
   * @return 非负创建时刻
   */
  public long createdMoment() {
    return createdMoment;
  }

  /**
   * 返回稳定的账户序列。
   *
   * @return 非负序列号
   */
  public long sequenceNo() {
    return sequenceNo;
  }

  /**
   * 返回稳定的订单标识。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 比较每个排序键字段。
   *
   * @param other 候选对象
   * @return 当每个字段都相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderSortKeyV1)) {
      return false;
    }
    OrderSortKeyV1 that = (OrderSortKeyV1) other;
    return createdMoment == that.createdMoment
        && sequenceNo == that.sequenceNo
        && riskPriority == that.riskPriority
        && pricePriority.equals(that.pricePriority)
        && orderId.equals(that.orderId);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(riskPriority, pricePriority, createdMoment, sequenceNo, orderId);
  }
}
