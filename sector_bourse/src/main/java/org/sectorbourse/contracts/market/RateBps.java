// 不可变的有符号基点利率值对象，一个基点等于 RAW_PER_BPS=10000 个原始单位。
// 通过 ofMinorUnits 校验范围 [MIN_MINOR_UNITS, MAX_MINOR_UNITS]，越界抛出 IllegalArgumentException。
// RATIO_DENOMINATOR=100000000 为按基点原始比率计算时的固定分母。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 由规范原始单位表示的不可变有符号基点利率。
 *
 * <p>一个基点等于 {@link #RAW_PER_BPS} 个原始单位，因此 {@code 0.5} 个基点的利率 恰好是 {@code 5000} 个原始单位。原始值不是基点的整数。
 */
public final class RateBps implements Comparable<RateBps> {
  /** 表示一个基点的规范原始单位。 */
  public static final long RAW_PER_BPS = 10000L;

  /** 应用规范基点原始比率时的固定分母。 */
  public static final long RATIO_DENOMINATOR = 100000000L;

  /** 最小的规范有符号基点原始值。 */
  public static final long MIN_MINOR_UNITS = -100000000L;

  /** 最大的规范有符号基点原始值。 */
  public static final long MAX_MINOR_UNITS = 100000000L;

  /** 已校验的规范基点原始值。 */
  private final long minorUnits;

  /** 创建一个经过校验的基点利率。 */
  private RateBps(long minorUnits) {
    this.minorUnits = minorUnits;
  }

  /**
   * 从规范原始单位创建基点利率。
   *
   * @param minorUnits 范围在 {@code [MIN_MINOR_UNITS, MAX_MINOR_UNITS]} 内的有符号原始单位
   * @return 不可变的已校验基点利率
   * @throws IllegalArgumentException 如果 {@code minorUnits} 超出支持的范围
   */
  public static RateBps ofMinorUnits(long minorUnits) {
    if (minorUnits < MIN_MINOR_UNITS || minorUnits > MAX_MINOR_UNITS) {
      throw new IllegalArgumentException("rate bps minor units are outside the supported range");
    }
    return new RateBps(minorUnits);
  }

  /**
   * 从完整基点数量创建利率。
   *
   * @param bps 完整基点数量
   * @return 对应原始单位的不可变利率
   * @throws ArithmeticException 基点数量与转换常量溢出时
   */
  public static RateBps ofBps(long bps) {
    return ofMinorUnits(Math.multiplyExact(bps, RAW_PER_BPS));
  }

  /**
   * 返回已校验的规范基点原始值。
   *
   * @return 有符号的原始基点值
   */
  public long minorUnits() {
    return minorUnits;
  }

  /**
   * 比较规范基点原始值。
   *
   * @param other 要比较的利率
   * @return 按原始值顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(RateBps other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(minorUnits, other.minorUnits);
  }

  /**
   * 比较规范原始值。
   *
   * @param other 候选对象
   * @return 当两个对象包含相同的原始利率时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RateBps)) {
      return false;
    }
    RateBps that = (RateBps) other;
    return minorUnits == that.minorUnits;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 规范原始利率的哈希值
   */
  @Override
  public int hashCode() {
    return Long.valueOf(minorUnits).hashCode();
  }

  /**
   * 返回规范原始值，不进行依赖区域设置的格式化。
   *
   * @return 十进制原始基点值
   */
  @Override
  public String toString() {
    return Long.toString(minorUnits);
  }
}
