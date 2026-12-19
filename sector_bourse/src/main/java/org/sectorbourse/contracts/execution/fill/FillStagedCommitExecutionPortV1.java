// 面向内部的跨所有者成交提交执行端口，继承变更屏障感知契约，非 UI 或适配器变更表面。
// commit 在同一共享变更屏障下组合市场状态、归因、日志、账本及可选 Stage 3 附加所有者；Stage 2 切片传 null 参与方。
// commitStage3 消耗精确的现金订单生命周期许可执行发布。
// currentMarketState(instrumentId) 默认按合约标识过滤当前状态，保持单一合约约定。
// findRecord 按规范日志幂等键查找已提交成交记录。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/**
 * 面向内部的执行端口，用于一次完整的跨所有者成交提交。
 *
 * <p>该端口在完全相同的共享变更屏障下组合市场状态、归因、日志、账本以及可选的 Stage 3 附加所有者。它不是 UI 或适配器的变更 表面。
 */
public interface FillStagedCommitExecutionPortV1 extends MutationBarrierAwareV1 {
  /**
   * 执行一次完整的成交提交，包括可选的附加所有者。
   *
   * @param context 不可变的成交上下文
   * @param participant 附加的 Stage 3 所有者参与方，对于 Stage 2 切片则为 {@code null}
   * @return 已提交、已重放、已拒绝或需要恢复的结果
   */
  FillStagedCommitResultV1 commit(
      FillStagedCommitContextV1 context, FillStagedCommitParticipantV1 participant);

  /**
   * 消耗一个精确的现金订单生命周期许可并执行发布。
   *
   * @param permit 精确的生命周期签发许可
   * @return 已提交、重放、需要恢复或已拒绝的结果
   */
  FillStagedCommitResultV1 commitStage3(FillStagedCommitStage3PermitV1 permit);

  /**
   * 返回当前已提交的市场状态组合。
   *
   * @return 可选的当前组合
   */
  Optional<FillStagedCommitMarketStateV1> currentMarketState();

  /**
   * 通过路由合约标识返回一个已提交的市场状态。
   *
   * <p>默认实现通过过滤遗留的当前状态来保持单一合约约定。
   *
   * @param instrumentId 请求的可见 ASCII 合约标识
   * @return 匹配的已提交状态，当该合约不是当前状态时为空
   */
  default Optional<FillStagedCommitMarketStateV1> currentMarketState(String instrumentId) {
    Objects.requireNonNull(instrumentId, "instrumentId");
    Optional<FillStagedCommitMarketStateV1> current = currentMarketState();
    return current.filter(state -> instrumentId.equals(state.snapshot().instrumentId()));
  }

  /**
   * 返回用于下一次已提交市场状态转换的带版本策略。
   *
   * @return 可选的影响转换策略
   */
  Optional<FillImpactTransitionPolicyV1> impactTransitionPolicy();

  /**
   * 返回成交提交所需的 Rust 确定性市场转移端口。
   *
   * <p>默认返回未绑定端口，生产组合缺少注入时必须 fail-closed。
   *
   * @return 价格与冲击转移端口
   */
  default FillStagedMarketStatePort.PriceTransitionPortV1 priceTransitionPort() {
    return FillStagedMarketStatePort.PriceTransitionPortV1.unbound();
  }

  /**
   * 通过规范日志键查找一个已提交的成交记录。
   *
   * @param journalIdempotencyKey 规范日志键
   * @return 可选的已提交记录
   */
  Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey);
}
