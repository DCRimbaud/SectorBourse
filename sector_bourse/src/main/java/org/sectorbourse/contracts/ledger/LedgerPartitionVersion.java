// 单个账户分区的单调递增已提交事务计数，不可变且可比较。
// 空分区版本为 ZERO；仅新提交使版本加一，幂等重放与暂存候选不影响。
// 仅表示单账户版本，绝不代表全局账本序列或暂存代次；
// next() 在 Long.MAX_VALUE 时抛 ArithmeticException，of() 拒绝负数。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;

/**
 * 单个账户分区的单调递增已提交事务计数。
 *
 * <p>空分区的版本为零。每个新提交的事务使版本加 一；精确重放和暂存候选不会。该版本仅限于单个账户，绝不 表示全局账本序列或暂存代次。
 */
public final class LedgerPartitionVersion implements Comparable<LedgerPartitionVersion> {
  /** 空账户分区的版本。 */
  public static final LedgerPartitionVersion ZERO = new LedgerPartitionVersion(0L);

  /** 已校验的非负已提交事务计数。 */
  private final long value;

  /** 创建一个经过校验的分区版本。 */
  private LedgerPartitionVersion(long value) {
    this.value = value;
  }

  /**
   * 根据已提交事务计数创建分区版本。
   *
   * @param value 非负已提交事务计数
   * @return 不可变分区版本
   * @throws IllegalArgumentException 如果 {@code value} 为负数
   */
  public static LedgerPartitionVersion of(long value) {
    if (value < 0L) {
      throw new IllegalArgumentException("ledger partition version must be non-negative");
    }
    return value == 0L ? ZERO : new LedgerPartitionVersion(value);
  }

  /**
   * 返回已提交事务计数。
   *
   * @return 非负事务计数
   */
  public long value() {
    return value;
  }

  /**
   * 返回一次新提交之后紧随此版本的版本。
   *
   * @return 递增后的分区版本
   * @throws ArithmeticException 如果版本无法递增
   */
  public LedgerPartitionVersion next() {
    if (value == Long.MAX_VALUE) {
      throw new ArithmeticException("ledger partition version overflow");
    }
    return of(value + 1L);
  }

  /**
   * 比较已提交事务计数。
   *
   * @param other 要比较的版本
   * @return 按数值顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(LedgerPartitionVersion other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(value, other.value);
  }

  /**
   * 比较已提交事务计数。
   *
   * @param other 候选对象
   * @return 当两个版本包含相同计数时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerPartitionVersion)) {
      return false;
    }
    LedgerPartitionVersion that = (LedgerPartitionVersion) other;
    return value == that.value;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 版本哈希
   */
  @Override
  public int hashCode() {
    return Long.valueOf(value).hashCode();
  }

  /**
   * 返回规范的十进制版本。
   *
   * @return 十进制事务计数
   */
  @Override
  public String toString() {
    return Long.toString(value);
  }
}
