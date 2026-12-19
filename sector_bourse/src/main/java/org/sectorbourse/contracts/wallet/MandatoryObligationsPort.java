// 强制义务端口：向钱包 Saga 提供负债和必须偿还金额。
// 返回值必须来自已提交账本状态；读取失败不得视为零负债。
package org.sectorbourse.contracts.wallet;

import org.sectorbourse.contracts.ledger.Money;

/**
 * 未拨付强制债务的只读来源，用于自愿还款优先级检查。
 *
 * <p>返回的金额必须已经表示未被已承诺现金覆盖的部分。 实现方不得包含自愿债务或贷款本金。
 */
public interface MandatoryObligationsPort {
  /**
   * 返回在自愿还款之前必须保持被覆盖的非负强制金额。
   *
   * @param accountId 用于评估债务的账户上下文
   * @return 非负的未覆盖强制金额
   * @throws WalletSagaPortException 如果无法可靠地评估债务
   */
  Money unfundedMandatoryObligation(String accountId) throws WalletSagaPortException;
}
