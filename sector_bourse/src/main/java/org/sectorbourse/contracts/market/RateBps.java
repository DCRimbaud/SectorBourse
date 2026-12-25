/*
 * 职责：承载有符号基点利率原始值 DTO，并把完整 bps 换算委托给 Rust ABI154。
 * 边界：Java 只保存与比较原始值；范围、缩放和舍入均由 Rust 单源负责。
 */

package org.sectorbourse.contracts.market;

import java.util.Objects;
import sxb.protocol.SxbOp154ProjectMarketOrderRiskResultV1T;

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

  /** 规范基点原始值。 */
  private final long minorUnits;

  /** 保存基点原始值。 */
  private RateBps(long minorUnits) {
    this.minorUnits = minorUnits;
  }

  /**
   * 承载规范原始单位基点利率。
   *
   * @param minorUnits 有符号原始单位
   * @return 不可变的基点利率 DTO
   */
  public static RateBps ofMinorUnits(long minorUnits) {
    return new RateBps(minorUnits);
  }

  /**
   * 将完整基点数量交给 Rust ABI154 换算为规范原始单位。
   *
   * @param bps 完整基点数量
   * @return 对应原始单位的不可变利率
   * @throws IllegalArgumentException 如果 Rust 合同边界拒绝参数
   */
  public static RateBps ofBps(long bps) {
    SxbOp154ProjectMarketOrderRiskResultV1T result =
        MarketOrderRiskTransportV1.project(
            MarketOrderRiskTransportV1.request("PROJECT_RATE_BPS_FROM_BPS", bps));
    if (!result.getHasRateBpsMinorUnits()) {
      throw new IllegalStateException("rate bps projection is incomplete");
    }
    return ofMinorUnits(result.getRateBpsMinorUnits());
  }

  /**
   * 返回规范基点原始值。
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
