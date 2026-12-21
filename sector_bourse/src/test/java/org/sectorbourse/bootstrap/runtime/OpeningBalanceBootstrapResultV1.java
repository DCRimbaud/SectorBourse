/*
 * 职责：承载成功 opening claim 产生的已提交 transaction 和 canonical journal。
 * 边界：只接受成功 claim 状态；交易列表与 journal 文本不可变且不得引用活动钱包。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.opening.OpeningBalanceClaimApplyStatusV1;

/** 可供全新 runtime 组装的不可变期初余额证据。 */
public final class OpeningBalanceBootstrapResultV1 {
  private final OpeningBalanceClaimApplyStatusV1 status;
  private final List<LedgerTransaction> transactions;
  private final String journalText;

  /**
   * 创建一份已验证 bootstrap 结果。
   *
   * @param status 成功 opening-claim 状态
   * @param transactions 已提交期初 ledger transaction
   * @param journalText canonical 期初 journal 文本
   * @throws IllegalArgumentException 状态不是成功 claim 结果时抛出
   */
  public OpeningBalanceBootstrapResultV1(
      OpeningBalanceClaimApplyStatusV1 status,
      List<LedgerTransaction> transactions,
      String journalText) {
    this.status = Objects.requireNonNull(status, "status");
    if (status != OpeningBalanceClaimApplyStatusV1.POSTED
        && status != OpeningBalanceClaimApplyStatusV1.POSTED_ZERO
        && status != OpeningBalanceClaimApplyStatusV1.REPLAYED
        && status != OpeningBalanceClaimApplyStatusV1.RECOVERED) {
      throw new IllegalArgumentException("opening bootstrap result requires a successful status");
    }
    Objects.requireNonNull(transactions, "transactions");
    List<LedgerTransaction> copied = new ArrayList<LedgerTransaction>(transactions.size());
    for (LedgerTransaction transaction : transactions) {
      copied.add(Objects.requireNonNull(transaction, "transaction"));
    }
    this.transactions = Collections.unmodifiableList(copied);
    this.journalText = Objects.requireNonNull(journalText, "journalText");
  }

  /**
   * 返回成功 claim 状态。
   *
   * @return posted、posted-zero、replayed 或 recovered
   */
  public OpeningBalanceClaimApplyStatusV1 status() {
    return status;
  }

  /**
   * 返回不可变已提交期初 transaction。
   *
   * @return 期初 transaction
   */
  public List<LedgerTransaction> transactions() {
    return transactions;
  }

  /**
   * 返回 canonical 期初 journal。
   *
   * @return journal 文本
   */
  public String journalText() {
    return journalText;
  }
}
