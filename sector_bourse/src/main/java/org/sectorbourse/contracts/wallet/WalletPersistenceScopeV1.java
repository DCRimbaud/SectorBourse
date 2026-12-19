/*
 * 职责：声明一次钱包 saga 持久化需要更新的活动代际域范围。
 * 边界：JOURNAL_ONLY 只适用于账户、持仓、订单和账本均未变化的纯状态推进。
 * 失败语义：不确定是否发生账本副作用时必须使用 ACCOUNTS_AND_JOURNAL。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.contracts.wallet;

/** 钱包检查点需要重新捕获的业务域范围。 */
public enum WalletPersistenceScopeV1 {
  /** 只替换 JOURNAL，ACCOUNTS 与其他活动域复用已提交精确文本。 */
  JOURNAL_ONLY,

  /** 重新捕获 ACCOUNTS，并与新 JOURNAL 一起发布。 */
  ACCOUNTS_AND_JOURNAL
}
