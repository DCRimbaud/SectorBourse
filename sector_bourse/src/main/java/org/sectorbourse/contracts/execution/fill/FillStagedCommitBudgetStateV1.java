// 单个暂存成交上下文的不可变预算栅栏值对象。
// 持有执行 tick、日标识、tick/日已消耗数量与单调递增成交序列。
// 构造时校验 tick、dayId、fillSequence 非负，数量字段不可为 null，违反抛 IllegalArgumentException。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;

/** 单个暂存成交上下文的不可变 tick/日预算与成交序列栅栏。 */
public final class FillStagedCommitBudgetStateV1 {
  /** 执行 tick。 */
  private final long tick;

  /** 交易日标识。 */
  private final long dayId;

  /** 该 tick 已消耗的数量。 */
  private final Quantity tickConsumed;

  /** 该日已消耗的数量。 */
  private final Quantity dayConsumed;

  /** 单调递增的成交序列。 */
  private final long fillSequence;

  /**
   * 创建一个已校验的预算栅栏。
   *
   * @param tick 非负执行 tick
   * @param dayId 非负日标识
   * @param tickConsumed 非负 tick 消耗量
   * @param dayConsumed 非负日消耗量
   * @param fillSequence 非负成交序列
   * @throws IllegalArgumentException 如果某个数值字段为负
   */
  public FillStagedCommitBudgetStateV1(
      long tick, long dayId, Quantity tickConsumed, Quantity dayConsumed, long fillSequence) {
    if (tick < 0L || dayId < 0L || fillSequence < 0L) {
      throw new IllegalArgumentException("budget tick, day, and sequence must be non-negative");
    }
    this.tick = tick;
    this.dayId = dayId;
    this.tickConsumed = Objects.requireNonNull(tickConsumed, "tickConsumed");
    this.dayConsumed = Objects.requireNonNull(dayConsumed, "dayConsumed");
    this.fillSequence = fillSequence;
  }

  /**
   * 返回执行 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回日标识。
   *
   * @return 非负日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回 tick 消耗量。
   *
   * @return 非负数量
   */
  public Quantity tickConsumed() {
    return tickConsumed;
  }

  /**
   * 返回日消耗量。
   *
   * @return 非负数量
   */
  public Quantity dayConsumed() {
    return dayConsumed;
  }

  /**
   * 返回成交序列。
   *
   * @return 非负序列
   */
  public long fillSequence() {
    return fillSequence;
  }
}
