/*
 * 职责：编解码一份完整已提交 ledger 快照及其 canonical 哈希证据。
 * 边界：固定版本与字段顺序，拒绝重复、未知、缺失字段和账本摘要篡改。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.persistence.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;

/** 单份完整已提交 ledger 快照的严格 canonical JSON codec。 */
public final class RuntimeLedgerSnapshotCodec {
  private static final int SCHEMA_VERSION = 1;
  private static final int CANONICAL_ENCODING_VERSION = 1;
  private static final long LEDGER_DIGEST_SCHEMA_VERSION = 1L;
  private static final int MAX_CANONICAL_CHARS = 16 * 1024 * 1024;
  private static final int MAX_DIGEST_DIAGNOSTIC_CHARACTERS = 128;
  private static final String LEDGER_DIGEST_DIAGNOSTIC_PREFIX = "SXB-LEDGER-DIGEST-";
  private static final Set<String> ROOT_KEYS =
      CanonicalSnapshotJson.keys(
          "schema_version", "canonical_encoding_version", "accounts", "state_hash");
  private static final Set<String> ACCOUNT_KEYS =
      CanonicalSnapshotJson.keys("account_id", "transactions");
  private static final Set<String> TRANSACTION_KEYS =
      CanonicalSnapshotJson.keys(
          "transaction_id",
          "account_id",
          "idempotency_key",
          "tick",
          "kind",
          "status",
          "source_event_id",
          "source_business_key",
          "termination_batch_identity_hash",
          "settlement_cashflow_version",
          "postings");
  private static final Set<String> POSTING_KEYS =
      CanonicalSnapshotJson.keys(
          "account_code",
          "debit_minor_units",
          "credit_minor_units",
          "instrument_id",
          "quantity_units",
          "termination_batch_identity_hash",
          "settlement_cashflow_version",
          "memo_key");
  private static final Set<String> LEDGER_DIGEST_RESPONSE_KEYS =
      CanonicalSnapshotJson.keys(
          "schemaVersion",
          "status",
          "accountId",
          "ledgerHash",
          "orderedTransactionIndices",
          "inputStrictlyOrdered",
          "diagnosticCode");

  private RuntimeLedgerSnapshotCodec() {}

  /** ABI112 摘要响应的不可变值型结果，隔离持久化 codec 与模块端口类型。 */
  public static final class DigestResultV1 {
    private final List<Integer> orderedTransactionIndices;
    private final String ledgerHash;
    private final boolean inputStrictlyOrdered;

    DigestResultV1(
        int transactionCount,
        List<Integer> orderedTransactionIndices,
        String ledgerHash,
        boolean inputStrictlyOrdered) {
      if (transactionCount < 0
          || orderedTransactionIndices == null
          || orderedTransactionIndices.size() != transactionCount) {
        throw new IllegalArgumentException("ledger digest result shape is invalid");
      }
      boolean[] seen = new boolean[transactionCount];
      List<Integer> copied = new ArrayList<Integer>(transactionCount);
      for (Integer index : orderedTransactionIndices) {
        if (index == null) {
          throw new IllegalArgumentException("orderedTransactionIndex is null");
        }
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
  }

  /**
   * 编码一份完整 ledger 快照。
   *
   * @param snapshot 不可变 ledger 快照
   * @return canonical JSON 文本
   */
  public static String encode(RuntimeLedgerSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    StringBuilder result = new StringBuilder(2048);
    result.append('{');
    CanonicalSnapshotJson.appendInt(result, "schema_version", SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendInt(
        result, "canonical_encoding_version", CANONICAL_ENCODING_VERSION, false);
    CanonicalSnapshotJson.appendKey(result, "accounts", false);
    result.append('[');
    boolean firstAccount = true;
    for (Map.Entry<String, List<LedgerTransaction>> account :
        snapshot.transactionsByAccount().entrySet()) {
      if (!firstAccount) {
        result.append(',');
      }
      appendAccount(result, account.getKey(), account.getValue());
      firstAccount = false;
    }
    result.append(']');
    CanonicalSnapshotJson.appendString(result, "state_hash", snapshot.stateHash(), false);
    result.append('}');
    checkSize(result);
    return result.toString();
  }

  /**
   * 解码并验证一份 canonical ledger 快照。
   *
   * @param source 精确 canonical JSON 文本
   * @return 不可变 ledger 快照
   * @throws IllegalArgumentException 文档非 canonical 或不一致时抛出
   */
  public static RuntimeLedgerSnapshotV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    checkSize(source);
    Map<String, Object> root = StrictJson.parseObject(source);
    RuntimeLedgerSnapshotV1 decoded = decodeObject(root);
    if (!encode(decoded).equals(source)) {
      throw new IllegalArgumentException("ledger snapshot is not canonical");
    }
    return decoded;
  }

  /**
   * 编码一笔独立的 canonical ledger transaction。
   *
   * @param transaction 不可变交易
   * @return 严格 canonical JSON
   */
  public static String encodeTransaction(LedgerTransaction transaction) {
    Objects.requireNonNull(transaction, "transaction");
    StringBuilder result = new StringBuilder(512);
    appendTransaction(result, transaction);
    checkSize(result);
    return result.toString();
  }

  /**
   * 编码 ABI112 严格 camelCase 账本摘要请求。
   *
   * @param accountId 拥有账户身份
   * @param transactions 完整交易列表
   * @return Rust ABI112 可严格解码的请求文本
   */
  public static String encodeLedgerDigestRequest(
      String accountId, List<LedgerTransaction> transactions) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(transactions, "transactions");
    StringBuilder result = new StringBuilder(512);
    result.append('{');
    CanonicalSnapshotJson.appendLong(result, "schemaVersion", LEDGER_DIGEST_SCHEMA_VERSION, true);
    CanonicalSnapshotJson.appendString(result, "accountId", accountId, false);
    CanonicalSnapshotJson.appendKey(result, "transactionsJson", false);
    result.append('[');
    for (int index = 0; index < transactions.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      CanonicalSnapshotJson.appendStringValue(
          result,
          encodeTransaction(Objects.requireNonNull(transactions.get(index), "transaction")));
    }
    return result.append("]}").toString();
  }

  /**
   * 严格解析并校验 ABI112 账本摘要响应。
   *
   * @param source Rust ABI112 响应 JSON
   * @param expectedAccountId 请求账户身份
   * @param transactionCount 请求交易数量
   * @return 已校验的不可变排序与摘要结果
   */
  public static DigestResultV1 decodeLedgerDigestResponse(
      String source, String expectedAccountId, int transactionCount) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(expectedAccountId, "expectedAccountId");
    if (transactionCount < 0) {
      throw new IllegalArgumentException("transactionCount must be non-negative");
    }
    Map<String, Object> root = StrictJson.parseObject(source);
    CanonicalSnapshotJson.requireExactKeys(
        root, LEDGER_DIGEST_RESPONSE_KEYS, "ledger digest response");
    long schemaVersion =
        CanonicalSnapshotJson.requireLong(root.get("schemaVersion"), "schemaVersion");
    if (schemaVersion != LEDGER_DIGEST_SCHEMA_VERSION) {
      throw new IllegalArgumentException("ledger digest schemaVersion is unsupported");
    }
    String status = CanonicalSnapshotJson.requireString(root.get("status"), "status");
    if ("INVALID_INPUT".equals(status)) {
      if (root.get("accountId") != null
          || root.get("ledgerHash") != null
          || root.get("orderedTransactionIndices") != null
          || root.get("inputStrictlyOrdered") != null) {
        throw new IllegalArgumentException("ledger digest failure payload is not closed");
      }
      String diagnosticCode =
          CanonicalSnapshotJson.requireString(root.get("diagnosticCode"), "diagnosticCode");
      if (diagnosticCode.length() <= LEDGER_DIGEST_DIAGNOSTIC_PREFIX.length()
          || diagnosticCode.length() > MAX_DIGEST_DIAGNOSTIC_CHARACTERS
          || !diagnosticCode.startsWith(LEDGER_DIGEST_DIAGNOSTIC_PREFIX)) {
        throw new IllegalArgumentException("ledger digest diagnosticCode is malformed");
      }
      throw new IllegalStateException("native Rust ledger digest rejected: " + diagnosticCode);
    }
    if (!"DIGESTED".equals(status)) {
      throw new IllegalArgumentException("ledger digest response status is unsupported");
    }
    if (root.get("diagnosticCode") != null) {
      throw new IllegalArgumentException("ledger digest success carries diagnosticCode");
    }
    String accountId = CanonicalSnapshotJson.requireString(root.get("accountId"), "accountId");
    if (!expectedAccountId.equals(accountId)) {
      throw new IllegalArgumentException("ledger digest response account drift");
    }
    String ledgerHash = CanonicalSnapshotJson.requireString(root.get("ledgerHash"), "ledgerHash");
    if (!isLowercaseSha256(ledgerHash)) {
      throw new IllegalArgumentException("ledger digest ledgerHash is malformed");
    }
    List<Object> encodedIndices =
        CanonicalSnapshotJson.requireArray(
            root.get("orderedTransactionIndices"), "orderedTransactionIndices");
    if (encodedIndices.size() != transactionCount) {
      throw new IllegalArgumentException("ledger digest ordered indices size mismatch");
    }
    List<Integer> indices = new ArrayList<Integer>(encodedIndices.size());
    boolean[] seen = new boolean[transactionCount];
    for (Object encodedIndex : encodedIndices) {
      long value = CanonicalSnapshotJson.requireLong(encodedIndex, "orderedTransactionIndex");
      if (value < 0 || value >= transactionCount || seen[(int) value]) {
        throw new IllegalArgumentException("ledger digest ordered indices are not a permutation");
      }
      seen[(int) value] = true;
      indices.add(Integer.valueOf((int) value));
    }
    boolean inputStrictlyOrdered =
        CanonicalSnapshotJson.requireBoolean(
            root.get("inputStrictlyOrdered"), "inputStrictlyOrdered");
    return new DigestResultV1(transactionCount, indices, ledgerHash, inputStrictlyOrdered);
  }

  private static boolean isLowercaseSha256(String value) {
    if (value.length() != 64) {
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

  /**
   * 为一笔账本事务建立跨 owner 持久化索引。
   *
   * <p>订单成交证据和 fill journal 只保存账号、事务 id 与 canonical transaction 哈希；恢复时 必须从同代账本取回完整对象。索引在单个存档 part
   * 编码或解码期间复用，避免同一事务重复计算 JSON 与 SHA-256。
   */
  static TransactionIndex indexTransactions(RuntimeLedgerSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    Map<String, LedgerTransaction> transactions = new TreeMap<String, LedgerTransaction>();
    for (Map.Entry<String, List<LedgerTransaction>> account :
        snapshot.transactionsByAccount().entrySet()) {
      for (LedgerTransaction transaction : account.getValue()) {
        String key = transactionKey(account.getKey(), transaction.transactionId());
        LedgerTransaction previous = transactions.put(key, transaction);
        if (previous != null) {
          throw new IllegalArgumentException("duplicate ledger transaction identity");
        }
      }
    }
    return new TransactionIndex(transactions);
  }

  /** 写入引用字段；完整事务只保留在账本 owner。 */
  static void appendTransactionReference(
      StringBuilder result, TransactionIndex index, LedgerTransaction transaction) {
    String hash = index.hash(transaction);
    CanonicalSnapshotJson.appendString(
        result, "transaction_account_id", transaction.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "transaction_id", transaction.transactionId(), false);
    CanonicalSnapshotJson.appendString(result, "transaction_hash", hash, false);
  }

  /** 解析并验证订单或成交记录中的账本事务引用。 */
  static LedgerTransaction resolveTransactionReference(
      TransactionIndex index, String accountId, String transactionId, String expectedHash) {
    return index.resolve(accountId, transactionId, expectedHash);
  }

  private static String hashText(String text) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      char[] digits = "0123456789abcdef".toCharArray();
      char[] result = new char[7 + digest.length * 2];
      "sha256:".getChars(0, 7, result, 0);
      for (int index = 0; index < digest.length; index++) {
        int value = digest[index] & 0xff;
        result[7 + index * 2] = digits[value >>> 4];
        result[7 + index * 2 + 1] = digits[value & 0x0f];
      }
      return new String(result);
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 algorithm is unavailable", failure);
    }
  }

  private static String transactionKey(String accountId, String transactionId) {
    return accountId + "\u0000" + transactionId;
  }

  /** 单次 part 编解码复用的不可变事务引用索引。 */
  static final class TransactionIndex {
    private final Map<String, LedgerTransaction> transactions;
    private final Map<String, String> hashCache = new TreeMap<String, String>();

    private TransactionIndex(Map<String, LedgerTransaction> transactions) {
      this.transactions = Collections.unmodifiableMap(transactions);
    }

    private String hash(LedgerTransaction transaction) {
      String key = transactionKey(transaction.accountId(), transaction.transactionId());
      LedgerTransaction indexed = transactions.get(key);
      if (indexed == null || !indexed.equals(transaction)) {
        throw new IllegalArgumentException("transaction is not present in the same ledger index");
      }
      String hash = hashCache.get(key);
      if (hash == null) {
        hash = hashText(encodeTransaction(transaction));
        hashCache.put(key, hash);
      }
      return hash;
    }

    private LedgerTransaction resolve(String accountId, String transactionId, String expectedHash) {
      LedgerTransaction transaction = transactions.get(transactionKey(accountId, transactionId));
      if (transaction == null || !transaction.accountId().equals(accountId)) {
        throw new IllegalArgumentException("transaction reference is missing from the ledger");
      }
      if (!hash(transaction).equals(expectedHash)) {
        throw new IllegalArgumentException("transaction reference hash mismatch");
      }
      return transaction;
    }
  }

  /** 解码一个已解析子对象，用于 root snapshot 组合。 */
  static RuntimeLedgerSnapshotV1 decodeObject(Map<String, Object> root) {
    CanonicalSnapshotJson.requireExactKeys(root, ROOT_KEYS, "ledger snapshot");
    requireVersion(root, "schema_version", SCHEMA_VERSION);
    requireVersion(root, "canonical_encoding_version", CANONICAL_ENCODING_VERSION);
    List<Object> encodedAccounts =
        CanonicalSnapshotJson.requireArray(root.get("accounts"), "accounts");
    Map<String, List<LedgerTransaction>> accounts = new TreeMap<String, List<LedgerTransaction>>();
    for (Object encodedAccount : encodedAccounts) {
      Map<String, Object> account = CanonicalSnapshotJson.requireObject(encodedAccount, "account");
      CanonicalSnapshotJson.requireExactKeys(account, ACCOUNT_KEYS, "ledger account");
      String accountId =
          CanonicalSnapshotJson.requireString(account.get("account_id"), "account_id");
      List<Object> encodedTransactions =
          CanonicalSnapshotJson.requireArray(account.get("transactions"), "transactions");
      List<LedgerTransaction> transactions =
          new ArrayList<LedgerTransaction>(encodedTransactions.size());
      for (Object encodedTransaction : encodedTransactions) {
        transactions.add(decodeTransaction(encodedTransaction));
      }
      if (accounts.put(accountId, transactions) != null) {
        throw new IllegalArgumentException("duplicate ledger account");
      }
    }
    RuntimeLedgerSnapshotV1 decoded = new RuntimeLedgerSnapshotV1(accounts);
    String storedHash = CanonicalSnapshotJson.requireString(root.get("state_hash"), "state_hash");
    if (!storedHash.equals(decoded.stateHash())) {
      throw new IllegalArgumentException("ledger snapshot hash mismatch");
    }
    return decoded;
  }

  private static void appendAccount(
      StringBuilder result, String accountId, List<LedgerTransaction> transactions) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_id", accountId, true);
    CanonicalSnapshotJson.appendKey(result, "transactions", false);
    result.append('[');
    boolean first = true;
    for (LedgerTransaction transaction : transactions) {
      if (!first) {
        result.append(',');
      }
      appendTransaction(result, transaction);
      first = false;
    }
    result.append("]}");
  }

  static void appendTransaction(StringBuilder result, LedgerTransaction transaction) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "transaction_id", transaction.transactionId(), true);
    CanonicalSnapshotJson.appendString(result, "account_id", transaction.accountId(), false);
    CanonicalSnapshotJson.appendString(
        result, "idempotency_key", transaction.idempotencyKey(), false);
    CanonicalSnapshotJson.appendLong(result, "tick", transaction.tick(), false);
    CanonicalSnapshotJson.appendString(result, "kind", transaction.kind().name(), false);
    CanonicalSnapshotJson.appendString(result, "status", transaction.status().name(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "source_event_id", transaction.sourceEventId().orElse(null), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "source_business_key", transaction.sourceBusinessKey().orElse(null), false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "termination_batch_identity_hash",
        transaction.terminationBatchIdentityHash().orElse(null),
        false);
    CanonicalSnapshotJson.appendNullableInt(
        result,
        "settlement_cashflow_version",
        transaction.settlementCashflowVersion().isPresent()
            ? Integer.valueOf(transaction.settlementCashflowVersion().getAsInt())
            : null,
        false);
    CanonicalSnapshotJson.appendKey(result, "postings", false);
    result.append('[');
    boolean first = true;
    for (LedgerPosting posting : transaction.postings()) {
      if (!first) {
        result.append(',');
      }
      appendPosting(result, posting);
      first = false;
    }
    result.append("]}");
  }

  private static void appendPosting(StringBuilder result, LedgerPosting posting) {
    result.append('{');
    CanonicalSnapshotJson.appendString(result, "account_code", posting.accountCode().name(), true);
    CanonicalSnapshotJson.appendLong(
        result, "debit_minor_units", posting.debit().minorUnits(), false);
    CanonicalSnapshotJson.appendLong(
        result, "credit_minor_units", posting.credit().minorUnits(), false);
    CanonicalSnapshotJson.appendNullableString(
        result, "instrument_id", posting.instrumentId().orElse(null), false);
    CanonicalSnapshotJson.appendNullableLong(
        result,
        "quantity_units",
        posting.quantity().isPresent() ? Long.valueOf(posting.quantity().getAsLong()) : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result,
        "termination_batch_identity_hash",
        posting.terminationBatchIdentityHash().orElse(null),
        false);
    CanonicalSnapshotJson.appendNullableInt(
        result,
        "settlement_cashflow_version",
        posting.settlementCashflowVersion().isPresent()
            ? Integer.valueOf(posting.settlementCashflowVersion().getAsInt())
            : null,
        false);
    CanonicalSnapshotJson.appendNullableString(
        result, "memo_key", posting.memoKey().orElse(null), false);
    result.append('}');
  }

  /**
   * 解码并验证一笔独立 canonical 账本交易。
   *
   * @param source 规范交易 JSON
   * @return 已校验不可变交易
   */
  public static LedgerTransaction decodeTransactionJson(String source) {
    Objects.requireNonNull(source, "source");
    LedgerTransaction transaction = decodeTransaction(StrictJson.parse(source));
    if (!encodeTransaction(transaction).equals(source)) {
      throw new IllegalArgumentException("ledger transaction is not canonical");
    }
    return transaction;
  }

  static LedgerTransaction decodeTransaction(Object value) {
    Map<String, Object> transaction =
        CanonicalSnapshotJson.requireObject(value, "ledger transaction");
    CanonicalSnapshotJson.requireExactKeys(transaction, TRANSACTION_KEYS, "ledger transaction");
    List<Object> encodedPostings =
        CanonicalSnapshotJson.requireArray(transaction.get("postings"), "postings");
    List<LedgerPosting> postings = new ArrayList<LedgerPosting>(encodedPostings.size());
    for (Object encodedPosting : encodedPostings) {
      postings.add(decodePosting(encodedPosting));
    }
    Integer settlementVersion =
        CanonicalSnapshotJson.optionalInt(
            transaction.get("settlement_cashflow_version"), "settlement_cashflow_version");
    return new LedgerTransaction(
        CanonicalSnapshotJson.requireString(transaction.get("transaction_id"), "transaction_id"),
        CanonicalSnapshotJson.requireString(transaction.get("account_id"), "account_id"),
        CanonicalSnapshotJson.requireString(transaction.get("idempotency_key"), "idempotency_key"),
        CanonicalSnapshotJson.requireLong(transaction.get("tick"), "tick"),
        LedgerTransactionKind.valueOf(
            CanonicalSnapshotJson.requireString(transaction.get("kind"), "kind")),
        LedgerStatus.valueOf(
            CanonicalSnapshotJson.requireString(transaction.get("status"), "status")),
        CanonicalSnapshotJson.optionalString(transaction.get("source_event_id"), "source_event_id"),
        CanonicalSnapshotJson.optionalString(
            transaction.get("source_business_key"), "source_business_key"),
        CanonicalSnapshotJson.optionalString(
            transaction.get("termination_batch_identity_hash"), "termination_batch_identity_hash"),
        settlementVersion == null ? 0 : settlementVersion.intValue(),
        postings);
  }

  private static LedgerPosting decodePosting(Object value) {
    Map<String, Object> posting = CanonicalSnapshotJson.requireObject(value, "posting");
    CanonicalSnapshotJson.requireExactKeys(posting, POSTING_KEYS, "ledger posting");
    Integer settlementVersion =
        CanonicalSnapshotJson.optionalInt(
            posting.get("settlement_cashflow_version"), "settlement_cashflow_version");
    Long quantity =
        CanonicalSnapshotJson.optionalLong(posting.get("quantity_units"), "quantity_units");
    return new LedgerPosting(
        AccountCode.valueOf(
            CanonicalSnapshotJson.requireString(posting.get("account_code"), "account_code")),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                posting.get("debit_minor_units"), "debit_minor_units")),
        Money.ofMinorUnits(
            CanonicalSnapshotJson.requireLong(
                posting.get("credit_minor_units"), "credit_minor_units")),
        CanonicalSnapshotJson.optionalString(posting.get("instrument_id"), "instrument_id"),
        quantity == null ? 0L : quantity.longValue(),
        CanonicalSnapshotJson.optionalString(
            posting.get("termination_batch_identity_hash"), "termination_batch_identity_hash"),
        settlementVersion == null ? 0 : settlementVersion.intValue(),
        CanonicalSnapshotJson.optionalString(posting.get("memo_key"), "memo_key"));
  }

  private static void checkSize(StringBuilder source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("ledger snapshot exceeds the character limit");
    }
  }

  private static void checkSize(String source) {
    if (source.length() > MAX_CANONICAL_CHARS) {
      throw new IllegalArgumentException("ledger snapshot exceeds the character limit");
    }
  }

  private static void requireVersion(Map<String, Object> root, String key, int expected) {
    int actual = CanonicalSnapshotJson.requireInt(root.get(key), key);
    if (actual != expected) {
      throw new IllegalArgumentException(key + " mismatch");
    }
  }
}
