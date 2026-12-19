// 公司生命周期快照：组合公司身份、当前状态、追加事件和观察批次幂等记录。
// 构造时校验公司标识唯一、事件闭包、批次引用和环境代际；快照哈希绑定完整有序证据。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 完整 NPC 公司生命周期内核的不可变规范快照。 */
public final class CompanyLifecycleSnapshotV1 {
  private static final Comparator<CompanyLifecycleStateV1> STATE_ORDER =
      new Comparator<CompanyLifecycleStateV1>() {
        @Override
        public int compare(CompanyLifecycleStateV1 left, CompanyLifecycleStateV1 right) {
          return left.identity().companyId().compareTo(right.identity().companyId());
        }
      };
  private static final Comparator<CompanyLifecycleBatchRecordV1> BATCH_ORDER =
      new Comparator<CompanyLifecycleBatchRecordV1>() {
        @Override
        public int compare(
            CompanyLifecycleBatchRecordV1 left, CompanyLifecycleBatchRecordV1 right) {
          return left.batch().idempotencyKey().compareTo(right.batch().idempotencyKey());
        }
      };

  private final List<CompanyLifecycleStateV1> states;
  private final List<CompanyLifecycleEventV1> events;
  private final List<CompanyLifecycleBatchRecordV1> batches;
  private final long environmentGeneration;
  private final String stateHash;

  /**
   * 创建一个不可变的生命周期快照。
   *
   * @param states 已提交的公司状态
   * @param events 按提交顺序排列的只追加生命周期事件
   * @param batches 已提交的观察批次幂等记录
   * @param environmentGeneration 最后一个环境代数，或 {@code -1}
   * @throws NullPointerException 如果必需的集合或元素为 {@code null}
   * @throws IllegalArgumentException 如果标识、事件闭合或环境代数校验失败
   */
  public CompanyLifecycleSnapshotV1(
      List<CompanyLifecycleStateV1> states,
      List<CompanyLifecycleEventV1> events,
      List<CompanyLifecycleBatchRecordV1> batches,
      long environmentGeneration) {
    Objects.requireNonNull(states, "states");
    Objects.requireNonNull(events, "events");
    Objects.requireNonNull(batches, "batches");
    if (environmentGeneration < -1L) {
      throw new IllegalArgumentException("environmentGeneration must be at least -1");
    }
    List<CompanyLifecycleStateV1> copiedStates =
        new ArrayList<CompanyLifecycleStateV1>(states.size());
    Set<String> companyIds = new TreeSet<String>();
    for (CompanyLifecycleStateV1 state : states) {
      CompanyLifecycleStateV1 checked = Objects.requireNonNull(state, "state");
      if (!companyIds.add(checked.identity().companyId())) {
        throw new IllegalArgumentException("snapshot contains duplicate company states");
      }
      copiedStates.add(checked);
    }
    Collections.sort(copiedStates, STATE_ORDER);
    List<CompanyLifecycleEventV1> copiedEvents =
        new ArrayList<CompanyLifecycleEventV1>(events.size());
    Set<String> eventIds = new TreeSet<String>();
    for (CompanyLifecycleEventV1 event : events) {
      CompanyLifecycleEventV1 checked = Objects.requireNonNull(event, "event");
      if (!eventIds.add(checked.eventId()) || !companyIds.contains(checked.companyId())) {
        throw new IllegalArgumentException("snapshot lifecycle event closure is invalid");
      }
      copiedEvents.add(checked);
    }
    List<CompanyLifecycleBatchRecordV1> copiedBatches =
        new ArrayList<CompanyLifecycleBatchRecordV1>(batches.size());
    Set<String> batchKeys = new TreeSet<String>();
    for (CompanyLifecycleBatchRecordV1 batch : batches) {
      CompanyLifecycleBatchRecordV1 checked = Objects.requireNonNull(batch, "batchRecord");
      if (!batchKeys.add(checked.batch().idempotencyKey())) {
        throw new IllegalArgumentException("snapshot contains duplicate observation batches");
      }
      for (CompanyLifecycleEventV1 event : checked.events()) {
        if (!eventIds.contains(event.eventId())) {
          throw new IllegalArgumentException("batch event is missing from snapshot events");
        }
      }
      copiedBatches.add(checked);
    }
    Collections.sort(copiedBatches, BATCH_ORDER);
    this.states = Collections.unmodifiableList(copiedStates);
    this.events = Collections.unmodifiableList(copiedEvents);
    this.batches = Collections.unmodifiableList(copiedBatches);
    this.environmentGeneration = environmentGeneration;
    this.stateHash =
        CompanyCanonicalHash.lifecycleSnapshotHash(
            this.states, this.events, this.batches, environmentGeneration);
  }

  /**
   * 为全新的生命周期所有者返回空快照。
   *
   * @return 空的规范快照
   */
  public static CompanyLifecycleSnapshotV1 empty() {
    return new CompanyLifecycleSnapshotV1(
        Collections.<CompanyLifecycleStateV1>emptyList(),
        Collections.<CompanyLifecycleEventV1>emptyList(),
        Collections.<CompanyLifecycleBatchRecordV1>emptyList(),
        -1L);
  }

  /**
   * 返回按公司标识排序的状态。
   *
   * @return 按公司标识排序的不可变状态
   */
  public List<CompanyLifecycleStateV1> states() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(states));
  }

  /**
   * 返回按提交顺序排列的只追加事件。
   *
   * @return 按提交顺序排列的不可变事件
   */
  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  /**
   * 返回按幂等键排序的观察批次记录。
   *
   * @return 按幂等键排序的不可变批次记录
   */
  public List<CompanyLifecycleBatchRecordV1> batches() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleBatchRecordV1>(batches));
  }

  /**
   * 返回最后一个环境代数，或 {@code -1}。
   *
   * @return 最后提交的环境代数，或 {@code -1}
   */
  public long environmentGeneration() {
    return environmentGeneration;
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 小写 SHA-256 快照哈希
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyLifecycleSnapshotV1)) {
      return false;
    }
    CompanyLifecycleSnapshotV1 that = (CompanyLifecycleSnapshotV1) other;
    return environmentGeneration == that.environmentGeneration
        && states.equals(that.states)
        && events.equals(that.events)
        && batches.equals(that.batches)
        && stateHash.equals(that.stateHash);
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }
}
