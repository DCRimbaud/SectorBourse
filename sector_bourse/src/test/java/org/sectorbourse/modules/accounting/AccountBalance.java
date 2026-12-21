/*
 * 职责：表示一个账户代码的不可变借方、贷方和签名净余额。
 * 边界：借贷总额必须非负；该类型只用于余额投影，不拥有账本提交或可变成分。
 */

package org.sectorbourse.modules.accounting;

import java.util.Objects;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 一个账户代码的借方和贷方总额不可变。
 *
 * <p>两个总数均为非负数。 {@link #netDebit()} 对于资产普通帐户很有用，例如 现金和多头头寸；责任——普通调用者可以否定它或直接检查双方。
 */
public final class AccountBalance {
  /** 此余额代表的帐户。 */
  private final AccountCode accountCode;

  /** 借方总额。 */
  private final Money debit;

  /** 信贷总额。 */
  private final Money credit;

  /**
   * 创建经过验证的帐户余额。
   *
   * @param accountCode 账户代表的总计
   * @param debit 非负总借方金额
   * @param credit 非负总信用金额
   * @throws NullPointerException 如果参数是 {@code null}
   * @throws IllegalArgumentException 如果任一总数为负数
   */
  public AccountBalance(AccountCode accountCode, Money debit, Money credit) {
    this.accountCode = Objects.requireNonNull(accountCode, "accountCode");
    this.debit = Objects.requireNonNull(debit, "debit");
    this.credit = Objects.requireNonNull(credit, "credit");
    if (debit.isNegative() || credit.isNegative()) {
      throw new IllegalArgumentException("Account balance totals must be non-negative");
    }
  }

  /**
   * 为帐户创建零余额。
   *
   * @param accountCode 账户余额代表
   * @return 账户余额为零
   * @throws NullPointerException 如果 {@code accountCode} 是 {@code null}
   */
  public static AccountBalance zero(AccountCode accountCode) {
    return new AccountBalance(accountCode, Money.zero(), Money.zero());
  }

  /**
   * 返回所代表的帐户。
   *
   * @return 不可变的帐户代码
   */
  public AccountCode accountCode() {
    return accountCode;
  }

  /**
   * 返回借方总额。
   *
   * @return 非负借方总额
   */
  public Money debit() {
    return debit;
  }

  /**
   * 返回总信用金额。
   *
   * @return 非负信用总额
   */
  public Money credit() {
    return credit;
  }

  /**
   * 返回借方减去贷方余额。
   *
   * @return 签名资产-正常余额
   */
  public Money netDebit() {
    return debit.minus(credit);
  }

  /**
   * 测试两个总数是否为零。
   *
   * @return {@code true} 当帐户没有过帐时
   */
  public boolean isEmpty() {
    return debit.isZero() && credit.isZero();
  }

  AccountBalance plus(LedgerPostingTotals totals) {
    return new AccountBalance(
        accountCode, debit.plus(totals.debit()), credit.plus(totals.credit()));
  }

  /**
   * 比较所有余额字段。
   *
   * @param other 候选对象 当每个字段都相等时 @return {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof AccountBalance)) {
      return false;
    }
    AccountBalance that = (AccountBalance) other;
    return accountCode == that.accountCode
        && debit.equals(that.debit)
        && credit.equals(that.credit);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(accountCode, debit, credit);
  }
}
