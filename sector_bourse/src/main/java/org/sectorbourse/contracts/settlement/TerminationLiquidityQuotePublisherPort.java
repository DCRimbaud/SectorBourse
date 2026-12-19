// 经认证终止流动性报价的窄应用命令端口，publish 为唯一写入口。
// 输入绑定计划、价格记录、终止事件、市场时钟及预算/流动性/费用策略版本与哈希，输出不可变报价。
// 幂等性由调用方保证；stateGeneration 与 expiresAtTick 决定报价代次与有效期。
// 名义本金预算与剩余每日预算必须非负，策略哈希须为规范化 SHA-256。

package org.sectorbourse.contracts.settlement;

import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 用于经认证的终止流动性报价的窄应用命令边界。 */
public interface TerminationLiquidityQuotePublisherPort extends MutationBarrierAwareV1 {
  /**
   * 发布或返回一条经认证的报价。
   *
   * @param accountId 其头寸正被结算的账户
   * @param plan 已签发的终止计划
   * @param record 经认证的价格记录
   * @param event 已提交的终止事件
   * @param clock 当前已提交的市场时钟
   * @param stateGeneration 报价执行代次
   * @param notionalBudget 每批次名义本金预算
   * @param remainingDailyNotional 剩余每日名义本金预算
   * @param budgetPolicyVersion 预算策略版本
   * @param budgetPolicyHash 预算策略哈希
   * @param liquidityPolicyVersion 流动性策略版本
   * @param liquidityPolicyHash 流动性策略哈希
   * @param expiresAtTick 含端点的报价到期 tick
   * @param settlementGameDay 结算比赛日
   * @return 不可变的经认证报价
   */
  TerminationLiquidityQuoteV1 publish(
      String accountId,
      TerminationExecutionPlanV1 plan,
      TerminationPriceRecordV1 record,
      CompanyTerminationEventV1 event,
      CommittedMarketClockV1 clock,
      long stateGeneration,
      Money notionalBudget,
      Money remainingDailyNotional,
      int budgetPolicyVersion,
      String budgetPolicyHash,
      int liquidityPolicyVersion,
      String liquidityPolicyHash,
      long expiresAtTick,
      long settlementGameDay);
}
