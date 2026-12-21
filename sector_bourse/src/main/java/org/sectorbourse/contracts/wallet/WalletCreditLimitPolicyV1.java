// 带版本的钱包信用额度策略只读 DTO。
// 上限选择与余额准入公式由 Rust 负责；本类只保存已解析的策略版本、模式和最大余额。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * Starsector 桥接的带版本钱包信用额度策略数据。
 *
 * <p>策略的默认选择、上下界与余额合法性判定完全由 Rust 返回，本对象只承载严格解析后的不可变字段。
 */
public final class WalletCreditLimitPolicyV1 {
  private final String policyVersion;
  private final boolean extended;
  private final long maximumBalanceMinorUnits;

  /** 使用 Rust 已解析的策略版本、模式与上限构造只读 DTO。 */
  public WalletCreditLimitPolicyV1(
      String policyVersion, boolean extended, long maximumBalanceMinorUnits) {
    this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion");
    this.extended = extended;
    this.maximumBalanceMinorUnits = maximumBalanceMinorUnits;
  }

  /** 返回 Rust 策略版本。 */
  public String policyVersion() {
    return policyVersion;
  }

  /**
   * 返回是否启用扩展 64 位策略。
   *
   * @return 扩展策略时为 {@code true}
   */
  public boolean isExtended() {
    return extended;
  }

  /**
   * 返回 Rust 冻结的最大余额，单位为最小货币单位。
   *
   * @return 最大余额最小单位
   */
  public long maximumBalanceMinorUnits() {
    return maximumBalanceMinorUnits;
  }

  /**
   * 返回 Rust 冻结的最大余额值对象。
   *
   * @return 不可变的最大余额
   */
  public Money maximumBalance() {
    return Money.ofMinorUnits(maximumBalanceMinorUnits);
  }
}
