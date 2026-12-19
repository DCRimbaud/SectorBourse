// 现金账户证据重校验结果的稳定枚举，作为对外契约的一部分，取值集合不可增删。
// MATCH 表示快照与已提交账本及批次状态完全绑定，MISMATCH 表示账户存在但快照不一致，MISSING_ACCOUNT 表示身份无已提交证据。

package org.sectorbourse.contracts.account;

/** 对已提交现金账户证据进行重新校验后的稳定结果。 */
public enum CashAccountEvidenceStatusV1 {
  /** 所提供的快照已完全绑定到当前已提交的账本和批次状态。 */
  MATCH,

  /** 已提交的账户状态存在，但与所提供的快照不匹配。 */
  MISMATCH,

  /** 所请求的身份不存在已提交的账户证据。 */
  MISSING_ACCOUNT
}
