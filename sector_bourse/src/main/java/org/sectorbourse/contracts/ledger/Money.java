// 不可变定精度金额，以积分的万分之一（long 最小单位）表示，精度固定四位小数。
// 缩放、受检算术与规范十进制文本由 Rust ABI156 单源计算，溢出保持 fail-closed。
// equals/hashCode/compareTo 均基于最小单位精确比较，toBigDecimal 只做宿主数值映射。

package org.sectorbourse.contracts.ledger;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 不可变的定精度金额，以一积分的万分之一表示。
 *
 * <p>所有算术运算都在 {@code long} 最小单位上执行。该类型刻意不提供 浮点数构造器，因此值在到达账本之前不会引入二进制舍入噪声。 算术溢出总是以异常形式报告，而不是静默回绕。
 */
public final class Money implements Comparable<Money> {
  /** 一个完整积分所包含的定精度单位数量。 */
  public static final int MONEY_SCALE = 10000;

  /** 一个定精度金额所表示的小数位数。 */
  public static final int DECIMAL_SCALE = 4;

  /** 在不溢出 {@code long} 的情况下可缩放的最大整积分金额。 */
  public static final long MAX_WHOLE_CREDITS = 922_337_203_685_477L;

  /** 以定精度最小单位表示的规范金额。 */
  private final long minorUnits;

  /** 从定精度表示创建金额。 */
  private Money(long minorUnits) {
    this.minorUnits = minorUnits;
  }

  /**
   * 返回零金额。
   *
   * @return 不可变的零金额
   */
  public static Money zero() {
    return new Money(0L);
  }

  /**
   * 从定精度最小单位创建金额。
   *
   * @param minorUnits 处于 {@link #MONEY_SCALE} 的带符号金额
   * @return 不可变金额
   */
  public static Money ofMinorUnits(long minorUnits) {
    return new Money(minorUnits);
  }

  /**
   * 从整数个积分创建金额。
   *
   * @param credits 带符号的整积分金额
   * @return 不可变的定精度金额
   * @throws ArithmeticException 如果缩放后的金额无法放入 {@code long}
   */
  public static Money ofCredits(long credits) {
    return new Money(
        LedgerContractProtocolV1.money("FROM_CREDITS", 0L, 0L, credits, 0L).getMinorUnits());
  }

  /**
   * 返回以定精度最小单位表示的带符号金额。
   *
   * @return 带符号的最小单位金额
   */
  public long minorUnits() {
    return minorUnits;
  }

  /**
   * 将另一金额相加，不进行饱和或回绕。
   *
   * @param other 要相加的金额
   * @return 本金额与 {@code other} 之和
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   * @throws ArithmeticException 如果和无法放入 {@code long}
   */
  public Money plus(Money other) {
    Objects.requireNonNull(other, "other");
    return new Money(
        LedgerContractProtocolV1.money("ADD", minorUnits, other.minorUnits, 0L, 0L)
            .getMinorUnits());
  }

  /**
   * 减去另一金额，不进行饱和或回绕。
   *
   * @param other 要减去的金额
   * @return 本金额与 {@code other} 之差
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   * @throws ArithmeticException 如果差无法放入 {@code long}
   */
  public Money minus(Money other) {
    Objects.requireNonNull(other, "other");
    return new Money(
        LedgerContractProtocolV1.money("SUBTRACT", minorUnits, other.minorUnits, 0L, 0L)
            .getMinorUnits());
  }

  /**
   * 返回加法逆元。
   *
   * @return 符号相反的金额
   * @throws ArithmeticException 如果本金额为 {@link Long#MIN_VALUE}
   */
  public Money negated() {
    return new Money(
        LedgerContractProtocolV1.money("NEGATE", minorUnits, 0L, 0L, 0L).getMinorUnits());
  }

  /**
   * 返回非负的绝对值。
   *
   * @return 绝对金额
   * @throws ArithmeticException 如果本金额为 {@link Long#MIN_VALUE}
   */
  public Money absolute() {
    return isNegative()
        ? new Money(
            LedgerContractProtocolV1.money("ABSOLUTE", minorUnits, 0L, 0L, 0L).getMinorUnits())
        : this;
  }

  /**
   * 将金额乘以有符号整数因子，溢出时不回绕。
   *
   * @param factor 数量或缩放因子
   * @return 精确乘积
   * @throws ArithmeticException 如果乘积无法放入 {@code long}
   */
  public Money multipliedBy(long factor) {
    return new Money(
        LedgerContractProtocolV1.money("MULTIPLY", minorUnits, 0L, 0L, factor).getMinorUnits());
  }

  /**
   * 测试本金额是否小于零。
   *
   * @return 负金额时为 {@code true}
   */
  public boolean isNegative() {
    return minorUnits < 0L;
  }

  /**
   * 测试本金额是否大于零。
   *
   * @return 正金额时为 {@code true}
   */
  public boolean isPositive() {
    return minorUnits > 0L;
  }

  /**
   * 测试本金额是否恰好为零。
   *
   * @return 当不存在最小单位时为 {@code true}
   */
  public boolean isZero() {
    return minorUnits == 0L;
  }

  /**
   * 将金额转换为带四位小数的精确十进制表示。
   *
   * <p>一个定精度最小单位恰好为 {@code 1/10000} 积分。
   *
   * @return 标度为 {@link #DECIMAL_SCALE} 的精确十进制值
   */
  public BigDecimal toBigDecimal() {
    return BigDecimal.valueOf(minorUnits, DECIMAL_SCALE);
  }

  /**
   * 比较数值。
   *
   * @param other 要比较的金额
   * @return 按数值顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(Money other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(minorUnits, other.minorUnits);
  }

  /**
   * 比较精确的定精度值。
   *
   * @param other 候选对象
   * @return 当两个对象包含相同的最小单位值时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof Money)) {
      return false;
    }
    Money that = (Money) other;
    return minorUnits == that.minorUnits;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 定精度值的哈希
   */
  @Override
  public int hashCode() {
    return Long.valueOf(minorUnits).hashCode();
  }

  /**
   * 返回与区域设置无关的精确十进制表示。
   *
   * @return 纯十进制文本
   */
  @Override
  public String toString() {
    return LedgerContractProtocolV1.money("FORMAT", minorUnits, 0L, 0L, 0L).getText();
  }
}
