/*
 * 测试职责：为 fill 适配器提供仅测试使用的完整已提交索引快照。
 * 边界：不可变副本不得成为生产状态源，也不得暴露私有候选对象。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.sectorbourse.contracts.execution.fill.FillJournalEntryV1;
import org.sectorbourse.contracts.execution.fill.FillParticipantImpactRecordV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;

/** fill 适配器仅测试使用的完整已提交索引快照。 */
public final class InMemoryFillStagedAdapterSnapshot {
  private InMemoryFillStagedAdapterSnapshot() {}

  /**
   * 捕获两个已提交归因索引。
   *
   * @param attribution 归因适配器
   * @return 不可变完整归因快照
   */
  public static AttributionState attribution(InMemoryFillStagedAttribution attribution) {
    return new AttributionState(
        attribution.committedRecordsForInspection(),
        attribution.committedFillReferencesForInspection());
  }

  /**
   * 捕获三个已提交 journal 索引。
   *
   * @param journal journal 适配器
   * @return 不可变完整 journal 快照
   */
  public static JournalState journal(InMemoryFillStagedJournal journal) {
    return new JournalState(
        journal.committedByKeyForInspection(),
        journal.committedByFillIdForInspection(),
        journal.committedRecordsForInspection());
  }

  /** 完整已提交归因状态。 */
  public static final class AttributionState {
    private final Map<String, FillParticipantImpactRecordV1> byRecordId;
    private final Map<String, String> recordIdByFillId;

    private AttributionState(
        Map<String, FillParticipantImpactRecordV1> byRecordId,
        Map<String, String> recordIdByFillId) {
      this.byRecordId =
          Collections.unmodifiableMap(
              new HashMap<String, FillParticipantImpactRecordV1>(byRecordId));
      this.recordIdByFillId =
          Collections.unmodifiableMap(new HashMap<String, String>(recordIdByFillId));
    }

    /**
     * 比较两个已提交归因索引。
     *
     * @param other 候选状态
     * @return 两个索引均相等时为 {@code true}
     */
    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof AttributionState)) {
        return false;
      }
      AttributionState that = (AttributionState) other;
      return byRecordId.equals(that.byRecordId) && recordIdByFillId.equals(that.recordIdByFillId);
    }

    /** {@inheritDoc} */
    @Override
    public int hashCode() {
      return java.util.Objects.hash(byRecordId, recordIdByFillId);
    }
  }

  /** 完整已提交 journal 状态。 */
  public static final class JournalState {
    private final Map<String, FillJournalEntryV1> byKey;
    private final Map<String, FillJournalEntryV1> byFillId;
    private final Map<String, FillStagedCommitRecordV1> records;

    private JournalState(
        Map<String, FillJournalEntryV1> byKey,
        Map<String, FillJournalEntryV1> byFillId,
        Map<String, FillStagedCommitRecordV1> records) {
      this.byKey = Collections.unmodifiableMap(new HashMap<String, FillJournalEntryV1>(byKey));
      this.byFillId =
          Collections.unmodifiableMap(new HashMap<String, FillJournalEntryV1>(byFillId));
      this.records =
          Collections.unmodifiableMap(new HashMap<String, FillStagedCommitRecordV1>(records));
    }

    /**
     * 比较全部已提交 journal 索引。
     *
     * @param other 候选状态
     * @return 全部索引均相等时为 {@code true}
     */
    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof JournalState)) {
        return false;
      }
      JournalState that = (JournalState) other;
      return byKey.equals(that.byKey)
          && byFillId.equals(that.byFillId)
          && records.equals(that.records);
    }

    /** {@inheritDoc} */
    @Override
    public int hashCode() {
      return java.util.Objects.hash(byKey, byFillId, records);
    }
  }
}
