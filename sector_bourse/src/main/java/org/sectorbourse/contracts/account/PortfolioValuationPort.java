// 投资组合估值端口：按账户读取当前已提交现金、持仓和标价闭包。
// 实现必须使用统一市场时点与聚合屏障；证据不足时返回结构化不可用结果。
package org.sectorbourse.contracts.account;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 已提交账户投资组合估值的只读端口。 */
public interface PortfolioValuationPort extends MutationBarrierAwareV1 {
  /**
   * 使用公共当前标记 tick 读取当前已提交的估值。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @return 完整估值或结构化的不可用结果
   */
  PortfolioValuationResultV1 snapshot(String accountId);

  /**
   * 读取当前已提交的估值并强制执行显式的市场 tick 栅栏。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param expectedMarketTick 必需的已提交标记 tick，或 {@code -1} 以使用公共当前 标记 tick
   * @return 完整估值或结构化的不可用结果
   */
  PortfolioValuationResultV1 snapshot(String accountId, long expectedMarketTick);
}
