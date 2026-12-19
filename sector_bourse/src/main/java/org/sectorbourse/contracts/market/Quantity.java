// 不可变的非负整单位数量值对象，实现 Comparable 按单位排序。
// 通过 ofUnits 工厂校验范围 [0, MAX_UNITS]，负数或超限抛出 IllegalArgumentException。
// 不表示带符号方向，交易方向必须由调用方在此类型之外维护。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 不可变的整单位数量。
 *
 * <p>数量为非负值，从不表示带符号的方向。调用方必须将任何 临时的带符号交易方向保留在此类型之外。
 */
public final class Quantity implements Comparable<Quantity> {
  /** 整单位下的最大规范数量。 */
  public static final long MAX_UNITS = 1000000000000L;

  /** 经过检查的整单位数量。 */
  private final long units;

  /** 创建一个经过校验的数量。 */
  private Quantity(long units) {
    this.units = units;
  }

  /**
   * 从整单位创建数量。
   *
   * @param units 范围在 {@code [0, MAX_UNITS]} 内的整单位
   * @return 不可变的已检查数量
   * @throws IllegalArgumentException 如果 {@code units} 为负数或超过 {@link #MAX_UNITS}
   */
  public static Quantity ofUnits(long units) {
    if (units < 0L || units > MAX_UNITS) {
      throw new IllegalArgumentException("quantity units must be in [0, MAX_UNITS]");
    }
    return new Quantity(units);
  }

  /**
   * 返回经过检查的整单位数量。
   *
   * @return 非负的整单位数量
   */
  public long units() {
    return units;
  }

  /**
   * 比较整单位数量。
   *
   * @param other 要比较的数量
   * @return 按单位排序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(Quantity other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(units, other.units);
  }

  /**
   * 比较整单位数值。
   *
   * @param other 候选对象
   * @return 当两个对象包含相同的单位数时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof Quantity)) {
      return false;
    }
    Quantity that = (Quantity) other;
    return units == that.units;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 整单位数量的哈希值
   */
  @Override
  public int hashCode() {
    return Long.valueOf(units).hashCode();
  }

  /**
   * 返回规范整单位数量，不进行依赖区域设置的格式化。
   *
   * @return 十进制单位数
   */
  @Override
  public String toString() {
    return Long.toString(units);
  }
}
