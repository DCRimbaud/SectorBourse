// 权威现金交易的命令边界端口。
// preview 只读预览不修改状态；submit 提交订单、cancel 取消或使订单过期，均返回不可变命令结果。
// 入参为已校验的命令对象，端口自身不做重复校验。

package org.sectorbourse.contracts.runtime;

import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;

/** 权威的现金交易命令边界。 */
public interface CashTradingKernelCommandPortV1 {
  /**
   * 预览一笔订单，不修改权威状态。
   *
   * @param command 已校验的订单意图
   * @return 不可变预览
   */
  OrderPreviewV1 preview(OrderSubmissionCommandV1 command);

  /**
   * 提交一笔订单。
   *
   * @param command 已校验的订单意图
   * @return 不可变命令结果
   */
  OrderResultV1 submit(OrderSubmissionCommandV1 command);

  /**
   * 取消或使一笔订单过期。
   *
   * @param command 已校验的终态命令
   * @return 不可变命令结果
   */
  OrderResultV1 cancel(OrderCancelCommandV1 command);
}
