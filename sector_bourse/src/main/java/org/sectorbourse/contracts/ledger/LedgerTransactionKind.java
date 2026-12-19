// 账务交易业务种类枚举，描述交易存在原因，与记账条目数无关。
// 名称被持久化账本与确定性回放视为稳定标识符，新增种类须经契约评审。
// 涵盖期初、出入金、划转、预留、成交结算、费用利息、股息、清算、冲正与迁移等 21 种。

package org.sectorbourse.contracts.ledger;

/**
 * 账务交易的业务种类常量。
 *
 * <p>种类描述交易存在的原因，与其记账条目数无关。新增种类 需要经过明确的契约评审，因为持久化账本和确定性回放会将 这些名称视为稳定标识符。
 */
public enum LedgerTransactionKind {
  /** 初始导入或显式期初余额。 */
  OPENING_BALANCE,

  /** 外部钱包资金进入交易账户。 */
  DEPOSIT,

  /** 交易账户资金转出至外部钱包。 */
  WITHDRAWAL,

  /** 现金子账户之间的中性划转。 */
  CASH_RECLASSIFICATION,

  /** 订单预留或释放可用现金。 */
  ORDER_RESERVATION,

  /** 单笔成交的执行、持仓、费用与现金结算。 */
  TRADE_SETTLEMENT,

  /** 独立的费用计提或支付。 */
  FEE,

  /** 利息计提或支付。 */
  INTEREST_ACCRUAL,

  /** 融券（借券）费用计提或支付。 */
  BORROW_FEE_ACCRUAL,

  /** 融资费用计提或支付。 */
  FINANCING_FEE_ACCRUAL,

  /** 股息权益确认。 */
  DIVIDEND_ACCRUAL,

  /** 股息结算。 */
  DIVIDEND_PAYMENT,

  /** 显式债务偿还。 */
  DEBT_REPAYMENT,

  /** 显式认证贷款偿还。 */
  LOAN_REPAYMENT,

  /** 已确认的非贷款义务的支付。 */
  OBLIGATION_PAYMENT,

  /** 清算或风险削减结算。 */
  LIQUIDATION,

  /** 固定价格终止或到期的现金结算。 */
  TERMINATION_SETTLEMENT,

  /** 对固定精度差异的显式更正。 */
  ROUNDING_ADJUSTMENT,

  /** 对先前已提交交易的冲正。 */
  REVERSAL,

  /** 将遗留数值只读导入为显式期初余额。 */
  LEGACY_MIGRATION,

  /** 对被跳过模拟时钟刻的确定性结算。 */
  GAP_SETTLEMENT
}
