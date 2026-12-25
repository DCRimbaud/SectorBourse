/*
 * 职责：承载有符号百万分率的不可变原始值 DTO。
 * 边界：Java 只保存与比较 ppm 值；范围与单位区间含义由 Rust 合同边界校验。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 不可变的带符号百万分率（ppm）。
 *
 * <p>一般语义范围为 {@code [-100000000, 100000000]}，单位区间因子语义范围为 {@code [0, 1000000]}；具体范围由 Rust 合同边界校验。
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

  /** 规范 ppm 值。 */
  private final long ppm;

  /** 保存 ppm 值。 */
  private RatePpm(long ppm) {
    this.ppm = ppm;
  }

  /**
   * 承载带符号的一般 ppm 值。
   *
   * @param ppm 带符号 ppm 值
   * @return 不可变的 ppm DTO
   */
  public static RatePpm ofPpm(long ppm) {
    return new RatePpm(ppm);
  }

  /**
   * 承载单位区间 ppm 因子。
   *
   * @param ppm 单位区间 ppm 值
   * @return 不可变的单位区间 ppm DTO
   */
  public static RatePpm ofUnitInterval(long ppm) {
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
   * 返回规范 ppm 值。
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
