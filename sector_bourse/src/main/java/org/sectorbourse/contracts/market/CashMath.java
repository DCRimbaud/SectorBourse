// 价格乘数量与基点比率应用现金的显式换算工具。
// priceTimesQuantity 提供精确无舍入的名义金额；applyRateBps 支持精确、floor、ceiling、远离零取半四种舍入策略。
// 溢出或无法精确整除时抛出 ArithmeticException，不发生静默回绕。

package org.sectorbourse.contracts.market;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 在价格、数量与基点标量类型之间进行显式的现金换算。
 *
 * <p>公共 ABI 有意限定为精确的价格乘以数量换算，以及一个 带会计合约中固定现金舍入策略的基点应用方法。
 */
public final class CashMath {
  /** 禁止实例化。 */
  private CashMath() {}

  /** 将基点比率应用于现金时的舍入策略。 */
  public enum RoundingMode {
    /** 拒绝任何非零的除法余数。 */
    EXACT,

    /** 向负无穷方向舍入。 */
    FLOOR,

    /** 向正无穷方向舍入。 */
    CEILING,

    /** 舍入到最接近的整数，平局时远离零。 */
    HALF_AWAY_FROM_ZERO
  }

  /**
   * 将规范价格与整单位数量换算为精确的现金最小单位。
   *
   * @param price 已校验的价格
   * @param quantity 已校验的数量
   * @return 精确的现金名义金额
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws ArithmeticException 如果乘积无法放入现金 {@code long}
   */
  public static Money priceTimesQuantity(Price price, Quantity quantity) {
    Objects.requireNonNull(price, "price");
    Objects.requireNonNull(quantity, "quantity");
    return Money.ofMinorUnits(FixedPointMath.exactProductToLong(price.raw(), quantity.units()));
  }

  /**
   * 按请求的舍入策略将带符号的基点比率应用于现金。
   *
   * @param money 带符号的现金金额
   * @param rate 基点比率
   * @param roundingMode 显式的现金舍入策略
   * @return 舍入后的现金结果
   * @throws AssertionError 如果舍入模式超出封闭枚举合约的范围
   * @throws NullPointerException 如果参数为 {@code null}
   * @throws ArithmeticException 如果要求精确换算但无法做到，或结果 溢出带符号的现金 {@code long}
   */
  public static Money applyRateBps(Money money, RateBps rate, CashMath.RoundingMode roundingMode) {
    Objects.requireNonNull(money, "money");
    Objects.requireNonNull(rate, "rate");
    Objects.requireNonNull(roundingMode, "roundingMode");

    final long result;
    switch (roundingMode) {
      case EXACT:
        result =
            FixedPointMath.mulDivExact(
                money.minorUnits(), rate.minorUnits(), RateBps.RATIO_DENOMINATOR);
        break;
      case FLOOR:
        result =
            FixedPointMath.mulDivFloor(
                money.minorUnits(), rate.minorUnits(), RateBps.RATIO_DENOMINATOR);
        break;
      case CEILING:
        result =
            FixedPointMath.mulDivCeiling(
                money.minorUnits(), rate.minorUnits(), RateBps.RATIO_DENOMINATOR);
        break;
      case HALF_AWAY_FROM_ZERO:
        result =
            FixedPointMath.mulDivHalfAway(
                money.minorUnits(), rate.minorUnits(), RateBps.RATIO_DENOMINATOR);
        break;
      default:
        throw new AssertionError("unreachable rounding mode");
    }
    return Money.ofMinorUnits(result);
  }
}
