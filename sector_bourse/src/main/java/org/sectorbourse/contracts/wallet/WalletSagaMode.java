// 定义单个外部钱包 Saga 的三种显式业务模式：存入、取款、存入并按先债务后贷款顺序偿还负债。
// 模式决定 Saga 的资金流向与负债清偿边界，取款只能动用可消费的交易所自由现金。

package org.sectorbourse.contracts.wallet;

/** 针对单个外部钱包 Saga 的显式业务模式。 */
public enum WalletSagaMode {
  /** 存入观测到的资金，并将其保留在 {@code CASH_FREE} 中。 */
  DEPOSIT,

  /** 将可消费的交易所现金转入外部钱包。 */
  WITHDRAW,

  /** 存入观测到的资金，然后按先债务后贷款的顺序显式偿还负债。 */
  REPAY_LIABILITIES
}
