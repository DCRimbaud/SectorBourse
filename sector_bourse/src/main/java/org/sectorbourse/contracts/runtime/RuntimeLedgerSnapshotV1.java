// 账户已提交账本的不可变快照，交易按所属账户分组并保持账户、tick 与交易标识的规范顺序。
// 构造时校验账户标识为可见 ASCII 且长度不超过 64，交易归属账户必须与分组键一致；投影与幂等索引为派生状态不存储。
// stateHash 遍历全部交易及其分录字段（含 Optional 的存在标记）计算 SHA-256，用于账本快照比对。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;

/**
 * 不可变的完整账户已提交账本快照。
 *
 * <p>交易按所属账户分组，并保留规范的账户、tick 和交易 标识顺序。账户投影、交易索引和幂等索引均为派生 状态，不单独存储。
 */
public final class RuntimeLedgerSnapshotV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_LEDGER_SNAPSHOT_V1";

  private final Map<String, List<LedgerTransaction>> transactionsByAccount;
  private final String stateHash;

  /**
   * 创建一个完整的已提交账本快照。
   *
   * @param transactionsByAccount 按所属账户分组的交易
   * @throws NullPointerException 如果映射、账户键或交易为 {@code null}
   * @throws IllegalArgumentException 如果账户归属或顺序无效
   */
  public RuntimeLedgerSnapshotV1(Map<String, List<LedgerTransaction>> transactionsByAccount) {
    Objects.requireNonNull(transactionsByAccount, "transactionsByAccount");
    Map<String, List<LedgerTransaction>> copied = new TreeMap<String, List<LedgerTransaction>>();
    for (Map.Entry<String, List<LedgerTransaction>> entry : transactionsByAccount.entrySet()) {
      String accountId = requireIdentifier(entry.getKey(), "accountId");
      Objects.requireNonNull(entry.getValue(), "transactions");
      List<LedgerTransaction> transactions =
          new ArrayList<LedgerTransaction>(entry.getValue().size());
      for (LedgerTransaction transaction : entry.getValue()) {
        LedgerTransaction required = Objects.requireNonNull(transaction, "transaction");
        if (!accountId.equals(required.accountId())) {
          throw new IllegalArgumentException(
              "ledger transaction account does not match its bucket");
        }
        transactions.add(required);
      }
      copied.put(accountId, Collections.unmodifiableList(transactions));
    }
    this.transactionsByAccount = Collections.unmodifiableMap(copied);
    this.stateHash = computeHash(this.transactionsByAccount);
  }

  /**
   * 返回按规范键顺序按账户分组的交易。
   *
   * @return 不可修改的账户交易列表
   */
  public Map<String, List<LedgerTransaction>> transactionsByAccount() {
    return transactionsByAccount;
  }

  /**
   * 返回所有账户交易的规范摘要。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  /** 比较所有交易内容和规范状态哈希。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeLedgerSnapshotV1)) {
      return false;
    }
    RuntimeLedgerSnapshotV1 that = (RuntimeLedgerSnapshotV1) other;
    return transactionsByAccount.equals(that.transactionsByAccount)
        && stateHash.equals(that.stateHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希。 */
  @Override
  public int hashCode() {
    return Objects.hash(transactionsByAccount, stateHash);
  }

  private static String computeHash(Map<String, List<LedgerTransaction>> transactionsByAccount) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(transactionsByAccount.size()));
    for (Map.Entry<String, List<LedgerTransaction>> entry : transactionsByAccount.entrySet()) {
      fields.add(entry.getKey());
      fields.add(Integer.toString(entry.getValue().size()));
      for (LedgerTransaction transaction : entry.getValue()) {
        appendTransaction(fields, transaction);
      }
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }

  private static void appendTransaction(List<String> fields, LedgerTransaction transaction) {
    fields.add(transaction.transactionId());
    fields.add(transaction.accountId());
    fields.add(transaction.idempotencyKey());
    fields.add(Long.toString(transaction.tick()));
    fields.add(transaction.kind().name());
    fields.add(transaction.status().name());
    appendOptionalString(fields, transaction.sourceEventId());
    appendOptionalString(fields, transaction.sourceBusinessKey());
    appendOptionalString(fields, transaction.terminationBatchIdentityHash());
    appendOptionalInt(fields, transaction.settlementCashflowVersion());
    fields.add(Integer.toString(transaction.postings().size()));
    for (LedgerPosting posting : transaction.postings()) {
      fields.add(posting.accountCode().name());
      fields.add(Long.toString(posting.debit().minorUnits()));
      fields.add(Long.toString(posting.credit().minorUnits()));
      appendOptionalString(fields, posting.instrumentId());
      appendOptionalLong(fields, posting.quantity());
      appendOptionalString(fields, posting.terminationBatchIdentityHash());
      appendOptionalInt(fields, posting.settlementCashflowVersion());
      appendOptionalString(fields, posting.memoKey());
    }
  }

  private static void appendOptionalString(List<String> fields, Optional<String> value) {
    fields.add(value.isPresent() ? "1" : "0");
    if (value.isPresent()) {
      fields.add(value.get());
    }
  }

  private static void appendOptionalLong(List<String> fields, OptionalLong value) {
    fields.add(value.isPresent() ? "1" : "0");
    if (value.isPresent()) {
      fields.add(Long.toString(value.getAsLong()));
    }
  }

  private static void appendOptionalInt(List<String> fields, OptionalInt value) {
    fields.add(value.isPresent() ? "1" : "0");
    if (value.isPresent()) {
      fields.add(Integer.toString(value.getAsInt()));
    }
  }

  private static String requireIdentifier(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty() || value.length() > 64) {
      throw new IllegalArgumentException(label + " length is invalid");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x21 || character > 0x7e) {
        throw new IllegalArgumentException(label + " must be visible ASCII without spaces");
      }
    }
    return value;
  }
}
