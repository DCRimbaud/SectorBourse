/*
 * 职责：保存已提交 NPC 终止事件，并桥接只读价格记录与 runtime 快照。
 * 边界：事件身份和哈希必须幂等一致；写入共享 runtime 屏障，不创建第二业务来源。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationEventSnapshotV1;
import org.sectorbourse.contracts.settlement.TerminationEvidencePort;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;

/** runtime 持有的已提交终止事件存储，并提供只读 price-record 桥。 */
public final class RuntimeTerminationEvidenceStore implements TerminationEvidencePort {
  private final MutationBarrierV1 mutationBarrier;
  private final Map<String, CompanyTerminationEventV1> events =
      new TreeMap<String, CompanyTerminationEventV1>();
  private volatile Function<String, Optional<TerminationPriceRecordV1>> priceRecords =
      EmptyPriceRecords.INSTANCE;

  /**
   * 在 runtime 屏障上创建空事件存储。
   *
   * @param mutationBarrier 精确共享 runtime 屏障
   */
  public RuntimeTerminationEvidenceStore(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /**
   * 替换只读 price-record 桥。
   *
   * @param priceRecord 按 record 身份查询已提交 price-record
   */
  public void bindPriceRecordSource(
      Function<String, Optional<TerminationPriceRecordV1>> priceRecord) {
    priceRecords = Objects.requireNonNull(priceRecord, "priceRecord");
  }

  /**
   * 提交一条不可变终止事件。
   *
   * @param event 由已提交公司生命周期证据生成的事件
   * @return 已提交事件，或已有相等事件
   * @throws IllegalArgumentException 事件哈希非法或冲突时抛出
   */
  public CompanyTerminationEventV1 commit(CompanyTerminationEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (!SettlementHashV1.recomputeEventHash(event).equals(event.eventHash())) {
      throw new IllegalArgumentException("termination event hash mismatch");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyTerminationEventV1 existing = events.get(event.eventId());
      if (existing != null) {
        if (existing.equals(event)) {
          return existing;
        }
        throw new IllegalArgumentException("termination event identity conflict");
      }
      for (CompanyTerminationEventV1 value : events.values()) {
        if (value.idempotencyKey().equals(event.idempotencyKey())) {
          throw new IllegalArgumentException("termination event idempotency conflict");
        }
      }
      events.put(event.eventId(), event);
      return event;
    } finally {
      lease.close();
    }
  }

  /** 按身份返回已提交终止事件。 */
  @Override
  public Optional<CompanyTerminationEventV1> terminationEvent(String eventId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(events.get(eventId));
    } finally {
      lease.close();
    }
  }

  /** 按账户与公司查找唯一终止事件。 */
  @Override
  public Optional<TerminationPriceRecordV1> priceRecord(String recordId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return priceRecords.apply(recordId);
    } finally {
      lease.close();
    }
  }

  /**
   * 捕获已提交事件集合。
   *
   * @return 不可变事件快照
   */
  public TerminationEventSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return new TerminationEventSnapshotV1(
          new java.util.ArrayList<CompanyTerminationEventV1>(events.values()));
    } finally {
      lease.close();
    }
  }

  /** 将事件快照恢复到精确 runtime 屏障。 */
  static RuntimeTerminationEvidenceStore restoreSnapshot(
      MutationBarrierV1 mutationBarrier, TerminationEventSnapshotV1 snapshot) {
    RuntimeTerminationEvidenceStore restored = new RuntimeTerminationEvidenceStore(mutationBarrier);
    for (CompanyTerminationEventV1 event : snapshot.events()) {
      restored.events.put(event.eventId(), event);
    }
    if (!snapshot.equals(restored.captureSnapshot())) {
      throw new IllegalArgumentException("restored termination event snapshot does not match");
    }
    return restored;
  }

  /** 返回 runtime 共享变更屏障。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /** 结算服务接入前使用的空 price-record 来源。 */
  private static final class EmptyPriceRecords
      implements Function<String, Optional<TerminationPriceRecordV1>> {
    private static final EmptyPriceRecords INSTANCE = new EmptyPriceRecords();

    @Override
    public Optional<TerminationPriceRecordV1> apply(String recordId) {
      return Optional.empty();
    }
  }
}
