// 将 Starsector 钱包 float 观测值转换为账本最小单位的不可变结果，同时携带状态分类、规范文本与原始 binary32 位模式。
// 规范文本是 Float.toString 对观测值的确切输出；roundTripsExactly 证明重新解析可重现捕获的位模式，保障持久化后的可复现性。
// 不变量：仅 OBSERVED 状态携带 minorUnits，构造器强制二者一一对应；非观测结果刻意不含金额。
// 失败语义：NaN、无穷、负数与超出 long 表示范围的输入分别归类为 NON_FINITE、NEGATIVE、OUT_OF_RANGE，调用方不得以零替代不可用观测。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.OptionalLong;

/**
 * 将一个 Starsector 钱包 {@code float} 转换为账本单位的不可变结果。
 *
 * <p>规范文本是 {@link Float#toString(float)} 对所观测值返回的确切字符串。
 * 保留原始位模式，以便调用者能证明解析规范文本会重现相同的二进制值。非观测结果刻意没有最小单位； 调用者不得用零替代不可用、负数、非有限或超出范围的输入。
 * 调用者不得用零替代不可用、负数、非有限或超出范围的输入。
 */
public final class WalletFloatConversion {
  /** 对一次钱包值转换的分类。 */
  public enum Status {
    /** 该值是有限的、非负的，并且可在账本精度下表示。 */
    OBSERVED,

    /** 源值为 {@code NaN}、正无穷或负无穷。 */
    NON_FINITE,

    /** 源值低于零，因此不能作为钱包余额。 */
    NEGATIVE,

    /** 舍入后的贷记值无法用有符号 {@code long} 最小单位表示。 */
    OUT_OF_RANGE
  }

  /** 转换分类。 */
  private final Status status;

  /** 由 {@link Float#toString(float)} 产生的与区域设置无关、可往返的表示。 */
  private final String canonicalText;

  /** 由 {@link Float#floatToIntBits(float)} 产生的原始 IEEE 754 binary32 位。 */
  private final int rawBits;

  /** 观测到时的固定精度金额；每个非观测状态均为 {@code null}。 */
  private final Long minorUnits;

  /**
   * 创建一个经过校验的转换结果。
   *
   * @param status 转换分类
   * @param canonicalText 规范源文本
   * @param rawBits 原始 binary32 位
   * @param minorUnits 固定精度金额，非观测结果时为 {@code null}
   */
  WalletFloatConversion(Status status, String canonicalText, int rawBits, Long minorUnits) {
    this.status = Objects.requireNonNull(status, "status");
    this.canonicalText = Objects.requireNonNull(canonicalText, "canonicalText");
    this.rawBits = rawBits;
    this.minorUnits = minorUnits;
    if ((status == Status.OBSERVED) != (minorUnits != null)) {
      throw new IllegalArgumentException("Only observed conversions may carry minor units");
    }
  }

  /**
   * 返回转换分类。
   *
   * @return 转换分类
   */
  public Status status() {
    return status;
  }

  /**
   * 测试此转换是否可用作账本观测。
   *
   * @return 仅当值为有限、非负且可表示时为 {@code true}
   */
  public boolean isObserved() {
    return status == Status.OBSERVED;
  }

  /**
   * 返回从源 {@code float} 捕获的规范十进制文本。
   *
   * @return 与区域设置无关的 binary32 往返文本
   */
  public String canonicalText() {
    return canonicalText;
  }

  /**
   * 返回原始 binary32 位模式。
   *
   * @return 由 {@link Float#floatToIntBits(float)} 产生的位
   */
  public int rawBits() {
    return rawBits;
  }

  /**
   * 测试解析 {@link #canonicalText()} 是否重现 {@link #rawBits()}。
   *
   * @return 当规范文本能精确往返到捕获的位时为 {@code true}
   */
  public boolean roundTripsExactly() {
    try {
      return Float.floatToIntBits(Float.parseFloat(canonicalText)) == rawBits;
    } catch (NumberFormatException exception) {
      return false;
    }
  }

  /**
   * 返回观测转换的固定精度金额。
   *
   * @return 以万分之一贷记为单位的金额，无效输入时为空值
   */
  public OptionalLong minorUnits() {
    return minorUnits == null ? OptionalLong.empty() : OptionalLong.of(minorUnits.longValue());
  }

  /**
   * 返回固定精度金额并拒绝非观测转换。
   *
   * @return 以万分之一贷记为单位的金额
   * @throws IllegalStateException 当此转换不能用作账本金额时
   */
  public long requireMinorUnits() {
    if (minorUnits == null) {
      throw new IllegalStateException("Wallet conversion is not observed: " + status);
    }
    return minorUnits.longValue();
  }

  /**
   * 返回诊断性转换信息。
   *
   * @return 状态、规范文本、原始位以及可选的最小单位
   */
  @Override
  public String toString() {
    return "WalletFloatConversion{status="
        + status
        + ", canonicalText="
        + canonicalText
        + ", rawBits="
        + Integer.toHexString(rawBits)
        + ", minorUnits="
        + minorUnits
        + '}';
  }
}
