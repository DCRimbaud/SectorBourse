/*
 * 职责：承载 Rust ABI152 已计算的 binary32 规范文本、位模式、HALF_UP 定点金额与状态。
 * 边界：Java 只保存不可变字段并映射生成枚举，不解析规范文本、不重新舍入或判定状态。
 */

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import java.util.OptionalLong;
import sxb.protocol.SxbOp152ProjectWalletObservationResultV1T;

/** Rust ABI152 转换结果的无计算只读承载。 */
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

  /** Rust 已验证规范文本可精确往返原始 binary32 位。 */
  private final boolean roundTripsExactly;

  /**
   * 创建一个经过校验的转换结果。
   *
   * @param status 转换分类
   * @param canonicalText 规范源文本
   * @param rawBits 原始 binary32 位
   * @param minorUnits 固定精度金额，非观测结果时为 {@code null}
   * @param roundTripsExactly 规范文本往返证明
   */
  WalletFloatConversion(
      Status status,
      String canonicalText,
      int rawBits,
      Long minorUnits,
      boolean roundTripsExactly) {
    this.status = Objects.requireNonNull(status, "status");
    this.canonicalText = Objects.requireNonNull(canonicalText, "canonicalText");
    this.rawBits = rawBits;
    this.minorUnits = minorUnits;
    this.roundTripsExactly = roundTripsExactly;
    if ((status == Status.OBSERVED) != (minorUnits != null)) {
      throw new IllegalArgumentException("Only observed conversions may carry minor units");
    }
  }

  /** 从 ABI152 生成结果无损映射转换 DTO。 */
  static WalletFloatConversion fromWire(SxbOp152ProjectWalletObservationResultV1T source) {
    Objects.requireNonNull(source, "source");
    String statusText = Objects.requireNonNull(source.getConversionStatus(), "conversionStatus");
    Status parsed;
    try {
      parsed = Status.valueOf(statusText);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("unknown wallet conversion status: " + statusText, failure);
    }
    Long minorUnits = source.getHasMinorUnits() ? Long.valueOf(source.getMinorUnits()) : null;
    return new WalletFloatConversion(
        parsed,
        Objects.requireNonNull(source.getCanonicalText(), "canonicalText"),
        source.getRawBits(),
        minorUnits,
        source.getRawFloatRoundTripsExactly());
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
    return roundTripsExactly;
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
