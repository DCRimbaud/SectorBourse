// 参与者资金流计算器：把日累计与策略转换为确定性投影。
// 计算顺序、覆盖门槛、取整和哈希必须可重放；不接受缺失证据或非规范累计顺序。
package org.sectorbourse.contracts.participant;

/**
 * 用于确定性聚合参与者 tick 投影的窄契约端口。
 *
 * <p>顺序回放接受有状态实现。并行回放要求实现 是线程安全的，因为一个端口实例可能并发地投影不同的合约品种。
 */
public interface ParticipantFlowCalculatorV1 {
  /**
   * 返回未绑定端口。
   *
   * @return 始终拒绝的端口
   */
  static ParticipantFlowCalculatorV1 unbound() {
    return request -> {
      throw new IllegalStateException("participant flow calculator port is unbound");
    };
  }

  /**
   * 报告此端口是否可能接收并发的合约品种投影。
   *
   * @return 仅当每个方法都可安全地并发使用时才为 {@code true}
   */
  default boolean supportsParallelProjection() {
    return false;
  }

  /**
   * 投影一个精确的合约品种 tick。
   *
   * @param request 不可变的参与者流量请求
   * @return 观察、覆盖范围以及 03 流动性输入
   * @throws NullPointerException 如果 {@code request} 为 {@code null}
   * @throws IllegalArgumentException 如果请求内部不一致
   */
  ParticipantFlowProjectionV1 project(ParticipantFlowRequestV1 request);
}
