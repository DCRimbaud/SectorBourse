// 单个权威现金交易会话的只读账户视图端口。
// readAccount 按稳定账户标识返回不可变只读视图，不得变更权威状态；账户不存在时的行为由实现定义。

package org.sectorbourse.contracts.runtime;

/** 单个权威现金交易会话的只读账户视图边界。 */
public interface CashTradingAccountReadPortV1 {
  /**
   * 读取一个当前账户视图而不变更权威。
   *
   * @param accountId 稳定的账户标识
   * @return 不可变的账户只读视图
   */
  CashTradingAccountReadViewV1 readAccount(String accountId);
}
