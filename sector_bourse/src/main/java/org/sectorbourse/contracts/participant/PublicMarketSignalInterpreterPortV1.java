/*
 * 职责：声明把公开市场信号批次解释为参与者事件输入的只读 Rust 端口。
 * 边界：接口只传已提交不可变值，禁止实现复制缩放、聚合或分配 ID 算法。
 */
package org.sectorbourse.contracts.participant;

import java.util.Optional;

/** 公开市场信号解释器的只读端口。 */
public interface PublicMarketSignalInterpreterPortV1 {
  /**
   * 为一个标的和精确 tick 生成聚合事件。
   *
   * @param instrumentId 规范标的身份
   * @param dayId 当前非负游戏日
   * @param tick 当前非负市场 tick
   * @param batch 已映射到该标的的公开信号批次
   * @return 没有有效来源时为空
   */
  Optional<ParticipantEventInputV1> interpret(
      String instrumentId, long dayId, long tick, PublicMarketSignalBatchV1 batch);
}
