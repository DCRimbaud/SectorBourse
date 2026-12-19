/*
 * 职责：保存终止事件、流动性报价、价格记录、执行批次、成交和 cashflow 的内存 owner 状态。
 * 不变量：所有唯一身份、跨引用、版本和 payload hash 必须闭合；失败恢复不得留下孤儿 prepared 记录。
 */

package org.sectorbourse.modules.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationStoreSnapshotV1;

/**
 * 终止记录、计划、队列、批次和现金流的内存中仅追加所有者。
 *
 * <p>提交的读取由一个不可变的状态引用提供，而确切的共享突变 障碍被持有。突变是针对捕获的基态准备的，并由一个人发布 引用交换，因此失败的聚合发布可以恢复完整的所有者状态。
 */
final class InMemoryTerminationStore {
  private final MutationBarrierV1 mutationBarrier;
  private volatile State state = State.empty();

  /** 在确切的共享结算屏障上创建一个空商店。 */
  InMemoryTerminationStore(MutationBarrierV1 mutationBarrier) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
  }

  /** 查找一项承诺价格记录。 */
  Optional<TerminationPriceRecordV1> priceRecord(String recordId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(state.recordsById.get(recordId));
    } finally {
      lease.close();
    }
  }

  /** 按确切的候选人身份查找一条记录。 */
  Optional<TerminationPriceRecordV1> priceRecordByCandidate(String exactCandidateKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      String recordId = state.recordIdByCandidate.get(exactCandidateKey);
      return recordId == null
          ? Optional.<TerminationPriceRecordV1>empty()
          : Optional.of(state.recordsById.get(recordId));
    } finally {
      lease.close();
    }
  }

  /** 返回一个系列的每个提交版本。 */
  java.util.List<TerminationPriceRecordV1> priceRecordVersions(String recordSeriesId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      java.util.List<TerminationPriceRecordV1> records =
          state.recordVersionsBySeries.get(recordSeriesId);
      return records == null
          ? Collections.<TerminationPriceRecordV1>emptyList()
          : Collections.unmodifiableList(new ArrayList<TerminationPriceRecordV1>(records));
    } finally {
      lease.close();
    }
  }

  /** 返回一个系列的当前头记录。 */
  Optional<TerminationPriceRecordV1> priceRecordHead(String recordSeriesId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      java.util.List<TerminationPriceRecordV1> records =
          state.recordVersionsBySeries.get(recordSeriesId);
      return records == null || records.isEmpty()
          ? Optional.<TerminationPriceRecordV1>empty()
          : Optional.of(records.get(records.size() - 1));
    } finally {
      lease.close();
    }
  }

  /** 找到一项承诺的计划。 */
  Optional<TerminationExecutionPlanV1> plan(String planId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(state.plansById.get(planId));
    } finally {
      lease.close();
    }
  }

  /** 查找一个已提交的队列。 */
  Optional<TerminationExecutionQueueV1> queue(String planId, String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(state.queuesByAccount.get(queueKey(planId, accountId)));
    } finally {
      lease.close();
    }
  }

  /** 返回一个帐户队列的已提交批次。 */
  java.util.List<TerminationExecutionBatchV1> batches(String planId, String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      java.util.List<TerminationExecutionBatchV1> batches =
          state.batchesByAccount.get(queueKey(planId, accountId));
      return batches == null
          ? Collections.<TerminationExecutionBatchV1>emptyList()
          : Collections.unmodifiableList(new ArrayList<TerminationExecutionBatchV1>(batches));
    } finally {
      lease.close();
    }
  }

  /** 返回一个账户队列的承诺现金流。 */
  java.util.List<SettlementCashflowV1> cashflows(String planId, String accountId) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      java.util.List<SettlementCashflowV1> cashflows =
          state.cashflowsByAccount.get(queueKey(planId, accountId));
      return cashflows == null
          ? Collections.<SettlementCashflowV1>emptyList()
          : Collections.unmodifiableList(new ArrayList<SettlementCashflowV1>(cashflows));
    } finally {
      lease.close();
    }
  }

  /** 通过命令键查找一个已提交的结算结果。 */
  Optional<TerminationSettlementResultV1> settlement(String idempotencyKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(state.settlementsByKey.get(idempotencyKey));
    } finally {
      lease.close();
    }
  }

  /** 查找原来与一个结算结果键绑定的命令。 */
  Optional<TerminationSettlementCommandV1> settlementCommand(String idempotencyKey) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(state.commandsByKey.get(idempotencyKey));
    } finally {
      lease.close();
    }
  }

  /** 捕获此存储拥有的每个仅附加对象。 */
  TerminationStoreSnapshotV1 captureSnapshot() {
    return captureSnapshot(Collections.<TerminationLiquidityQuoteV1>emptyList());
  }

  /** 捕获每个仅附加对象以及提供的提交引用。 */
  TerminationStoreSnapshotV1 captureSnapshot(List<TerminationLiquidityQuoteV1> quotes) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      State current = state;
      List<SettlementCashflowV1> cashflows = new ArrayList<SettlementCashflowV1>();
      for (List<SettlementCashflowV1> values : current.cashflowsByAccount.values()) {
        cashflows.addAll(values);
      }
      List<TerminationExecutionBatchV1> batches = new ArrayList<TerminationExecutionBatchV1>();
      for (List<TerminationExecutionBatchV1> values : current.batchesByAccount.values()) {
        batches.addAll(values);
      }
      List<TerminationExecutionQueueV1> queues =
          new ArrayList<TerminationExecutionQueueV1>(current.queuesByAccount.values());
      List<TerminationStoreSnapshotV1.SettlementEntryV1> settlementEntries =
          new ArrayList<TerminationStoreSnapshotV1.SettlementEntryV1>(current.commandsByKey.size());
      for (Map.Entry<String, TerminationSettlementCommandV1> entry :
          current.commandsByKey.entrySet()) {
        TerminationSettlementResultV1 result = current.settlementsByKey.get(entry.getKey());
        if (result == null) {
          throw new IllegalStateException("termination store has a command without a result");
        }
        settlementEntries.add(
            new TerminationStoreSnapshotV1.SettlementEntryV1(entry.getValue(), result));
      }
      if (settlementEntries.size() != current.settlementsByKey.size()) {
        throw new IllegalStateException("termination store has a result without a command");
      }
      List<TerminationPriceRecordV1> records =
          new ArrayList<TerminationPriceRecordV1>(current.recordsById.values());
      List<TerminationExecutionPlanV1> plans =
          new ArrayList<TerminationExecutionPlanV1>(current.plansById.values());
      return new TerminationStoreSnapshotV1(
          records, plans, settlementEntries, queues, batches, cashflows, quotes);
    } finally {
      lease.close();
    }
  }

  /** 在确切的共享屏障上恢复完整的存储快照。 */
  static InMemoryTerminationStore restoreSnapshot(
      MutationBarrierV1 mutationBarrier, TerminationStoreSnapshotV1 snapshot) {
    InMemoryTerminationStore restored = new InMemoryTerminationStore(mutationBarrier);
    Map<String, TerminationPriceRecordV1> records = new TreeMap<String, TerminationPriceRecordV1>();
    Map<String, java.util.List<TerminationPriceRecordV1>> recordVersions =
        new TreeMap<String, java.util.List<TerminationPriceRecordV1>>();
    Map<String, String> recordCandidates = new TreeMap<String, String>();
    for (TerminationPriceRecordV1 record : snapshot.priceRecords()) {
      records.put(record.recordId(), record);
      java.util.List<TerminationPriceRecordV1> values = recordVersions.get(record.recordSeriesId());
      if (values == null) {
        values = new ArrayList<TerminationPriceRecordV1>();
        recordVersions.put(record.recordSeriesId(), values);
      }
      values.add(record);
    }
    Map<String, TerminationExecutionPlanV1> plans =
        new TreeMap<String, TerminationExecutionPlanV1>();
    for (TerminationExecutionPlanV1 plan : snapshot.plans()) {
      plans.put(plan.planId(), plan);
    }
    Map<String, TerminationSettlementCommandV1> commands =
        new TreeMap<String, TerminationSettlementCommandV1>();
    Map<String, TerminationSettlementResultV1> settlements =
        new TreeMap<String, TerminationSettlementResultV1>();
    for (TerminationStoreSnapshotV1.SettlementEntryV1 entry : snapshot.settlementEntries()) {
      commands.put(entry.command().idempotencyKey(), entry.command());
      settlements.put(entry.command().idempotencyKey(), entry.result());
    }
    Map<String, TerminationExecutionQueueV1> queues =
        new TreeMap<String, TerminationExecutionQueueV1>();
    for (TerminationExecutionQueueV1 queue : snapshot.queues()) {
      queues.put(queueKey(queue.plan().planId(), queue.accountId()), queue);
    }
    Map<String, java.util.List<TerminationExecutionBatchV1>> batches =
        new TreeMap<String, java.util.List<TerminationExecutionBatchV1>>();
    for (TerminationExecutionBatchV1 batch : snapshot.batches()) {
      String key = queueKey(batch.plan().planId(), batch.accountId());
      java.util.List<TerminationExecutionBatchV1> values = batches.get(key);
      if (values == null) {
        values = new ArrayList<TerminationExecutionBatchV1>();
        batches.put(key, values);
      }
      values.add(batch);
    }
    Map<String, java.util.List<SettlementCashflowV1>> cashflows =
        new TreeMap<String, java.util.List<SettlementCashflowV1>>();
    for (SettlementCashflowV1 cashflow : snapshot.cashflows()) {
      String key = queueKey(cashflow.planId(), cashflow.accountId());
      java.util.List<SettlementCashflowV1> values = cashflows.get(key);
      if (values == null) {
        values = new ArrayList<SettlementCashflowV1>();
        cashflows.put(key, values);
      }
      values.add(cashflow);
    }
    restored.state =
        new State(
            records,
            recordVersions,
            recordCandidates,
            plans,
            settlements,
            commands,
            queues,
            batches,
            cashflows);
    return restored;
  }

  /** 准备一份仅附加的价格记录出版物。 */
  PriceCandidate preparePriceRecord(TerminationPriceRecordV1 record, String exactCandidateKey) {
    requireBarrier();
    State base = state;
    String existingId = base.recordIdByCandidate.get(exactCandidateKey);
    if (existingId != null) {
      TerminationPriceRecordV1 existing = base.recordsById.get(existingId);
      if (existing.equals(record)) {
        return PriceCandidate.idempotent(base, existing);
      }
      throw new IllegalArgumentException("exact price candidate conflicts with stored record");
    }
    TerminationPriceRecordV1 existingById = base.recordsById.get(record.recordId());
    if (existingById != null) {
      if (existingById.equals(record)) {
        return PriceCandidate.idempotent(base, existingById);
      }
      throw new IllegalArgumentException("price record id conflicts with stored payload");
    }
    java.util.List<TerminationPriceRecordV1> versions =
        base.recordVersionsBySeries.get(record.recordSeriesId());
    int expectedVersion =
        versions == null || versions.isEmpty()
            ? 1
            : versions.get(versions.size() - 1).recordVersion() + 1;
    if (record.recordVersion() != expectedVersion) {
      throw new IllegalArgumentException("price record version is not the next series version");
    }
    if (versions != null && !versions.isEmpty()) {
      TerminationPriceRecordV1 head = versions.get(versions.size() - 1);
      if (!record.supersedesRecordId().isPresent()
          || !record.supersedesRecordId().get().equals(head.recordId())) {
        throw new IllegalArgumentException("price record does not supersede the current head");
      }
    }
    Map<String, TerminationPriceRecordV1> nextById =
        new TreeMap<String, TerminationPriceRecordV1>(base.recordsById);
    nextById.put(record.recordId(), record);
    Map<String, java.util.List<TerminationPriceRecordV1>> nextBySeries =
        copyListMap(base.recordVersionsBySeries);
    java.util.List<TerminationPriceRecordV1> appended =
        versions == null
            ? new ArrayList<TerminationPriceRecordV1>()
            : new ArrayList<TerminationPriceRecordV1>(versions);
    appended.add(record);
    nextBySeries.put(record.recordSeriesId(), Collections.unmodifiableList(appended));
    Map<String, String> nextCandidates = new TreeMap<String, String>(base.recordIdByCandidate);
    nextCandidates.put(exactCandidateKey, record.recordId());
    State next = base.withPriceState(nextById, nextBySeries, nextCandidates);
    return PriceCandidate.prepared(base, next, record);
  }

  /** 准备一份仅附加计划出版物。 */
  PlanCandidate preparePlan(TerminationExecutionPlanV1 plan) {
    requireBarrier();
    State base = state;
    TerminationExecutionPlanV1 existing = base.plansById.get(plan.planId());
    if (existing != null) {
      if (existing.equals(plan)) {
        return PlanCandidate.idempotent(base, existing);
      }
      throw new IllegalArgumentException("plan id conflicts with stored payload");
    }
    Map<String, TerminationExecutionPlanV1> nextPlans =
        new TreeMap<String, TerminationExecutionPlanV1>(base.plansById);
    nextPlans.put(plan.planId(), plan);
    return PlanCandidate.prepared(base, base.withPlans(nextPlans), plan);
  }

  /** 准备一份完整的和解出版物。 */
  SettlementCandidate prepareSettlement(
      TerminationSettlementCommandV1 command,
      TerminationSettlementResultV1 result,
      TerminationExecutionQueueV1 queue,
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow) {
    requireBarrier();
    State base = state;
    TerminationSettlementResultV1 existing = base.settlementsByKey.get(command.idempotencyKey());
    if (existing != null) {
      TerminationSettlementCommandV1 existingCommand =
          base.commandsByKey.get(command.idempotencyKey());
      if (command.equals(existingCommand)) {
        return SettlementCandidate.idempotent(base, existing);
      }
      throw new IllegalArgumentException("settlement key conflicts with stored command");
    }
    String key = queueKey(command.planId(), command.accountId());
    Map<String, TerminationSettlementResultV1> nextSettlements =
        new TreeMap<String, TerminationSettlementResultV1>(base.settlementsByKey);
    nextSettlements.put(command.idempotencyKey(), result);
    Map<String, TerminationSettlementCommandV1> nextCommands =
        new TreeMap<String, TerminationSettlementCommandV1>(base.commandsByKey);
    nextCommands.put(command.idempotencyKey(), command);
    Map<String, TerminationExecutionQueueV1> nextQueues =
        new TreeMap<String, TerminationExecutionQueueV1>(base.queuesByAccount);
    nextQueues.put(key, queue);
    Map<String, java.util.List<TerminationExecutionBatchV1>> nextBatches =
        copyListMap(base.batchesByAccount);
    java.util.List<TerminationExecutionBatchV1> batches = base.batchesByAccount.get(key);
    java.util.List<TerminationExecutionBatchV1> appendedBatches =
        batches == null
            ? new ArrayList<TerminationExecutionBatchV1>()
            : new ArrayList<TerminationExecutionBatchV1>(batches);
    appendedBatches.add(batch);
    nextBatches.put(key, Collections.unmodifiableList(appendedBatches));
    Map<String, java.util.List<SettlementCashflowV1>> nextCashflows =
        copyListMap(base.cashflowsByAccount);
    java.util.List<SettlementCashflowV1> cashflows = base.cashflowsByAccount.get(key);
    java.util.List<SettlementCashflowV1> appendedCashflows =
        cashflows == null
            ? new ArrayList<SettlementCashflowV1>()
            : new ArrayList<SettlementCashflowV1>(cashflows);
    appendedCashflows.add(cashflow);
    nextCashflows.put(key, Collections.unmodifiableList(appendedCashflows));
    State next =
        base.withSettlementState(
            nextSettlements, nextCommands, nextQueues, nextBatches, nextCashflows);
    return SettlementCandidate.prepared(base, next, result);
  }

  private void requireBarrier() {
    if (!mutationBarrier.isHeldByCurrentThread()) {
      throw new IllegalStateException("termination store mutation requires the shared barrier");
    }
  }

  private static String queueKey(String planId, String accountId) {
    return planId.length() + ":" + planId + accountId;
  }

  private static <T> Map<String, java.util.List<T>> copyListMap(
      Map<String, java.util.List<T>> source) {
    Map<String, java.util.List<T>> copied = new TreeMap<String, java.util.List<T>>();
    for (Map.Entry<String, java.util.List<T>> entry : source.entrySet()) {
      copied.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<T>(entry.getValue())));
    }
    return copied;
  }

  /** 不可变的完整存储状态。 */
  private static final class State {
    private final Map<String, TerminationPriceRecordV1> recordsById;
    private final Map<String, java.util.List<TerminationPriceRecordV1>> recordVersionsBySeries;
    private final Map<String, String> recordIdByCandidate;
    private final Map<String, TerminationExecutionPlanV1> plansById;
    private final Map<String, TerminationSettlementResultV1> settlementsByKey;
    private final Map<String, TerminationSettlementCommandV1> commandsByKey;
    private final Map<String, TerminationExecutionQueueV1> queuesByAccount;
    private final Map<String, java.util.List<TerminationExecutionBatchV1>> batchesByAccount;
    private final Map<String, java.util.List<SettlementCashflowV1>> cashflowsByAccount;

    private State(
        Map<String, TerminationPriceRecordV1> recordsById,
        Map<String, java.util.List<TerminationPriceRecordV1>> recordVersionsBySeries,
        Map<String, String> recordIdByCandidate,
        Map<String, TerminationExecutionPlanV1> plansById,
        Map<String, TerminationSettlementResultV1> settlementsByKey,
        Map<String, TerminationSettlementCommandV1> commandsByKey,
        Map<String, TerminationExecutionQueueV1> queuesByAccount,
        Map<String, java.util.List<TerminationExecutionBatchV1>> batchesByAccount,
        Map<String, java.util.List<SettlementCashflowV1>> cashflowsByAccount) {
      this.recordsById = immutable(recordsById);
      this.recordVersionsBySeries = immutableListMap(recordVersionsBySeries);
      this.recordIdByCandidate = immutable(recordIdByCandidate);
      this.plansById = immutable(plansById);
      this.settlementsByKey = immutable(settlementsByKey);
      this.commandsByKey = immutable(commandsByKey);
      this.queuesByAccount = immutable(queuesByAccount);
      this.batchesByAccount = immutableListMap(batchesByAccount);
      this.cashflowsByAccount = immutableListMap(cashflowsByAccount);
    }

    private static State empty() {
      return new State(
          Collections.<String, TerminationPriceRecordV1>emptyMap(),
          Collections.<String, java.util.List<TerminationPriceRecordV1>>emptyMap(),
          Collections.<String, String>emptyMap(),
          Collections.<String, TerminationExecutionPlanV1>emptyMap(),
          Collections.<String, TerminationSettlementResultV1>emptyMap(),
          Collections.<String, TerminationSettlementCommandV1>emptyMap(),
          Collections.<String, TerminationExecutionQueueV1>emptyMap(),
          Collections.<String, java.util.List<TerminationExecutionBatchV1>>emptyMap(),
          Collections.<String, java.util.List<SettlementCashflowV1>>emptyMap());
    }

    private State withPriceState(
        Map<String, TerminationPriceRecordV1> nextRecords,
        Map<String, java.util.List<TerminationPriceRecordV1>> nextSeries,
        Map<String, String> nextCandidates) {
      return new State(
          nextRecords,
          nextSeries,
          nextCandidates,
          plansById,
          settlementsByKey,
          commandsByKey,
          queuesByAccount,
          batchesByAccount,
          cashflowsByAccount);
    }

    private State withPlans(Map<String, TerminationExecutionPlanV1> nextPlans) {
      return new State(
          recordsById,
          recordVersionsBySeries,
          recordIdByCandidate,
          nextPlans,
          settlementsByKey,
          commandsByKey,
          queuesByAccount,
          batchesByAccount,
          cashflowsByAccount);
    }

    private State withSettlementState(
        Map<String, TerminationSettlementResultV1> nextSettlements,
        Map<String, TerminationSettlementCommandV1> nextCommands,
        Map<String, TerminationExecutionQueueV1> nextQueues,
        Map<String, java.util.List<TerminationExecutionBatchV1>> nextBatches,
        Map<String, java.util.List<SettlementCashflowV1>> nextCashflows) {
      return new State(
          recordsById,
          recordVersionsBySeries,
          recordIdByCandidate,
          plansById,
          nextSettlements,
          nextCommands,
          nextQueues,
          nextBatches,
          nextCashflows);
    }

    private static <V> Map<String, V> immutable(Map<String, V> source) {
      return Collections.unmodifiableMap(new TreeMap<String, V>(source));
    }

    private static <V> Map<String, java.util.List<V>> immutableListMap(
        Map<String, java.util.List<V>> source) {
      Map<String, java.util.List<V>> copied = new TreeMap<String, java.util.List<V>>();
      for (Map.Entry<String, java.util.List<V>> entry : source.entrySet()) {
        copied.put(
            entry.getKey(), Collections.unmodifiableList(new ArrayList<V>(entry.getValue())));
      }
      return Collections.unmodifiableMap(copied);
    }
  }

  /** 不透明的价格记录发布能力。 */
  static final class PriceCandidate {
    private final State base;
    private final State next;
    private final TerminationPriceRecordV1 record;
    private final boolean idempotent;
    private boolean published;

    private PriceCandidate(
        State base, State next, TerminationPriceRecordV1 record, boolean idempotent) {
      this.base = base;
      this.next = next;
      this.record = record;
      this.idempotent = idempotent;
    }

    private static PriceCandidate prepared(
        State base, State next, TerminationPriceRecordV1 record) {
      return new PriceCandidate(base, next, record, false);
    }

    private static PriceCandidate idempotent(State base, TerminationPriceRecordV1 record) {
      return new PriceCandidate(base, base, record, true);
    }

    TerminationPriceRecordV1 record() {
      return record;
    }
  }

  /** 不透明的计划发布能力。 */
  static final class PlanCandidate {
    private final State base;
    private final State next;
    private final TerminationExecutionPlanV1 plan;
    private final boolean idempotent;

    private PlanCandidate(
        State base, State next, TerminationExecutionPlanV1 plan, boolean idempotent) {
      this.base = base;
      this.next = next;
      this.plan = plan;
      this.idempotent = idempotent;
    }

    private static PlanCandidate prepared(State base, State next, TerminationExecutionPlanV1 plan) {
      return new PlanCandidate(base, next, plan, false);
    }

    private static PlanCandidate idempotent(State base, TerminationExecutionPlanV1 plan) {
      return new PlanCandidate(base, base, plan, true);
    }

    TerminationExecutionPlanV1 plan() {
      return plan;
    }
  }

  /** 不透明的完全结算公布能力。 */
  static final class SettlementCandidate {
    private final State base;
    private final State next;
    private final TerminationSettlementResultV1 result;
    private final boolean idempotent;
    private boolean published;

    private SettlementCandidate(
        State base, State next, TerminationSettlementResultV1 result, boolean idempotent) {
      this.base = base;
      this.next = next;
      this.result = result;
      this.idempotent = idempotent;
    }

    private static SettlementCandidate prepared(
        State base, State next, TerminationSettlementResultV1 result) {
      return new SettlementCandidate(base, next, result, false);
    }

    private static SettlementCandidate idempotent(
        State base, TerminationSettlementResultV1 result) {
      return new SettlementCandidate(base, base, result, true);
    }

    TerminationSettlementResultV1 result() {
      return result;
    }
  }

  /** 使用一份参考掉期发布一份候选价格。 */
  void publishPrepared(PriceCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    requireBarrier();
    if (candidate.idempotent) {
      return;
    }
    if (state != candidate.base) {
      throw new IllegalStateException("price candidate became stale");
    }
    state = candidate.next;
    candidate.published = true;
  }

  /** 回滚一项已发布的候选价格。 */
  void rollbackPrepared(PriceCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    requireBarrier();
    if (!candidate.published) {
      return;
    }
    if (state != candidate.next) {
      throw new IllegalStateException("price candidate rollback observed intervening state");
    }
    state = candidate.base;
    candidate.published = false;
  }

  /** 使用一个参考交换发布一个候选计划。 */
  void publishPrepared(PlanCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    requireBarrier();
    if (candidate.idempotent) {
      return;
    }
    if (state != candidate.base) {
      throw new IllegalStateException("plan candidate became stale");
    }
    state = candidate.next;
  }

  /** 使用一份参考互换发布一份完整的和解候选方案。 */
  void publishPrepared(SettlementCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    requireBarrier();
    if (candidate.idempotent) {
      return;
    }
    if (state != candidate.base) {
      throw new IllegalStateException("settlement candidate became stale");
    }
    state = candidate.next;
    candidate.published = true;
  }

  /** 回滚一项已发布的完整和解候选方案。 */
  void rollbackPrepared(SettlementCandidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    requireBarrier();
    if (!candidate.published) {
      return;
    }
    if (state != candidate.next) {
      throw new IllegalStateException("settlement rollback observed intervening state");
    }
    state = candidate.base;
    candidate.published = false;
  }
}
