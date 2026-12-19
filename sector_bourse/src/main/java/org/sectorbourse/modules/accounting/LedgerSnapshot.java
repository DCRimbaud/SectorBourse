/*
 * 职责：不可变的、确定性排序的账本视图。 交易按订单号排序，然后按交易身份排序。计算账本哈希值 来自拥有帐户、规范编码版本和规范交易字段，而不是 Java 对象哈希或映射迭代顺序。在帐户快照编码版本 2 之前生成的哈希值 使用不同的原像并且故意不兼容。
 * 边界：账本、余额和预占状态必须通过显式端口提交；失败不得留下半更新，集合访问保持不可变。
 */
package org.sectorbourse.modules.accounting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.sectorbourse.contracts.ledger.LedgerTransaction;

/**
 * 不可变的、确定性排序的账本视图。
 *
 * <p>交易按订单号排序，然后按交易身份排序。计算账本哈希值 来自拥有帐户、规范编码版本和规范交易字段，而不是 Java 对象哈希或映射迭代顺序。在帐户快照编码版本 2 之前生成的哈希值
 * 使用不同的原像并且故意不兼容。
 */
public final class LedgerSnapshot {
  /** 其提交的事务分区生成此快照的帐户。 */
  private final String accountId;

  /** 按规范排序的不可变事务列表。 */
  private final List<LedgerTransaction> transactions;

  /** 从完整的交易列表重建投影。 */
  private final AccountProjection accountProjection;

  /** 完整规范账本有效负载的小写 SHA-256 摘要。 */
  private final String ledgerHash;

  /** 创建完整的不可变快照。 */
  LedgerSnapshot(
      String accountId, List<LedgerTransaction> transactions, AccountProjection accountProjection) {
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.transactions =
        Collections.unmodifiableList(
            new ArrayList<LedgerTransaction>(Objects.requireNonNull(transactions, "transactions")));
    this.accountProjection = Objects.requireNonNull(accountProjection, "accountProjection");
    this.ledgerHash = DeterministicLedgerDigest.hash(accountId, this.transactions);
  }

  /**
   * 返回其事务分区生成此快照的帐户。
   *
   * @return 可见-ASCII账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回规范交易列表。
   *
   * @return 按价格和身份排序的不可修改交易
   */
  public List<LedgerTransaction> transactions() {
    return transactions;
  }

  /**
   * 返回关联的只读帐户投影。
   *
   * @return 不可变账户投影
   */
  public AccountProjection accountProjection() {
    return accountProjection;
  }

  /**
   * 返回稳定的 SHA-256 账本哈希值。
   *
   * @return 小写 64 字符摘要
   */
  public String ledgerHash() {
    return ledgerHash;
  }

  /**
   * 返回已提交的事务数。
   *
   * @return 非负交易计数
   */
  public int transactionCount() {
    return transactions.size();
  }

  /**
   * 返回最新提交的刻度。
   *
   * @return 可选的最新报价，空则为空账本
   */
  public OptionalLong lastTick() {
    return transactions.isEmpty()
        ? OptionalLong.empty()
        : OptionalLong.of(transactions.get(transactions.size() - 1).tick());
  }
}
