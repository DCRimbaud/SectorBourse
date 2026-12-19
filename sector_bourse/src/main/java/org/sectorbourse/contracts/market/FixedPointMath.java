// 确定性的受检整数与宽位定点算术工具。
// 提供 checkedAdd/Subtract/Multiply、mulDiv 的 floor/ceiling/精确/远离零取半语义，分母必须为正。
// 乘积溢出时回退到 BigInteger 宽位路径，宽位中间值不外泄，最终结果受检为 long。
// exactMoney 将 BigDecimal 转为四位小数现金最小单位，非精确值或溢出即抛异常。

package org.sectorbourse.contracts.market;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 确定性的受检整数与宽位定点算术。
 *
 * <p>宽位中间值绝不会逃逸出本类，除非作为受检的 {@code long} 结果。所有 基于分母的操作都要求分母为正，并按方法名称使用数学 floor、ceiling、 精确或远离零取半的语义。
 */
public final class FixedPointMath {
  private static final int MONEY_DECIMAL_SCALE = Money.DECIMAL_SCALE;

  /** 阻止实例化。 */
  private FixedPointMath() {}

  /**
   * 将两个有符号值相加且不发生回绕。
   *
   * @param left 第一个值
   * @param right 第二个值
   * @return 受检的和
   * @throws ArithmeticException 如果和无法放入 {@code long}
   */
  public static long checkedAdd(long left, long right) {
    try {
      return Math.addExact(left, right);
    } catch (ArithmeticException exception) {
      throw withCause("LONG_OVERFLOW", exception);
    }
  }

  /**
   * 将两个有符号值相减且不发生回绕。
   *
   * @param left 被减数
   * @param right 减数
   * @return 受检的差
   * @throws ArithmeticException 如果差无法放入 {@code long}
   */
  public static long checkedSubtract(long left, long right) {
    try {
      return Math.subtractExact(left, right);
    } catch (ArithmeticException exception) {
      throw withCause("LONG_OVERFLOW", exception);
    }
  }

  /**
   * 将两个有符号值相乘且不发生回绕。
   *
   * @param left 第一个值
   * @param right 第二个值
   * @return 受检的积
   * @throws ArithmeticException 如果积无法放入 {@code long}
   */
  public static long checkedMultiply(long left, long right) {
    try {
      return Math.multiplyExact(left, right);
    } catch (ArithmeticException exception) {
      throw withCause("LONG_OVERFLOW", exception);
    }
  }

  /**
   * 在宽位乘积与除法之后计算数学 floor。
   *
   * @param left 左乘数
   * @param right 右乘数
   * @param denominator 正除数
   * @return {@code left * right / denominator} 的 floor
   * @throws ArithmeticException 如果分母非正或结果溢出
   */
  public static long mulDivFloor(long left, long right, long denominator) {
    requirePositiveDenominator(denominator);
    try {
      long product = Math.multiplyExact(left, right);
      long quotient = product / denominator;
      return product < 0L && product % denominator != 0L ? quotient - 1L : quotient;
    } catch (ArithmeticException overflow) {
      return mulDivFloor(multiplyWide(left, right), denominator);
    }
  }

  /**
   * 在宽位乘积之后计算最接近的整数，平局时远离零。
   *
   * @param left 左乘数
   * @param right 右乘数
   * @param denominator 正除数
   * @return 舍入后的 {@code left * right / denominator}
   * @throws ArithmeticException 如果分母非正或结果溢出
   */
  public static long mulDivHalfAway(long left, long right, long denominator) {
    requirePositiveDenominator(denominator);
    try {
      return roundHalfAwayProduct(Math.multiplyExact(left, right), denominator);
    } catch (ArithmeticException overflow) {
      return roundHalfAway(multiplyWide(left, right), denominator);
    }
  }

  /**
   * 将有符号分数舍入到最接近的整数，平局时远离零。
   *
   * @param numerator 有符号分子
   * @param denominator 正除数
   * @return 舍入后的商
   * @throws ArithmeticException 如果分母非正或结果溢出
   */
  public static long roundHalfAway(long numerator, long denominator) {
    requirePositiveDenominator(denominator);
    return roundHalfAwayProduct(numerator, denominator);
  }

  /**
   * 精确地将两个值相乘并检查有符号的 {@code long} 结果。
   *
   * @param left 第一个值
   * @param right 第二个值
   * @return 精确的受检积
   * @throws ArithmeticException 如果积无法放入 {@code long}
   */
  public static long exactProductToLong(long left, long right) {
    return checkedLong(multiplyWide(left, right));
  }

  /**
   * 将十进制金额转换为精确的四位小数现金最小单位。
   *
   * @param value 导入或导出边界处的金额
   * @return 不可变的精确现金金额
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws ArithmeticException 如果该值在四位小数下不精确或溢出 long
   */
  public static Money exactMoney(BigDecimal value) {
    Objects.requireNonNull(value, "value");
    BigInteger scaled;
    try {
      scaled = value.movePointRight(MONEY_DECIMAL_SCALE).toBigIntegerExact();
    } catch (ArithmeticException exception) {
      throw withCause("NON_EXACT_MONEY_VALUE", exception);
    }
    return Money.ofMinorUnits(checkedLong(scaled));
  }

  static long mulDivExact(long left, long right, long denominator) {
    requirePositiveDenominator(denominator);
    BigInteger product = multiplyWide(left, right);
    BigInteger[] quotientAndRemainder = product.divideAndRemainder(BigInteger.valueOf(denominator));
    if (quotientAndRemainder[1].signum() != 0) {
      throw new ArithmeticException("NON_EXACT_CASH_RESULT");
    }
    return checkedLong(quotientAndRemainder[0]);
  }

  /**
   * 在宽位乘积与除法之后计算数学 ceiling。
   *
   * @param left 左乘数
   * @param right 右乘数
   * @param denominator 正除数
   * @return {@code left * right / denominator} 的 ceiling
   * @throws ArithmeticException 如果分母非正或结果溢出
   */
  public static long mulDivCeiling(long left, long right, long denominator) {
    requirePositiveDenominator(denominator);
    BigInteger product = multiplyWide(left, right);
    BigInteger[] quotientAndRemainder = product.divideAndRemainder(BigInteger.valueOf(denominator));
    BigInteger quotient = quotientAndRemainder[0];
    // BigInteger 除法向零截断，因此只有正余数需要向上
    // 修正。负余数已经是数学上的 ceiling。
    if (product.signum() > 0 && quotientAndRemainder[1].signum() != 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    return checkedLong(quotient);
  }

  private static long mulDivFloor(BigInteger product, long denominator) {
    BigInteger[] quotientAndRemainder = product.divideAndRemainder(BigInteger.valueOf(denominator));
    BigInteger quotient = quotientAndRemainder[0];
    if (product.signum() < 0 && quotientAndRemainder[1].signum() != 0) {
      quotient = quotient.subtract(BigInteger.ONE);
    }
    return checkedLong(quotient);
  }

  private static long roundHalfAway(BigInteger numerator, long denominator) {
    BigInteger divisor = BigInteger.valueOf(denominator);
    BigInteger[] quotientAndRemainder = numerator.abs().divideAndRemainder(divisor);
    BigInteger quotient = quotientAndRemainder[0];
    if (quotientAndRemainder[1].shiftLeft(1).compareTo(divisor) >= 0) {
      quotient = quotient.add(BigInteger.ONE);
    }
    if (numerator.signum() < 0) {
      quotient = quotient.negate();
    }
    return checkedLong(quotient);
  }

  private static long roundHalfAwayProduct(long numerator, long denominator) {
    if (numerator == Long.MIN_VALUE) {
      return roundHalfAway(BigInteger.valueOf(numerator), denominator);
    }
    boolean negative = numerator < 0L;
    long magnitude = negative ? -numerator : numerator;
    long quotient = magnitude / denominator;
    long remainder = magnitude % denominator;
    if (remainder >= denominator - remainder) {
      quotient++;
    }
    return negative ? -quotient : quotient;
  }

  private static BigInteger multiplyWide(long left, long right) {
    return BigInteger.valueOf(left).multiply(BigInteger.valueOf(right));
  }

  private static long checkedLong(BigInteger value) {
    try {
      return value.longValueExact();
    } catch (ArithmeticException exception) {
      throw withCause("LONG_OVERFLOW", exception);
    }
  }

  private static ArithmeticException withCause(String message, ArithmeticException cause) {
    ArithmeticException failure = new ArithmeticException(message);
    failure.initCause(cause);
    return failure;
  }

  private static void requirePositiveDenominator(long denominator) {
    if (denominator == 0L) {
      throw new ArithmeticException("DIVISION_BY_ZERO");
    }
    if (denominator < 0L) {
      throw new ArithmeticException("DENOMINATOR_NOT_POSITIVE");
    }
  }
}
