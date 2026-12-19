// 不可变的正数定点指数级别值对象，原始单位为百万分之一级别（SCALE=1000000）。
// 不变量：raw 必须为正，ofRaw 对非正输入抛出 IllegalArgumentException；相等性仅基于 raw，无浮点参与。

package org.sectorbourse.contracts.index;

import java.util.Objects;

/** 不可变的正数定点指数级别。 */
public final class IndexLevel implements Comparable<IndexLevel> {
  /** 以一个完整指数级别为单位的原始值。 */
  public static final long SCALE = 1000000L;

  private final long raw;

  private IndexLevel(long raw) {
    this.raw = raw;
  }

  /**
   * 从规范化的原始单位创建指数级别。
   *
   * @param raw 正的原始级别
   * @return 不可变的指数级别
   * @throws IllegalArgumentException 如果 {@code raw} 非正
   */
  public static IndexLevel ofRaw(long raw) {
    if (raw <= 0L) {
      throw new IllegalArgumentException("index level raw must be positive");
    }
    return new IndexLevel(raw);
  }

  /**
   * 返回规范化的原始级别单位。
   *
   * @return 正的原始级别
   */
  public long raw() {
    return raw;
  }

  @Override
  public int compareTo(IndexLevel other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(raw, other.raw);
  }

  @Override
  public boolean equals(Object other) {
    return this == other || (other instanceof IndexLevel && raw == ((IndexLevel) other).raw);
  }

  @Override
  public int hashCode() {
    return Long.valueOf(raw).hashCode();
  }

  @Override
  public String toString() {
    return Long.toString(raw);
  }
}
