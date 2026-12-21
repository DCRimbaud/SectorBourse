// 参与者日累计端口：按游戏日、参与者和聚合键提交累计观察。
// 同一幂等身份只能应用一次；写入必须原子更新累计状态和回执，失败不得暴露半更新。
package org.sectorbourse.contracts.participant;

/**
 * 窄端口，恰好一次地聚合一个完整的参与者交易日。
 *
 * <p>顺序重放接受有状态的实现。并行重放要求实现 是线程安全的，因为一个端口实例可能并发地聚合不同的合约。
 */
public interface ParticipantDayAccumulationPortV1 {
  /**
   * 报告此端口是否可能接收并发的合约聚合请求。
   *
   * @return 仅当每个方法都可安全并发使用时为 {@code true}
   */
  default boolean supportsParallelAccumulation() {
    return false;
  }

  /**
   * 将每个有序的 tick 观测和事件聚合到次日策略状态中。
   *
   * @param request 完整交易日聚合请求
   * @return 次日参与者策略状态
   * @throws NullPointerException 如果 {@code request} 为 {@code null}
   * @throws IllegalArgumentException 如果请求不一致
   */
  ParticipantFlowStateV1 accumulate(ParticipantDayAccumulationRequestV1 request);
}
