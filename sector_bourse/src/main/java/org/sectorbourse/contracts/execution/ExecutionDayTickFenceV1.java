// 表示执行 tick 在其交易日内位置的枚举：WITHIN_DAY 为普通日内 tick。
// FINAL_TICK_OF_DAY 标记当日最后一个可执行 tick，用于日有效余量到期判定，禁止从预算或序列值推断。

package org.sectorbourse.contracts.execution;

/**
 * 某个执行 tick 在其交易日内的类型化位置。
 *
 * <p>该栅栏将普通的日内 tick 与当日最后一个可执行 tick 区分开来。它防止 日有效的余量处理从无关的预算或序列值推断到期。
 */
public enum ExecutionDayTickFenceV1 {
  /** 该 tick 不是当日最后一个可执行 tick。 */
  WITHIN_DAY,

  /** 该 tick 是当日最后一个可执行 tick。 */
  FINAL_TICK_OF_DAY
}
