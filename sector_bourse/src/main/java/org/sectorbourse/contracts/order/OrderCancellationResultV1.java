// 批量撤销中单个订单的不可变结果，携带被尝试撤销的订单标识以便归因。
// 关键输入：1 到 128 字符的可见 ASCII 订单 id 与真实的 OrderResultV1；被拒绝或需恢复的结果无需虚构订单视图。
// 构造时校验订单 id 并拒绝 null 结果。

package org.sectorbourse.contracts.order;

import java.util.Objects;

/**
 * 批量撤销请求中每个订单的不可变结果。
 *
 * <p>显式的订单标识使被拒绝和需要恢复的结果可归因，而无需 构造一个虚构的订单视图。
 */
public final class OrderCancellationResultV1 {
  /** 尝试撤销的订单标识。 */
  private final String orderId;

  /** 每个订单的真实撤销结果。 */
  private final OrderResultV1 result;

  /**
   * 创建一个可归因的撤销结果。
   *
   * @param orderId 尝试撤销的订单标识
   * @param result 真实撤销结果
   * @throws NullPointerException 如果参数为 {@code null}
   */
  public OrderCancellationResultV1(String orderId, OrderResultV1 result) {
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    this.result = Objects.requireNonNull(result, "result");
  }

  /**
   * 返回尝试撤销的订单标识。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回每个订单的真实结果。
   *
   * @return 不可变结果
   */
  public OrderResultV1 result() {
    return result;
  }
}
