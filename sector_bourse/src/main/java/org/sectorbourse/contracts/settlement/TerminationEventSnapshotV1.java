// 已提交 NPC 公司终止事件的不可变规范快照，事件按标识升序排列且不可修改。
// 构造时校验事件哈希重算一致，且事件标识与幂等键均唯一，不闭合即抛出非法参数异常。
// 状态哈希由事件数量与有序事件哈希序列派生，equals 与 hashCode 基于该哈希。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 已提交的 NPC 公司终止事件的不可变规范快照。 */
public final class TerminationEventSnapshotV1 {
  private static final Comparator<CompanyTerminationEventV1> EVENT_ORDER =
      new Comparator<CompanyTerminationEventV1>() {
        @Override
        public int compare(CompanyTerminationEventV1 left, CompanyTerminationEventV1 right) {
          return left.eventId().compareTo(right.eventId());
        }
      };

  private final List<CompanyTerminationEventV1> events;
  private final String stateHash;

  /**
   * 创建一个不可变的终止事件快照。
   *
   * @param events 已提交的终止事件
   * @throws NullPointerException 如果必需的参数或事件为 {@code null}
   * @throws IllegalArgumentException 如果事件标识、哈希或唯一性无效
   */
  public TerminationEventSnapshotV1(List<CompanyTerminationEventV1> events) {
    Objects.requireNonNull(events, "events");
    List<CompanyTerminationEventV1> copied =
        new ArrayList<CompanyTerminationEventV1>(events.size());
    Set<String> eventIds = new TreeSet<String>();
    Set<String> eventKeys = new TreeSet<String>();
    for (CompanyTerminationEventV1 event : events) {
      CompanyTerminationEventV1 checked = Objects.requireNonNull(event, "event");
      if (!eventIds.add(checked.eventId())
          || !eventKeys.add(checked.idempotencyKey())
          || !SettlementHashV1.recomputeEventHash(checked).equals(checked.eventHash())) {
        throw new IllegalArgumentException("termination event snapshot is not closed");
      }
      copied.add(checked);
    }
    Collections.sort(copied, EVENT_ORDER);
    this.events = Collections.unmodifiableList(copied);
    StringBuilder payload = new StringBuilder();
    payload.append(Integer.toString(copied.size()));
    for (CompanyTerminationEventV1 event : copied) {
      payload.append('|').append(event.eventHash());
    }
    this.stateHash =
        SettlementHashV1.derivedId("termination-event-snapshot-v1", payload.toString());
  }

  /**
   * 返回一个空快照。
   *
   * @return 空的终止事件快照
   */
  public static TerminationEventSnapshotV1 empty() {
    return new TerminationEventSnapshotV1(Collections.<CompanyTerminationEventV1>emptyList());
  }

  /**
   * 按稳定的事件标识排序返回事件。
   *
   * @return 不可变的有序事件
   */
  public List<CompanyTerminationEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyTerminationEventV1>(events));
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String stateHash() {
    return stateHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationEventSnapshotV1
            && stateHash.equals(((TerminationEventSnapshotV1) other).stateHash));
  }

  @Override
  public int hashCode() {
    return stateHash.hashCode();
  }
}
