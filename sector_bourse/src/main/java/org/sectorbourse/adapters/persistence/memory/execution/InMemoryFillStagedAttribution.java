/*
 * 职责：维护 fill 归因记录的私有候选、已提交索引和幂等发布。
 * 边界：候选在提交前不可见；所有读写共享注入屏障，discard/rollback 失败必须显式报告。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedAttributionPort;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentKindV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** 不可变归因记录的内存私有候选存储。 */
final class InMemoryFillStagedAttribution implements FillStagedAttributionPort {
  private final MutationBarrierV1 mutationBarrier;
  private final Map<String, Candidate> candidates = new HashMap<String, Candidate>();
  private final Map<String, Candidate> candidateByRecordId = new HashMap<String, Candidate>();
  private final Map<String, Candidate> candidateByFillId = new HashMap<String, Candidate>();
  private long nextCandidateId = 1L;
  private IndexState current = IndexState.empty();

  /**
   * 使用一个共享聚合屏障创建空归因存储。
   *
   * @param mutationBarrier 全部聚合 owner 与 reader 共享的屏障
   * @throws NullPointerException {@code mutationBarrier} 为 {@code null} 时抛出
   */
  InMemoryFillStagedAttribution(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = java.util.Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /** 在已持有屏障时准备一条私有归因候选。 */
  @Override
  public FillStagedComponentResultV1 prepare(FillParticipantImpactRecordV1 record) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (record == null) {
        return FillStagedComponentResultV1.rejected(
            FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT);
      }
      Candidate existingByRecord = candidateByRecordId.get(record.participantImpactRecordId());
      Candidate existingByFill = candidateByFillId.get(record.fillId());
      if (existingByRecord != null || existingByFill != null) {
        if (existingByRecord == null
            || existingByFill == null
            || existingByRecord != existingByFill
            || !existingByRecord.record.equals(record)) {
          return FillStagedComponentResultV1.rejected(
              FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT);
        }
        if (existingByRecord.state == State.PREPARED) {
          return existingByRecord.preparedResult;
        }
        if (existingByRecord.state == State.COMMITTED) {
          return existingByRecord.committedResult;
        }
        removeCandidateIndexes(existingByRecord);
      }
      if (current.byRecordId.containsKey(record.participantImpactRecordId())
          || current.recordIdByFillId.containsKey(record.fillId())) {
        return FillStagedComponentResultV1.rejected(
            FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT);
      }
      FillStagedComponentCandidateV1 handle =
          new FillStagedComponentCandidateV1(
              FillStagedComponentKindV1.ATTRIBUTION,
              "attribution-candidate-" + Long.toHexString(nextCandidateId++));
      Candidate candidate =
          new Candidate(
              handle,
              record,
              current,
              current.with(record),
              FillStagedComponentResultV1.prepared(handle),
              FillStagedComponentResultV1.committed(handle),
              FillStagedComponentResultV1.discarded(handle));
      candidates.put(handle.candidateId(), candidate);
      candidateByRecordId.put(record.participantImpactRecordId(), candidate);
      candidateByFillId.put(record.fillId(), candidate);
      return candidate.preparedResult;
    } finally {
      lease.close();
    }
  }

  /** 发布已准备归因候选。 */
  @Override
  public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.COMMITTED) {
        return staged.committedResult;
      }
      if (staged.state == State.DISCARDED
          || current.byRecordId.containsKey(staged.record.participantImpactRecordId())
          || current.recordIdByFillId.containsKey(staged.record.fillId())) {
        staged.state = State.DISCARDED;
        removeCandidateIndexes(staged);
        return FillStagedComponentResultV1.rejected(
            FillStagedCommitReasonCodeV1.ATTRIBUTION_CONFLICT);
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

  /** 按归因身份查找已提交记录。 */
  @Override
  public Optional<FillParticipantImpactRecordV1> find(String participantImpactRecordId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(current.byRecordId.get(participantImpactRecordId));
    } finally {
      lease.close();
    }
  }

  /** 返回底层共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /** 从精确已提交 journal 记录重建两个归因索引。 */
  void restoreFromRecords(List<FillStagedCommitRecordV1> records) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(records, "records");
      if (hasPreparedCandidate()) {
        throw new IllegalArgumentException("fill attribution has a prepared candidate");
      }
      candidates.clear();
      candidateByRecordId.clear();
      candidateByFillId.clear();
      IndexState restored = IndexState.empty();
      for (FillStagedCommitRecordV1 record : records) {
        Objects.requireNonNull(record, "record");
        FillParticipantImpactRecordV1 attribution = record.attributionRecord();
        if (attribution == null
            || restored.byRecordId.containsKey(attribution.participantImpactRecordId())
            || restored.recordIdByFillId.containsKey(attribution.fillId())
            || !attribution.fillId().equals(record.fillId())) {
          throw new IllegalArgumentException("attribution record is invalid or duplicated");
        }
        restored = restored.with(attribution);
      }
      current = restored;
    } finally {
      lease.close();
    }
  }

  private Candidate find(FillStagedComponentCandidateV1 candidate) {
    if (candidate == null || candidate.kind() != FillStagedComponentKindV1.ATTRIBUTION) {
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
    candidateByRecordId.remove(candidate.record.participantImpactRecordId(), candidate);
    candidateByFillId.remove(candidate.record.fillId(), candidate);
  }

  /** 返回已提交索引副本，供包内 no-visible-change 测试使用。 */
  java.util.Map<String, FillParticipantImpactRecordV1> committedRecordsForInspection() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new java.util.HashMap<String, FillParticipantImpactRecordV1>(current.byRecordId);
    } finally {
      lease.close();
    }
  }

  /** 返回已提交 fill 引用副本，供 no-visible-change 测试使用。 */
  java.util.Map<String, String> committedFillReferencesForInspection() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new java.util.HashMap<String, String>(current.recordIdByFillId);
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
    private final FillParticipantImpactRecordV1 record;
    private final IndexState baseState;
    private final IndexState nextState;
    private final FillStagedComponentResultV1 preparedResult;
    private final FillStagedComponentResultV1 committedResult;
    private final FillStagedComponentResultV1 discardedResult;
    private State state;

    private Candidate(
        FillStagedComponentCandidateV1 handle,
        FillParticipantImpactRecordV1 record,
        IndexState baseState,
        IndexState nextState,
        FillStagedComponentResultV1 preparedResult,
        FillStagedComponentResultV1 committedResult,
        FillStagedComponentResultV1 discardedResult) {
      this.handle = handle;
      this.record = record;
      this.baseState = baseState;
      this.nextState = nextState;
      this.preparedResult = preparedResult;
      this.committedResult = committedResult;
      this.discardedResult = discardedResult;
      this.state = State.PREPARED;
    }
  }

  /** 不可变已提交归因索引。 */
  private static final class IndexState {
    /** 按归因身份索引的记录。 */
    private final Map<String, FillParticipantImpactRecordV1> byRecordId;

    /** 按 fill 身份索引的归因身份。 */
    private final Map<String, String> recordIdByFillId;

    /** 创建一个不可变状态。 */
    private IndexState(
        Map<String, FillParticipantImpactRecordV1> byRecordId,
        Map<String, String> recordIdByFillId) {
      this.byRecordId =
          java.util.Collections.unmodifiableMap(
              new HashMap<String, FillParticipantImpactRecordV1>(byRecordId));
      this.recordIdByFillId =
          java.util.Collections.unmodifiableMap(new HashMap<String, String>(recordIdByFillId));
    }

    /** 创建空已提交状态。 */
    private static IndexState empty() {
      return new IndexState(
          new HashMap<String, FillParticipantImpactRecordV1>(), new HashMap<String, String>());
    }

    /** 创建一个预构造下一状态。 */
    private IndexState with(FillParticipantImpactRecordV1 record) {
      Map<String, FillParticipantImpactRecordV1> nextRecords =
          new HashMap<String, FillParticipantImpactRecordV1>(byRecordId);
      Map<String, String> nextFillReferences = new HashMap<String, String>(recordIdByFillId);
      nextRecords.put(record.participantImpactRecordId(), record);
      nextFillReferences.put(record.fillId(), record.participantImpactRecordId());
      return new IndexState(nextRecords, nextFillReferences);
    }
  }
}
