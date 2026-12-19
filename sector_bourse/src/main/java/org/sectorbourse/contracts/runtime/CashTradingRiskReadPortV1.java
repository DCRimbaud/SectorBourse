// 单个权威现金交易会话的只读股票风险边界接口。
// 输入账户标识与风险策略标识，输出 StockRiskResultV1 完整快照或明确的不可用原因。

package org.sectorbourse.contracts.runtime;

import org.sectorbourse.contracts.risk.StockRiskResultV1;

/** 单个权威现金交易会话的只读股票风险边界。 */
public interface CashTradingRiskReadPortV1 {
  /**
   * 读取一个当前股票风险结果。
   *
   * @param accountId 稳定的账户标识。
   * @param riskPolicyId 稳定的风险策略标识。
   * @return 完整的可用快照或明确的不可用原因。
   */
  StockRiskResultV1 readRisk(String accountId, String riskPolicyId);
}
