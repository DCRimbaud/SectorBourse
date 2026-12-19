// 钱包浮点转换器：把游戏 binary32 值转换为规范文本、位模式和固定精度金额。
// 非有限值、负值、溢出和小数信用点必须显式分类；换算不得引入二进制浮点噪声。
package org.sectorbourse.contracts.wallet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 转换 Starsector 钱包的 {@code float} 值，且不声称具备二进制精确的十进制精度。
 *
 * <p>该转换器首先获取能往返映射到同一 binary32 的最短十进制文本， 然后对该文本应用账本刻度。它绝不会将 {@code float} 扩宽为 {@code
 * double}，也不会把由此产生的二进制近似值当作精确的货币金额。
 *
 * <p>舍入在第四位小数处使用 {@link RoundingMode#HALF_UP}。对于非负 钱包余额，这是远离零的半进位。负数输入在转换前先被分类， 因为舰队钱包余额不能低于零。
 */
public final class WalletFloatConverter {
  /** 针对第五位及之后小数位的显式舍入策略。 */
  public static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP;

  /** 阻止实例化这个无状态转换器。 */
  private WalletFloatConverter() {}

  /**
   * 将一个观测到的钱包值转换为万分之一的信用。
   *
   * @param value 由 Starsector 的可变钱包值返回的原始值
   * @return 不可变的转换结果；无效输入不携带任何账本金额
   */
  public static WalletFloatConversion convert(float value) {
    String canonicalText = Float.toString(value);
    int rawBits = Float.floatToIntBits(value);
    if (!Float.isFinite(value)) {
      return new WalletFloatConversion(
          WalletFloatConversion.Status.NON_FINITE, canonicalText, rawBits, null);
    }
    if (value < 0.0f) {
      return new WalletFloatConversion(
          WalletFloatConversion.Status.NEGATIVE, canonicalText, rawBits, null);
    }

    BigDecimal scaled = new BigDecimal(canonicalText).movePointRight(Money.DECIMAL_SCALE);
    try {
      long minorUnits = scaled.setScale(0, ROUNDING_MODE).longValueExact();
      return new WalletFloatConversion(
          WalletFloatConversion.Status.OBSERVED, canonicalText, rawBits, minorUnits);
    } catch (ArithmeticException overflow) {
      return new WalletFloatConversion(
          WalletFloatConversion.Status.OUT_OF_RANGE, canonicalText, rawBits, null);
    }
  }
}
