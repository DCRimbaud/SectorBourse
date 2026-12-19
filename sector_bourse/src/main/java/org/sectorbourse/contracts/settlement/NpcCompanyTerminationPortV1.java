// 面向应用程序的NPC公司终止端口：评估并追加参考价格记录、签发不可变执行计划、执行固定价格仅现金结算批次。
// 三个操作均以幂等方式返回已创建/已存在/延迟/冲突/被拒绝等结果；不暴露UI或游戏运行时变更入口。

package org.sectorbourse.contracts.settlement;

/**
 * 面向应用程序的 NPC 公司终止 API。
 *
 * <p>该端口评估只追加的参考价格，签发不可变的执行计划，并 在交易停止后执行固定价格、仅现金结算的批次。它不暴露任何 UI 或游戏运行时 的变更入口。
 */
public interface NpcCompanyTerminationPortV1 extends TerminationReadModelPort {
  /**
   * 评估并追加一条不可变的终止参考价格记录。
   *
   * @param request 定价请求
   * @param policy 带版本的定价策略
   * @return 已创建、已存在、延迟、冲突或被拒绝的结果
   */
  TerminationPriceRecordResultV1 evaluatePrice(
      TerminationPriceRequestV1 request, TerminationReferencePricePolicyV1 policy);

  /**
   * 签发或返回一个不可变的执行计划。
   *
   * @param request 计划请求
   * @return 已创建、已存在、冲突或被拒绝的结果
   */
  TerminationExecutionPlanResultV1 issuePlan(TerminationExecutionPlanRequestV1 request);

  /**
   * 执行或重放一个固定价格现金结算批次。
   *
   * @param command 结算命令
   * @return 已应用、已重放、延迟、被拒绝、冲突或恢复的结果
   */
  TerminationSettlementResultV1 settle(TerminationSettlementCommandV1 command);
}
