/*
 * 职责：仅在重建投影时使用包私有可变聚合单元。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.Money;

/** 仅在重建投影时使用包私有可变聚合单元。 */
final class LedgerPostingTotals {
  /** 累计借方金额。 */
  private Money debit = Money.zero();

  /** 累计信用金额。 */
  private Money credit = Money.zero();

  /** 向此聚合单元添加一个帖子。 */
  void add(LedgerPosting posting) {
    debit = debit.plus(posting.debit());
    credit = credit.plus(posting.credit());
  }

  /** 返回累计借方金额。 */
  Money debit() {
    return debit;
  }

  /** 返回累计信用金额。 */
  Money credit() {
    return credit;
  }
}
