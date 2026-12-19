// 不可变的正数定点索引除数，原始单位固定为 SCALE 即百万分之一。
// 不变量：raw 严格为正；仅能通过 ofRaw 工厂构造，非正输入抛出 IllegalArgumentException。

package org.sectorbourse.contracts.index;

import java.util.Objects;

/** 不可变的正数定点索引除数。 */
public final class Divisor implements Comparable<Divisor> {
  /** 用于除数运算的原始单位。 */
  public static final long SCALE = 1000000L;

  private final long raw;

  private Divisor(long raw) {
    this.raw = raw;
  }

  /**
   * 从规范化的原始单位创建除数。
   *
   * @param raw 正的原始除数
   * @return 不可变除数
   * @throws IllegalArgumentException 如果 {@code raw} 非正
   */
  public static Divisor ofRaw(long raw) {
    if (raw <= 0L) {
      throw new IllegalArgumentException("index divisor raw must be positive");
    }
    return new Divisor(raw);
  }

  /**
   * 返回规范化的原始除数单位。
   *
   * @return 正的原始除数
   */
  public long raw() {
    return raw;
  }

  @Override
  public int compareTo(Divisor other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(raw, other.raw);
  }

  @Override
  public boolean equals(Object other) {
    return this == other || (other instanceof Divisor && raw == ((Divisor) other).raw);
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
