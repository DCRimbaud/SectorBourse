/*
 * 职责：定义核心会话 runtime 的只读已提交订单查询边界。
 * 边界：返回不可变视图或 empty，不提交订单、不修改预占，也不跨越账户读取。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 核心会话 runtime 暴露的只读已提交订单视图。 */
public interface SessionRuntimeOrderReadPortV1 extends MutationBarrierAwareV1 {
  /**
   * 读取一条已提交订单。
   *
   * @param accountId 稳定账户身份
   * @param orderId 稳定订单身份
   * @return 可选已提交视图
   */
  Optional<OrderReadViewV1> read(String accountId, String orderId);

  /**
   * 列出一个账户的未终止订单。
   *
   * @param accountId 稳定账户身份
   * @return 不可变活动订单列表
   */
  List<OrderReadViewV1> activeOrders(String accountId);
}
