/*
 * 职责：选择无人市场重播如何安排独立乐器工作。 需要注入的参与者计算器和日累加器 是线程安全的。重播保留了仪器顺序和日期障碍，因此可以安排 选择不会改变规范结果。并行模式使用调用者JVM的公共fork-join 池，因此与该池的其他用户共享其工作预算。
 * 边界：行情、时钟和重放必须确定并受 tick/generation 边界约束；缺失或过期输入 fail closed。
 */
package org.sectorbourse.modules.market.replay;

/**
 * 选择无人市场重播如何安排独立乐器工作。
 *
 * <p>{@link #INSTRUMENT_PARALLEL} 需要注入的参与者计算器和日累加器 是线程安全的。重播保留了仪器顺序和日期障碍，因此可以安排
 * 选择不会改变规范结果。并行模式使用调用者JVM的公共fork-join 池，因此与该池的其他用户共享其工作预算。
 */
public enum NoPlayerMarketReplayExecutionPolicy {
  /** 在调用线程上按固定顺序执行工具。 */
  SEQUENTIAL,

  /** 同时执行当天的工具，同时保留有序的结果集合。 */
  INSTRUMENT_PARALLEL
}
