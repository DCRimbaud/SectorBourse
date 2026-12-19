// 单个外部钱包的不可变可观察状态，作为恢复证据而非账户账本余额。
// 不变量：账户标识为不超过 64 字符的可见 ASCII，余额只能为零或正数；
// 相等性同时覆盖账户标识与精确定点精度余额，withBalance 用于预期后置状态计算。

package org.sectorbourse.contracts.wallet;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 单个外部钱包的不可变可观察状态。
 *
 * <p>该快照是恢复证据，而非账户账本余额。钱包余额只能为零或正数， 相等性同时包括账户标识和精确的定点精度 余额。
 */
public final class WalletSnapshot {
  /** 稳定的外部钱包账户标识。 */
  private final String accountId;

  /** 非负的钱包余额。 */
  private final Money balance;

  /**
   * 创建一个经过校验的钱包快照。
   *
   * @param accountId 稳定的外部钱包账户标识
   * @param balance 非负的钱包余额
   * @throws NullPointerException 如果某个参数为 {@code null}
   * @throws IllegalArgumentException 如果标识格式错误或余额为负
   */
  public WalletSnapshot(String accountId, Money balance) {
    this.accountId = WalletContractText.requireIdentifier(accountId, "accountId", 64);
    this.balance = Objects.requireNonNull(balance, "balance");
    if (balance.isNegative()) {
      throw new IllegalArgumentException("Wallet balance must be non-negative");
    }
  }

  /**
   * 返回稳定的钱包账户标识。
   *
   * @return 可见 ASCII 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回精确观察到的钱包余额。
   *
   * @return 非负的定点精度余额
   */
  public Money balance() {
    return balance;
  }

  /**
   * 创建一个带有替换余额的快照，用于预期后置状态计算。
   *
   * @param replacementBalance 非负的替换余额
   * @return 同一账户且带有替换余额的快照
   * @throws NullPointerException 如果 {@code replacementBalance} 为 {@code null}
   * @throws IllegalArgumentException 如果替换余额为负
   */
  public WalletSnapshot withBalance(Money replacementBalance) {
    return new WalletSnapshot(accountId, replacementBalance);
  }

  /**
   * 比较账户标识和精确余额。
   *
   * @param other 候选对象
   * @return 当两个快照字段相等时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof WalletSnapshot)) {
      return false;
    }
    WalletSnapshot that = (WalletSnapshot) other;
    return accountId.equals(that.accountId) && balance.equals(that.balance);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(accountId, balance);
  }

  /**
   * 返回用于诊断的快照表示。
   *
   * @return 账户与精确余额的文本
   */
  @Override
  public String toString() {
    return "WalletSnapshot{accountId=" + accountId + ", balance=" + balance + '}';
  }
}
