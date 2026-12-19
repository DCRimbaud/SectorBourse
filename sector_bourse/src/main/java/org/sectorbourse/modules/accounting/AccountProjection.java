/*
 * 职责：已提交账本交易的不可变只读投影。 该预测公开了每个账户的借方和贷方总额，并从中得出现金总额 正好五个子帐户。 从来都不是发布源；消费者 使用 将外部账户状态现金价值与导出的总额进行比较。没有任何方法可以改变源分类帐。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 已提交账本交易的不可变只读投影。
 *
 * <p>该预测公开了每个账户的借方和贷方总额，并从中得出现金总额 正好五个子帐户。 {@link AccountCode#CASH_CONTROL} 从来都不是发布源；消费者 使用 {@link
 * #cashSubaccountConservationDelta(Money)} 将外部账户状态现金价值与导出的总额进行比较。没有任何方法可以改变源分类帐。
 */
public final class AccountProjection {
  /** 稳定帐户枚举顺序中不可修改的余额。 */
  private final Map<AccountCode, AccountBalance> balances;

  /** 创建包含每个帐户代码的投影。 */
  private AccountProjection(Map<AccountCode, AccountBalance> balances) {
    EnumMap<AccountCode, AccountBalance> copied =
        new EnumMap<AccountCode, AccountBalance>(AccountCode.class);
    copied.putAll(balances);
    this.balances = Collections.unmodifiableMap(copied);
  }

  /**
   * 为每个帐户创建一个包含零行的空投影。
   *
   * @return 不可变的空投影
   */
  public static AccountProjection empty() {
    return fromTransactions(Collections.<LedgerTransaction>emptyList());
  }

  static AccountProjection fromTransactions(Collection<LedgerTransaction> transactions) {
    Objects.requireNonNull(transactions, "transactions");
    EnumMap<AccountCode, LedgerPostingTotals> totals =
        new EnumMap<AccountCode, LedgerPostingTotals>(AccountCode.class);
    for (LedgerTransaction transaction : transactions) {
      Objects.requireNonNull(transaction, "transaction");
      for (LedgerPosting posting : transaction.postings()) {
        LedgerPostingTotals accountTotals = totals.get(posting.accountCode());
        if (accountTotals == null) {
          accountTotals = new LedgerPostingTotals();
          totals.put(posting.accountCode(), accountTotals);
        }
        accountTotals.add(posting);
      }
    }

    EnumMap<AccountCode, AccountBalance> result =
        new EnumMap<AccountCode, AccountBalance>(AccountCode.class);
    for (AccountCode accountCode : AccountCode.values()) {
      LedgerPostingTotals accountTotals = totals.get(accountCode);
      result.put(
          accountCode,
          accountTotals == null
              ? AccountBalance.zero(accountCode)
              : AccountBalance.zero(accountCode).plus(accountTotals));
    }
    return new AccountProjection(result);
  }

  /**
   * 返回一个账户的不可变余额。
   *
   * @param accountCode 要查询的账户代码
   * @return 不可修改的账户余额；未知代码返回零余额
   * @throws NullPointerException {@code accountCode} 为 {@code null} 时抛出
   */
  public AccountBalance balanceOf(AccountCode accountCode) {
    Objects.requireNonNull(accountCode, "accountCode");
    return balances.get(accountCode);
  }

  /**
   * 以稳定的枚举顺序返回所有余额。
   *
   * @return 不可修改的账户余额映射
   */
  public Map<AccountCode, AccountBalance> balances() {
    return balances;
  }

  /**
   * 返回五个现金子账户的签名借方减去贷方总额。
   *
   * @return 衍生现金控制余额
   * @throws ArithmeticException 如果聚合超出固定精度范围
   */
  public Money cashSubaccountTotal() {
    Money total = Money.zero();
    for (AccountCode accountCode : AccountCode.values()) {
      if (accountCode.isCashSubaccount()) {
        total = total.plus(balanceOf(accountCode).netDebit());
      }
    }
    return total;
  }

  /**
   * 将五个现金子账户的导出总额与外部控制账户余额进行比较。
   *
   * @param expectedControlBalance 期望的非负现金控制账户余额
   * @return 导出总额减去期望余额；为零表示守恒
   * @throws NullPointerException {@code expectedControlBalance} 为 {@code null} 时抛出
   */
  public Money cashSubaccountConservationDelta(Money expectedControlBalance) {
    Objects.requireNonNull(expectedControlBalance, "expectedControlBalance");
    return cashSubaccountTotal().minus(expectedControlBalance);
  }

  /**
   * 查找第一个具有负借方正常余额的现金子账户。
   *
   * <p>此方法支持提交时验证，并且故意不公开，因为调用者 不得突变或修复投影状态本身。
   *
   * @return 枚举顺序中的第一个无效现金子帐户，或者当所有都非负时为空
   */
  Optional<AccountCode> firstNegativeCashSubaccount() {
    for (AccountCode accountCode : AccountCode.values()) {
      if (accountCode.isCashSubaccount() && balanceOf(accountCode).netDebit().isNegative()) {
        return Optional.of(accountCode);
      }
    }
    return Optional.empty();
  }
}
