// 账本完整稳定账户代码词汇表，名称已持久化并哈希，禁止重命名或重排现有常量。
// CASH_CONTROL 为派生控制账户，绝不能出现在记账分录中；五个 CASH_* 子账户是唯一计入现金守恒总额的账户。
// 通过 isCashSubaccount 与 isControlAccount 暴露分类标志，供现金守恒校验与记账合法性检查使用。

package org.sectorbourse.contracts.ledger;

/**
 * Sector Bourse 账本完整的稳定账户代码词汇表。
 *
 * <p>名称是持久化并已哈希的契约，因此不得重命名或重排现有常量。 {@link #CASH_CONTROL} 是派生的控制账户，绝不能作为记账分录。 五个现金子账户是唯一计入现金守恒总额的账户。
 */
public enum AccountCode {
  /** 外部车队钱包对手方，仅由显式的充值和提现事件使用。 */
  EXTERNAL_FLEET,

  /** 由特定公司义务控制的公司托管资产。 */
  COMPANY_ESCROW,

  /** 派生的现金控制边界；此账户绝不能出现在记账分录中。 */
  CASH_CONTROL(false, true),

  /** 可立即使用的交易账户现金。 */
  CASH_FREE(true, false),

  /** 为订单或预留日记账分录保留的现金。 */
  CASH_RESERVED_ORDER(true, false),

  /** 限制用于空头头寸的现金抵押品。 */
  CASH_RESTRICTED_SHORT(true, false),

  /** 为待处理结算义务扣留的现金。 */
  CASH_SETTLEMENT_HOLDBACK(true, false),

  /** 为已确认的应付款保留的现金。 */
  CASH_PAYABLE_RESERVE(true, false),

  /** 经认证的保证金贷款负债。 */
  MARGIN_LOAN,

  /** 需要显式还款事件的无担保账户债务。 */
  DEBT,

  /** 多头股票或基金头寸资产。 */
  LONG_POSITION,

  /** 空头头寸负债。 */
  SHORT_POSITION,

  /** 借入证券的负债。 */
  BORROW_LIABILITY,

  /** 账户应收的股息金额。 */
  DIVIDEND_RECEIVABLE,

  /** 账户应付的股息金额。 */
  DIVIDEND_PAYABLE,

  /** 审计相关义务。 */
  AUDIT_PAYABLE,

  /** 强制退款义务。 */
  FORCED_REFUND_PAYABLE,

  /** 外部损失义务。 */
  EXTERNAL_LOSS_PAYABLE,

  /** 应计利息义务。 */
  INTEREST_PAYABLE,

  /** 应计借券费义务。 */
  BORROW_FEE_PAYABLE,

  /** 应计融资费义务。 */
  FINANCING_FEE_PAYABLE,

  /** 终止或到期结算义务。 */
  SETTLEMENT_PAYABLE,

  /** 通用费用义务。 */
  FEE_PAYABLE,

  /** 通用费用支出。 */
  FEE_EXPENSE,

  /** 利息支出。 */
  INTEREST_EXPENSE,

  /** 借券支出。 */
  BORROW_FEE_EXPENSE,

  /** 融资支出。 */
  FINANCING_FEE_EXPENSE,

  /** 股息收入。 */
  DIVIDEND_INCOME,

  /** 由账户承担的股息支出。 */
  DIVIDEND_EXPENSE,

  /** 已实现盈亏。 */
  REALIZED_PNL,

  /** 基金份额资产或负债边界。 */
  FUND_UNITS,

  /** 应收的基金申购金额。 */
  FUND_SUBSCRIPTION_RECEIVABLE,

  /** 应付的基金赎回金额。 */
  FUND_REDEMPTION_PAYABLE,

  /** 显式的定点精度舍入差额。 */
  ROUNDING;

  /** 此账户是否计入五账户现金总额。 */
  private final boolean cashSubaccount;

  /** 此账户是否为不可记账的派生现金控制账户。 */
  private final boolean controlAccount;

  /** 创建非现金、非控制账户代码。 */
  AccountCode() {
    this(false, false);
  }

  /**
   * 创建具有显式现金分类的账户代码。
   *
   * @param cashSubaccount 账户是否参与现金守恒
   * @param controlAccount 账户是否为不可记账的控制边界
   */
  AccountCode(boolean cashSubaccount, boolean controlAccount) {
    this.cashSubaccount = cashSubaccount;
    this.controlAccount = controlAccount;
  }

  /**
   * 测试此账户是否为五个账本现金子账户之一。
   *
   * @return 现金子账户时为 {@code true}
   */
  public boolean isCashSubaccount() {
    return cashSubaccount;
  }

  /**
   * 测试此账户是否为派生的现金控制边界。
   *
   * @return 仅当为 {@link #CASH_CONTROL} 时为 {@code true}
   */
  public boolean isControlAccount() {
    return controlAccount;
  }
}
