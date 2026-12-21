/*
 * 职责：保存不可变账户分区快照，并通过显式 Rust 端口取得规范交易顺序与 SHA-256 摘要。
 * 边界：不实现交易比较器或摘要公式；端口缺失、响应索引非排列或摘要非法时 fail closed。
 * 最近修改：2026-12-20。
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
 * <p>交易顺序和账户分区摘要由显式端口计算；快照只应用端口返回的排列并保持只读。
 */
public final class LedgerSnapshot {
  /** 显式账本规范排序与摘要端口。 */
  @FunctionalInterface
  public interface PortV1 {
    /**
     * 对单个账户的完整交易集合计算规范排序和摘要。
     *
     * @param accountId 拥有账户身份
     * @param transactions 未排序或已排序的完整交易集合
     * @return 排列、严格顺序标志和摘要
     */
    DigestResultV1 digest(String accountId, List<LedgerTransaction> transactions);

    /**
     * 返回未绑定端口；任何摘要调用都显式失败。
     *
     * @return 失败关闭端口
     */
    static PortV1 unbound() {
      return new PortV1() {
        @Override
        public DigestResultV1 digest(String accountId, List<LedgerTransaction> transactions) {
          throw new IllegalStateException("ledger snapshot digest port is unbound");
        }
      };
    }
  }

  /** 端口返回的排序排列、严格顺序标志与摘要。 */
  public static final class DigestResultV1 {
    private final List<Integer> orderedTransactionIndices;
    private final String ledgerHash;
    private final boolean inputStrictlyOrdered;

    /**
     * 创建并校验不可变摘要结果。
     *
     * @param transactionCount 原交易数量
     * @param orderedTransactionIndices 原始索引的完整排列
     * @param ledgerHash 小写 64 字符 SHA-256
     * @param inputStrictlyOrdered 原始输入是否已按规范键严格递增
     */
    public DigestResultV1(
        int transactionCount,
        List<Integer> orderedTransactionIndices,
        String ledgerHash,
        boolean inputStrictlyOrdered) {
      if (transactionCount < 0) {
        throw new IllegalArgumentException("transactionCount must be non-negative");
      }
      Objects.requireNonNull(orderedTransactionIndices, "orderedTransactionIndices");
      if (orderedTransactionIndices.size() != transactionCount) {
        throw new IllegalArgumentException("orderedTransactionIndices size does not match input");
      }
      boolean[] seen = new boolean[transactionCount];
      List<Integer> copied = new ArrayList<Integer>(transactionCount);
      for (Integer index : orderedTransactionIndices) {
        Objects.requireNonNull(index, "orderedTransactionIndex");
        int value = index.intValue();
        if (value < 0 || value >= transactionCount || seen[value]) {
          throw new IllegalArgumentException("orderedTransactionIndices is not a permutation");
        }
        seen[value] = true;
        copied.add(index);
      }
      if (!isLowercaseSha256(ledgerHash)) {
        throw new IllegalArgumentException("ledgerHash must be lower-case SHA-256");
      }
      this.orderedTransactionIndices = Collections.unmodifiableList(copied);
      this.ledgerHash = ledgerHash;
      this.inputStrictlyOrdered = inputStrictlyOrdered;
    }

    /** 返回按规范顺序排列的原始索引。 */
    public List<Integer> orderedTransactionIndices() {
      return orderedTransactionIndices;
    }

    /** 返回小写 SHA-256 账户分区摘要。 */
    public String ledgerHash() {
      return ledgerHash;
    }

    /** 返回原始输入是否已按规范键严格递增。 */
    public boolean inputStrictlyOrdered() {
      return inputStrictlyOrdered;
    }

    boolean preservesInputOrder() {
      for (int index = 0; index < orderedTransactionIndices.size(); index++) {
        if (orderedTransactionIndices.get(index).intValue() != index) {
          return false;
        }
      }
      return true;
    }
  }

  /** 其提交的事务分区生成此快照的帐户。 */
  private final String accountId;

  /** 按端口返回排列排序的不可变事务列表。 */
  private final List<LedgerTransaction> transactions;

  /** 从完整规范交易列表重建的投影。 */
  private final AccountProjection accountProjection;

  /** 完整规范账本有效负载的小写 SHA-256 摘要。 */
  private final String ledgerHash;

  /** 创建完整不可变快照。 */
  LedgerSnapshot(String accountId, List<LedgerTransaction> transactions, PortV1 digestPort) {
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(transactions, "transactions");
    List<LedgerTransaction> copied = new ArrayList<LedgerTransaction>(transactions.size());
    for (LedgerTransaction transaction : transactions) {
      Objects.requireNonNull(transaction, "transaction");
      if (!accountId.equals(transaction.accountId())) {
        throw new IllegalArgumentException(
            "ledger transaction account does not match snapshot account");
      }
      copied.add(transaction);
    }
    DigestResultV1 digest = requireDigest(accountId, copied, digestPort);
    this.transactions = orderedTransactions(copied, digest);
    this.accountProjection = AccountProjection.fromTransactions(this.transactions);
    this.ledgerHash = digest.ledgerHash();
  }

  static DigestResultV1 requireDigest(
      String accountId, List<LedgerTransaction> transactions, PortV1 digestPort) {
    Objects.requireNonNull(transactions, "transactions");
    Objects.requireNonNull(digestPort, "digestPort");
    DigestResultV1 result =
        digestPort.digest(accountId, Collections.unmodifiableList(transactions));
    if (result == null) {
      throw new IllegalStateException("ledger snapshot digest port returned null");
    }
    if (result.orderedTransactionIndices().size() != transactions.size()) {
      throw new IllegalArgumentException("ledger digest result size does not match input");
    }
    return result;
  }

  static List<LedgerTransaction> orderedTransactions(
      List<LedgerTransaction> source, DigestResultV1 digest) {
    if (digest.orderedTransactionIndices().size() != source.size()) {
      throw new IllegalArgumentException("ledger digest result size does not match input");
    }
    List<LedgerTransaction> ordered = new ArrayList<LedgerTransaction>(source.size());
    for (Integer index : digest.orderedTransactionIndices()) {
      ordered.add(source.get(index.intValue()));
    }
    return Collections.unmodifiableList(ordered);
  }

  /**
   * 返回其事务分区生成此快照的帐户。
   *
   * @return 账户身份
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回规范交易列表。
   *
   * @return 按账户、tick 和交易身份排序的不可修改交易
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
   * @return 可选的最新刻度，空账本为空
   */
  public OptionalLong lastTick() {
    return transactions.isEmpty()
        ? OptionalLong.empty()
        : OptionalLong.of(transactions.get(transactions.size() - 1).tick());
  }

  private static boolean isLowercaseSha256(String value) {
    if (value == null || value.length() != 64) {
      return false;
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        return false;
      }
    }
    return true;
  }
}
