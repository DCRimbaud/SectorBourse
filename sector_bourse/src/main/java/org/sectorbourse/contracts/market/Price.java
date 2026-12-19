// 不可变固定精度价格，规范表示为标度 10000 的原始单位，仅支持整数原始值。
// 边界：raw 必须严格为正且不超过 MAX_RAW（1e12），ofRaw 越界抛出 IllegalArgumentException。
// 实现 Comparable 按原始值排序，equals/hashCode/toString 均基于原始值，无区域设置相关格式化。

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 不可变的固定精度价格。
 *
 * <p>规范表示使用标度为 {@link #SCALE} 的原始单位。每个有效价格都 严格为正且不大于 {@link #MAX_RAW}；有意不支持小数或浮点状态。 （无内容，见上）
 */
public final class Price implements Comparable<Price> {
  /** 一个完整价格单位中的原始单位数量。 */
  public static final long SCALE = 10000L;

  /** 最大的规范原始价格。 */
  public static final long MAX_RAW = 1000000000000L;

  /** 已校验的规范原始价格。 */
  private final long raw;

  /** 创建一个经过校验的原始价格。 */
  private Price(long raw) {
    this.raw = raw;
  }

  /**
   * 从规范原始单位创建价格。
   *
   * @param raw 范围在 {@code (0, MAX_RAW]} 内的原始价格
   * @return 不可变的已校验价格
   * @throws IllegalArgumentException 如果 {@code raw} 非正或超过 {@link #MAX_RAW}
   */
  public static Price ofRaw(long raw) {
    if (raw <= 0L || raw > MAX_RAW) {
      throw new IllegalArgumentException("price raw must be in (0, MAX_RAW]");
    }
    return new Price(raw);
  }

  /**
   * 返回已校验的规范原始价格。
   *
   * @return 严格为正的原始价格
   */
  public long raw() {
    return raw;
  }

  /**
   * 比较原始价格值。
   *
   * @param other 要比较的价格
   * @return 按原始排序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(Price other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(raw, other.raw);
  }

  /**
   * 比较规范原始值。
   *
   * @param other 候选对象
   * @return 当两个对象包含相同的原始价格时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof Price)) {
      return false;
    }
    Price that = (Price) other;
    return raw == that.raw;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 规范原始价格的哈希值
   */
  @Override
  public int hashCode() {
    return Long.valueOf(raw).hashCode();
  }

  /**
   * 返回规范原始价格，不进行依赖区域设置的格式化。
   *
   * @return 十进制原始价格
   */
  @Override
  public String toString() {
    return Long.toString(raw);
  }
}
