// 带版本的钱包信用额度策略，提供扩展（64 位定点账本上限）与原始（有符号 32 位上限 2147483647）两种不可变实例。
// fromExtendedBoolean 将配置开关解析为策略，格式错误或缺失的输入默认采用调用方传入的扩展取向。
// allows 仅接受非负、最小单位对齐且不超过策略上限的余额；null 输入立即抛出 NullPointerException，不产生部分判定结果。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * Starsector 桥接的带版本钱包信用额度策略。
 *
 * <p>默认策略将软件限制扩展到超出原始有符号 32 位信用上限， 同时仍受限于精确的 {@code long} 定点账本表示。 兼容性策略恢复原始的 {@code 2,147,483,647}
 * 整数信用上限。
 */
public final class WalletCreditLimitPolicyV1 {
  /** 原始有符号 32 位整数信用上限。 */
  public static final long ORIGINAL_MAX_WHOLE_CREDITS = Integer.MAX_VALUE;

  /** 定点账本容器可表示的最大整数信用余额。 */
  public static final long EXTENDED_MAX_WHOLE_CREDITS = Money.MAX_WHOLE_CREDITS;

  private static final Money ORIGINAL_MAXIMUM = Money.ofCredits(ORIGINAL_MAX_WHOLE_CREDITS);
  private static final Money EXTENDED_MAXIMUM = Money.ofCredits(EXTENDED_MAX_WHOLE_CREDITS);

  private final boolean extended;
  private final Money maximumBalance;

  private WalletCreditLimitPolicyV1(boolean extended, Money maximumBalance) {
    this.extended = extended;
    this.maximumBalance = Objects.requireNonNull(maximumBalance, "maximumBalance");
  }

  /**
   * 返回默认的扩展策略。
   *
   * @return 64 位定点钱包策略
   */
  public static WalletCreditLimitPolicyV1 extended() {
    return new WalletCreditLimitPolicyV1(true, EXTENDED_MAXIMUM);
  }

  /**
   * 返回原始的 Starsector 兼容策略。
   *
   * @return 有符号 32 位整数信用策略
   */
  public static WalletCreditLimitPolicyV1 original() {
    return new WalletCreditLimitPolicyV1(false, ORIGINAL_MAXIMUM);
  }

  /**
   * 解析一个配置开关，将格式错误或缺失的输入默认为由调用方扩展。
   *
   * @param extendTo64Bit 扩展策略是否已启用
   * @return 选定的不可变策略
   */
  public static WalletCreditLimitPolicyV1 fromExtendedBoolean(boolean extendTo64Bit) {
    return extendTo64Bit ? extended() : original();
  }

  /**
   * 返回此策略是否扩展到超出原始有符号 32 位上限。
   *
   * @return 扩展策略时为 {@code true}
   */
  public boolean isExtended() {
    return extended;
  }

  /**
   * 返回可表示的正余额的包含最大值。
   *
   * @return 不可变的最大余额
   */
  public Money maximumBalance() {
    return maximumBalance;
  }

  /**
   * 测试非负钱包余额是否被允许。
   *
   * @param balance 候选余额
   * @return 余额是否在此策略范围内
   */
  public boolean allows(Money balance) {
    Objects.requireNonNull(balance, "balance");
    return !balance.isNegative()
        && balance.minorUnits() % Money.MONEY_SCALE == 0L
        && balance.compareTo(maximumBalance) <= 0;
  }
}
