// 面向内部的确定性执行投影端口，输入一个意图与当前 tick 的市场与预算快照。
// 输入包括 tick/日剩余预算、批量大小、参考价与可执行价、临时/请求/已实现永久冲击率及两个小写 SHA-256 快照哈希。
// 返回 ExecutionPlanResultV1；实现必须对相同输入产生相同输出，不得依赖外部可变状态。

package org.sectorbourse.contracts.execution;

import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;

/** 面向内部的端口，用于确定性执行投影。 */
public interface ExecutionProjectionPortV1 {
  /**
   * 为一个 tick 规划一个意图。
   *
   * @param intent 不可变的执行意图
   * @param currentTick 非负的执行 tick
   * @param dayTickFence 显式的普通或最终 tick 栅栏
   * @param tickBudgetRemaining 当前 tick 剩余单位
   * @param dayBudgetRemaining 当前日剩余单位
   * @param lotSize 严格为正的批量大小
   * @param referencePrice 当前已校验的参考价格
   * @param executablePrice 当前已校验的可执行价格
   * @param temporaryImpactBps 非负的临时冲击
   * @param requestedPermanentImpactBps 请求的永久冲击
   * @param realizedPermanentImpactBps 已实现的永久冲击
   * @param participantLiquidityInputHash 小写 SHA-256 参与者哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 market-base 哈希
   * @return 不可变的执行计划
   */
  ExecutionPlanResultV1 plan(
      ExecutionIntentV1 intent,
      long currentTick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity tickBudgetRemaining,
      Quantity dayBudgetRemaining,
      Quantity lotSize,
      Price referencePrice,
      Price executablePrice,
      RateBps temporaryImpactBps,
      RateBps requestedPermanentImpactBps,
      RateBps realizedPermanentImpactBps,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash);
}
