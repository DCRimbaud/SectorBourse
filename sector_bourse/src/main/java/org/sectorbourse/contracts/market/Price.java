/*
 * 职责：承载固定精度价格的不可变原始值 DTO。
 * 边界：Java 只保存与比较原始值；价格范围与业务合法性由 Rust 合同边界校验。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;

/**
 * 不可变的固定精度价格。
 *
 * <p>规范表示使用标度为 {@link #SCALE} 的原始单位。每个有效价格都严格为正且不大于 {@link #MAX_RAW}，具体合法性由 Rust
 * 合同边界校验；有意不支持小数或浮点状态。
 */
public final class Price implements Comparable<Price> {
  /** 一个完整价格单位中的原始单位数量。 */
  public static final long SCALE = 10000L;

  /** 最大的规范原始价格。 */
  public static final long MAX_RAW = 1000000000000L;

  /** 规范原始价格。 */
  private final long raw;

  /** 保存规范原始价格值。 */
  private Price(long raw) {
    this.raw = raw;
  }

  /**
   * 承载规范原始单位价格。
   *
   * @param raw 原始价格值
   * @return 不可变的原始价格 DTO
   */
  public static Price ofRaw(long raw) {
    return new Price(raw);
  }

  /**
   * 返回规范原始价格。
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
