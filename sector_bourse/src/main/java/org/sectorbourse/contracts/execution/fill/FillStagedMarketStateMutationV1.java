// 封装单次暂存提交的市场状态变更对：expected 为发布时必须仍为当前状态的快照，next 为完全预构建的下一状态。
// 不可变值对象，构造时拒绝 null；equals/hashCode 按值比较两个状态引用。

package org.sectorbourse.contracts.execution.fill;

import java.util.Objects;

/** 针对单次暂存提交的不可变 expected/current 与 next 市场状态对。 */
public final class FillStagedMarketStateMutationV1 {
  /** 在发布时必须仍为当前状态的状态。 */
  private final FillStagedCommitMarketStateV1 expected;

  /** 完全预先构造好的下一状态。 */
  private final FillStagedCommitMarketStateV1 next;

  /**
   * 创建一次市场状态变更。
   *
   * @param expected 发布时预期的状态
   * @param next 完全预先构造好的下一状态
   * @throws NullPointerException 如果参数为 {@code null}
   */
  public FillStagedMarketStateMutationV1(
      FillStagedCommitMarketStateV1 expected, FillStagedCommitMarketStateV1 next) {
    this.expected = Objects.requireNonNull(expected, "expected");
    this.next = Objects.requireNonNull(next, "next");
  }

  /**
   * 返回预期状态。
   *
   * @return 预期状态
   */
  public FillStagedCommitMarketStateV1 expected() {
    return expected;
  }

  /**
   * 返回下一状态。
   *
   * @return 下一状态
   */
  public FillStagedCommitMarketStateV1 next() {
    return next;
  }

  /**
   * 按值比较两个状态引用。
   *
   * @param other 候选对象
   * @return 当两个状态相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedMarketStateMutationV1)) {
      return false;
    }
    FillStagedMarketStateMutationV1 that = (FillStagedMarketStateMutationV1) other;
    return expected.equals(that.expected) && next.equals(that.next);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(expected, next);
  }
}
