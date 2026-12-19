/*
 * 职责：持有按 journal 幂等键排序的已归档 fill 封条，提供精确索引、状态摘要查询与合并。
 * 边界：只保存紧凑封条，不保存旧完整市场状态或记录；不启用裁剪，也不代替近期完整快照。
 * 失败语义：空元素、重复 journal/fill/交易身份、冲突合并或非规范摘要直接拒绝。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitArchiveMatchV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;

/** 已提交 fill 旧前缀的不可变封条归档。 */
public final class RuntimeFillHistoryArchiveV1 {
  /** 归档合同版本。 */
  public static final int SCHEMA_VERSION = 1;

  private static final String HASH_DOMAIN = "SECTOR_BOURSE_RUNTIME_FILL_HISTORY_ARCHIVE_V1";
  private static final Comparator<RuntimeFillRecordSealV1> SEAL_ORDER =
      Comparator.comparing(RuntimeFillRecordSealV1::journalIdempotencyKey);

  private final List<RuntimeFillRecordSealV1> seals;
  private final Map<String, RuntimeFillRecordSealV1> byJournalKey;
  private final Map<String, RuntimeFillRecordSealV1> byFillId;
  private final Map<String, RuntimeFillRecordSealV1> byLedgerTransactionId;
  private final Set<String> marketStateDigests;
  private final String stateHash;

  private RuntimeFillHistoryArchiveV1(List<RuntimeFillRecordSealV1> source) {
    List<RuntimeFillRecordSealV1> sorted = new ArrayList<RuntimeFillRecordSealV1>(source.size());
    for (RuntimeFillRecordSealV1 value : source) {
      sorted.add(Objects.requireNonNull(value, "seal"));
    }
    Collections.sort(sorted, SEAL_ORDER);
    TreeMap<String, RuntimeFillRecordSealV1> journalIndex =
        new TreeMap<String, RuntimeFillRecordSealV1>();
    TreeMap<String, RuntimeFillRecordSealV1> fillIndex =
        new TreeMap<String, RuntimeFillRecordSealV1>();
    TreeMap<String, RuntimeFillRecordSealV1> transactionIndex =
        new TreeMap<String, RuntimeFillRecordSealV1>();
    TreeSet<String> stateDigests = new TreeSet<String>();
    for (RuntimeFillRecordSealV1 seal : sorted) {
      if (journalIndex.put(seal.journalIdempotencyKey(), seal) != null
          || fillIndex.put(seal.fillId(), seal) != null
          || transactionIndex.put(seal.ledgerTransactionId(), seal) != null) {
        throw new IllegalArgumentException("fill history archive contains a duplicate identity");
      }
      stateDigests.add(seal.beforeMarketStateDigest());
      stateDigests.add(seal.afterMarketStateDigest());
    }
    this.seals = Collections.unmodifiableList(sorted);
    this.byJournalKey = Collections.unmodifiableMap(journalIndex);
    this.byFillId = Collections.unmodifiableMap(fillIndex);
    this.byLedgerTransactionId = Collections.unmodifiableMap(transactionIndex);
    this.marketStateDigests = Collections.unmodifiableSet(stateDigests);
    this.stateHash = computeHash(this);
  }

  /** 返回空归档。 */
  public static RuntimeFillHistoryArchiveV1 empty() {
    return new RuntimeFillHistoryArchiveV1(Collections.<RuntimeFillRecordSealV1>emptyList());
  }

  /** 从封条集合构造严格排序且身份唯一的归档。 */
  public static RuntimeFillHistoryArchiveV1 of(List<RuntimeFillRecordSealV1> seals) {
    return new RuntimeFillHistoryArchiveV1(Objects.requireNonNull(seals, "seals"));
  }

  /** 从完整记录集合生成封条归档，不保留完整记录内容。 */
  public static RuntimeFillHistoryArchiveV1 fromRecords(
      List<? extends FillStagedCommitRecordV1> records) {
    Objects.requireNonNull(records, "records");
    List<RuntimeFillRecordSealV1> seals = new ArrayList<RuntimeFillRecordSealV1>(records.size());
    for (FillStagedCommitRecordV1 record : records) {
      seals.add(RuntimeFillRecordSealV1.from(Objects.requireNonNull(record, "record")));
    }
    return new RuntimeFillHistoryArchiveV1(seals);
  }

  /** 返回按 journal 幂等键排序的不可变封条列表。 */
  public List<RuntimeFillRecordSealV1> seals() {
    return seals;
  }

  /** 返回归档记录数。 */
  public int size() {
    return seals.size();
  }

  /** 判断归档是否为空。 */
  public boolean isEmpty() {
    return seals.isEmpty();
  }

  public Optional<RuntimeFillRecordSealV1> findByJournalKey(String journalKey) {
    return Optional.ofNullable(byJournalKey.get(journalKey));
  }

  public Optional<RuntimeFillRecordSealV1> findByFillId(String fillId) {
    return Optional.ofNullable(byFillId.get(fillId));
  }

  public Optional<RuntimeFillRecordSealV1> findByLedgerTransactionId(String transactionId) {
    return Optional.ofNullable(byLedgerTransactionId.get(transactionId));
  }

  /** 判断候选的任一稳定身份是否已出现在归档索引中。 */
  public boolean hasAnyIdentity(String journalKey, String fillId, String ledgerTransactionId) {
    return byJournalKey.containsKey(Objects.requireNonNull(journalKey, "journalKey"))
        || byFillId.containsKey(Objects.requireNonNull(fillId, "fillId"))
        || byLedgerTransactionId.containsKey(
            Objects.requireNonNull(ledgerTransactionId, "ledgerTransactionId"));
  }

  /**
   * 用完整候选记录核对三类身份和封条摘要。
   *
   * @param candidate 完整候选记录
   * @return 无重叠、精确匹配或冲突
   */
  public FillStagedCommitArchiveMatchV1 classify(FillStagedCommitRecordV1 candidate) {
    Objects.requireNonNull(candidate, "candidate");
    RuntimeFillRecordSealV1 byKey =
        byJournalKey.get(candidate.journalEntry().journalIdempotencyKey());
    RuntimeFillRecordSealV1 byFill = byFillId.get(candidate.fillId());
    RuntimeFillRecordSealV1 byTransaction =
        byLedgerTransactionId.get(candidate.ledgerTransaction().transactionId());
    if (byKey == null && byFill == null && byTransaction == null) {
      return FillStagedCommitArchiveMatchV1.ABSENT;
    }
    if (byKey == null
        || byFill == null
        || byTransaction == null
        || !byKey.equals(byFill)
        || !byKey.equals(byTransaction)) {
      return FillStagedCommitArchiveMatchV1.CONFLICT;
    }
    return byKey.matches(candidate)
        ? FillStagedCommitArchiveMatchV1.EXACT_MATCH
        : FillStagedCommitArchiveMatchV1.CONFLICT;
  }

  /** 判断任一封条的成交前或成交后市场组合摘要是否命中。 */
  public boolean containsMarketStateDigest(String digest) {
    return marketStateDigests.contains(digest);
  }

  /** 用完整候选记录核对归档中的精确幂等封条。 */
  public boolean matches(FillStagedCommitRecordV1 record) {
    if (record == null) {
      return false;
    }
    Optional<RuntimeFillRecordSealV1> stored =
        findByJournalKey(record.journalEntry().journalIdempotencyKey());
    return stored.isPresent() && stored.get().matches(record);
  }

  /** 合并两个归档；相同封条幂等，身份相同但内容不同则拒绝。 */
  public RuntimeFillHistoryArchiveV1 merge(RuntimeFillHistoryArchiveV1 other) {
    Objects.requireNonNull(other, "other");
    TreeMap<String, RuntimeFillRecordSealV1> merged =
        new TreeMap<String, RuntimeFillRecordSealV1>(byJournalKey);
    for (RuntimeFillRecordSealV1 seal : other.seals) {
      RuntimeFillRecordSealV1 existing = merged.put(seal.journalIdempotencyKey(), seal);
      if (existing != null && !existing.equals(seal)) {
        throw new IllegalArgumentException("fill history archive merge conflict");
      }
    }
    return new RuntimeFillHistoryArchiveV1(new ArrayList<RuntimeFillRecordSealV1>(merged.values()));
  }

  /** 返回按次序绑定全部封条的域分离摘要。 */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RuntimeFillHistoryArchiveV1)) {
      return false;
    }
    RuntimeFillHistoryArchiveV1 that = (RuntimeFillHistoryArchiveV1) other;
    return seals.equals(that.seals) && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(seals, stateHash);
  }

  private static String computeHash(RuntimeFillHistoryArchiveV1 archive) {
    List<String> fields = new ArrayList<String>();
    fields.add(Integer.toString(SCHEMA_VERSION));
    fields.add(Integer.toString(archive.seals.size()));
    for (RuntimeFillRecordSealV1 seal : archive.seals) {
      fields.add(seal.journalIdempotencyKey());
      fields.add(seal.canonicalHash());
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }
}
