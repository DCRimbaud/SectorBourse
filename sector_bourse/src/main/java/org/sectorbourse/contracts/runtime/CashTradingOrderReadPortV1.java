// 单个权威现金交易会话的只读订单摘要边界接口。
// 输入为账户标识加可选的合约与订单过滤器，可选指定 ALL、ACTIVE 或 TERMINAL 范围。
// 输出不可变的 CashTradingOrderReadViewV1；实现必须保证视图与权威观察一致。

package org.sectorbourse.contracts.runtime;

/** 针对单个权威现金交易会话的只读订单摘要边界。 */
public interface CashTradingOrderReadPortV1 {
  /**
   * 读取当前订单摘要。
   *
   * @param accountId 稳定的账户标识
   * @param instrumentId 可选的合约（instrument）过滤器
   * @param orderId 可选的订单过滤器
   * @return 不可变的订单摘要视图
   */
  CashTradingOrderReadViewV1 readOrders(String accountId, String instrumentId, String orderId);

  /**
   * 读取单个显式范围的当前订单视图。
   *
   * @param accountId 稳定的账户标识
   * @param instrumentId 可选的合约（instrument）过滤器
   * @param orderId 可选的订单过滤器
   * @param scope ALL、ACTIVE 或 TERMINAL
   * @return 不可变的完整订单视图
   */
  CashTradingOrderReadViewV1 readOrders(
      String accountId, String instrumentId, String orderId, CashTradingOrderScopeV1 scope);
}
