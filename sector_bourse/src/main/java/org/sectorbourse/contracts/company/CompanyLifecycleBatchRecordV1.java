// 公司观察批次幂等记录：绑定扫描身份、捕获顺序、观察日、状态和事件列表。
// 批次哈希与记录哈希在构造时重算；事件引用必须来自同一生命周期快照。
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 针对单个已提交公司观测批次的不可变幂等记录。 */
public final class CompanyLifecycleBatchRecordV1 {
  private final CompanyObservationBatchV1 batch;
  private final String batchHash;
  private final String policyHash;
  private final List<CompanyLifecycleEventV1> events;
  private final String recordHash;

  /**
   * 创建一条已提交的批次记录。
   *
   * @param batch 不可变的观测批次
   * @param policyHash 该批次所使用的生命周期策略哈希
   * @param events 由该批次产生的仅追加事件
   * @throws NullPointerException 如果必需的参数或事件为 {@code null}
   * @throws IllegalArgumentException 如果策略哈希或事件闭包无效
   */
  public CompanyLifecycleBatchRecordV1(
      CompanyObservationBatchV1 batch, String policyHash, List<CompanyLifecycleEventV1> events) {
    this.batch = Objects.requireNonNull(batch, "batch");
    this.batchHash = CompanyCanonicalHash.observationBatchHash(batch);
    this.policyHash = CompanyContractText.requireSha256(policyHash, "policyHash");
    Objects.requireNonNull(events, "events");
    List<CompanyLifecycleEventV1> copied = new ArrayList<CompanyLifecycleEventV1>(events.size());
    Set<String> eventHashes = new HashSet<String>();
    for (CompanyLifecycleEventV1 event : events) {
      CompanyLifecycleEventV1 checked = Objects.requireNonNull(event, "event");
      if (!eventHashes.add(checked.eventHash())) {
        throw new IllegalArgumentException("batch record contains duplicate lifecycle events");
      }
      copied.add(checked);
    }
    this.events = Collections.unmodifiableList(copied);
    this.recordHash = CompanyCanonicalHash.lifecycleBatchRecordHash(this);
  }

  /**
   * 返回该观测批次。
   *
   * @return 不可变批次
   */
  public CompanyObservationBatchV1 batch() {
    return batch;
  }

  /**
   * 返回规范化的观测批次哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String batchHash() {
    return batchHash;
  }

  /**
   * 返回该批次所使用的生命周期策略哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String policyHash() {
    return policyHash;
  }

  /**
   * 按追加顺序返回该批次产生的事件。
   *
   * @return 不可变事件
   */
  public List<CompanyLifecycleEventV1> events() {
    return Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
  }

  /**
   * 返回规范化的批次记录哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String recordHash() {
    return recordHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof CompanyLifecycleBatchRecordV1
            && recordHash.equals(((CompanyLifecycleBatchRecordV1) other).recordHash));
  }

  @Override
  public int hashCode() {
    return recordHash.hashCode();
  }
}
