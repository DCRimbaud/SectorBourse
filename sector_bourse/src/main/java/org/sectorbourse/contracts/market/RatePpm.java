// 不可变的有符号百万分率（ppm）值对象，一般范围 [-100000000, 100000000]。
// ofPpm 创建一般比率，ofUnitInterval 创建单位区间因子并额外限制在 [0, 1000000]；
// fromAuthoritativePpm 只用于 Rust 已校验 typed wire 的原样值映射，不重复范围校验。
// RATIO_DENOMINATOR=1000000 为单位区间比值的固定分母，越界抛出 IllegalArgumentException。
// 最近修改：2026-12-21。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 不可变的带符号百万分率（ppm）。
 *
 * <p>一般范围为 {@code [-100000000, 100000000]}。用作单位区间因子的比率 还必须通过 {@link #ofUnitInterval(long)} 创建，且限制在
 * {@code [0, 1000000]} 内。
 */
public final class RatePpm implements Comparable<RatePpm> {
  /** 单位区间百万分率比值的固定分母。 */
  public static final long RATIO_DENOMINATOR = 1000000L;

  /** 最小的带符号一般 ppm 值。 */
  public static final long MIN_PPM = -100000000L;

  /** 最大的带符号一般 ppm 值。 */
  public static final long MAX_PPM = 100000000L;

  /** 单位区间因子允许的最大 ppm 值。 */
  public static final long UNIT_INTERVAL_MAX_PPM = 1000000L;

  /** 已校验的规范 ppm 值。 */
  private final long ppm;

  /** 创建一个经过校验的 ppm 比率。 */
  private RatePpm(long ppm) {
    this.ppm = ppm;
  }

  /**
   * 创建一个带符号的一般 ppm 比率。
   *
   * @param ppm 范围在 {@code [MIN_PPM, MAX_PPM]} 内的带符号 ppm
   * @return 不可变的已校验 ppm 比率
   * @throws IllegalArgumentException 如果 {@code ppm} 超出带符号一般范围
   */
  public static RatePpm ofPpm(long ppm) {
    if (ppm < MIN_PPM || ppm > MAX_PPM) {
      throw new IllegalArgumentException("rate ppm is outside the supported range");
    }
    return new RatePpm(ppm);
  }

  /**
   * 创建一个单位区间 ppm 因子。
   *
   * @param ppm 范围在 {@code [0, 1000000]} 内的单位区间 ppm
   * @return 不可变的已校验单位区间比率
   * @throws IllegalArgumentException 如果 {@code ppm} 为负数或大于一百万
   */
  public static RatePpm ofUnitInterval(long ppm) {
    if (ppm < 0L || ppm > UNIT_INTERVAL_MAX_PPM) {
      throw new IllegalArgumentException("unit-interval rate ppm must be in [0, 1000000]");
    }
    return new RatePpm(ppm);
  }

  /**
   * 按 Rust 权威 wire 已校验的 ppm 值原样重建不可变值。
   *
   * <p>本工厂不重复范围校验，调用方只可用于已经由 Rust 校验过的协议字段映射。
   *
   * @param ppm Rust 已校验的 ppm
   * @return 携带该 ppm 的不可变值
   */
  public static RatePpm fromAuthoritativePpm(long ppm) {
    return new RatePpm(ppm);
  }

  /**
   * 返回已校验的规范 ppm 值。
   *
   * @return 带符号 ppm 值
   */
  public long ppm() {
    return ppm;
  }

  /**
   * 比较规范 ppm 值。
   *
   * @param other 要比较的比率
   * @return 按 ppm 顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(RatePpm other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(ppm, other.ppm);
  }

  /**
   * 比较规范 ppm 值。
   *
   * @param other 候选对象
   * @return 当两个对象包含相同的 ppm 值时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RatePpm)) {
      return false;
    }
    RatePpm that = (RatePpm) other;
    return ppm == that.ppm;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 规范 ppm 值的哈希
   */
  @Override
  public int hashCode() {
    return Long.valueOf(ppm).hashCode();
  }

  /**
   * 返回规范 ppm 值，不进行依赖区域设置的格式化。
   *
   * @return 十进制 ppm 值
   */
  @Override
  public String toString() {
    return Long.toString(ppm);
  }
}
