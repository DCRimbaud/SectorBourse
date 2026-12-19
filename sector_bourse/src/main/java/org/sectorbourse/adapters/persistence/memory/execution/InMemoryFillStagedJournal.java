/*
 * 职责：维护 staged fill journal 的幂等 key、fill 索引和完整已提交记录。
 * 边界：候选保持私有；发布与回滚共享注入屏障，冲突和陈旧候选不得覆盖已提交记录。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentKindV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedJournalPort;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** staged fill 的内存幂等与已提交记录索引。 */
final class InMemoryFillStagedJournal implements FillStagedJournalPort {
  private static final String SUPPORTED_RECORD_CLASS =
      "org.sectorbourse.application.execution.fill.FillStagedCommitRecordImplV1";
  private static final Comparator<FillStagedCommitRecordV1> RECORD_COMPARATOR =
      new Comparator<FillStagedCommitRecordV1>() {
        @Override
        public int compare(FillStagedCommitRecordV1 left, FillStagedCommitRecordV1 right) {
          return left.journalEntry()
              .journalIdempotencyKey()
              .compareTo(right.journalEntry().journalIdempotencyKey());
        }
      };

  private final MutationBarrierV1 mutationBarrier;
  private final Map<String, Candidate> candidates = new HashMap<String, Candidate>();
  private final Map<String, Candidate> candidateByKey = new HashMap<String, Candidate>();
  private final Map<String, Candidate> candidateByFillId = new HashMap<String, Candidate>();
  private long nextCandidateId = 1L;
  private IndexState current = IndexState.empty();

  /**
   * 使用一个共享聚合屏障创建空 journal。
   *
   * @param mutationBarrier 全部聚合 owner 与 reader 共享的屏障
   * @throws NullPointerException {@code mutationBarrier} 为 {@code null} 时抛出
   */
  InMemoryFillStagedJournal(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = java.util.Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /** 在已持有屏障时准备一条私有 journal 候选。 */
  @Override
  public FillStagedComponentResultV1 prepare(
      FillJournalEntryV1 entry, FillStagedCommitRecordV1 record) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (entry == null
          || record == null
          || !SUPPORTED_RECORD_CLASS.equals(record.getClass().getName())
          || !record.journalEntry().equals(entry)) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
      }
      Candidate existingByKey = candidateByKey.get(entry.journalIdempotencyKey());
      Candidate existingByFill = candidateByFillId.get(entry.fillId());
      if (existingByKey != null || existingByFill != null) {
        if (existingByKey == null
            || existingByFill == null
            || existingByKey != existingByFill
            || !existingByKey.entry.equals(entry)
            || !existingByKey.record.equals(record)) {
          return FillStagedComponentResultV1.rejected(
              FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
        }
        if (existingByKey.state == State.PREPARED) {
          return existingByKey.preparedResult;
        }
        if (existingByKey.state == State.COMMITTED) {
          return existingByKey.committedResult;
        }
        removeCandidateIndexes(existingByKey);
      }
      FillJournalEntryV1 committedByKey = current.byKey.get(entry.journalIdempotencyKey());
      FillJournalEntryV1 committedByFill = current.byFillId.get(entry.fillId());
      if (committedByKey != null || committedByFill != null) {
        FillStagedCommitRecordV1 committedRecord =
            current.records.get(entry.journalIdempotencyKey());
        if (committedByKey == null
            || committedByFill == null
            || !committedByKey.equals(entry)
            || !committedByFill.equals(entry)
            || committedRecord == null
            || !committedRecord.equals(record)) {
          return FillStagedComponentResultV1.rejected(
              FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
        }
        Candidate committedCandidate = candidateByKey.get(entry.journalIdempotencyKey());
        if (committedCandidate == null || committedCandidate.state != State.COMMITTED) {
          return FillStagedComponentResultV1.rejected(
              FillStagedCommitReasonCodeV1.INTERNAL_INVARIANT_FAILURE);
        }
        return committedCandidate.committedResult;
      }
      FillStagedComponentCandidateV1 handle =
          new FillStagedComponentCandidateV1(
              FillStagedComponentKindV1.JOURNAL,
              "journal-candidate-" + Long.toHexString(nextCandidateId++));
      Candidate candidate =
          new Candidate(
              handle,
              entry,
              record,
              current,
              current.with(entry, record),
              FillStagedComponentResultV1.prepared(handle),
              FillStagedComponentResultV1.committed(handle),
              FillStagedComponentResultV1.discarded(handle));
      candidates.put(handle.candidateId(), candidate);
      candidateByKey.put(entry.journalIdempotencyKey(), candidate);
      candidateByFillId.put(entry.fillId(), candidate);
      return candidate.preparedResult;
    } finally {
      lease.close();
    }
  }

  /** 发布已准备 journal 候选。 */
  @Override
  public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate);
      if (staged == null || !staged.record.journalEntry().equals(staged.entry)) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.COMMITTED) {
        return staged.committedResult;
      }
      if (staged.state == State.DISCARDED
          || current.byKey.containsKey(staged.entry.journalIdempotencyKey())
          || current.byFillId.containsKey(staged.entry.fillId())) {
        staged.state = State.DISCARDED;
        removeCandidateIndexes(staged);
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.JOURNAL_CONFLICT);
      }
      current = staged.nextState;
      staged.state = State.COMMITTED;
      return staged.committedResult;
    } finally {
      lease.close();
    }
  }

  /** 丢弃未发布候选；终止态 tombstone 视为成功。 */
  @Override
  public FillStagedComponentResultV1 rollback(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.DISCARDED) {
        return staged.discardedResult;
      }
      if (staged.state == State.PREPARED) {
        staged.state = State.DISCARDED;
        removeCandidateIndexes(staged);
        return staged.discardedResult;
      }
      if (staged.state != State.COMMITTED || current != staged.nextState) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
      }
      current = staged.baseState;
      staged.state = State.DISCARDED;
      removeCandidateIndexes(staged);
      return staged.discardedResult;
    } finally {
      lease.close();
    }
  }

  /** 回滚已发布候选；终止态 tombstone 视为成功。 */
  @Override
  public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.COMMITTED) {
        return staged.committedResult;
      }
      staged.state = State.DISCARDED;
      removeCandidateIndexes(staged);
      return staged.discardedResult;
    } finally {
      lease.close();
    }
  }

  /** 按 journal 幂等 key 查找已提交 entry。 */
  @Override
  public Optional<FillJournalEntryV1> findByKey(String journalIdempotencyKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(current.byKey.get(journalIdempotencyKey));
    } finally {
      lease.close();
    }
  }

  /** 按 fill 身份查找已提交 entry。 */
  @Override
  public Optional<FillJournalEntryV1> findByFillId(String fillId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(current.byFillId.get(fillId));
    } finally {
      lease.close();
    }
  }

  /** 按 journal 幂等 key 查找完整已提交记录。 */
  @Override
  public Optional<FillStagedCommitRecordV1> findRecord(String journalIdempotencyKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(current.records.get(journalIdempotencyKey));
    } finally {
      lease.close();
    }
  }

  /** 返回底层共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /** 按 canonical journal key 顺序捕获全部已提交记录。 */
  List<FillStagedCommitRecordV1> captureRecords() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (hasPreparedCandidate()) {
        throw new IllegalStateException("fill journal has a prepared candidate");
      }
      List<FillStagedCommitRecordV1> records =
          new ArrayList<FillStagedCommitRecordV1>(current.records.values());
      Collections.sort(records, RECORD_COMPARATOR);
      return Collections.unmodifiableList(records);
    } finally {
      lease.close();
    }
  }

  /**
   * 按账户捕获已提交记录，不复制其他账户的成交正文。
   *
   * @param accountId 稳定账户身份
   * @param maximum 最多返回的记录数
   * @return 按 journal key 排序的不可变记录窗口
   */
  List<FillStagedCommitRecordV1> captureRecordsForAccount(String accountId, int maximum) {
    if (maximum < 1) {
      throw new IllegalArgumentException("maximum must be positive");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (hasPreparedCandidate()) {
        throw new IllegalStateException("fill journal has a prepared candidate");
      }
      List<FillStagedCommitRecordV1> records = new ArrayList<FillStagedCommitRecordV1>();
      for (FillStagedCommitRecordV1 record : current.records.values()) {
        if (accountId.equals(record.accountId())) {
          records.add(record);
        }
      }
      Collections.sort(records, RECORD_COMPARATOR);
      if (records.size() > maximum) {
        records =
            new ArrayList<FillStagedCommitRecordV1>(
                records.subList(records.size() - maximum, records.size()));
      }
      return Collections.unmodifiableList(records);
    } finally {
      lease.close();
    }
  }

  /** 将一组已预校验已提交记录安装到空 journal。 */
  void restoreRecords(List<FillStagedCommitRecordV1> records) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(records, "records");
      if (hasPreparedCandidate()) {
        throw new IllegalArgumentException("fill journal has a prepared candidate");
      }
      candidates.clear();
      candidateByKey.clear();
      candidateByFillId.clear();
      IndexState restored = IndexState.empty();
      for (FillStagedCommitRecordV1 record : records) {
        Objects.requireNonNull(record, "record");
        if (!SUPPORTED_RECORD_CLASS.equals(record.getClass().getName())
            || record.journalEntry() == null
            || restored.byKey.containsKey(record.journalEntry().journalIdempotencyKey())
            || restored.byFillId.containsKey(record.fillId())) {
          throw new IllegalArgumentException("fill journal record is invalid or duplicated");
        }
        restored = restored.with(record.journalEntry(), record);
      }
      current = restored;
    } finally {
      lease.close();
    }
  }

  private Candidate find(FillStagedComponentCandidateV1 candidate) {
    if (candidate == null || candidate.kind() != FillStagedComponentKindV1.JOURNAL) {
      return null;
    }
    Candidate staged = candidates.get(candidate.candidateId());
    return staged != null && staged.handle == candidate ? staged : null;
  }

  /** 返回调用方是否仍持有已准备发布候选。 */
  private boolean hasPreparedCandidate() {
    for (Candidate candidate : candidates.values()) {
      if (candidate.state == State.PREPARED) {
        return true;
      }
    }
    return false;
  }

  /** 候选丢弃后移除私有身份索引。 */
  private void removeCandidateIndexes(Candidate candidate) {
    candidateByKey.remove(candidate.entry.journalIdempotencyKey(), candidate);
    candidateByFillId.remove(candidate.entry.fillId(), candidate);
  }

  /** 返回已提交 key 索引副本，供包内 no-visible-change 测试使用。 */
  java.util.Map<String, FillJournalEntryV1> committedByKeyForInspection() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new java.util.HashMap<String, FillJournalEntryV1>(current.byKey);
    } finally {
      lease.close();
    }
  }

  /** 返回已提交 fill 索引副本，供包内 no-visible-change 测试使用。 */
  java.util.Map<String, FillJournalEntryV1> committedByFillIdForInspection() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new java.util.HashMap<String, FillJournalEntryV1>(current.byFillId);
    } finally {
      lease.close();
    }
  }

  /** 返回已提交记录副本，供包内 no-visible-change 测试使用。 */
  java.util.Map<String, FillStagedCommitRecordV1> committedRecordsForInspection() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new java.util.HashMap<String, FillStagedCommitRecordV1>(current.records);
    } finally {
      lease.close();
    }
  }

  private enum State {
    PREPARED,
    COMMITTED,
    DISCARDED
  }

  private static final class Candidate {
    private final FillStagedComponentCandidateV1 handle;
    private final FillJournalEntryV1 entry;
    private final FillStagedCommitRecordV1 record;
    private final IndexState baseState;
    private final IndexState nextState;
    private final FillStagedComponentResultV1 preparedResult;
    private final FillStagedComponentResultV1 committedResult;
    private final FillStagedComponentResultV1 discardedResult;
    private State state;

    private Candidate(
        FillStagedComponentCandidateV1 handle,
        FillJournalEntryV1 entry,
        FillStagedCommitRecordV1 record,
        IndexState baseState,
        IndexState nextState,
        FillStagedComponentResultV1 preparedResult,
        FillStagedComponentResultV1 committedResult,
        FillStagedComponentResultV1 discardedResult) {
      this.handle = handle;
      this.entry = entry;
      this.record = record;
      this.baseState = baseState;
      this.nextState = nextState;
      this.preparedResult = preparedResult;
      this.committedResult = committedResult;
      this.discardedResult = discardedResult;
      this.state = State.PREPARED;
    }
  }

  /** 不可变已提交 journal 索引。 */
  private static final class IndexState {
    /** 按 canonical journal key 索引的 entry。 */
    private final Map<String, FillJournalEntryV1> byKey;

    /** 按 fill 身份索引的 entry。 */
    private final Map<String, FillJournalEntryV1> byFillId;

    /** 按 canonical journal key 索引的完整记录。 */
    private final Map<String, FillStagedCommitRecordV1> records;

    /** 创建一个不可变状态。 */
    private IndexState(
        Map<String, FillJournalEntryV1> byKey,
        Map<String, FillJournalEntryV1> byFillId,
        Map<String, FillStagedCommitRecordV1> records) {
      this.byKey =
          java.util.Collections.unmodifiableMap(new HashMap<String, FillJournalEntryV1>(byKey));
      this.byFillId =
          java.util.Collections.unmodifiableMap(new HashMap<String, FillJournalEntryV1>(byFillId));
      this.records =
          java.util.Collections.unmodifiableMap(
              new HashMap<String, FillStagedCommitRecordV1>(records));
    }

    /** 创建空已提交状态。 */
    private static IndexState empty() {
      return new IndexState(
          new HashMap<String, FillJournalEntryV1>(),
          new HashMap<String, FillJournalEntryV1>(),
          new HashMap<String, FillStagedCommitRecordV1>());
    }

    /** 创建一个预构造下一状态。 */
    private IndexState with(FillJournalEntryV1 entry, FillStagedCommitRecordV1 record) {
      Map<String, FillJournalEntryV1> nextByKey = new HashMap<String, FillJournalEntryV1>(byKey);
      Map<String, FillJournalEntryV1> nextByFillId =
          new HashMap<String, FillJournalEntryV1>(byFillId);
      Map<String, FillStagedCommitRecordV1> nextRecords =
          new HashMap<String, FillStagedCommitRecordV1>(records);
      nextByKey.put(entry.journalIdempotencyKey(), entry);
      nextByFillId.put(entry.fillId(), entry);
      nextRecords.put(entry.journalIdempotencyKey(), record);
      return new IndexState(nextByKey, nextByFillId, nextRecords);
    }
  }
}
